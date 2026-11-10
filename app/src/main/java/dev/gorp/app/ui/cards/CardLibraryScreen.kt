package dev.gorp.app.ui.cards

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.ui.theme.NavBar
import dev.gorp.app.ui.theme.NavItem
import dev.gorp.app.ui.theme.page

/**
 * 过渡外壳：把四个首页分栏（[RecentList]、[CardGrid]、[BenchList]、[BookList]）用底栏串起来，页眉左侧一个设置入口。
 *
 * 抽屉已去掉。首页分栏和设置入口归导航层管，导航层接手后这个文件整个删掉，直接把四个页面挂成目的地。
 * [onSettings] 的参数是设置页分页下标，-1 打开设置总表。
 */
@Composable
fun CardLibraryScreen(onOpenChat: (String) -> Unit, onSettings: (Int) -> Unit, model: CardLibraryViewModel = viewModel()) {
    var home by rememberSaveable { mutableIntStateOf(HOME_CARDS) }
    val settings: @Composable () -> Unit = {
        IconButton(onClick = { onSettings(-1) }) { Icon(Icons.Outlined.Settings, contentDescription = "设置") }
    }
    val configureModel = { onSettings(SETTINGS_MODELS) }
    Column(Modifier.fillMaxSize().page()) {
        Box(Modifier.weight(1f)) {
            when (home) {
                HOME_CHATS -> RecentList(onOpenChat, onBrowseCards = { home = HOME_CARDS }, leading = settings, model = model)
                HOME_BENCH -> BenchList(configureModel, leading = settings, model = model)
                HOME_BOOKS -> BookList(leading = settings, model = model)
                else -> CardGrid(onOpenChat, configureModel, leading = settings, model = model)
            }
        }
        NavBar(
            items = HOME.map { (label, icon) -> NavItem(label, icon) },
            selected = home,
            onSelect = { home = it },
            modifier = Modifier.navigationBarsPadding(),
        )
    }
}

private const val HOME_CHATS = 0
private const val HOME_CARDS = 1
private const val HOME_BENCH = 2
private const val HOME_BOOKS = 3
private val HOME = listOf(
    "对话" to Icons.Outlined.ChatBubbleOutline, "角色卡" to Icons.Outlined.Style,
    "工作台" to Icons.Outlined.Build, "世界书" to Icons.AutoMirrored.Outlined.MenuBook,
)

/** 设置页「模型」分页的下标（空状态的「配置模型」）。 */
private const val SETTINGS_MODELS = 0
