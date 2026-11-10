package dev.gorp.app.ui.nav

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.gorp.app.ui.cards.CardLibraryScreen
import dev.gorp.app.ui.chat.ChatScreen
import dev.gorp.app.ui.chat.StatePanel
import dev.gorp.app.ui.gallery.GalleryScreen
import dev.gorp.app.ui.settings.SettingsScreen
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Motion
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.page

/** 够宽（平板、横屏）时卡库常驻左栏。 */
private val WIDE = 840.dp
/** 再宽时右栏放这一局的变量和表格。 */
private val WIDER = 1200.dp
private val SIDEBAR = 320.dp

/**
 * 整个界面的根：一个返回栈，窄屏一页一页叠，宽屏左栏常驻卡库、中间是返回栈、最宽时右栏放变量和表格。
 *
 * 每个对话是返回栈里的一个条目，对话的 ViewModel 跟着条目走：退出对话（或被别的对话替换）就清理，
 * 不再全挂在 Activity 上。宽窄切换（旋转、分屏）不丢返回栈：返回栈只有一个，宽屏只是多画了左右两栏。
 */
@Composable
fun GoRPRoot() {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= WIDE
        val wider = maxWidth >= WIDER
        val openChat = entry?.takeIf { it.destination.route == Routes.CHAT }?.arguments?.getString(Routes.ARG_ID)
        Row(Modifier.fillMaxSize().page()) {
            if (wide) {
                Box(Modifier.width(SIDEBAR)) {
                    CardLibraryScreen(onOpenChat = { nav.openChat(it) }, onSettings = { nav.openSettings(it) })
                }
                VerticalDivider(color = LocalTones.current.rule)
            }
            // 返回栈在宽窄两种排法里都是这一个调用点，切换时不会被重建。
            Box(Modifier.weight(1f)) { GoRPNavHost(nav, wide) }
            if (wider && openChat != null) {
                VerticalDivider(color = LocalTones.current.rule)
                key(openChat) { StatePanel(openChat, Modifier.width(SIDEBAR)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GoRPNavHost(nav: NavHostController, wide: Boolean) {
    NavHost(
        nav,
        startDestination = Routes.LIBRARY,
        // 进页：轻微横移加淡入，强 ease-out；退页比进页快（Motion 的规矩）。
        enterTransition = { fadeIn(tween(Motion.Small, easing = EaseOutStrong)) + slideInHorizontally(tween(Motion.Small, easing = EaseOutStrong)) { it / 10 } },
        exitTransition = { fadeOut(tween(Motion.Exit, easing = EaseOutStrong)) },
        popEnterTransition = { fadeIn(tween(Motion.Small, easing = EaseOutStrong)) },
        popExitTransition = { fadeOut(tween(Motion.Exit, easing = EaseOutStrong)) + slideOutHorizontally(tween(Motion.Exit, easing = EaseOutStrong)) { it / 10 } },
    ) {
        composable(Routes.LIBRARY) {
            // 宽屏时卡库已经在左栏，中间空着等选对话。
            if (!wide) CardLibraryScreen(onOpenChat = { nav.openChat(it) }, onSettings = { nav.openSettings(it) })
        }
        composable(
            Routes.CHAT,
            arguments = listOf(
                navArgument(Routes.ARG_ID) { type = NavType.StringType },
                navArgument(Routes.ARG_MID) { type = NavType.LongType; defaultValue = Routes.NO_MESSAGE },
            ),
        ) { e ->
            val id = e.arguments?.getString(Routes.ARG_ID) ?: return@composable
            val mid = e.arguments?.getLong(Routes.ARG_MID)?.takeIf { it >= 0 }
            ChatScreen(
                id,
                onBack = { nav.popBackStack() },
                onSettings = { nav.navigate(Routes.settings()) { launchSingleTop = true } },
                onOpenChat = { other -> nav.openChat(other) },
                targetMessageId = mid,
            )
        }
        composable(
            Routes.SETTINGS,
            arguments = listOf(navArgument(Routes.ARG_PAGE) { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { e ->
            SettingsScreen(
                onBack = { nav.popBackStack() },
                initial = SettingsPage.parse(e.arguments?.getString(Routes.ARG_PAGE)),
            )
        }
        composable(Routes.GALLERY) {
            Scaffold(
                containerColor = Color.Transparent,
                modifier = Modifier.page(),
                topBar = { PageHeader(title = "图库", onBack = { nav.popBackStack() }) },
            ) { padding ->
                Box(Modifier.padding(padding)) {
                    GalleryScreen(onOpenChat = { chat, mid -> nav.openChat(chat, mid) })
                }
            }
        }
    }
}

/**
 * 打开一个对话：卡库之上只留这一个对话（设置、图库、别的对话都退掉），返回直接回卡库。
 * [mid] 给了就定位到那一楼。
 */
internal fun NavController.openChat(id: String, mid: Long? = null) {
    // 已经停在这一局、也不用定位：什么都不做，别把对话页拆了重建。
    val top = currentBackStackEntry
    if (mid == null && top?.destination?.route == Routes.CHAT && top.arguments?.getString(Routes.ARG_ID) == id) return
    // 不用 launchSingleTop：同一个目的地换参数会复用旧条目，两局的 ViewModel 挤在一个条目里，旧的永远不清理。
    // 退到卡库再进，旧对话的条目连同它的 ViewModel 一起清掉。
    navigate(Routes.chat(id, mid)) { popUpTo(Routes.LIBRARY) }
}

/** 按旧下标打开设置的某一页（卡库抽屉还在用 Int）；下标 8 是图库。 */
internal fun NavController.openSettings(index: Int) {
    val route = if (index == Routes.LEGACY_GALLERY_INDEX) Routes.GALLERY else Routes.settings(SettingsPage.fromIndex(index))
    navigate(route) { launchSingleTop = true }
}
