package dev.gorp.app.chat

/**
 * 掷骰与检定的流水：面板的"最近结果"、AcuDice.getHistory、正文前的注记都读这一份。
 * 只放在内存里，进程结束就没了——骰子记录不进楼层变量，也不写卡。
 *
 * 每局按 chatId 分开；[take] 取走这一局还没进过提示词的结果（[DicePlugin.prompt] 用），
 * 这样"这一轮掷过骰子才加注记，没掷就不加"是确定的，不会因为面板被反复打开而重复注入。
 */
class DiceLog(private val limit: Int = LIMIT) {
    sealed interface Entry {
        val id: Long
        val chatId: String
        val at: Long

        /** 一行话，给注记和面板用。 */
        val line: String
    }

    data class Rolled(override val id: Long, override val chatId: String, override val at: Long, val roll: Dice.Roll) : Entry {
        override val line get() = "${roll.formula} = ${roll.total}"
    }

    data class Checked(override val id: Long, override val chatId: String, override val at: Long, val check: Dice.Check) : Entry {
        override val line get() = check.message
    }

    data class Contested(override val id: Long, override val chatId: String, override val at: Long, val contest: Dice.Contest) : Entry {
        override val line get() = contest.message
    }

    /** 无 / 必成 / 必败：不掷骰，但也要进流水，prompt 注记和面板「最近结果」才看得到（验收 B）。 */
    data class Fixed(
        override val id: Long,
        override val chatId: String,
        override val at: Long,
        /** 命令原文（如「必成」），给面板和注记展示。 */
        val text: String,
        /** success / failure / none。 */
        val outcome: String,
    ) : Entry {
        override val line get() = "「$text」：" + when (outcome) {
            DiceCommand.SUCCESS -> "必定成功，不用掷骰。"
            DiceCommand.FAILURE -> "必定失败，不用掷骰。"
            else -> "这一条不掷骰。"
        }
    }

    private val entries = ArrayDeque<Entry>()
    private val noted = HashSet<Long>()
    private var next = 1L

    @Synchronized
    fun record(chatId: String, roll: Dice.Roll, now: Long = System.currentTimeMillis()): Rolled =
        add(Rolled(next++, chatId, now, roll)) as Rolled

    @Synchronized
    fun record(chatId: String, check: Dice.Check, now: Long = System.currentTimeMillis()): Checked =
        add(Checked(next++, chatId, now, check)) as Checked

    @Synchronized
    fun record(chatId: String, contest: Dice.Contest, now: Long = System.currentTimeMillis()): Contested =
        add(Contested(next++, chatId, now, contest)) as Contested

    /** 无 / 必成 / 必败这类不掷骰的结果也记一条，验收 B 要求结果进流水。 */
    @Synchronized
    fun record(chatId: String, text: String, outcome: String, now: Long = System.currentTimeMillis()): Fixed =
        add(Fixed(next++, chatId, now, text, outcome)) as Fixed

    /** 最近的若干条，新的在前。[type] 为 check / contest / roll 时只取这一类。 */
    @Synchronized
    fun recent(chatId: String, limit: Int = DEFAULT_LIMIT, type: String? = null): List<Entry> = entries.asReversed()
        .filter { it.chatId == chatId }
        .filter { type == null || it.type() == type }
        .take(limit.coerceIn(1, this.limit))

    @Synchronized
    fun latestCheck(chatId: String): Dice.Check? = entries.lastOrNull { it.chatId == chatId && it is Checked }?.let { (it as Checked).check }

    @Synchronized
    fun latestContest(chatId: String): Dice.Contest? = entries.lastOrNull { it.chatId == chatId && it is Contested }?.let { (it as Contested).contest }

    /** 这一局还没进过提示词的结果，按发生顺序。只是看一眼，不改状态（重试时同一批还在）。 */
    @Synchronized
    fun pending(chatId: String): List<Entry> = entries.filter { it.chatId == chatId && it.id !in noted }

    /** 这些结果已经写进过提示词了，之后不再重复注入（落楼后调用）。 */
    @Synchronized
    fun consume(chatId: String) {
        entries.forEach { if (it.chatId == chatId) noted += it.id }
    }

    /** 清空（[chatId] 为 null 时清全部；测试和面板的"清空记录"用）。 */
    @Synchronized
    fun clear(chatId: String? = null) {
        if (chatId == null) {
            entries.clear()
            noted.clear()
            return
        }
        // 只清这一局已注入的标记：别的对话里还没进提示词的结果不能被顺手标成"已注入"。
        val gone = entries.filter { it.chatId == chatId }.map { it.id }.toSet()
        entries.removeAll { it.chatId == chatId }
        noted.removeAll(gone)
    }

    /**
     * 一局最多留 [limit] 条，新的一来就丢这一局最旧的；
     * 总共也不超过 [MAX_TOTAL]，免得开过很多局之后内存一直涨。
     */
    private fun add(entry: Entry): Entry {
        entries.addLast(entry)
        var mine = entries.count { it.chatId == entry.chatId }
        while (mine > limit) {
            val removed = entries.firstOrNull { it.chatId == entry.chatId } ?: break
            entries.remove(removed)
            noted -= removed.id
            mine--
        }
        while (entries.size > MAX_TOTAL) {
            val removed = entries.removeFirst()
            noted -= removed.id
        }
        return entry
    }

    private fun Entry.type(): String = when (this) {
        is Checked -> "check"
        is Contested -> "contest"
        is Rolled -> "roll"
        is Fixed -> "fixed"
    }

    companion object {
        const val DEFAULT_LIMIT = 20
        private const val LIMIT = 100
        private const val MAX_TOTAL = 400
    }
}
