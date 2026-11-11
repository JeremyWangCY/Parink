package dev.gorp.app.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.gorp.app.chat.Failures
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/** 一条一次性提示：「已复制」「导出失败：…」。[action] 给了就带一个按钮，点了执行 [onAction]。 */
@Immutable
data class UiMessage(
    val text: String,
    val action: String? = null,
    val onAction: (() -> Unit)? = null,
    val long: Boolean = false,
)

/**
 * 全 App 的一次性提示，替代散落各处的 Toast。
 *
 * 任何线程、任何地方（ViewModel、点击回调、协程）都直接调 [show]，不用拿 Context。
 * 提示条画在最上面那一层：底部面板、整页开着时出现在它们里面，不会被盖在底下。
 * 常驻状态（「模型未配置」）不走这里，用 [Notice]。
 */
object Feedback {
    private val queue = MutableSharedFlow<UiMessage>(extraBufferCapacity = 16)

    /** 已挂上的提示条，后挂的在上面。只在主线程（组合的副作用里）增删。 */
    private val hosts = mutableStateListOf<SnackbarHostState>()

    internal val messages: SharedFlow<UiMessage> = queue

    fun show(message: UiMessage) {
        queue.tryEmit(message)
    }

    fun show(text: String) = show(UiMessage(text))

    /** 失败提示：文案统一走 [Failures.of]，停留时间长一些。 */
    fun failure(what: String, error: Throwable) = show(UiMessage(Failures.of(what, error), long = true))

    internal fun attach(host: SnackbarHostState) {
        hosts += host
    }

    internal fun detach(host: SnackbarHostState) {
        hosts -= host
    }

    internal fun top(): SnackbarHostState? = hosts.lastOrNull()
}

/** 已经有根宿主在收消息了：嵌套的 [FeedbackRoot] 不再收第二遍。 */
private val LocalFeedbackRoot = staticCompositionLocalOf { false }

/**
 * 根宿主：包住整个界面，收 [Feedback] 的消息交给最上面那一层提示条。只认最外层一个。
 * 由 [GoRPTheme] 调用，页面不用自己放。
 */
@Composable
internal fun FeedbackRoot(content: @Composable () -> Unit) {
    if (LocalFeedbackRoot.current) {
        content()
        return
    }
    CompositionLocalProvider(LocalFeedbackRoot provides true) {
        Box(Modifier.fillMaxSize()) {
            content()
            FeedbackHost(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
        }
    }
    LaunchedEffect(Unit) {
        Feedback.messages.collect { message ->
            val host = Feedback.top() ?: return@collect
            launch { host.deliver(message) }
        }
    }
}

/**
 * 一层提示条。底部面板和整页各自挂一个（见 [dev.gorp.app.ui.settings.BottomSheet]、[ContentPage]），
 * 它们开着时提示出现在里面；关掉后回到下面一层。
 */
@Composable
fun FeedbackHost(modifier: Modifier = Modifier) {
    val state = remember { SnackbarHostState() }
    DisposableEffect(state) {
        Feedback.attach(state)
        onDispose { Feedback.detach(state) }
    }
    SnackbarHost(state, modifier) { data ->
        Snackbar(
            data,
            modifier = Modifier.padding(horizontal = 16.dp).softShadow(Radius.lg, level = 2),
            shape = Radius.lg,
            containerColor = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            actionColor = MaterialTheme.colorScheme.inversePrimary,
        )
    }
}

private suspend fun SnackbarHostState.deliver(message: UiMessage) {
    val duration = if (message.long || message.action != null) SnackbarDuration.Long else SnackbarDuration.Short
    val result = showSnackbar(message.text, actionLabel = message.action, duration = duration)
    if (result == SnackbarResult.ActionPerformed) message.onAction?.invoke()
}
