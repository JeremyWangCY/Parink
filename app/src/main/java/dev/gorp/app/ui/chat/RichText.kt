package dev.gorp.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gorp.app.ui.theme.LocalReading
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius

/**
 * 正文的轻量 Markdown：标题、引用、列表、分隔线、代码块，行内粗体 / 斜体 / 删除线 / 行内代码。
 * 扮演文本里 *动作* 用斜体次级色，和对白拉开。不认识的写法原样显示。
 */
@Composable
fun RichText(text: String, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val code = MaterialTheme.colorScheme.surfaceContainerHigh
    // 字号 / 行距 / 字族来自外观设置，正文和标题都按它算，换字号时层级不塌。
    val reading = LocalReading.current
    val base = MaterialTheme.typography.bodyLarge
    val body = remember(reading, base) { reading.body(base) }
    // 解析和行内样式都跟着正文缓存：几千楼的对话里，正文一长每帧重算一遍就会拖住滚动。
    val blocks = remember(text, muted, code, body) { parse(text).map { block -> block to styled(block, muted, code, reading.code) } }
    // 段间距跟着字号微调：小字挤太紧、大字贴太近都难读。
    Column(modifier, verticalArrangement = Arrangement.spacedBy((reading.size * 0.75f).dp)) {
        blocks.forEach { (block, styled) ->
            when (block) {
                is Block.Paragraph -> Text(styled ?: AnnotatedString(block.text), style = body)
                is Block.Heading -> Text(
                    styled ?: AnnotatedString(block.text),
                    style = body.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = reading.heading(block.level).sp,
                        lineHeight = (reading.heading(block.level) * 1.35f).sp,
                    ),
                )
                is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(LocalTones.current.rule, Radius.xs))
                    Text(styled ?: AnnotatedString(block.text), style = body, color = muted, modifier = Modifier.padding(start = 12.dp))
                }
                is Block.Item -> Row {
                    Text(block.marker, style = body, color = muted, modifier = Modifier.width((reading.size * 1.4f).dp))
                    Text(styled ?: AnnotatedString(block.text), style = body)
                }
                is Block.Code -> Box(
                    Modifier.fillMaxWidth().background(code, Radius.md).horizontalScroll(rememberScrollState()).padding(14.dp, 12.dp),
                ) {
                    Text(
                        block.text,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = reading.code.sp,
                            lineHeight = (reading.code * 1.5f).sp,
                        ),
                    )
                }
                Block.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(LocalTones.current.rule))
            }
        }
    }
}

/** 每个块的行内样式；代码块和分隔线直接用原文 / 不画文字。 */
private fun styled(block: Block, muted: Color, code: Color, codeSize: Float): AnnotatedString? = when (block) {
    is Block.Paragraph -> inline(block.text, muted, code, codeSize)
    is Block.Heading -> inline(block.text, muted, code, codeSize)
    is Block.Quote -> inline(block.text, muted, code, codeSize)
    is Block.Item -> inline(block.text, muted, code, codeSize)
    is Block.Code -> null
    Block.Rule -> null
}

private sealed interface Block {
    data class Paragraph(val text: String) : Block
    data class Heading(val level: Int, val text: String) : Block
    data class Quote(val text: String) : Block
    data class Item(val marker: String, val text: String) : Block
    data class Code(val text: String) : Block
    data object Rule : Block
}

private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
private val BULLET = Regex("^\\s{0,3}[-*+]\\s+(.*)$")
private val NUMBERED = Regex("^\\s{0,3}(\\d{1,3})[.)]\\s+(.*)$")
private val RULE = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")
private val FENCE = Regex("^\\s{0,3}(```|~~~)")

private fun parse(text: String): List<Block> {
    val blocks = mutableListOf<Block>()
    val paragraph = mutableListOf<String>()
    val quote = mutableListOf<String>()
    fun flush() {
        if (paragraph.isNotEmpty()) blocks += Block.Paragraph(paragraph.joinToString("\n")).also { paragraph.clear() }
        if (quote.isNotEmpty()) blocks += Block.Quote(quote.joinToString("\n")).also { quote.clear() }
    }
    val lines = text.trim('\n').split('\n')
    var i = 0
    while (i < lines.size) {
        val line = lines[i].trimEnd()
        val fence = FENCE.find(line)
        when {
            fence != null -> {
                flush()
                val body = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith(fence.groupValues[1])) body += lines[i++]
                blocks += Block.Code(body.joinToString("\n"))
            }
            line.isBlank() -> flush()
            RULE.matches(line) -> { flush(); blocks += Block.Rule }
            line.trimStart().startsWith(">") -> {
                if (paragraph.isNotEmpty()) flush()
                quote += line.trimStart().removePrefix(">").removePrefix(" ")
            }
            else -> {
                val heading = HEADING.find(line)
                val bullet = BULLET.find(line)
                val numbered = NUMBERED.find(line)
                when {
                    heading != null -> { flush(); blocks += Block.Heading(heading.groupValues[1].length, heading.groupValues[2]) }
                    bullet != null -> { flush(); blocks += Block.Item("•", bullet.groupValues[1]) }
                    numbered != null -> { flush(); blocks += Block.Item(numbered.groupValues[1] + ".", numbered.groupValues[2]) }
                    else -> { if (quote.isNotEmpty()) flush(); paragraph += line }
                }
            }
        }
        i++
    }
    flush()
    return blocks
}

/** 行内标记按长度优先匹配，顺序不能乱：先长后短，否则 ** 会被当成两个 *。 */
private val INLINE_TOKENS = listOf("**", "__", "~~", "`", "*", "_")

/** 行内：**粗** __粗__ *斜* _斜_ ~~删~~ `码`。成对才生效。 */
private fun inline(text: String, muted: Color, codeBackground: Color, codeSize: Float): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        // 这里原来每前进一个字符就 substring 一次尾部（O(n²) 的拷贝）：几万字的楼层会卡住滚动。
        val token = INLINE_TOKENS.firstOrNull { text.startsWith(it, i) }
        if (token != null) {
            val end = text.indexOf(token, i + token.length)
            // _ 只在词边界生效，避免把 snake_case 拆开。
            val boundary = token != "_" || ((i == 0 || !text[i - 1].isLetterOrDigit()) && (end + 1 >= text.length || !text[end + 1].isLetterOrDigit()))
            if (end > i + token.length && boundary && '\n' !in text.substring(i, end).takeIf { token == "`" }.orEmpty()) {
                val inner = text.substring(i + token.length, end)
                when (token) {
                    "**", "__" -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(inline(inner, muted, codeBackground, codeSize)) }
                    "~~" -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(inline(inner, muted, codeBackground, codeSize)) }
                    "`" -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground, fontSize = codeSize.sp)) { append(inner) }
                    else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = muted)) { append(inline(inner, muted, codeBackground, codeSize)) }
                }
                i = end + token.length
                continue
            }
        }
        append(text[i])
        i++
    }
}
