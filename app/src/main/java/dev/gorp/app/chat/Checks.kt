package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData

/**
 * 检定开关：候选行动固定 [COUNT] 条。开着时 [CHECKED] 条要检定（建议表里写明属性和难度，界面带骰子标记），其余不检定；
 * 关着时全都不检定。卡设置没选过时按卡和预设里有没有检定 / 属性 / 骰子机制定（[detect]）。
 *
 * 点带检定的那几条（[checked] 认出来的行，命令不是「无」「必成」「必败」）时由 [CheckRoller] 在本地掷骰，
 * 结果和行动一起填进输入框，正文按 [WRITE_NOTE] 照结果写。
 */
object Checks {
    const val COUNT = 6
    const val CHECKED = 3

    private val WORDS = listOf("检定", "骰", "掷", "d20", "d100", "1d", "属性", "dice", "TRPG", "COC", "DND", "跑团")

    /** 卡（人物卡字段、世界书）或正文预设的条目里提到了检定机制。 */
    fun detect(card: CharacterCard, preset: Preset?): Boolean {
        val texts = sequenceOf(card.description, card.personality, card.scenario) +
            card.book?.entries.orEmpty().asSequence().filter { it.enabled }.flatMap { sequenceOf(it.comment, it.content) } +
            preset?.prompts.orEmpty().asSequence().filter { it.enabled }.map { it.content }
        return texts.any { text -> WORDS.any { text.contains(it, ignoreCase = true) } }
    }

    /** 这条建议要不要检定：骰子命令不是空的，也不是「无」「必成」「必败」这类直接给结果的。 */
    fun needsCheck(suggestion: CheckSuggestion): Boolean = suggestion.command.isNotBlank() && suggestion.fixed == null

    /** 建议表能放几行：row_id 有上限且小于 [COUNT] 时按上限来（老模板是 5 行）。 */
    fun capacity(sheet: Sheet): Int = runCatching { sheet.schema.maxRows }.getOrNull()?.coerceAtMost(COUNT) ?: COUNT

    /** 在 [capacity] 条里要检定的几条。 */
    fun checkedOf(total: Int, on: Boolean): Int = if (on) minOf(CHECKED, total / 2 + total % 2) else 0

    /** 建议表 note 里候选行动规则那一段的开头；有它就说明规则已经写在表里了。 */
    const val RULES_HEAD = "【候选行动规则】"
    private const val RULES_TAIL = "玩家也可以不选，自己写行动。"
    private val RULES_BLOCK = Regex(Regex.escape(RULES_HEAD) + "[\\s\\S]*?" + Regex.escape(RULES_TAIL))
    private val ROW_RANGE = Regex("""(CHECK\s*\(\s*row_id\s+BETWEEN\s+1\s+AND\s+)(\d+)(\s*\))""", RegexOption.IGNORE_CASE)

    /**
     * 写进建议表 note 的候选行动规则。检定开关是运行时变的，所以开、关两种都写，每轮另给一句「本轮检定：开/关」。
     * 这样玩家在表格界面就看得到、改得了，不靠每轮临时注入一长段。
     */
    fun note(total: Int = COUNT): String {
        val checked = checkedOf(total, true)
        return RULES_HEAD + "每轮整表重写（先 DELETE 清空再 INSERT），固定 $total 条，一条一行；几条方向各不相同（行动、对话、探索、战斗、回避之类尽量分散），每条是玩家能直接执行的一句话。\n" +
            "检定开时：其中 $checked 条要检定，骰子命令那一列写「检定 <角色> <属性> 难度=<难度>」，属性名用表里已有的；另外 ${total - checked} 条写「无」。\n" +
            "检定关时：$total 条的骰子命令一律写「无」。本轮开没开看填表提示里的「本轮检定」。\n" +
            "选项不是唯一出路，" + RULES_TAIL
    }

    /** 建议表的 note 里已经写着候选行动规则。 */
    fun hasRules(sheet: Sheet): Boolean = RULES_HEAD in sheet.note

    /**
     * 初始化时整理建议表：row_id 上限不到 [COUNT] 的改成 [COUNT]，note 开头写上（或换成最新的）候选行动规则，
     * 卡自己的口吻、属性名之类留在后面。不是检定建议表的原样返回。
     */
    fun prepare(sheet: Sheet): Sheet {
        if (DiceTables.kindOf(sheet) != DiceTables.Kind.CHECK) return sheet
        val ddl = ROW_RANGE.find(sheet.ddl)?.takeIf { it.groupValues[2].toInt() < COUNT }
            ?.let { sheet.ddl.replaceRange(it.range, it.groupValues[1] + COUNT + it.groupValues[3]) } ?: sheet.ddl
        val rest = sheet.note.replace(RULES_BLOCK, "").trim()
        val upgraded = sheet.copy(ddl = ddl)
        val rules = note(capacity(upgraded))
        return upgraded.copy(note = if (rest.isEmpty()) rules else rules + "\n" + rest)
    }

    fun prepare(sheets: List<Sheet>): List<Sheet> = sheets.map(::prepare)

    /**
     * 填表提示词里讲候选行动的那段；[sheet] 是建议表。规则已经写在表的 note 里时只给一句本轮开关（省 token，不和 note 重复）；
     * 表里放不下 [COUNT] 条（玩家改回 5 行）时补一句按几条写。老卡的 note 里没有规则，照旧给整段。
     */
    fun rules(sheet: Sheet, on: Boolean): String {
        val total = capacity(sheet)
        val checked = checkedOf(total, on)
        if (hasRules(sheet)) {
            return "【候选行动】本轮检定：${if (on) "开" else "关"}" +
                if (total != COUNT) "（「${sheet.name}」只放得下 $total 条：按 $total 条写，其中 $checked 条要检定）" else ""
        }
        return buildString {
            append("【候选行动（「${sheet.name}」）】每轮整表重写，固定 $total 条，一条一行，方向各不相同。")
            if (on) {
                append("其中 $checked 条需要检定：检定那一列写明用哪个属性、难度多少（照表规则里的命令格式，如「检定 <角色> <属性> 难度=<难度>」，属性名用表里已有的）；")
                append("另外 ${total - checked} 条不需要检定，那一列写「无」。")
            } else {
                append("检定已关闭：$total 条都不需要检定，检定那一列一律写「无」。")
            }
        }
    }

    /**
     * 这一轮填完后建议表对不对：条数和检定条数都要对上，不对就返回交回填表重写的说明。
     * 只认 [DiceTables.Kind.CHECK] 的表；没有这张表时不查。
     */
    fun problem(sheets: List<Sheet>, data: TableData, on: Boolean): String? {
        val sheet = sheets.firstOrNull { DiceTables.kindOf(it) == DiceTables.Kind.CHECK } ?: return null
        val rows = DiceTables.suggestions(listOf(sheet), data, limit = Int.MAX_VALUE)
        val total = capacity(sheet)
        val checked = checkedOf(total, on)
        val have = rows.count(::needsCheck)
        if (rows.size == total && have == checked) return null
        return "「${sheet.name}」现在 ${rows.size} 条、其中 $have 条要检定，应是 $total 条、其中 $checked 条要检定。" +
            "先 DELETE 清空这张表，再 INSERT 写满 $total 条；别的表不用重复提交。"
    }

    /** 带检定的候选行动（按钮文字），界面据此加骰子标记。 */
    fun checked(sheets: List<Sheet>, data: TableData): Set<String> =
        DiceTables.suggestions(sheets, data).filter(::needsCheck).map { it.label.trim() }.toSet()

    /** 正文要知道：输入里「（检定：… → 结果）」是程序掷出来的，照着写；要检定却没有结果时按表里的属性和难度自己裁定。 */
    const val WRITE_NOTE = "【检定】玩家输入里「（检定：… → 大成功/成功/失败/大失败）」是程序已经掷出的结果，是这一轮的既定事实：照这个成败写，不改判、不重掷，也不必在正文里复述骰点。" +
        "玩家本轮的行动如果要检定而输入里没有结果，就按记录表里的属性和难度自行裁定成败，并把结果写进剧情。"

    /**
     * 正文这一轮要不要带 [WRITE_NOTE]：玩家输入里有程序掷的检定结果（主动检定不受开关影响），
     * 或者这张卡有建议表且检定开着。
     */
    fun writeNote(input: String?, checksOn: Boolean): String? =
        WRITE_NOTE.takeIf { checksOn || (input != null && CheckRoller.PATTERN.containsMatchIn(input)) }
}
