package dev.gorp.app.ui.chat

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * 对话页的路由约定：`chat/{id}?mid={mid}`，[ARG_ID] 是对话 id，[ARG_MID] 是要定位的楼 id（图库「回到那一层」）。
 * 第 1 包的导航按这个签名接；[ChatViewModel] 从 [DEFAULT_ARGS_KEY] 里取对话 id，不再手动给 key。
 */
object ChatRoute {
    const val ARG_ID = "id"
    const val ARG_MID = "mid"
    const val PATTERN = "chat/{$ARG_ID}?$ARG_MID={$ARG_MID}"

    fun of(chatId: String, messageId: Long? = null): String = "chat/$chatId" + (messageId?.let { "?$ARG_MID=$it" } ?: "")

    fun args(chatId: String, messageId: Long? = null): Bundle = Bundle().apply {
        putString(ARG_ID, chatId)
        messageId?.let { putLong(ARG_MID, it) }
    }
}

/**
 * 在没有导航层之前，给每个对话一个自己的 ViewModelStore：离开这个对话（换对话、返回卡库）就清掉，
 * ViewModel 的 onCleared 会执行、协程会停（审计 A1 的临时办法），同一时刻也只有一个对话的 ViewModel 在收插件效果（A2）。
 * 旋转等配置变化时不清：仓库挂在 Activity 级的 [ChatStores] 上，重建后还是同一个。
 * 第 1 包接上 navigation-compose 后，返回栈条目本身就是 owner，去掉这层包装即可。
 */
@Composable
internal fun ChatOwner(chatId: String, messageId: Long?, content: @Composable () -> Unit) {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "没有 ViewModelStoreOwner" }
    // 已经在一个带参数的 owner 里（导航返回栈条目）就直接用它。
    val existing = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras?.get(DEFAULT_ARGS_KEY)?.getString(ChatRoute.ARG_ID)
    if (existing == chatId) {
        content()
        return
    }
    val stores: ChatStores = viewModel(viewModelStoreOwner = parent)
    val context = LocalContext.current
    val application = context.applicationContext as Application
    val owner = remember(chatId) { ChatStoreOwner(stores.store(chatId), ChatRoute.args(chatId, messageId), application) }
    DisposableEffect(chatId) {
        onDispose { if (context.activity()?.isChangingConfigurations != true) stores.clear(chatId) }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content() }
}

/** Activity 级：按对话 id 存各自的 ViewModelStore，Activity 真正结束时全部清掉。 */
internal class ChatStores : ViewModel() {
    private val stores = mutableMapOf<String, ViewModelStore>()

    fun store(chatId: String): ViewModelStore = stores.getOrPut(chatId) { ViewModelStore() }

    fun clear(chatId: String) {
        stores.remove(chatId)?.clear()
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }
}

private class ChatStoreOwner(
    override val viewModelStore: ViewModelStore,
    private val args: Bundle,
    private val application: Application,
) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory get() = ChatViewModel.Factory
    override val defaultViewModelCreationExtras: CreationExtras
        get() = MutableCreationExtras().apply {
            set(DEFAULT_ARGS_KEY, args)
            set(ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY, application)
        }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
