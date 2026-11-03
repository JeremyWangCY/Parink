package dev.gorp.app.data.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebTest {
    @Test
    fun parsesDuckDuckGo() {
        val html = """<div class="result results_links"><h2 class="result__title"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fa%3Fb%3D1&amp;rut=x">龙族 <b>百科</b></a></h2>
            <a class="result__snippet" href="#">卡塞尔学院&amp;屠龙</a></div>
            <div class="result"><h2 class="result__title"><a class="result__a" href="https://example.com/b">第二条</a></h2></div>"""
        val hits = Web.duckDuckGo(html)
        assertEquals(listOf("https://example.org/a?b=1", "https://example.com/b"), hits.map { it.url })
        assertEquals("龙族 百科", hits[0].title)
        assertEquals("卡塞尔学院&屠龙", hits[0].snippet)
        assertEquals("", hits[1].snippet)
    }

    @Test
    fun parsesBing() {
        val html = """<li class="b_algo"><div><a class="tilk" href="https://icon.example/">图标</a></div><h2><a target="_blank" href="https://example.org/x">标题</a></h2><div class="b_caption"><p class="b_lineclamp2">摘要 &#20013;</p></div></li>"""
        val hit = Web.bing(html).single()
        assertEquals("https://example.org/x", hit.url)
        assertEquals("摘要 中", hit.snippet)
    }

    @Test
    fun blocksLocalAddressesAndStripsHtml() {
        assertTrue(Web.allowed("https://baike.example.com/item"))
        assertTrue(Web.allowed("https://fd.example.com/"))
        listOf("http://localhost:8080", "http://127.0.0.1/", "http://192.168.1.2/", "http://10.0.2.2/", "http://[::1]/", "file:///etc/passwd").forEach { assertFalse(it, Web.allowed(it)) }
        assertEquals("标题\n正文 a<b", Web.text("<head><title>x</title></head><h1>标题</h1><script>alert(1)</script><p>正文&nbsp;a&lt;b</p>"))
    }
}
