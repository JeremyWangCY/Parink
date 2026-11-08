package dev.gorp.app.plugin

import dev.gorp.app.chat.CheckSuggestion
import dev.gorp.app.chat.Dice
import dev.gorp.app.chat.DiceBook
import dev.gorp.app.chat.DiceCommand
import dev.gorp.app.chat.DiceCommands
import dev.gorp.app.chat.DiceException
import dev.gorp.app.chat.DiceService
import dev.gorp.app.chat.DiceStats
import dev.gorp.app.chat.DiceTables
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 骰子（AcuDice）：纯 Kotlin 的掷骰 / 检定引擎加一个声明式面板。
 *
 * **属性主要来自记录表**（这一局最新的 [TableData]，和正文填表用的是同一份），记录表读不到才退回当前楼的 MVU 变量；
 * 检定建议表（表名含「检定建议」）的每一行在面板上是一个按钮，点了按 骰子命令 列执行并进流水；
 * 选项表 / 交互列给出的候选行动点一下送进输入框（走 [PluginEffect.Input]，和外部插件同一个通道）。
 * 一样都没导入时照常可用：纯掷骰 + MVU 变量，不报错、不空白面板；面板会提示
 * 「表里没有数据时，先跑一轮正文让 AI 填表，或用显式 targetValue」。
 *
 * 和上游 AcuDice 的关系：只照它的 API 文档和类型重写了行为和字段名。上游是 AFPL 授权，
 * 它的 JS 和 2.2MB 的 stable.js 产物一行都不能进这个仓库，所以这里没有任何它的代码。
 *
 * 默认关闭，理由见 [Builtins.DEFAULT_OFF]。关着的时候 [prompt]、[afterReply]、[panel] 都不会被调到。
 */
class DicePlugin(
    private val dice: DiceService,
    /** 这一局导入的记录表（ChatEngine.sheets）；没导入时给空表。 */
    private val sheets: suspend (String) -> List<Sheet>? = { null },
    /** 这一局最新的填表结果（MemoryStore.latestTables）；没填过时是空表。 */
    private val tables: suspend (String) -> TableData = { emptyMap() },
    /** 正文自带的候选行动（ChatEngine.options）：以它为准，表驱动的排在后面。 */
    private val bodyOptions: suspend (String) -> List<String> = { emptyList() },
    /** 把一段文字送进对话输入框，走宿主已有的效果通道（[PluginEffect.Input]）。 */
    private val input: (String, String) -> Unit = { _, _ -> },
    /** 玩家设的主角名：把「检定 小明 …」认回常驻主角表那一行（行名固定叫「主角」）。 */
    private val hero: () -> String = { "" },
) : BuiltinPlugin {
    override val manifest = Builtins.DICE

    /** 面板上回选的角色；面板关掉就没了，只影响下次打开时的默认选项。 */
    private var character: String? = null

    /** 正文之前：这一轮掷过骰子才加一段注记，没掷返回 null，不污染提示词。 */
    override suspend fun prompt(turn: BuiltinPlugin.Turn): String? {
        val pending = dice.pending(turn.chatId)
        if (pending.isEmpty()) return null
        val shown = pending.take(MAX_NOTES)
        return buildString {
            append("【本轮掷骰】玩家刚掷出的结果，已经生效，写正文时照它来，不要改写数字：\n")
            shown.forEach { append("- ").append(it.line).append('\n') }
            if (pending.size > shown.size) append("- 另有 ").append(pending.size - shown.size).append(" 条较早的结果\n")
        }.trimEnd()
    }

    /** 落楼之后：这批结果已经进过提示词了，重试时不再重复注入。 */
    override suspend fun afterReply(turn: BuiltinPlugin.Turn) = dice.consume(turn.chatId)

    /**
     * 面板：掷骰输入框、按记录表 / MVU 的属性检定与对抗、检定建议表的按钮、表驱动的行动选项、最近结果。
     * 属性、建议和选项每次都重新读这一局的表和变量，不在插件里缓存。
     */
    override suspend fun panel(action: String?, values: Map<String, JsonElement>, chatId: String?, ctx: PluginHost.Ctx?): List<PanelNode> {
        if (chatId == null) return listOf(PanelNode.Text("掷骰面板要在对话里打开。", "caption"))
        val stat = ctx?.full?.get("variables") as? JsonObject
        val sheetList = runCatching { sheets(chatId).orEmpty() }.getOrDefault(emptyList())
        val data = runCatching { tables(chatId) }.getOrDefault(emptyMap())
        val book = DiceBook.of(sheetList, data, stat, hero())
        val roster = book.roster()
        val name = values.text("character")?.ifBlank { null }?.takeIf { it in roster }
            ?: character?.takeIf { it in roster } ?: roster.firstOrNull().orEmpty()
        val attributes = book.attributes(name)
        val formula = values.text("formula")?.ifBlank { null } ?: DEFAULT_FORMULA
        // 下拉里选过的属性；换角色后旧属性可能不存在，这时候照实报「没有这个属性」，不悄悄换一个去检定。
        val requested = values.text("attribute")?.ifBlank { null }
        val attribute = requested?.takeIf { it in attributes } ?: attributes.keys.firstOrNull().orEmpty()
        val target = requested?.takeIf { it !in attributes } ?: attribute
        character = name.ifBlank { null }
        // 对抗检定的平局规则：面板上可以选，认不出的值退回默认的「发起方胜」。
        val tieText = values.text("tieRule")?.takeIf { it in TIE_RULES } ?: TIE_RULES.first()

        val suggestions = runCatching { DiceTables.suggestions(sheetList, data) }.getOrDefault(emptyList())
        val body = runCatching { bodyOptions(chatId) }.getOrDefault(emptyList())
        val fromTables = runCatching { DiceTables.options(sheetList, data) }.getOrDefault(emptyList())
        val merged = DiceTables.merge(body, fromTables)

        val nodes = mutableListOf<PanelNode>()
        // 面板动作一律兜住：出错只显示一行错误，面板其余部分照常画出来（命令解析失败不能把面板弄没）。
        val notice = runCatching {
            when {
                action == "roll" -> roll(chatId, formula)
                action == "check" -> check(chatId, book, name, target)
                action == "contest" -> contest(chatId, book, name, target, tieText)
                action == "clear" -> { dice.clear(chatId); "记录已清空。" }
                action != null && action.startsWith(SUGGESTION) -> suggestion(chatId, book, suggestions, action.removePrefix(SUGGESTION).toIntOrNull())
                action != null && (action.startsWith(OPTION) || action.startsWith(BODY)) -> {
                    val index = action.substringAfter(':').toIntOrNull()
                    val text = merged.getOrNull(index ?: -1)
                        ?: throw DiceException("这条选项已经不在表里了（表可能刚被改过），刷新一下面板。")
                    input(chatId, text)
                    "已把「" + text + "」填进输入框。"
                }
                else -> null
            }
        }.getOrElse { e -> e.message ?: e.javaClass.simpleName }
        notice?.let { nodes += PanelNode.Text(it, "body") }

        nodes += PanelNode.Text("掷骰", "title")
        nodes += PanelNode.Input("formula", "骰子表达式（2d6+3、4d6kh3、d%）", formula, 1)
        nodes += PanelNode.Row(listOf(PanelNode.Button("roll", "掷骰")))

        nodes += PanelNode.Divider
        nodes += PanelNode.Text("检定", "title")
        // 表里没有数据时把出路写清楚，别让玩家对着空面板猜为什么没有属性。
        if (data.values.none { it.isNotEmpty() }) {
            nodes += PanelNode.Text("表里没有数据时，先跑一轮正文让 AI 填表，或用显式 targetValue（检定命令里写死目标值）。", "caption")
        }
        if (roster.isEmpty()) {
            nodes += PanelNode.Text(book.missing("", "") + "。可以照常掷骰，或者先让正文填一次记录表 / 结算一次变量。", "caption")
        } else {
            if (roster.size > 1) nodes += PanelNode.Select("character", "角色", roster, name)
            if (attributes.isEmpty()) {
                nodes += PanelNode.Text(
                    "没有「" + name.ifBlank { DiceStats.GROUP } + "」的属性。找的是：表名含 " +
                        DiceTables.HERO_WORDS.joinToString("/") + "（主角表）或 " + DiceTables.NPC_WORDS.joinToString("/") +
                        "（NPC 表），名称列含 姓名/名称，还要有一列列名含「属性」；这局导入的表：" +
                        (if (book.tableNames.isEmpty()) "没有" else book.tableNames.joinToString("、")),
                    "caption",
                )
            } else {
                nodes += PanelNode.Select("attribute", "属性", attributes.keys.toList(), attribute)
                nodes += PanelNode.Text("目标值：" + (attributes[attribute] ?: "—") + "（来自" + book.source(name, attribute) + "）", "caption")
                nodes += PanelNode.Row(listOf(PanelNode.Button("check", "检定 1d100"), PanelNode.Button("contest", "对抗")))
                // 验收要求三条平局规则都能用：引擎和脚本桥有，面板也得能选（默认发起方胜）。
                nodes += PanelNode.Select("tieRule", "平局规则", TIE_RULES, tieText)
            }
        }

        // 检定建议表：表名含「检定建议」，每行一个按钮；解析不了的那行显示成错误，不影响别的行。
        if (suggestions.isNotEmpty()) {
            nodes += PanelNode.Divider
            nodes += PanelNode.Text("检定建议（来自记录表）", "title")
            suggestions.forEachIndexed { index, item -> nodes += suggestionNode(index, item) }
        }

        // 行动选项：正文自带的 <options> 在前（以它为准、不覆盖不删除），表驱动的排在后面。
        if (merged.isNotEmpty()) {
            nodes += PanelNode.Divider
            nodes += PanelNode.Text("行动选项", "title")
            if (fromTables.isNotEmpty()) nodes += PanelNode.Text("正文自带的选项排在前面；下面是记录表里给的。点一下填进输入框。", "caption")
            merged.chunked(2).forEach { row ->
                val start = merged.indexOf(row.first())
                nodes += PanelNode.Row(
                    row.mapIndexed { offset, text ->
                        val index = start + offset
                        PanelNode.Button((if (index < body.size) BODY else OPTION) + index, text)
                    },
                )
            }
        }

        nodes += PanelNode.Divider
        nodes += PanelNode.Text("最近结果", "title")
        val recent = dice.history(chatId, PANEL_HISTORY)
        if (recent.isEmpty()) nodes += PanelNode.Text("还没有掷过。", "caption") else recent.forEach { nodes += PanelNode.Text(it.line, "caption") }
        if (recent.isNotEmpty()) nodes += PanelNode.Row(listOf(PanelNode.Button("clear", "清空记录")))
        return nodes
    }

    /** 掷骰的结果：一行算式和总数，再一行每个骰子的点数，方便现场核对。 */
    private fun roll(chatId: String, formula: String): String {
        val result = dice.roll(chatId, formula)
        if (result.dice.size <= 1) return result.breakdown
        return result.breakdown + "\n点数：" + result.dice.joinToString(", ") +
            if (result.kept.size != result.dice.size) "，保留 " + result.kept.joinToString(", ") else ""
    }

    private fun check(chatId: String, book: DiceBook, name: String, attribute: String): String {
        if (attribute.isBlank()) throw DiceException(book.missing(name, attribute))
        val target = book.value(name, attribute) ?: throw DiceException(book.missing(name, attribute))
        val result = dice.check(
            chatId, book,
            buildJsonObject { put("attribute", attribute); put("name", name); put("targetValue", target) },
        )
        return result.message + "\n" + detail(result) + "\n目标值来自" + book.source(name, attribute)
    }

    /** 对抗：同属性对上属性书里的另一个角色，平局按面板选的 [tieText]（默认发起方胜）。 */
    private fun contest(chatId: String, book: DiceBook, name: String, attribute: String, tieText: String): String {
        if (attribute.isBlank()) throw DiceException(book.missing(name, attribute))
        book.value(name, attribute) ?: throw DiceException(book.missing(name, attribute))
        val opponent = book.roster().firstOrNull { it != name && book.value(it, attribute) != null }
            ?: throw DiceException(
                "没有另一个有「" + attribute + "」的角色，对抗检定要两个人。查过的角色：" +
                    book.roster().joinToString("、").ifEmpty { "（没有）" },
            )
        val result = dice.contest(
            chatId, book,
            buildJsonObject {
                put("left", buildJsonObject { put("name", name); put("attribute", attribute) })
                put("right", buildJsonObject { put("name", opponent); put("attribute", attribute) })
                put("rule", tieRuleOf(tieText))
            },
        )
        return result.message
    }

    /** 检定建议表的一行：解析命令、执行、把结果写进流水。解析不了抛 DiceException，面板显示成一行错误。 */
    private fun suggestion(chatId: String, book: DiceBook, suggestions: List<CheckSuggestion>, index: Int?): String {
        val item = suggestions.getOrNull(index ?: -1)
            ?: throw DiceException("这条检定建议已经不在表里了（表可能刚被改过），刷新一下面板。")
        return dice.command(chatId, book, item.command).text
    }

    /** 检定建议的一行按钮 + 命令原文；命令看不懂时换成一行错误，不挡其他行。 */
    private fun suggestionNode(index: Int, item: CheckSuggestion): PanelNode {
        val parsed = runCatching { DiceCommands.parse(item.command) }
        val error = parsed.exceptionOrNull()
        return if (error == null) {
            val children = mutableListOf<PanelNode>(
                PanelNode.Button(SUGGESTION + index, item.label),
                PanelNode.Text(item.caption, "caption"),
            )
            // 难度词认不出时按普通门槛算——这一点要让玩家看见，不然"困难"写错字会被当成普通。
            val difficulty = (parsed.getOrNull() as? DiceCommand.Check)?.difficulty
            if (difficulty != null && !DiceCommands.knows(difficulty)) {
                children += PanelNode.Text("难度「" + difficulty + "」看不懂，按普通（≤属性目标值）算。", "caption")
            }
            PanelNode.Column(children)
        } else {
            PanelNode.Column(
                listOf(
                    PanelNode.Text("「" + item.label + "」这条命令用不了：" + (error.message ?: "看不懂"), "caption"),
                    PanelNode.Text(item.caption, "caption"),
                ),
            )
        }
    }

    /** 面板交回来的值：输入框是字符串，认不出的当没填。 */
    private fun Map<String, JsonElement>.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** 面板上的三种平局规则 → 引擎认的 initiator_win / initiator_lose / tie。 */
    private fun tieRuleOf(label: String): String = when (label.trim()) {
        "发起方负" -> "initiator_lose"
        "平局" -> "tie"
        else -> "initiator_win"
    }

    private fun detail(check: Dice.Check): String = buildString {
        append("掷出 ").append(check.die).append("，目标 ").append(check.target).append("，余量 ").append(check.margin)
        if (check.criticalSuccess) append("（大成功）")
        if (check.criticalFailure) append("（大失败）")
    }

    private companion object {
        const val MAX_NOTES = 6
        const val PANEL_HISTORY = 8
        const val DEFAULT_FORMULA = "1d100"

        /** 面板上对抗检定的平局规则，顺序就是下拉里的顺序；第一条是默认。 */
        val TIE_RULES = listOf("发起方胜", "发起方负", "平局")

        /** 检定建议按钮 id 的前缀，后面跟表里的行号。 */
        const val SUGGESTION = "suggestion:"

        /** 行动选项按钮 id 的前缀，后面跟合并后的下标：正文自带的用 body:，表驱动的用 option:。 */
        const val OPTION = "option:"
        const val BODY = "body:"
    }
}
