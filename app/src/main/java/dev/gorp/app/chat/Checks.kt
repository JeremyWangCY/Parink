package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData

/**
 * 检定开关：候选行动默认 [COUNT] 条。开着时按行动本身判断：结果有悬念的才要检定（建议表里写明属性和难度，界面带骰子标记），
 * 稳稳能做到的不检定，几条要检定不定数；关着时全都不检定。卡设置没选过时按卡和预设里有没有检定 / 属性 / 骰子机制定（[detect]）。
 *
 * 点带检定的那几条（[checked] 认出来的行，命令不是「无」「必成」「必败」）时由 [CheckRoller] 在本地掷骰，
 * 结果和行动一起填进输入框，正文按 [WRITE_NOTE] 照结果写。
 */
object Checks {
    const val COUNT = 4

    private val WORDS = listOf("检定", "骰", "掷", "d20", "d100", "1d", "属性", "dice", "TRPG", "COC", "DND", "跑团")

    /** 卡（人物卡字段、世界书）或正文预设的条目里提到了检定机制。 */
    fun detect(card: CharacterCard, preset: Preset?): Boolean {
        val texts = sequenceOf(card.description, card.personality, card.scenario) +
            card.book?.entries.orEmpty().asSequence().filter { it.enabled }.flatMap { sequenceOf(it.comment, it.content) } +
            preset?.prompts.orEmpty().asSequence().filter { it.enabled }.map { it.content }
        return texts.any { text -> WORDS.any { text.contains(it, ignoreCase = true) } }
    }

    /** 表里这一行有没有写「要掷骰」的命令（「无」「必成」「必败」不算）。填表验收看这个。 */
    private fun wantsCheck(suggestion: CheckSuggestion): Boolean = suggestion.command.isNotBlank() && suggestion.fixed == null

    /**
     * 这条候选行动能不能由内置检定在本地掷出来：只有「检定」命令可以。
     * 「对抗」和解析不了的命令由骰子面板 / 正文裁定，不带骰子标记，免得点了不掷骰还误报「属性表里没有这项」。
     */
    fun needsCheck(suggestion: CheckSuggestion): Boolean = wantsCheck(suggestion) &&
        runCatching { DiceCommands.parse(suggestion.command) }.getOrNull() is DiceCommand.Check

    /** 建议表能放几行：row_id 有上限且小于 [COUNT] 时按上限来（玩家自己改小过）。 */
    fun capacity(sheet: Sheet): Int = runCatching { sheet.schema.maxRows }.getOrNull()?.coerceAtMost(COUNT) ?: COUNT

    /** 检定开时命令怎么写：绝大多数只判主角，角色名可省；对抗和奖惩骰是骰子面板的能力，不进建议表。 */
    const val COMMAND_FORMAT = "「检定 <属性> [难度=普通/困难/极难]」，判文中出现的人时写「检定 <角色> <属性> [难度=…]」"

    /** 主角是默认对象，命令里不要多写一格；只有比拼才带记录表里那一行的姓名。 */
    const val ROLE_RULE = "只判主角就不写角色名（默认主角）；判文中出现的人才写记录表里那一行的姓名。属性名用表里已有的，不要臆造。"

    /** 难度不是形容词，是掷点门槛：填表模型按动作本身的阻力挑，别一律写普通，也别为凑难度硬挑极难。 */
    const val DIFFICULTY_RULE = "难度按这件事本身有多难定：普通 = 掷点 ≤ 属性目标值；困难 = ≤ 目标值的一半；" +
        "极难 = ≤ 目标值的五分之一（侦查 75 → 普通 ≤75、困难 ≤37、极难 ≤15）。" +
        "没有阻力、只是有悬念的用普通；有阻力、时间压力、对手干扰、环境恶劣用困难；" +
        "条件极差、几乎不可能、要超常发挥才够用极难。按行动逐条判断，几条可以各不相同。"

    /**
     * 候选行动里可以有一条不由主角起意：外面撞上来的事（突如其来的敲门、意外的来信、旁人捎来的话、天降之喜）。
     * 它不是玩家主动要做的动作，没有可判定的能力对抗，所以不检定，命令写「无」；玩家点它是让这件事发生。
     */
    const val OUTSIDE_RULE = "其中可以有一条不是主角主动去做、而是外界撞上来的（有人敲门、意外的来信、旁人捎来的传话、突如其来的变故或好事），" +
        "写成「突然发生什么」，玩家点它就是让它发生；这条没有可判定的动作，不检定，骰子命令写「无」。"

    /** 哪些要检定：按结果确不确定来定，不凑数。 */
    const val WHEN_CHECK = "结果不确定的行动才要检定——有风险、有阻力、要和人相争、靠能力或运气才可能做成的（类似跑团里 KP 让玩家掷骰的场合）；" +
        "稳稳能做到、没有悬念的日常举动不检定，骰子命令写「无」（剧情上注定成败的写「必成」「必败」）。几条要检定不定数，全要、全不要都可以，按行动本身判断，不要为凑数硬加或硬去。"

    /** 建议表 note 里候选行动规则那一段的开头；有它就说明规则已经写在表里了。 */
    const val RULES_HEAD = "【候选行动规则】"
    private const val RULES_TAIL = "玩家也可以不选，自己写行动。"
    private val RULES_BLOCK = Regex(Regex.escape(RULES_HEAD) + "[\\s\\S]*?" + Regex.escape(RULES_TAIL))
    private val ROW_RANGE = Regex("""(CHECK\s*\(\s*row_id\s+BETWEEN\s+1\s+AND\s+)(\d+)(\s*\))""", RegexOption.IGNORE_CASE)

    /** 老卡建议表里那段旧版检定说明（写了奖惩骰 / 对抗 / 「角色写具体姓名」），升级时整段换掉，避免两套规则并存。 */
    private val LEGACY_RULES = Regex("""检定分配看本请求里的【检定：开/关】：[\s\S]*?(?:若清单为空[^\n]*|(?=\n\n))""")

    /**
     * 写进建议表 note 的候选行动规则。检定开关是运行时变的，所以开、关两种都写，每轮另给一句「本轮检定：开/关」。
     * 这样玩家在表格界面就看得到、改得了，不靠每轮临时注入一长段。
     */
    fun note(total: Int = COUNT): String {
        return RULES_HEAD + "每轮整表重写（先 DELETE 清空再 INSERT），固定 $total 条，一条一行；几条方向各不相同（行动、对话、探索、战斗、回避之类尽量分散），每条都是能直接推进这一轮的一句话。\n" +
            OUTSIDE_RULE + "\n" +
            "检定开时：$WHEN_CHECK 要检定的，骰子命令那一列写$COMMAND_FORMAT。$ROLE_RULE $DIFFICULTY_RULE\n" +
            "检定关时：$total 条的骰子命令一律写「无」。本轮开没开看填表提示里的「本轮检定」。\n" +
            "选项不是唯一出路，" + RULES_TAIL
    }

    /** 建议表的 note 里已经写着候选行动规则。 */
    fun hasRules(sheet: Sheet): Boolean = RULES_HEAD in sheet.note

    /** note 里的规则是当前版本（老卡初始化时写的是「固定 6 条、其中 3 条要检定」，那就不算）。 */
    private fun hasCurrentRules(sheet: Sheet, total: Int): Boolean = note(COUNT) in sheet.note || note(total) in sheet.note

    /**
     * 初始化时整理建议表：row_id 上限不是 [COUNT] 的改成 [COUNT]，note 开头写上（或换成最新的）候选行动规则，
     * 卡自己的口吻、属性名之类留在后面。不是检定建议表的原样返回。
     */
    fun prepare(sheet: Sheet): Sheet {
        if (DiceTables.kindOf(sheet) != DiceTables.Kind.CHECK) return sheet
        val ddl = ROW_RANGE.find(sheet.ddl)?.takeIf { it.groupValues[2].toInt() != COUNT }
            ?.let { sheet.ddl.replaceRange(it.range, it.groupValues[1] + COUNT + it.groupValues[3]) } ?: sheet.ddl
        val rest = sheet.note.replace(RULES_BLOCK, "").replace(LEGACY_RULES, "").trim()
        val upgraded = sheet.copy(ddl = ddl)
        val rules = note(capacity(upgraded))
        return upgraded.copy(note = if (rest.isEmpty()) rules else rules + "\n" + rest)
    }

    fun prepare(sheets: List<Sheet>): List<Sheet> = sheets.map(::prepare)

    /**
     * 填表提示词里讲候选行动的那段；[sheet] 是建议表。规则已经写在表的 note 里时只给一句本轮开关（省 token，不和 note 重复）；
     * 表里放不下 [COUNT] 条（玩家改小过）时补一句按几条写。老卡的 note 里没有规则、或者是旧版规则（6 条 3 检定），照旧给整段，并说明以这段为准。
     */
    fun rules(sheet: Sheet, on: Boolean): String {
        val total = capacity(sheet)
        if (hasCurrentRules(sheet, total)) {
            return "【候选行动】本轮检定：${if (on) "开" else "关"}" +
                if (total != COUNT) "（「${sheet.name}」只放得下 $total 条：按 $total 条写）" else ""
        }
        return buildString {
            append("【候选行动（「${sheet.name}」）】每轮整表重写，固定 $total 条，一条一行，方向各不相同。")
            append(OUTSIDE_RULE)
            if (hasRules(sheet)) append("表规则里写的候选行动条数和检定分配是旧版的，以这里为准。")
            if (on) {
                append(WHEN_CHECK)
                append("要检定的，检定那一列写$COMMAND_FORMAT。$ROLE_RULE $DIFFICULTY_RULE")
            } else {
                append("检定已关闭：$total 条都不需要检定，检定那一列一律写「无」。")
            }
        }
    }

    /**
     * 这一轮填完后建议表对不对：条数要对上；检定关着时不能有要检定的（开着时几条要检定由模型按行动判断，不查）。不对就返回交回填表重写的说明。
     * 只认 [DiceTables.Kind.CHECK] 的表；没有这张表时不查。
     */
    fun problem(sheets: List<Sheet>, data: TableData, on: Boolean): String? {
        val sheet = sheets.firstOrNull { DiceTables.kindOf(it) == DiceTables.Kind.CHECK } ?: return null
        val rows = DiceTables.suggestions(listOf(sheet), data, limit = Int.MAX_VALUE)
        val total = capacity(sheet)
        val have = rows.count(::wantsCheck)
        if (rows.size == total && (on || have == 0)) return null
        val want = if (on) "应是 $total 条" else "应是 $total 条、检定已关所以都不检定（骰子命令写「无」）"
        return "「${sheet.name}」现在 ${rows.size} 条、其中 $have 条要检定，$want。" +
            "先 DELETE 清空这张表，再 INSERT 写满 $total 条；别的表不用重复提交。"
    }

    /** 带检定的候选行动（按钮文字），界面据此加骰子标记。 */
    fun checked(sheets: List<Sheet>, data: TableData): Set<String> =
        DiceTables.suggestions(sheets, data).filter(::needsCheck).map { it.label.trim() }.toSet()

    /** 正文要知道：输入里「（检定：… → 结果）」是程序掷出来的，照着写；要检定却没有结果时按表里的属性和难度自己裁定。 */
    const val WRITE_NOTE = "【检定】玩家输入里「（检定：… → 大成功/成功/失败/大失败）」是程序已经掷出的结果，是这一轮的既定事实：照这个成败写，不改判、不重掷，也不必在正文里复述骰点。" +
        "括号里的「普通成功 / 困难成功 / 极难成功」是完成得有多漂亮，等级越高写得越利落、收获越多；" +
        "玩家本轮的行动如果要检定而输入里没有结果，就按记录表里的属性和难度自行裁定成败，并把结果写进剧情。"

    /**
     * 正文这一轮要不要带 [WRITE_NOTE]：玩家输入里有程序掷的检定结果（主动检定不受开关影响），
     * 或者这张卡有建议表且检定开着。
     */
    fun writeNote(input: String?, checksOn: Boolean): String? =
        WRITE_NOTE.takeIf { checksOn || (input != null && CheckRoller.PATTERN.containsMatchIn(input)) }
}
