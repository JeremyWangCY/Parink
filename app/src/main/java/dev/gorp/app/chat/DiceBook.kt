package dev.gorp.app.chat

import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.json.JsonObject

/**
 * 骰子的属性书：**记录表优先，MVU 变量补充**。
 *
 * 查一个属性的顺序：
 * 1. 这一局最新的记录表（[DiceTables.book]，主角表在前、NPC 表在后）；
 * 2. 记录表没有再用这一楼的 MVU 变量（[DiceStats.Book]）。
 *
 * 两边都没有就明确失败（[missing]），并把"找的是哪些表名、哪些列名"说清楚，
 * 不猜、不给默认值、不拿别人的数据顶上。没导入记录表也不会报错——这本属性书退化成只有 MVU 的那一层。
 *
 * 主角信息表整表蓝灯常驻（默认模板 `splitByRow=false` / `entryType=constant`），行名固定叫「主角」。
 * 检定命令不写角色名就是主角，[resolve] 直接落到那一行；玩家或模型写了主角本名、「玩家」这类叫法也认回来。
 * 判定层、面板和脚本层共用这一份解析，不再各写一套别名。
 */
class DiceBook private constructor(
    /** 记录表读出来的角色属性。 */
    val sheet: DiceTables.SheetBook,
    private val mvu: DiceStats.Book,
    private val mvuNames: List<String>,
    /** 玩家设的主角名；只用来把主角本名认回常驻的那一行，不参与 NPC 查值。 */
    private val hero: String? = null,
) {
    /**
     * 角色名解析：表里有的名字原样用；主角别名或主角本名指向主角表那一行。
     *
     * 主角信息表是整表蓝灯常驻（默认模板 `splitByRow=false` / `entryType=constant`），行名固定写成「主角」，
     * 所以玩家、模型用本名或「玩家」指主角时，不该再在判定层逐个猜别名，也不该静默按默认目标值掷。
     * NPC 名字一律精确查，绝不因为带个「我」字就被认成主角。
     */
    fun resolve(name: String): String {
        val clean = name.trim()
        // 命令里不写角色名就是主角：直接落到常驻主角表那一行，不再要求模型或玩家补一个名字。
        if (clean.isEmpty()) return sheet.heroNames.firstOrNull() ?: clean
        if (clean in sheet.roles) return clean
        val mvuHit = mvuNames.firstOrNull { it.equals(clean, ignoreCase = true) }
        if (mvuHit != null) return mvuHit
        if (!isHeroAlias(clean) && !hero.equals(clean, ignoreCase = true)) return clean
        return sheet.heroNames.firstOrNull() ?: clean
    }

    /** 换一个主角名：[ChatEngine.checkBook] 给的是设置里的最新值，每次现取；传空就保留已有的。 */
    fun forHero(name: String?): DiceBook {
        val wanted = name?.trim()?.ifBlank { null } ?: hero
        return if (wanted == hero) this else DiceBook(sheet, mvu, mvuNames, wanted)
    }

    /** 这一局有没有读到的记录表属性。 */
    val hasSheet: Boolean get() = !sheet.isEmpty

    /** 这一局导入的表名（没导入就是空）。 */
    val tableNames: List<String> get() = sheet.tableNames

    /** 面板上的角色：记录表的角色在前，MVU 里能查到属性的角色在后。 */
    fun roster(): List<String> = (sheet.roster() + mvuNames).distinct()

    /** 某个角色的全部属性：MVU 打底，记录表的同名项覆盖它。 */
    fun attributes(name: String): Map<String, Int> {
        val who = resolve(name)
        val out = linkedMapOf<String, Int>()
        out.putAll(mvu.attributes(mvuName(name, who)))
        sheet.attributes(who).forEach { (key, value) -> out[key] = value }
        return out
    }

    /**
     * MVU 这一层用哪个名字：不写角色名就是不区分角色的视图（[DiceStats.GROUP]）。
     * 主角别名同理——很多卡（尤其没有记录表的 MVU 卡）把主角属性直接写在 `stat_data` 顶层，而不是 `角色.主角` 下面，
     * 所以别名在 MVU 里没有同名分支时也退回不区分角色的视图，跟不写名字走同一条路。
     * NPC 名字不做这个回退：查不到就是查不到，不拿别人的数据顶上。
     */
    private fun mvuName(given: String, resolved: String): String = when {
        given.isBlank() -> DiceStats.GROUP
        !isHeroAlias(resolved) && !resolved.equals(hero, true) -> resolved
        mvu.attributes(resolved).isNotEmpty() -> resolved
        else -> DiceStats.GROUP
    }

    /** 只在记录表里查（面板上要标"这条来自记录表"时用）。 */
    fun sheetValue(name: String, attribute: String): Int? = sheet.value(resolve(name), attribute)

    /** 查值：记录表优先（不写角色名查常驻主角表那行），查不到再用 MVU。 */
    fun value(name: String, attribute: String): Int? {
        val who = resolve(name)
        return sheet.value(who, attribute) ?: mvu.value(mvuName(name, who), attribute)
    }

    /** 这个属性是从哪来的：记录表 / MVU 变量 / 都没有。 */
    fun source(name: String, attribute: String): String = when {
        sheetValue(name, attribute) != null -> "记录表"
        mvu.value(mvuName(name, resolve(name)), attribute) != null -> "MVU 变量"
        else -> "无"
    }

    /** MVU 这一层有没有东西（记录表读不到时决定面板措辞）。 */
    val hasMvu: Boolean get() = mvuNames.isNotEmpty()

    /** 表是怎么读的，一句话。 */
    fun describe(): String = sheet.describe()

    /**
     * 查不到时说的话：明确"记录表里没有"，并列出它在找的表名关键词、列名关键词、
     * 这一局实际导入了哪些表、表里有哪些角色。面板和脚本层共用这一句。
     */
    fun missing(name: String, attribute: String): String {
        val who = displayName(name)
        val head = if (tableNames.isEmpty()) "这一局没有记录表" else "记录表里没有「$who」的「$attribute」"
        return buildString {
            append(head)
            if (tableNames.isNotEmpty()) {
                append("。找的是：表名含 ")
                append(DiceTables.HERO_WORDS.joinToString("/"))
                append("（主角表）或 ")
                append(DiceTables.NPC_WORDS.joinToString("/"))
                append("（NPC 表）的表，名称列含 姓名/名称，还要有一列列名含「属性」")
                append("；这局导入的表：").append(tableNames.joinToString("、"))
                val roles = sheet.roster()
                if (roles.isNotEmpty()) append("；记录表里的角色：").append(roles.joinToString("、"))
                val reads = sheet.reads
                if (reads.isNotEmpty() && roles.isEmpty()) append("；").append(sheet.describe())
            }
            if (hasMvu) append("。MVU 变量里也没有「$who」的「$attribute」")
            else if (tableNames.isEmpty()) append("，MVU 变量里也没有「$who」的「$attribute」")
        }
    }

    /**
     * 报错里写的名字：主角表那一行固定叫「主角」，但玩家看的是角色的本名，
     * 所以别名一律换成设置里的主角名（没设就叫「主角」）；不写角色名时就是主角。
     */
    private fun displayName(name: String): String {
        val clean = name.trim().ifBlank { sheet.heroNames.firstOrNull().orEmpty() }
        if (clean.isEmpty()) return DiceStats.GROUP
        return if (isHeroAlias(clean)) hero?.takeIf(String::isNotBlank) ?: clean else clean
    }

    companion object {
        /** 什么都没有：纯掷骰也能用。 */
        val EMPTY: DiceBook = DiceBook(DiceTables.SheetBook(), DiceStats.book(null), emptyList())

        /** 主角在建议表 / 记录表里的通用叫法；主角本名另由 [hero] 认。全仓只此一份。 */
        val HERO_ALIASES = listOf("主角", "玩家", "{{user}}", "<user>", "我", "user")

        fun isHeroAlias(name: String?): Boolean =
            name != null && HERO_ALIASES.any { it.equals(name.trim(), ignoreCase = true) }

        /** 只有 MVU 变量（没有记录表时的退化形态，脚本层查属性走这个）。 */
        fun of(stat: JsonObject?): DiceBook = of(emptyList(), emptyMap(), stat)

        /** 记录表 + MVU 变量。两者都可以是空的；[hero] 是玩家设的主角名。 */
        fun of(sheets: List<Sheet>, data: TableData, stat: JsonObject?, hero: String? = null): DiceBook {
            val mvu = DiceStats.book(stat)
            return DiceBook(DiceTables.book(sheets, data), mvu, mvu.roster(), hero?.trim()?.ifBlank { null })
        }
    }
}
