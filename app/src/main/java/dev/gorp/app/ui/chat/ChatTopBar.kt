package dev.gorp.app.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import dev.gorp.app.ui.theme.Notice
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.Radius

/** 顶栏 ⋮ 菜单里能做的事。只把回调交出去，弹哪个面板由对话页的 [ChatOverlay] 决定。 */
internal class ChatMenu(
    val onOverlay: (ChatOverlay) -> Unit,
    val onInspector: () -> Unit,
    val onToggleImmersed: () -> Unit,
    val onExport: () -> Unit,
    val onNovel: () -> Unit,
)

/**
 * 对话页顶栏：返回、标题、插件（有界面的插件才有）、搜索、⋮。没配模型时下面挂一条常驻提示。
 * [last] 是最新一楼的回复（跳到旧楼层时为 null），评审 / 验收 / 诊断的快捷入口作用在它上面。
 */
@Composable
internal fun ChatTopBar(
    title: String,
    onBack: () -> Unit,
    hasPanels: Boolean,
    scripted: Boolean,
    immersed: Boolean,
    hasRound: Boolean,
    last: Long?,
    modelReady: Boolean,
    onSettings: () -> Unit,
    menu: ChatMenu,
) {
    Column {
        PageHeader(
            title = title,
            onBack = onBack,
            actions = {
                // 插件只留顶栏这一个入口（审计 B14）。
                if (hasPanels) IconButton(onClick = { menu.onOverlay(ChatOverlay.Plugins) }) { Icon(Icons.Outlined.Extension, contentDescription = "插件") }
                // 搜索是高频操作，从 ⋮ 提到顶栏，菜单也短一项。
                IconButton(onClick = { menu.onOverlay(ChatOverlay.Find) }) { Icon(Icons.Outlined.Search, contentDescription = "搜索正文") }
                Box {
                    var more by rememberSaveable { mutableStateOf(false) }
                    IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "更多") }
                    // 按「看内容 / 读法 / 排查 / 带走 / 结构」分五段，段间压一条发丝线。
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }, shape = Radius.md) {
                        val close = { more = false }
                        MenuItem(close, "变量与表格", Icons.Outlined.TableChart) { menu.onOverlay(ChatOverlay.State) }
                        MenuItem(close, "提示词", Icons.Outlined.Insights, menu.onInspector)
                        MenuItem(close, "插图库", Icons.Outlined.Image) { menu.onOverlay(ChatOverlay.Gallery) }
                        MenuRule()
                        MenuItem(close, "阅读排版", Icons.Outlined.FormatSize) { menu.onOverlay(ChatOverlay.ReadingLayout) }
                        MenuItem(close, if (immersed) "退出阅读模式" else "阅读模式", if (immersed) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen, menu.onToggleImmersed)
                        // 剧本只留菜单这一个入口（审计 B14）。
                        if (scripted) MenuItem(close, "剧本进度", Icons.Outlined.Timeline) { menu.onOverlay(ChatOverlay.Script) }
                        MenuRule()
                        last?.let { id ->
                            MenuItem(close, "评审对照", Icons.Outlined.EditNote) { menu.onOverlay(ChatOverlay.Review(id)) }
                            // 楼层长按在 WebView 卡片上会被吃掉，最新一楼的验收在这里也留一个入口。
                            MenuItem(close, "验收", Icons.AutoMirrored.Outlined.Rule) { menu.onOverlay(ChatOverlay.Audit(id)) }
                            MenuItem(close, "诊断", Icons.Outlined.BugReport) { menu.onOverlay(ChatOverlay.Debug(id)) }
                        }
                        // 用量原来只能点最新一楼下面那行灰字进；这里给个固定入口（同一个面板）。
                        if (hasRound) MenuItem(close, "用量", Icons.Outlined.Speed) { menu.onOverlay(ChatOverlay.Stats) }
                        MenuItem(close, "卡设置", Icons.Outlined.Tune) { menu.onOverlay(ChatOverlay.Setup) }
                        MenuRule()
                        MenuItem(close, "导出对话", Icons.Outlined.FileDownload, menu.onExport)
                        MenuItem(close, "导出 EPUB", Icons.AutoMirrored.Outlined.MenuBook, menu.onNovel)
                        MenuRule()
                        MenuItem(close, "分支", Icons.Outlined.AccountTree) { menu.onOverlay(ChatOverlay.Branches) }
                    }
                }
            },
        )
        if (!modelReady) Notice("模型未配置", action = "去设置", onAction = onSettings, warn = true)
    }
}

@Composable
private fun MenuItem(close: () -> Unit, label: String, icon: ImageVector, action: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = { close(); action() })
}
