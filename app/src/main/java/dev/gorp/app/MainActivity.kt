package dev.gorp.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.gorp.app.ui.cards.CardLibraryScreen
import dev.gorp.app.ui.chat.ChatScreen
import dev.gorp.app.ui.settings.SettingsScreen
import dev.gorp.app.ui.theme.Appearance
import dev.gorp.app.ui.theme.GoRPTheme
import dev.gorp.app.ui.theme.page
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val appearance = (application as GoRPApp).appearance
            val mode by appearance.mode.collectAsState()
            val dynamic by appearance.dynamic.collectAsState()
            val reading by appearance.reading.collectAsState()
            val dark = when (mode) {
                Appearance.Mode.SYSTEM -> isSystemInDarkTheme()
                Appearance.Mode.LIGHT -> false
                Appearance.Mode.DARK -> true
            }
            // 主题固定深浅色时，状态栏和导航栏的图标颜色跟着主题走，不跟系统。
            androidx.compose.runtime.DisposableEffect(dark) {
                val style = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }
            // 底部弹窗等自带窗口的组件按 isSystemInDarkTheme() 定系统栏图标，固定深浅色时把 uiMode 也改掉。
            val base = androidx.compose.ui.platform.LocalConfiguration.current
            val configuration = remember(base, dark) {
                android.content.res.Configuration(base).apply {
                    val night = if (dark) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
                    uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalConfiguration provides configuration) {
            GoRPTheme(dark = dark, dynamic = dynamic, reading = reading) {
                // 路由栈：library / settings[分页下标] / chat:<id>[#<messageId>]
                val stack = rememberSaveable(saver = listSaver({ it.toList() }, { mutableStateListOf(*it.toTypedArray()) })) {
                    mutableStateListOf(LIBRARY)
                }
                val go = { route: String -> stack.add(route); Unit }
                val back = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
                val openSettings: (Int) -> Unit = { tab -> go(SETTINGS + tab) }
                // 从图库「回到那一层」：关掉设置页 / 旧对话，打开目标对话并带 messageId 锚点（chat:<id>#<mid>）。
                val openChatAt: (String, Long?) -> Unit = { id, mid ->
                    stack.removeAll { it.startsWith(SETTINGS) || it.startsWith(CHAT) }
                    stack.add(CHAT + id + (mid?.let { "#$it" } ?: ""))
                    Unit
                }
                BackHandler(stack.size > 1) { back() }
                val route = stack.last()
                // 从对话进设置时对话留在底下（同一个调用点），卡片页面（WebView）不被销毁，回来不用重新加载。
                val under = stack.getOrNull(stack.lastIndex - 1)
                val chatRoute = when {
                    route.startsWith(CHAT) -> route.removePrefix(CHAT)
                    route.startsWith(SETTINGS) && under?.startsWith(CHAT) == true -> under.removePrefix(CHAT)
                    else -> null
                }
                // route 形如 chat:<id> 或 chat:<id>#<messageId>；# 后面是图库导航要定位的楼。
                val chatId = chatRoute?.substringBefore("#")
                val targetMessageId = chatRoute?.substringAfter("#", "")?.toLongOrNull()
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                val width = maxWidth
                if (width >= WIDE) {
                    // 平板 / 横屏：卡库常驻左栏，对话在中间，够宽时右栏放变量和表格。设置盖在最上面。
                    val open = stack.lastOrNull { it.startsWith(CHAT) }?.removePrefix(CHAT)?.substringBefore("#")
                    val select = { id: String -> stack.removeAll { it.startsWith(CHAT) || it.startsWith(SETTINGS) }; stack.add(CHAT + id); Unit }
                    Box(Modifier.fillMaxSize()) {
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxSize().page().then(if (route.startsWith(SETTINGS)) Modifier.clearAndSetSemantics { } else Modifier)) {
                            Box(Modifier.width(SIDEBAR)) { CardLibraryScreen(onOpenChat = select, onSettings = openSettings) }
                            androidx.compose.material3.VerticalDivider(color = dev.gorp.app.ui.theme.LocalTones.current.rule)
                            Box(Modifier.weight(1f)) {
                                if (open != null) key(open) { ChatScreen(open, onBack = { stack.removeAll { it.startsWith(CHAT) } }, onSettings = { go(SETTINGS) }, covered = route.startsWith(SETTINGS), onOpenChat = select, targetMessageId = targetMessageId) }
                            }
                            if (open != null && width >= WIDER) {
                                androidx.compose.material3.VerticalDivider(color = dev.gorp.app.ui.theme.LocalTones.current.rule)
                                key(open) { dev.gorp.app.ui.chat.StatePanel(open, Modifier.width(SIDEBAR)) }
                            }
                        }
                        if (route.startsWith(SETTINGS)) Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
                            SettingsScreen(onBack = { back() }, initial = route.removePrefix(SETTINGS).toIntOrNull() ?: -1, onOpenChat = openChatAt)
                        }
                    }
                } else
                Box(Modifier.fillMaxSize()) {
                    if (chatId != null) Box(if (route.startsWith(SETTINGS)) Modifier.clearAndSetSemantics { } else Modifier) {
                        key(chatId) { ChatScreen(chatId, onBack = { back() }, onSettings = { go(SETTINGS) }, covered = route.startsWith(SETTINGS), onOpenChat = { id -> stack.removeAll { it.startsWith(CHAT) }; go(CHAT + id) }, targetMessageId = targetMessageId) }
                    }
                    when {
                        route.startsWith(SETTINGS) -> Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
                            SettingsScreen(onBack = { back() }, initial = route.removePrefix(SETTINGS).toIntOrNull() ?: -1, onOpenChat = openChatAt)
                        }
                        chatId == null -> CardLibraryScreen(onOpenChat = { go(CHAT + it) }, onSettings = openSettings)
                    }
                }
                }
            }
            }
        }
    }

    private companion object {
        const val LIBRARY = "library"
        const val SETTINGS = "settings"
        const val CHAT = "chat:"
        val WIDE = 840.dp
        val WIDER = 1200.dp
        val SIDEBAR = 320.dp
    }
}
