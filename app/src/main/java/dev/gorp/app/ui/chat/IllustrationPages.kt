package dev.gorp.app.ui.chat

import dev.gorp.app.data.CrashLog
import dev.gorp.app.data.image.ImageFailures
import dev.gorp.app.data.image.Record

/**
 * 全屏查看页的页：同一楼的全部插图，一个槽位一页。纯函数，不碰界面和磁盘。
 *
 * 一个槽位可能有好几个版本（重新生成会新增版本）；查看页只展示每个槽位「当前生效」的那一条，
 * 版本切换留在图库详情里。
 */
object IllustrationPages {
    /** 打开的这张所在那一楼的全部插图：每个槽位取展示的那条，先按「这一楼里的第几张」、再按时间排。 */
    fun of(all: List<Record>, opened: Record): List<Record> {
        val floor = floorKey(opened)
        return all.filter { floorKey(it) == floor }
            .groupBy { it.slotId.ifEmpty { it.id } }
            .values.map(::shown)
            .sortedWith(compareBy<Record>({ it.slot }, { it.createdAt }))
    }

    /** 楼的身份：优先用消息 id，旧数据靠楼层序号回退。 */
    private fun floorKey(record: Record): String = record.messageId?.let { "m$it" } ?: "f${record.floor}"

    /** 一个槽位里展示哪一版：生效的那版；都没标生效就取最新的。 */
    fun shown(versions: List<Record>): Record = versions.firstOrNull { it.selected } ?: versions.maxBy { it.createdAt }

    /** [slotId] 在页里的位置；找不到回 0。 */
    fun indexOf(pages: List<Record>, slotId: String): Int =
        pages.indexOfFirst { it.slotId.ifEmpty { it.id } == slotId }.coerceAtLeast(0)

    /** 页的稳定身份（pager 的 key）。 */
    fun key(record: Record): String = record.slotId.ifEmpty { record.id }

    /** 顶部页码「1 / N」。 */
    fun label(index: Int, size: Int): String = "${index + 1} / $size"

    /** 删掉第 [index] 页之后停在哪：停在原位置（也就是后一张），删的是最后一张就退到前一张；一张不剩返回 null（关闭查看页）。 */
    fun afterDelete(index: Int, remaining: Int): Int? = if (remaining <= 0) null else index.coerceIn(0, remaining - 1)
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
