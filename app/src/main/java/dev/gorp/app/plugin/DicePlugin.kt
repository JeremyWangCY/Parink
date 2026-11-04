package dev.gorp.app.plugin

import dev.gorp.app.chat.Dice
import dev.gorp.app.chat.DiceException
import dev.gorp.app.chat.DiceService
import dev.gorp.app.chat.DiceStats
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 骰子（AcuDice）：纯 Kotlin 的掷骰 / 检定引擎加一个声明式面板，属性读当前楼的 MVU 变量。
 *
 * 和上游 AcuDice 的关系：只照它的 API 文档和类型重写了行为和字段名。上游是 AFPL 授权，
 * 它的 JS 和 2.2MB 的 stable.js 产物一行都不能进这个仓库，所以这里没有任何它的代码。
 *
 * 默认关闭，理由见 [Builtins.DEFAULT_OFF]。关着的时候 [prompt]、[afterReply]、[panel] 都不会被调到。
 */
class DicePlugin(private val dice: DiceService) : BuiltinPlugin {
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

    /** 面板：掷骰输入框、按属性检定 / 对抗、最近结果。属性值每次都重新从这一楼的变量里查。 */
    override suspend fun panel(action: String?, values: Map<String, JsonElement>, chatId: String?, ctx: PluginHost.Ctx?): List<PanelNode> {
        if (chatId == null) return listOf(PanelNode.Text("掷骰面板要在对话里打开。", "caption"))
        val stat = ctx?.full?.get("variables") as? JsonObject
        val book = DiceStats.book(stat)
        val roster = book.roster()
        val name = values.text("character")?.ifBlank { null }?.takeIf { it in roster } ?: character?.takeIf { it in roster } ?: roster.firstOrNull().orEmpty()
        val attributes = book.attributes(name)
        val formula = values.text("formula")?.ifBlank { null } ?: DEFAULT_FORMULA
        val attribute = values.text("attribute")?.ifBlank { null }?.takeIf { it in attributes } ?: attributes.keys.firstOrNull().orEmpty()
        character = name.ifBlank { null }

        val nodes = mutableListOf<PanelNode>()
        val notice = runCatching {
            when (action) {
                "roll" -> roll(chatId, formula)
                "check" -> check(chatId, stat, name, attribute)
                "contest" -> contest(chatId, stat, name, attribute)
                "clear" -> { dice.clear(chatId); "记录已清空。" }
                else -> null
            }
        }.getOrElse { e -> if (e is DiceException) e.message else throw e }
        notice?.let { nodes += PanelNode.Text(it, "body") }

        nodes += PanelNode.Text("掷骰", "title")
        nodes += PanelNode.Input("formula", "骰子表达式（2d6+3、4d6kh3、d%）", formula, 1)
        nodes += PanelNode.Row(listOf(PanelNode.Button("roll", "掷骰")))

        nodes += PanelNode.Divider
        nodes += PanelNode.Text("检定", "title")
        if (stat == null) {
            nodes += PanelNode.Text("这一楼还没有 MVU 变量（stat_data），查不到属性；可以照常掷骰，或者先让正文结算一次变量。", "caption")
        } else if (roster.isEmpty() || (roster.singleOrNull() == DiceStats.GROUP && attributes.isEmpty())) {
            nodes += PanelNode.Text("这一楼的变量里没有能当属性用的数值。", "caption")
        } else {
            if (roster.size > 1 || roster.first() != DiceStats.GROUP) nodes += PanelNode.Select("character", "角色", roster, name)
            if (attributes.isEmpty()) {
                nodes += PanelNode.Text("变量里没有「${name.ifBlank { DiceStats.GROUP }}」的属性。", "caption")
            } else {
                nodes += PanelNode.Select("attribute", "属性", attributes.keys.toList(), attribute)
                nodes += PanelNode.Text("目标值：${attributes[attribute] ?: "—"}（来自这一楼的变量）", "caption")
                nodes += PanelNode.Row(listOf(PanelNode.Button("check", "检定 1d100"), PanelNode.Button("contest", "对抗")))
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

    private fun check(chatId: String, stat: JsonObject?, name: String, attribute: String): String {
        if (attribute.isBlank()) throw DiceException("这一楼的变量里没有可以检定的属性")
        val target = dice.value(stat, name, attribute) ?: throw DiceException(DiceService.missing(name, attribute))
        val result = dice.check(chatId, stat, buildJsonObject { put("attribute", attribute); put("name", name); put("targetValue", target) })
        return result.message + "\n" + detail(result)
    }

    /** 对抗：同属性对上变量里的另一个角色，平局按发起方胜（面板里没地方选规则，这是最常见的默认）。 */
    private fun contest(chatId: String, stat: JsonObject?, name: String, attribute: String): String {
        if (attribute.isBlank()) throw DiceException("这一楼的变量里没有可以对抗的属性")
        dice.value(stat, name, attribute) ?: throw DiceException(DiceService.missing(name, attribute))
        val opponent = dice.characters(stat).firstOrNull { it != name && dice.value(stat, it, attribute) != null }
            ?: throw DiceException("变量里没有另一个有「$attribute」的角色，对抗检定要两个人")
        val result = dice.contest(
            chatId, stat,
            buildJsonObject {
                put("left", buildJsonObject { put("name", name); put("attribute", attribute) })
                put("right", buildJsonObject { put("name", opponent); put("attribute", attribute) })
                put("rule", "initiator_win")
            },
        )
        return result.message
    }

    /** 面板交回来的值：输入框是字符串，认不出的当没填。 */
    private fun Map<String, JsonElement>.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun detail(check: Dice.Check): String = buildString {
        append("掷出 ").append(check.die).append("，目标 ").append(check.target).append("，余量 ").append(check.margin)
        if (check.criticalSuccess) append("（大成功）")
        if (check.criticalFailure) append("（大失败）")
    }

    private companion object {
        const val MAX_NOTES = 6
        const val PANEL_HISTORY = 8
        const val DEFAULT_FORMULA = "1d100"
    }
}