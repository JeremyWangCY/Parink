package dev.gorp.app.chat

/**
 * 「改完重算状态」能不能做、从哪份表格算起，抽成不依赖数据库和模型的纯函数，方便 JVM 单测。
 *
 * 重算会连带影响后续楼的变量/记录表/纪要，所以只允许对最后一楼做；中间楼明确拒绝并提示先回退，
 * 避免留下「正文变了、后面每一楼的状态却还按旧正文算」的半截状态。
 */
object EditRecompute {
    /**
     * [at] 要重算的楼 id；[tableBase] 是重填记录表的起点（该楼之前最近一次填表结果，绝不含该楼旧数据，
     * 所以不会拿编辑前算错的表当起点累加）；[allowed] / [reason] 表示能不能重算和拒绝原因。
     */
    data class Plan(val at: Long, val allowed: Boolean, val reason: String?, val tableBase: dev.gorp.app.data.memory.TableData)

    /**
     * [alive] 是当前存活楼层 id（按先后顺序），[remembered] 是按 [alive] 过滤后的记忆。
     */
    fun plan(alive: List<Long>, replyId: Long, remembered: dev.gorp.app.data.memory.MemoryStore.Memory): Plan {
        val index = alive.indexOf(replyId)
        val allowed = index >= 0 && index == alive.lastIndex
        val reason = when {
            index < 0 -> "这一楼已不存在，无法重算状态。"
            !allowed -> "只能重算最后一楼的状态；这一楼后面还有 ${alive.lastIndex - index} 楼，改动会连带影响后面各楼的记录表/纪要，请先「从这里删除」回退到这一楼，或改用「仅改文字」。"
            else -> null
        }
        return Plan(
            at = replyId,
            allowed = allowed,
            reason = reason,
            tableBase = remembered.tablesBefore(replyId),
        )
    }
}
