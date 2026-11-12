package dev.gorp.app.ui.chat

import dev.gorp.app.data.CrashLog
import dev.gorp.app.data.image.ImageFailures
import dev.gorp.app.data.image.Record

/**
 * 全屏查看页的数据：一楼有几个「位置」（插图槽位），每个位置有它的全部历史版本。纯函数，不碰界面和磁盘。
 *
 * - 左右滑翻的是**同一个位置的版本**：新的在前（第 1 张就是最新生成的），往右滑是更旧的，顺序固定。
 * - 同一楼有多个位置时，查看页顶部用「位置 a / b」的小标记切换，不把不同位置和不同版本混成一个序列。
 * - 「正文里显示的」永远是被选中（[Record.selected]）的那一版；默认是最新生成的，翻到别的版本可以「设为当前」。
 */
object IllustrationPages {
    /** 打开的这张所在那一楼的全部位置，按「这一楼里的第几张」排；每个位置是它的版本列表（[versions]）。 */
    fun positions(all: List<Record>, opened: Record): List<List<Record>> {
        val floor = floorKey(opened)
        return all.filter { floorKey(it) == floor }
            .groupBy { key(it) }
            .values.map(::versions)
            .sortedWith(compareBy({ it.last().slot }, { it.last().createdAt }))
    }

    /** 楼的身份：优先用消息 id，旧数据靠楼层序号回退。 */
    private fun floorKey(record: Record): String = record.messageId?.let { "m$it" } ?: "f${record.floor}"

    /**
     * 一个位置的版本，新的在前。只列画好的；这个位置一张画好的都没有（占位 / 没画成）时留最新那条，让查看页能显示原因。
     * 旧数据没有历史：单张图就是只有一个版本的位置。
     */
    fun versions(group: List<Record>): List<Record> {
        val newestFirst = group.sortedByDescending { it.createdAt }
        return newestFirst.filter { it.done }.ifEmpty { newestFirst.take(1) }
    }

    /** 位置的稳定身份（pager 的 key、位置切换用）。 */
    fun key(record: Record): String = record.slotId.ifEmpty { record.id }

    /** 位置标记：位置 a / b / c……（第 27 个起用数字，实际上一楼不会有这么多）。 */
    fun positionLabel(index: Int): String = "位置 " + (if (index < 26) ('a' + index).toString() else (index + 1).toString())

    /** 正文里显示的那一版；都没标就取最新的。 */
    fun current(versions: List<Record>): Record = versions.firstOrNull { it.selected } ?: versions.first()

    /** 打开时停在哪一页：被点的那张，其次正文里显示的，最后第一张（最新）。 */
    fun initialIndex(versions: List<Record>, openedId: String?): Int {
        val byId = openedId?.let { id -> versions.indexOfFirst { it.id == id } } ?: -1
        if (byId >= 0) return byId
        return versions.indexOfFirst { it.selected }.takeIf { it >= 0 } ?: 0
    }

    /** 当前看的这一版能不能「设为当前」：画好了、而且不是正文里显示的那张。 */
    fun canSetCurrent(record: Record): Boolean = record.done && !record.selected

    /** 顶部页码「1 / N」。 */
    fun label(index: Int, size: Int): String = "${index + 1} / $size"

    /** 删掉第 [index] 页之后停在哪：停在原位置（也就是更旧的一张），删的是最后一张就退到前一张；一张不剩返回 null。 */
    fun afterDelete(index: Int, remaining: Int): Int? = if (remaining <= 0) null else index.coerceIn(0, remaining - 1)

    /** 删除确认框的后果说明：删的是最后一版时说清「该位置回到空位」。 */
    fun deleteNote(versions: Int): String = if (versions <= 1) VIEWER_LAST_NOTE else VIEWER_DELETE_NOTE
}

/** 参数弹层里的一行。 */
data class IllustrationParam(val label: String, val value: String)

/**
 * 「查看参数」展示的内容：能从记录里读到的才列（模型、尺寸、种子、正向 / 负面提示词、分角色提示词）。
 * 每个文本都再过一遍脱敏——提示词会被复制出去发给别人，宁可多抹：不带任何 Key、Authorization、Bearer、地址里的 key 参数。
 */
object IllustrationParams {
    fun redact(text: String): String = ImageFailures.redact(CrashLog.redact(text))

    /** [size] 是读图片文件头得到的「宽 × 高」，读不到就不列。 */
    fun of(record: Record, size: String?): List<IllustrationParam> = buildList {
        record.model.takeIf(String::isNotBlank)?.let { add(IllustrationParam("模型", redact(it))) }
        size?.let { add(IllustrationParam("尺寸", it)) }
        record.seed?.let { add(IllustrationParam("种子", it.toString())) }
        add(IllustrationParam("提示词", redact(record.prompt)))
        record.negative.takeIf(String::isNotBlank)?.let { add(IllustrationParam("负面提示词", redact(it))) }
        record.characters.forEachIndexed { index, caption ->
            val n = index + 1
            add(IllustrationParam("角色 $n 提示词", redact(caption.prompt)))
            caption.uc.takeIf(String::isNotBlank)?.let { add(IllustrationParam("角色 $n 负面词", redact(it))) }
            if (caption.x != null && caption.y != null) add(IllustrationParam("角色 $n 位置", "${caption.x}, ${caption.y}"))
        }
    }

    /** 「复制全部」的文本。 */
    fun asText(params: List<IllustrationParam>): String = params.joinToString("\n\n") { "${it.label}\n${it.value}" }
}
