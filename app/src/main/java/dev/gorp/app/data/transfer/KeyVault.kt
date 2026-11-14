package dev.gorp.app.data.transfer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** 密码不对（或密文被改过）：和别的类别的错误分开，调用方只提示这一项，其他类别照常导入。 */
class WrongPasswordException : IOException("密码不对，或 Key 文件已损坏")

/**
 * API Key 的密码保护：PBKDF2-HMAC-SHA256 派生 256 位密钥，AES-256-GCM 加密。
 *
 * 文件布局：`GRPKEY1\n` + 一行 JSON 头（版本、kdf 名、迭代次数、盐、nonce、算法）+ `\n` + 密文（含 GCM 校验尾）。
 * 头整行作为 GCM 的附加认证数据，改掉任何参数都解不开。盐和 nonce 每次随机。
 * 明文只在内存里：不写日志、不进异常消息。
 */
object KeyVault {
    private const val MAGIC = "GRPKEY1\n"
    private const val KDF = "PBKDF2WithHmacSHA256"
    private const val ALG = "AES-256-GCM"
    const val ITERATIONS = 210_000
    private const val MAX_ITERATIONS = 2_000_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private val json = Json { ignoreUnknownKeys = true }

    /** 头里公开的参数（给清单展示用，不含任何密钥材料）。 */
    data class Params(val kdf: String, val iterations: Int, val alg: String)

    fun encrypt(plain: ByteArray, password: CharArray, iterations: Int = ITERATIONS, random: SecureRandom = SecureRandom()): ByteArray {
        require(password.isNotEmpty()) { "密码不能为空" }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = buildJsonObject {
            put("v", 1)
            put("kdf", KDF)
            put("iter", iterations)
            put("salt", Base64.getEncoder().encodeToString(salt))
            put("nonce", Base64.getEncoder().encodeToString(nonce))
            put("alg", ALG)
        }.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(derive(password, salt, iterations), "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
        }
        return MAGIC.toByteArray() + header + byteArrayOf('\n'.code.toByte()) + cipher.doFinal(plain)
    }

    /** 解密；密码错误或密文被改动抛 [WrongPasswordException]，文件格式不对抛 [IOException]。 */
    fun decrypt(blob: ByteArray, password: CharArray): ByteArray {
        // 加密时不允许空密码，所以空密码一定不对；也不把空数组交给 PBKDF2（有的实现会直接抛异常）。
        if (password.isEmpty()) throw WrongPasswordException()
        val magic = MAGIC.toByteArray()
        if (blob.size < magic.size + 2 || !blob.copyOfRange(0, magic.size).contentEquals(magic)) throw IOException("不是 GoRP 的 Key 文件")
        val end = blob.indexOf('\n'.code.toByte(), magic.size)
        if (end < 0) throw IOException("Key 文件头不完整")
        val header = blob.copyOfRange(magic.size, end)
        val obj = runCatching { json.parseToJsonElement(String(header, Charsets.UTF_8)) as JsonObject }.getOrNull() ?: throw IOException("Key 文件头读不出来")
        val iterations = (obj["iter"] as? JsonPrimitive)?.intOrNull ?: throw IOException("Key 文件头缺迭代次数")
        if (obj.text("kdf") != KDF || obj.text("alg") != ALG) throw IOException("Key 文件用了这个版本不认识的加密方式")
        if (iterations !in 1..MAX_ITERATIONS) throw IOException("Key 文件头的迭代次数不合理")
        val salt = runCatching { Base64.getDecoder().decode(obj.text("salt")) }.getOrNull() ?: throw IOException("Key 文件头缺盐")
        val nonce = runCatching { Base64.getDecoder().decode(obj.text("nonce")) }.getOrNull()?.takeIf { it.size == NONCE_BYTES } ?: throw IOException("Key 文件头缺 nonce")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(derive(password, salt, iterations), "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
        }
        return try {
            cipher.doFinal(blob, end + 1, blob.size - end - 1)
        } catch (e: GeneralSecurityException) {
            throw WrongPasswordException()
        }
    }

    /** 读头里的公开参数，不需要密码。 */
    fun params(blob: ByteArray): Params? = runCatching {
        val magic = MAGIC.toByteArray()
        val end = blob.indexOf('\n'.code.toByte(), magic.size)
        val obj = json.parseToJsonElement(String(blob.copyOfRange(magic.size, end), Charsets.UTF_8)) as JsonObject
        Params(obj.text("kdf").orEmpty(), (obj["iter"] as JsonPrimitive).intOrNull ?: 0, obj.text("alg").orEmpty())
    }.getOrNull()

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun ByteArray.indexOf(value: Byte, from: Int): Int {
        for (i in from until size) if (this[i] == value) return i
        return -1
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
