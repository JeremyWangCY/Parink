package dev.gorp.app.template

import android.content.Context
import androidx.concurrent.futures.await
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * androidx.javascriptengine 的沙箱连接：一个进程只能连一个，模板引擎和插件共用。
 * 沙箱是独立进程里的 V8，没有 DOM、网络和文件；每个任务自己开隔离环境，跑完关掉。
 */
object JsSandbox {
    private val lock = Mutex()
    private var sandbox: JavaScriptSandbox? = null

    suspend fun connect(context: Context): JavaScriptSandbox = lock.withLock {
        sandbox?.let { return it }
        if (!JavaScriptSandbox.isSupported()) throw TemplateException("系统 WebView 版本太旧，跑不了脚本，请更新 Android System WebView")
        val created = JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext).await()
        if (!created.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN)) {
            created.close()
            throw TemplateException("系统 WebView 版本太旧，跑不了脚本，请更新 Android System WebView")
        }
        sandbox = created
        created
    }

    /** 沙箱进程可能被系统回收：出错后断开，下次重连。 */
    fun reset() {
        runCatching { sandbox?.close() }
        sandbox = null
    }

    fun isolate(box: JavaScriptSandbox, maxHeap: Long): JavaScriptIsolate {
        val params = IsolateStartupParameters()
        if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) params.maxHeapSizeBytes = maxHeap
        return box.createIsolate(params)
    }

    /** 老版本 WebView 走 binder 传代码，上限约 1MB（UTF-16 下按字符数留余量）。 */
    fun fits(box: JavaScriptSandbox, code: String) =
        box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT) || code.length <= BINDER_SAFE_CHARS

    private const val BINDER_SAFE_CHARS = 400_000
}
