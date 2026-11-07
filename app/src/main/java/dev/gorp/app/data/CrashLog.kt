package dev.gorp.app.data

import java.io.File
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃兜底与日志：
 * - 内存里留最近 [capacity] 条运行记录（环形缓冲），进来时就脱敏；
 * - 未捕获异常时把堆栈、版本号、时间和最近的记录写进 [dir]（filesDir/crash/），再交回系统默认处理；
 * - 下次启动有没看过的崩溃，卡库首页给提示；「导出日志」把崩溃记录和运行记录写成一个文本文件。
 * 写进文件和导出的每一行都过 [redact]：Key、Authorization、sk- / pst- 开头的令牌一律抹掉。
 */
class CrashLog(
    private val dir: File,
    private val capacity: Int = 300,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val ring = ArrayDeque<String>()

    /** 记一条运行记录。 */
    fun note(tag: String, message: String) {
        val line = "${stamp(now())} $tag ${redact(message)}"
        synchronized(ring) {
            ring.addLast(line)
            while (ring.size > capacity) ring.removeFirst()
        }
    }

    fun recent(): List<String> = synchronized(ring) { ring.toList() }

    /** 写一份崩溃记录，返回文件。只留最近 [KEEP] 份。 */
    fun record(thread: String, error: Throwable, version: String): File {
        dir.mkdirs()
        val at = now()
        val stack = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val text = buildString {
            append("GoRP 崩溃记录\n")
            append("时间：").append(stamp(at)).append('\n')
            append("版本：").append(version).append('\n')
            append("线程：").append(thread).append("\n\n")
            append(stack.trimEnd()).append("\n\n")
            append("—— 崩溃前的运行记录 ——\n")
            recent().forEach { append(it).append('\n') }
        }
        val file = File(dir, "crash-$at.txt")
        file.writeText(redact(text))
        File(dir, UNSEEN).writeText(at.toString())
        crashes().drop(KEEP).forEach { it.delete() }
        return file
    }

    /** 崩溃记录，新的在前。 */
    fun crashes(): List<File> = dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("crash-") && it.name.endsWith(".txt") }
        .sortedByDescending { it.name.removePrefix("crash-").removeSuffix(".txt").toLongOrNull() ?: 0L }

    /** 有没看过的崩溃（提示还没被点掉）。 */
    fun pending(): Boolean = File(dir, UNSEEN).exists() && crashes().isNotEmpty()

    /** 用户看过了（导出过或点掉了提示）。 */
    fun acknowledge() {
        File(dir, UNSEEN).delete()
    }

    /** 导出：抬头（版本、机型等）、各份崩溃记录、当前的运行记录、[extra]（如 logcat），全部再脱敏一遍。 */
    fun export(out: OutputStream, header: String, extra: String = "") {
        val writer = out.bufferedWriter()
        writer.write(redact(header).trimEnd() + "\n\n")
        val list = crashes()
        writer.write(if (list.isEmpty()) "没有崩溃记录\n\n" else "崩溃记录 ${list.size} 份\n\n")
        list.forEach { file ->
            writer.write("==== ${file.name} ====\n")
            writer.write(redact(file.readText()).trimEnd() + "\n\n")
        }
        writer.write("==== 本次运行记录 ====\n")
        recent().forEach { writer.write(it + "\n") }
        if (extra.isNotBlank()) {
            writer.write("\n==== 系统日志 ====\n")
            writer.write(redact(extra).trimEnd() + "\n")
        }
        writer.flush()
    }

    /** 把它装成默认的未捕获异常处理：先记下来，再交给原来的处理（系统弹「已停止」、结束进程）。 */
    fun install(version: () -> String) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(handler(version, previous))
    }

    fun handler(version: () -> String, previous: Thread.UncaughtExceptionHandler?) = Thread.UncaughtExceptionHandler { thread, error ->
        runCatching { record(thread.name, error, version()) }
        if (previous != null) previous.uncaughtException(thread, error)
        else Runtime.getRuntime().halt(10)
    }

    companion object {
        private const val KEEP = 10
        private const val UNSEEN = "unseen"
        private const val MASK = "***"

        private fun stamp(at: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(at))

        /** 键名像密钥的 JSON / 表单 / 头字段：值抹掉，键名留着方便看出是哪一项。 */
        private val KEYED = Regex(
            """(?i)((?:["']|&quot;)?(?:api[_-]?key|x-api-key|x-goog-api-key|authorization|access[_-]?token|secret|password|token)(?:["']|&quot;)?\s*[:=]\s*(?:["']|&quot;)?)(?:bearer\s+|basic\s+)?[^\s"',;&<>\}\]]+""",
        )

        /** 网址里的 key= / api_key= / token= 参数（Gemini 的 ?key= 之类）。 */
        private val QUERY = Regex("""(?i)([?&](?:key|api_key|apikey|token|access_token)=)[^&\s"'<>]+""")

        /** 裸露的 Bearer 令牌。 */
        private val BEARER = Regex("""(?i)(\bbearer\s+)[A-Za-z0-9._~+/=\-]+""")

        /** 常见令牌前缀：OpenAI / Anthropic / 中转站的 sk-，NovelAI 的 pst-，Google 的 AIza。 */
        private val PREFIXED = Regex("""\b(sk-|pst-|AIza)[A-Za-z0-9._\-]{4,}""")

        /** 抹掉文本里所有像密钥的东西。 */
        fun redact(text: String): String = text
            .replace(KEYED) { it.groupValues[1] + MASK }
            .replace(QUERY) { it.groupValues[1] + MASK }
            .replace(BEARER) { it.groupValues[1] + MASK }
            .replace(PREFIXED) { it.groupValues[1] + MASK }
    }
}
