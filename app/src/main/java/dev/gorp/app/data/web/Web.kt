package dev.gorp.app.data.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/** 工作台联网用：免 key 的网页搜索（DuckDuckGo HTML 版，不行换 Bing）和读网页正文。只发 GET，不碰本机和内网地址。 */
class Web(
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).followRedirects(true).build(),
) {
    data class Hit(val title: String, val url: String, val snippet: String)

    suspend fun search(query: String): List<Hit> = withContext(Dispatchers.IO) {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val ddg = runCatching { duckDuckGo(get("https://html.duckduckgo.com/html/?q=$q")) }.getOrDefault(emptyList())
        ddg.ifEmpty { bing(get("https://cn.bing.com/search?q=$q")) }.take(MAX_HITS)
    }

    /** 网页正文，去掉脚本、样式和标签，截到 [limit] 字。 */
    suspend fun fetch(url: String, limit: Int = PAGE_LIMIT): String = withContext(Dispatchers.IO) {
        if (!allowed(url)) throw IOException("只能读公网的 http/https 地址")
        text(get(url)).take(limit)
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", AGENT).header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return response.body?.string().orEmpty()
        }
    }

    companion object {
        private const val MAX_HITS = 8
        const val PAGE_LIMIT = 8000
        private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
        private val LINK = Regex("""<a[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""")
        /** Bing 每块先是站点图标的链接，标题在 h2 里。 */
        private val BING_LINK = Regex("""<h2[^>]*>\s*<a[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""")
        private val PRIVATE = Regex("""^(localhost|127\.|10\.|192\.168\.|169\.254\.|172\.(1[6-9]|2\d|3[01])\.|0\.)""", RegexOption.IGNORE_CASE)

        /** 按结果块切开，每块取第一个链接（标题）和摘要。 */
        private fun blocks(html: String, marker: String, snippet: Regex, link: Regex = LINK): List<Hit> = html.split(marker).drop(1).mapNotNull { block ->
            val match = link.find(block) ?: return@mapNotNull null
            Hit(text(match.groupValues[2]), match.groupValues[1].replace("&amp;", "&"), snippet.find(block)?.groupValues?.get(1)?.let(::text).orEmpty())
        }

        fun duckDuckGo(html: String): List<Hit> = blocks(html, "class=\"result__title", Regex("""class="result__snippet"[^>]*>([\s\S]*?)</a>""")).map { hit ->
            val url = Regex("[?&]uddg=([^&]+)").find(hit.url)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }
                ?: if (hit.url.startsWith("//")) "https:${hit.url}" else hit.url
            hit.copy(url = url)
        }.filter { it.url.startsWith("http") && "duckduckgo.com" !in it.url }

        fun bing(html: String): List<Hit> = blocks(html, "<li class=\"b_algo\"", Regex("""<p[^>]*>([\s\S]*?)</p>"""), BING_LINK)
            .filter { it.url.startsWith("http") }

        fun allowed(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            return parsed.scheme in setOf("http", "https") && !PRIVATE.containsMatchIn(parsed.host) && ':' !in parsed.host
        }

        /** HTML 转纯文本：块级标签换行，实体解码，压掉多余空白。 */
        fun text(html: String): String = html
            .replace(Regex("""<(script|style|noscript|svg|head)\b[\s\S]*?</\1>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<!--[\s\S]*?-->"""), " ")
            .replace(Regex("""<(br|/p|/div|/li|/h\d|/tr|/section|/article)\b[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&amp;", "&")
            .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let { code -> String(Character.toChars(code)) } ?: it.value }
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex(" *\\n[ \\n]*"), "\n")
            .trim()
    }
}
