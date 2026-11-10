package dev.gorp.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.gorp.app.ui.nav.GoRPRoot
import dev.gorp.app.ui.theme.Appearance
import dev.gorp.app.ui.theme.GoRPTheme
import dev.gorp.app.ui.theme.ProvideHostInsets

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
            androidx.compose.runtime.LaunchedEffect(dark) {
                val style = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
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
                // 路由、宽窄排版都在 GoRPRoot；这里只管主题和系统栏。宿主 insets 传下去给全屏弹窗兜底用。
                ProvideHostInsets { GoRPRoot() }
            }
            }
        }
    }
}
