package dev.gorp.app.data.story

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 写作 Skill：一份按场景使用的写作方法（文风、战斗、感情戏……）。[description] 写清什么场景用、什么场景不用，
 * 正文模型先看简介判断，需要时再读 [body] 全文。存在 skills/<名字>.json，卡设置里勾选哪些给这张卡用。
 */
class WritingSkills(private val root: File) {
    @Serializable
    data class Skill(val name: String, val description: String = "", val body: String = "")

    private val list = MutableStateFlow(scan())

    val all: StateFlow<List<Skill>> = list

    fun get(name: String): Skill? = list.value.firstOrNull { it.name == name }

    @Synchronized
    fun save(skill: Skill, previous: String? = null) {
        root.mkdirs()
        val name = skill.name.trim().replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "未命名" }
        if (previous != null && previous != name) file(previous).delete()
        file(name).writeText(json.encodeToString(Skill.serializer(), skill.copy(name = name)))
        list.value = scan()
    }

    @Synchronized
    fun delete(name: String) {
        file(name).delete()
        list.value = scan()
    }

    private fun file(name: String) = File(root, "$name.json")

    private fun scan(): List<Skill> = root.listFiles().orEmpty().filter { it.extension == "json" }
        .mapNotNull { runCatching { json.decodeFromString<Skill>(it.readText()) }.getOrNull() }
        .sortedBy { it.name }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
