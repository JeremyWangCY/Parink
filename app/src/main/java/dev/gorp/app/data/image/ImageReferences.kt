package dev.gorp.app.data.image

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * 参考图库：vibe、角色 / 风格参考用的图存在这里，各套绘画预设都能从库里挑同一张（[Ref.id] 指向库里的图，
 * [Ref.path] 记它的文件路径，导出导入和旧数据都按路径读）。
 * NovelAI V4 以后的 vibe 要先调 /ai/encode-vibe 编码（扣 Anlas），编码结果按「图的内容 + 模型 + 提取强度」缓存在 `vibes/` 下，
 * 同一张图换着预设用、或者旧数据按路径引用的图，都不会重复扣。
 */
class ImageReferences(private val root: File) {
    @Serializable
    data class Reference(val id: String, val name: String = "", val createdAt: Long = 0)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val state = MutableStateFlow(load())
    val all: StateFlow<List<Reference>> = state

    fun file(id: String) = File(root, "$id.img")

    fun bytes(id: String): ByteArray? = file(id).takeIf { it.exists() }?.readBytes()

    @Synchronized
    fun put(bytes: ByteArray, name: String = ""): Reference {
        require(bytes.isNotEmpty()) { "空图片" }
        root.mkdirs()
        val reference = Reference(UUID.randomUUID().toString(), name.trim(), System.currentTimeMillis())
        atomic(file(reference.id)) { it.writeBytes(bytes) }
        save(state.value + reference)
        return reference
    }

    @Synchronized
    fun delete(id: String) {
        file(id).delete()
        save(state.value.filterNot { it.id == id })
    }

    /** 编码过的 vibe：同一张图（按内容）、同一个模型、同一个提取强度才算同一份。 */
    fun vibe(image: ByteArray, model: String, extracted: Double): ByteArray? = vibeFile(image, model, extracted).takeIf { it.exists() }?.readBytes()

    fun putVibe(image: ByteArray, model: String, extracted: Double, data: ByteArray) {
        val target = vibeFile(image, model, extracted)
        target.parentFile?.mkdirs()
        atomic(target) { it.writeBytes(data) }
    }

    private fun vibeFile(image: ByteArray, model: String, extracted: Double) = File(File(root, VIBES), vibeKey(image, model, extracted) + ".vibe")

    private fun save(list: List<Reference>) {
        root.mkdirs()
        atomic(File(root, INDEX)) { it.writeText(json.encodeToString(ListSerializer(Reference.serializer()), list)) }
        state.value = list
    }

    private fun load(): List<Reference> = runCatching {
        json.decodeFromString(ListSerializer(Reference.serializer()), File(root, INDEX).readText())
    }.getOrDefault(emptyList()).filter { file(it.id).exists() }

    private fun atomic(target: File, write: (File) -> Unit) {
        val temp = File(target.parentFile, target.name + ".tmp")
        write(temp)
        if (!temp.renameTo(target)) { target.delete(); temp.renameTo(target) }
    }

    companion object {
        private const val INDEX = "index.json"
        private const val VIBES = "vibes"

        /** 缓存键：图的内容、模型名、提取强度（两位小数）一起摘要，文件名里不出现奇怪字符。 */
        fun vibeKey(image: ByteArray, model: String, extracted: Double): String {
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update(image)
            digest.update((model.trim().lowercase() + "@" + String.format(Locale.ROOT, "%.2f", extracted)).toByteArray())
            return digest.digest().take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
