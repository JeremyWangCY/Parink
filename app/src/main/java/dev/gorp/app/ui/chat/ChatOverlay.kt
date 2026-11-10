package dev.gorp.app.ui.chat

import androidx.compose.runtime.saveable.Saver

/**
 * 对话页上同一时刻开着的那一个弹层或面板。原来是三十来个各自 `remember` 的开关和草稿，旋转、改字号、切深色一重建就全关、
 * 写了一半的编辑也丢了（审计 A6）。现在收成一个值，用 [saver] 存进 rememberSaveable：只存种类和 id（楼 id / 插图 id），
 * 恢复后再按 id 找回那一楼；草稿在 ViewModel 里（[ChatViewModel.draft]），重建也还在。
 *
 * 插图详情和提示词面板本来就是 ViewModel 状态，不在这里。
 */
sealed interface ChatOverlay {
    /** 跟某一楼有关的：编辑、删到这里、诊断、评审、验收、构思原文、选择文字、重填记录表。 */
    sealed interface OnMessage : ChatOverlay { val messageId: Long }

    data class Edit(override val messageId: Long) : OnMessage
    data class Rewind(override val messageId: Long) : OnMessage
    data class Debug(override val messageId: Long) : OnMessage
    data class Review(override val messageId: Long) : OnMessage
    data class Audit(override val messageId: Long) : OnMessage
    data class Plan(override val messageId: Long) : OnMessage
    data class Select(override val messageId: Long) : OnMessage
    data class Refill(override val messageId: Long) : OnMessage

    /** 跟某张插图有关的：改提示词重画、删除确认。 */
    data class Prompt(val recordId: String) : ChatOverlay
    data class DeleteImage(val recordId: String) : ChatOverlay

    data object Rewrite : ChatOverlay
    data object Setup : ChatOverlay
    data object Gallery : ChatOverlay
    data object Script : ChatOverlay
    data object ReadingLayout : ChatOverlay
    data object Find : ChatOverlay
    data object Plugins : ChatOverlay
    data object Stats : ChatOverlay
    data object Toolbox : ChatOverlay
    data object Dice : ChatOverlay
    data object State : ChatOverlay
    data object Branches : ChatOverlay

    companion object {
        private val singles: List<ChatOverlay> =
            listOf(Rewrite, Setup, Gallery, Script, ReadingLayout, Find, Plugins, Stats, Toolbox, Dice, State, Branches)

        /** 存成一行字：`Edit:123`、`Prompt:<插图 id>`、`Find`。 */
        fun encode(overlay: ChatOverlay): String = when (overlay) {
            is Edit -> "Edit:${overlay.messageId}"
            is Rewind -> "Rewind:${overlay.messageId}"
            is Debug -> "Debug:${overlay.messageId}"
            is Review -> "Review:${overlay.messageId}"
            is Audit -> "Audit:${overlay.messageId}"
            is Plan -> "Plan:${overlay.messageId}"
            is Select -> "Select:${overlay.messageId}"
            is Refill -> "Refill:${overlay.messageId}"
            is Prompt -> "Prompt:${overlay.recordId}"
            is DeleteImage -> "DeleteImage:${overlay.recordId}"
            else -> overlay.toString()
        }

        /** [encode] 的反向；认不出的（版本升级后改了名）当作没开。 */
        fun decode(text: String): ChatOverlay? {
            singles.firstOrNull { it.toString() == text }?.let { return it }
            val kind = text.substringBefore(':')
            val arg = text.substringAfter(':', "").ifEmpty { return null }
            val id = arg.toLongOrNull()
            return when (kind) {
                "Prompt" -> Prompt(arg)
                "DeleteImage" -> DeleteImage(arg)
                else -> id?.let {
                    when (kind) {
                        "Edit" -> Edit(it)
                        "Rewind" -> Rewind(it)
                        "Debug" -> Debug(it)
                        "Review" -> Review(it)
                        "Audit" -> Audit(it)
                        "Plan" -> Plan(it)
                        "Select" -> Select(it)
                        "Refill" -> Refill(it)
                        else -> null
                    }
                }
            }
        }

        val saver: Saver<ChatOverlay?, String> = Saver(
            save = { overlay -> overlay?.let(::encode) ?: "" },
            restore = { text -> decode(text) },
        )
    }
}
