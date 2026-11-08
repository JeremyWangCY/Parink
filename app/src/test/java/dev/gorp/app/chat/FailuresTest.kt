package dev.gorp.app.chat

import dev.gorp.app.data.llm.LlmException
import org.junit.Assert.assertEquals

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 出错文案：模型服务给的错误原样露出，网络层的英文异常翻成中文，
 * 界面上不能出现 "Unable to resolve host …" 这种。
 */
class FailuresTest {

    @Test fun networkErrorsAreChinese() {
        val noHost = Failures.of("生成失败", UnknownHostException("api.deepseek.com"))
        assertEquals("生成失败：连不上服务器：检查网络或代理", noHost)

        val timeout = Failures.of("生成失败", SocketTimeoutException("timeout"))
        assertTrue(timeout, "等太久" in timeout)

        val cut = Failures.of("重画插图失败", EOFException("unexpected end of stream"))
        assertTrue(cut, cut.startsWith("重画插图失败：") && "中断" in cut)

        val other = Failures.of("生成失败", IOException("boom"))
        assertTrue(other, other.startsWith("生成失败：网络出错（boom）"))
    }

    /** 服务方的原文带 HTTP 状态和自己的说明，加前缀反而读着别扭；原样给出去。 */
    @Test fun serviceErrorsKeepTheirOwnWording() {
        val balance = Failures.of("生成失败", LlmException("HTTP 402：Insufficient Balance"))
        assertEquals("HTTP 402：Insufficient Balance", balance)

        val empty = Failures.of("生成失败", LlmException("模型没有返回正文（结束原因：length）"))
        assertEquals("模型没有返回正文（结束原因：length）", empty)
    }

    /** 断开不说「重试一次」：出错的地方都有重试入口，写进去就成了两个冒号加一句废话。 */
    @Test fun disconnectLeavesTheRetryWordToTheButton() {
        val cut = Failures.of("生成失败", SocketException("Connection reset"))
        assertEquals("生成失败：连接中断了", cut)
        val alone = Failures.of("初始化失败", IOException("broken pipe"))
        assertTrue(alone, alone.startsWith("初始化失败："))
    }

    /** 没有 message 的异常不能只显示「null」。 */
    @Test fun missingMessageFallsBackToTheClassName() {
        val blank = Failures.of("", object : Exception() {})
        assertTrue(blank, blank.isNotBlank() && blank != "null")

        val labelled = Failures.of("结算失败", IllegalStateException())
        assertTrue(labelled, labelled.startsWith("结算失败：") && !labelled.contains("null"))
    }

    @Test fun labelsAreOptional() {
        // 没有前缀时就是那句话本身，不能留下「：」在开头。
        assertEquals("连不上服务器：检查网络或代理", Failures.of("", UnknownHostException("x")))
    }
}
