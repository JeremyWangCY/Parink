package dev.gorp.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/**
 * 正文排版：几千楼的长篇，默认字号和行距不一定合眼，得能自己调。
 * 只影响正文（助手、玩家、流式、开场白预览），不改提示词、不改导出。
 */
@Immutable
data class Reading(
    /** 正文字号，15–22 sp。 */
    val size: Int = 16,
    val leading: Leading = Leading.NORMAL,
    /** 宋体/衬线：长篇连续阅读时比黑体省眼。 */
    val serif: Boolean = false,
    /** 新出的插图先收成一行，点一下才展开；已经手动展开过的图不再改。 */
    val collapseImages: Boolean = false,
) {
    enum class Leading(val label: String, val ratio: Float) {
        TIGHT("紧凑", 1.5f),
        NORMAL("标准", 1.7f),
        LOOSE("宽松", 1.95f),
    }

    /** 行高跟着字号走，换字号不会把行距压扁或撑开。 */
    val lineHeight: Float get() = size * leading.ratio

    val family: FontFamily get() = if (serif) FontFamily.Serif else FontFamily.Default

    /** 正文样式：字号、行高、字族三样一起给，调用方不用各自 copy。 */
    fun body(base: TextStyle): TextStyle = base.copy(fontSize = size.sp, lineHeight = lineHeight.sp, fontFamily = family)

    /** 行内代码比正文小两号；不能小于可读下限。 */
    val code: Float get() = (size - 2).coerceAtLeast(12).toFloat()

    /** 标题按正文放大，不写死，换字号时层级还在。 */
    fun heading(level: Int): Float = when (level) {
        1 -> size + 4f
        2 -> size + 2f
        else -> size.toFloat()
    }

    companion object {
        val SIZES = 15..22
        const val MIN = 15
        const val MAX = 22
    }
}

val LocalReading = staticCompositionLocalOf { Reading() }
