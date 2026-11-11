package dev.gorp.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.gorp.app.ui.nav.GoRPRoot
import dev.gorp.app.ui.theme.GoRPTheme
import dev.gorp.app.ui.theme.ProvideHostInsets

class MainActivity : ComponentActivity() {
    // 配色固定是手札浅色：系统开着深色时 App 也保持浅色，状态栏 / 导航栏图标一律是深色图标。
    private val lightBars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = lightBars, navigationBarStyle = lightBars)
        setContent {
            val appearance = (application as GoRPApp).appearance
            val reading by appearance.reading.collectAsState()
            // 底部弹窗、对话框等自带窗口的组件会按系统的明暗取色：把配置里的明暗位固定成「非夜间」，它们也跟着是浅色。
            val base = androidx.compose.ui.platform.LocalConfiguration.current
            val configuration = remember(base) {
                android.content.res.Configuration(base).apply {
                    uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_NO
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalConfiguration provides configuration) {
                GoRPTheme(reading = reading) {
                    // 路由、宽窄排版都在 GoRPRoot；这里只管主题和系统栏。宿主 insets 传下去给全屏弹窗兜底用。
                    ProvideHostInsets { GoRPRoot() }
                }
            }
        }
    }
}
