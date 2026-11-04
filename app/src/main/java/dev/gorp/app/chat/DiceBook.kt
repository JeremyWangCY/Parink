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
 * 两边都没有就明确失败（[DiceService.missing]），并把"找的是哪些表名、哪些列名"说清楚，
 * 不猜、不给默认值、不拿别人的数据顶上。没导入记录表也不会报错——这本属性书退化成只有 MVU 的那一层。
 */
class DiceBook private constructor(
    /** 记录表读出来的角色属性。 */
    val sheet: DiceTables.SheetBook,
    private val mvu: DiceStats.Book,
    private val mvuNames: List<String>,
) {
    /** 这一局有没有读到的记录表属性。 */
    val hasSheet: Boolean get() = !sheet.isEmpty

    /** 这一局导入的表名（没导入就是空）。 */
    val tableNames: List<String> get() = sheet.tableNames

    /** 面板上的角色：记录表的角色在前，MVU 里能查到属性的角色在后。 */
    fun roster(): List<String> = (sheet.roster() + mvuNames).distinct()

    /** 某个角色的全部属性：MVU 打底，记录表的同名项覆盖它。 */
    fun attributes(name: String): Map<String, Int> {
        val out = linkedMapOf<String, Int>()
        out.putAll(mvu.attributes(name))
        sheet.attributes(name).forEach { (key, value) -> out[key] = value }
        return out
    }

    /** 只在记录表里查（面板上要标"这条来自记录表"时用）。 */
    fun sheetValue(name: String, attribute: String): Int? = sheet.value(name, attribute)

    /** 查值：记录表优先，查不到再用 MVU。 */
    fun value(name: String, attribute: String): Int? =
        sheet.value(name, attribute) ?: mvu.value(name.ifBlank { DiceStats.GROUP }, attribute)

    /** 这个属性是从哪来的：记录表 / MVU 变量 / 都没有。 */
    fun source(name: String, attribute: String): String = when {
        sheet.value(name, attribute) != null -> "记录表"
        mvu.value(name.ifBlank { DiceStats.GROUP }, attribute) != null -> "MVU 变量"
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
        val who = name.ifBlank { DiceStats.GROUP }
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

    companion object {
        /** 什么都没有：纯掷骰也能用。 */
        val EMPTY: DiceBook = DiceBook(DiceTables.SheetBook(), DiceStats.book(null), emptyList())

        /** 只有 MVU 变量（没有记录表时的退化形态，脚本层查属性走这个）。 */
        fun of(stat: JsonObject?): DiceBook = of(emptyList(), emptyMap(), stat)

        /** 记录表 + MVU 变量。两者都可以是空的。 */
        fun of(sheets: List<Sheet>, data: TableData, stat: JsonObject?): DiceBook {
            val mvu = DiceStats.book(stat)
            return DiceBook(DiceTables.book(sheets, data), mvu, mvu.roster())
        }
    }
}
