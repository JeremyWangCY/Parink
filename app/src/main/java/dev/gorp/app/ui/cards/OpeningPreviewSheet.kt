package dev.gorp.app.ui.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gorp.app.chat.CardRegex
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.Opening
import dev.gorp.app.ui.chat.CardFrame
import dev.gorp.app.ui.chat.RichText
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.tight

/**
 * 开场白全文预览：全屏 Dialog（卡详情本身在 bottom sheet 里，这里独立成窗，避免嵌套、
 * 滚动互不干扰；全屏弹层的写法和 ChatScreen 的 [dev.gorp.app.ui.chat.IllustrationDetail] 一致）。
 *
 * 正文走楼层渲染管线：显示正则 + Tags.content → [CardRegex.segments] → [RichText] / [CardFrame]，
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
    /** 宏渲染（{{user}} / {{char}} 等），和真实开局一致；默认原样返回，预览单测不受影响。 */
    renderMacros: (String) -> String = { it },
) {
    val tones = LocalTones.current
    val opening = openings[index]
    // 只在预览打开时算一次：宏 + 显示正则 + 统一标签取正文 + 拆段。预览不跑模板 / 变量 / 脚本层。
    val segments = remember(opening.id, card, renderMacros) {
        CardRegex.segments(OpeningPreview.renderSource(opening.text, CardRegex.scripts(card), renderMacros))
    }
    Dialog(
        onDismissRequest = onDismiss,
        // decorFitsSystemWindows=false：窗口自己铺满整屏，再由下面的 Row 用 insets padding 让开系统栏。
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val dialogView = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.LaunchedEffect(dialogView) {
            // Dialog 的 Window 默认避开状态栏（实测从 y=128 起），这里强制铺满整屏，
            // 再由内容自己的 statusBarsPadding / navigationBarsPadding 让开系统栏。
            // 背景用透明：Surface 自带主题色，写死黑会在打开瞬间闪黑。
            (dialogView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.apply {
                setLayout(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            }
        }
        Surface(color = tones.pageBottom, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // 顶部：「开场白 N / 共 M」+ 卡名。窗口不再避让状态栏，这里自己让开。
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "开场白 ${index + 1} / 共 ${openings.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = tones.faint,
                        )
                        Text(
                            cardName,
                            style = MaterialTheme.typography.titleMedium.tight(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = "关闭") }
                }
                HorizontalDivider(color = tones.rule)
                // 正文：可滚动，按楼层段渲染。
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (segments.isEmpty()) {
                        Text("（这段开场白没有可显示的正文）", style = MaterialTheme.typography.bodyMedium, color = tones.faint)
                    } else segments.forEach { segment ->
                        when (segment) {
                            is CardRegex.Segment.Text -> RichText(segment.text)
                            // 预览里页面按钮 / 发消息 / 触发一律忽略，保持零副作用。
                            is CardRegex.Segment.Html -> CardFrame(segment.html, "{}", onAction = {})
                            is CardRegex.Segment.Image -> Unit // 预览不插图
                        }
                    }
                }
                HorizontalDivider(color = tones.rule)
                // 底部：关闭 / 用这张开局。全屏 Dialog 不送 inset，这里自己让开系统手势条。
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(onClick = onDismiss, shape = CircleShape, modifier = Modifier.weight(1f)) { Text("关闭") }
                    Button(onClick = { onStart(opening) }, shape = CircleShape, modifier = Modifier.weight(1f)) { Text("用这张开局") }
                }
            }
        }
    }
}
