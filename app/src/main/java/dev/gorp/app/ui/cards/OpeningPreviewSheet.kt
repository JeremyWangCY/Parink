package dev.gorp.app.ui.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.CardRegex
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.Opening
import dev.gorp.app.ui.chat.CardFrame
import dev.gorp.app.ui.chat.RichText
import dev.gorp.app.ui.theme.ContentPage
import dev.gorp.app.ui.theme.LocalTones

/**
 * 开场白全文预览：长文本要读很久，按 Kit.kt 顶上的规矩用整页 [ContentPage]（卡详情在底部面板里，这里独立成窗，滚动互不干扰）。
 * 标题「卡名 · 开场白 n / m」，右上角「用这张开局」。
 *
 * 正文走楼层渲染管线：[CardRegex.shown] → [CardRegex.segments] → [RichText] / [CardFrame]，
 * 所以卡里写 HTML / 前端的开场白能正常渲染，而不是把标签糊成纯文本。
 *
 * 预览零副作用：不持有 model、不创建对话、不结算变量、不调模型、不跑 ScriptLayer / ScriptOverlay；
 * [CardFrame] 的页面动作一律丢弃（onAction 空实现、data 传空对象）。「用这张开局」只是把用户意图回调出去。
 */
@Composable
fun OpeningPreviewSheet(
    cardName: String,
    openings: List<Opening>,
    index: Int,
    card: CharacterCard,
    onStart: (Opening) -> Unit,
    onDismiss: () -> Unit,
    /** 宏渲染（{{user}} / {{char}} 等），和真实开局一致；调用方按当前用户名给，用户名改了预览跟着变。 */
    renderMacros: (String) -> String = { it },
) {
    val tones = LocalTones.current
    val opening = openings[index]
    // 只在预览打开时算一次：宏 + 楼层显示链 + 拆段。预览不跑模板 / 变量 / 脚本层。
    val segments = remember(opening.id, card, renderMacros) {
        CardRegex.segments(OpeningPreview.renderSource(opening.text, CardRegex.scripts(card), renderMacros))
    }
    ContentPage(
        title = "$cardName · 开场白 ${index + 1} / ${openings.size}",
        onClose = onDismiss,
        actions = { TextButton(onClick = { onStart(opening) }) { Text("用这张开局") } },
    ) {
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (segments.isEmpty()) {
                Text(OpeningPreview.NO_BODY, style = MaterialTheme.typography.bodyMedium, color = tones.faint)
            } else segments.forEach { segment ->
                when (segment) {
                    is CardRegex.Segment.Text -> RichText(segment.text)
                    // 预览里页面按钮 / 发消息 / 触发一律忽略，保持零副作用。
                    is CardRegex.Segment.Html -> CardFrame(segment.html, "{}", onAction = {})
                    is CardRegex.Segment.Image -> Unit // 预览不插图
                }
            }
        }
    }
}
