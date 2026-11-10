package dev.gorp.app.data.image

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * 参考图库：vibe（氛围参考）、角色 / 风格参考用的图，按 id 存成文件，出图参数里只记 id（[VibeRef] / [CharacterRef]）。
 * NovelAI V4 以后的 vibe 要先调 /ai/encode-vibe 编码（要扣 Anlas），编码结果按「图 + 模型 + 提取强度」缓存在 `vibes/` 下，
 * 同一张图换着用不会重复扣。
 */
class ImageReferences(private val root: File) {
    @Serializable
    data class Reference(val id: String, val name: String = "", val createdAt: Long = 0)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val state = MutableStateFlow(load())
    val all: StateFlow<List<Reference>> = state

    fun bytes(id: String): ByteArray? = file(id).takeIf { it.exists() }?.readBytes()

    @Synchronized
    fun put(bytes: ByteArray, name: String = ""): Reference {
        require(bytes.isNotEmpty()) { "空图片" }
        root.mkdirs()
        val reference = Reference(UUID.randomUUID().toString(), name.trim(), System.currentTimeMillis())
        file(reference.id).writeBytes(bytes)
        save(state.value + reference)
        return reference
    }

    @Synchronized
    fun rename(id: String, name: String) = save(state.value.map { if (it.id == id) it.copy(name = name.trim()) else it })

    @Synchronized
    fun delete(id: String) {
        file(id).delete()
        File(root, VIBES).listFiles { file -> file.name.startsWith("$id.") }?.forEach(File::delete)
        save(state.value.filterNot { it.id == id })
    }

    /** 编码过的 vibe：同一张图、同一个模型、同一个提取强度才算同一份。 */
    fun vibe(id: String, model: String, extracted: Double): ByteArray? = vibeFile(id, model, extracted).takeIf { it.exists() }?.readBytes()

    fun putVibe(id: String, model: String, extracted: Double, data: ByteArray) {
        val target = vibeFile(id, model, extracted)
        target.parentFile?.mkdirs()
        atomic(target) { it.writeBytes(data) }
    }

    private fun vibeFile(id: String, model: String, extracted: Double) = File(File(root, VIBES), "$id.${vibeKey(model, extracted)}.vibe")

    private fun file(id: String) = File(root, "$id.img")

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

        /** 缓存键：模型名和提取强度（两位小数）的摘要，文件名里不出现奇怪字符。 */
        fun vibeKey(model: String, extracted: Double): String {
            val text = model.trim().lowercase() + "@" + String.format(java.util.Locale.ROOT, "%.2f", extracted)
            return MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        }
    }
}
