package dev.gorp.app.chat

import dev.gorp.app.data.llm.LlmException
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 出错时给玩家看的一句话。
 *
 * 服务方自己给的错误（[LlmException]：「HTTP 401：…」「模型没有返回正文（…）」）原样用——
 * 比任何转述都准；只有网络层的英文异常才翻成中文，免得红框里冒出
 * "Unable to resolve host api.deepseek.com"。原始信息留在日志里，界面上不丢。
 */
object Failures {
    fun human(error: Throwable): String = when (error) {
        // 先判具体类型：SocketTimeoutException 是 InterruptedIOException 的子类，
        // SocketException / EOFException 也都是 IOException，顺序反了会落到笼统那一句。
        is UnknownHostException -> "连不上服务器：检查网络或代理"
        is SocketTimeoutException -> "等太久没有回应：网络慢，或服务方在排队"
        is InterruptedIOException -> "连接超时：网络不稳定"
        is SSLException -> "安全连接失败：检查代理或证书"
        // 不写「重试一次」：出错的地方都有「重试 / 继续 / 再发一次」的入口，
        // 再加上外层前缀就成了「生成失败：连接中断了：重试一次」，两个冒号读着绕。
        is SocketException, is EOFException -> "连接中断了"
        is LlmException -> error.message?.takeIf(String::isNotBlank) ?: "模型没有返回正文"
        is IOException -> "网络出错（${error.message ?: error.javaClass.simpleName.ifBlank { "IO" }}）"
        // 匿名异常没有 simpleName，不能落成空字符串让红框一片空白。
        else -> error.message?.takeIf(String::isNotBlank) ?: error.javaClass.simpleName.ifBlank { "出错了" }
    }

    /** 「生成失败：连不上服务器…」。服务方原文已经自带说明，不再套前缀。 */
    fun of(label: String, error: Throwable): String {
        val text = human(error)
        return if (label.isBlank() || error is LlmException) text else "$label：$text"
    }
}
