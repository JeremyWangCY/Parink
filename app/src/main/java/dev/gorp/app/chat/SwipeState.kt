package dev.gorp.app.chat

/**
 * 切 swipe 版本时，记录表和选项怎么跟着版本走，抽成不依赖数据库和模型的纯函数，方便 JVM 单测。
 *
 * 版本列表里存的是「各历史版」的表 / 选项快照；memory 里存的是「当前显示那版」的快照。
 * 切换时先 [capture] 把当前楼的快照收进当前版（切走不丢），再 [restore] 把目标版快照取回来。
 */
object SwipeState {
    /** 切换前：把该楼当前的表 / 选项收进 [swipeId] 指向的那版，返回更新后的版本列表。 */
    fun capture(
        versions: List<Swipes.Version>,
        swipeId: Int,
        tables: dev.gorp.app.data.memory.TableData?,
        options: List<String>?,
    ): List<Swipes.Version> = versions.mapIndexed { index, version ->
        if (index == swipeId) version.copy(tables = tables, options = options) else version
    }

    /**
     * 切到目标版后该显示什么：有独立表快照就用它，没有就用 [tableBase]（该楼之前的中性基线）兜底；
     * 两者都没有就返回 null（不显示这一楼的表，避免显示上一版正文算出来的错版数据）。
     * 选项照目标版原样返回（null = 这一版没存过选项，不显示）。
     */
    fun restore(
        target: Swipes.Version,
        tableBase: dev.gorp.app.data.memory.TableData,
    ): Pair<dev.gorp.app.data.memory.TableData?, List<String>?> =
        (target.tables ?: tableBase.takeIf { it.isNotEmpty() }) to target.options
}
