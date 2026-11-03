package dev.gorp.app.template

import android.content.Context
import androidx.concurrent.futures.await
import androidx.javascriptengine.EvaluationFailedException
import androidx.javascriptengine.JavaScriptSandbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive

/**
 * 用 androidx.javascriptengine 跑模板：独立进程里的 V8 隔离环境，没有 DOM、网络和文件。
 * 沙箱连接常驻；每个任务新建一个隔离环境，跑完即销毁，卡脚本之间不会互相污染全局。
 */
class SandboxTemplateEngine(context: Context) : TemplateRenderer {
    private val context = context.applicationContext
    private val lock = Mutex()
    // 隔离环境里没有 window / global / self，顶层 this 也是 undefined；UMD 包装的库（ejs）要靠 self 找全局。
    private val scripts by lazy { listOf(PRELUDE) + SCRIPTS.map { name -> context.assets.open("template/$name").bufferedReader().use { it.readText() } } }

    override suspend fun render(job: TemplateJob): TemplateResult = lock.withLock {
        val code = "GoRPTemplate.run(${JsonPrimitive(TemplateJson.encodeToString(TemplateJob.serializer(), job))})"
        val output = try {
            evaluate(connect(), code)
        } catch (e: TemplateException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: EvaluationFailedException) {
            throw TemplateException("脚本沙箱出错：${e.message}", e)
        } catch (e: Exception) {
            // 沙箱进程可能被系统回收：断开重连一次。
            reset()
            try {
                evaluate(connect(), code)
            } catch (retry: Exception) {
                if (retry is CancellationException || retry is TemplateException) throw retry
                reset()
                throw TemplateException("脚本沙箱出错：${retry.message ?: retry.javaClass.simpleName}", retry)
            }
        }
        TemplateJson.decodeFromString(TemplateResult.serializer(), output)
    }

    private suspend fun connect(): JavaScriptSandbox = JsSandbox.connect(context)

    private suspend fun evaluate(box: JavaScriptSandbox, code: String): String {
        if (!JsSandbox.fits(box, code)) throw TemplateException("这张卡的脚本数据太大，需要更新 Android System WebView")
        return JsSandbox.isolate(box, MAX_HEAP).use { isolate ->
            try {
                withTimeout(TIMEOUT_MS) {
                    scripts.forEach { isolate.evaluateJavaScriptAsync(it).await() }
                    isolate.evaluateJavaScriptAsync(code).await()
                }
            } catch (e: TimeoutCancellationException) {
                throw TemplateException("卡里的脚本运行超时", e)
            }
        }
    }

    private fun reset() = JsSandbox.reset()

    private companion object {
        val SCRIPTS = listOf("lodash.min.js", "ejs.js", "runtime.js")
        const val PRELUDE = "globalThis.self = globalThis;"
        const val TIMEOUT_MS = 30_000L
        const val MAX_HEAP = 256L shl 20
    }
}
