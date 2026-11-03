package dev.gorp.app.data.card

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import dev.gorp.app.chat.BookEdits
import dev.gorp.app.data.memory.Sheet
import java.io.File

/**
 * 工作台对一张卡的改造结果：各阶段的本卡要求、记录表格的结构、优化过的正则、世界书改动。原卡文件不动，
 * 存在 profiles/<卡 id>.json，卡设置里关掉「用改造结果」就回到原样。
 */
class CardProfiles(private val root: File) {
    @Serializable
    data class Profile(
        /** 通读后的结构分析，后面各步和查看用。 */
        val analysis: String = "",
        val plan: String = "",
        val write: String = "",
        val update: String = "",
        val summary: String = "",
        /** 按这张卡调整过的记录表；null 用卡设置里选的模板。 */
        val sheets: List<Sheet>? = null,
        /** ST 格式的 regex_scripts，替换卡自带的；null 表示沿用卡的。 */
        val regex: JsonArray? = null,
        val model: String = "",
        val createdAt: Long = 0,
        /** 改造前定下的目标、红线和验收项。 */
        val contract: Contract? = null,
        /** 验收结果，没过的项在卡设置里提示。 */
        val review: List<Check>? = null,
        /** 对合并后世界书的逐条改动；null 表示不改。 */
        val book: List<BookEdits.Edit>? = null,
        /** 初始化之后按用户要求做的改造，从旧到新；每次记下改之前的世界书改动和阶段要求，好撤销。 */
        val customs: List<Custom> = emptyList(),
        /** 改写成统一标签的开场白，按开场白 id（primary / alternate:N）；没有的沿用卡的。 */
        val openings: Map<String, String>? = null,
        /** 初始化时同步过首楼的已有对话：对话 id → 同步前的首楼原文，重置时恢复。 */
        val beforeFloors: Map<String, String>? = null,
    )

    @Serializable
    data class Custom(
        val request: String,
        val result: String,
        val at: Long,
        val beforeBook: List<BookEdits.Edit>? = null,
        val beforePlan: String = "",
        val beforeWrite: String = "",
        /** 评审给的分（0~10），和最后仍没解决的问题。 */
        val score: Int? = null,
        val issues: List<String> = emptyList(),
        /** 改之前的改写开场白，和这次同步过首楼的对话的旧首楼（对话 id → 原文），撤销时一起恢复。 */
        val beforeOpenings: Map<String, String>? = null,
        val beforeFloors: Map<String, String>? = null,
    )

    @Serializable
    data class Contract(val goal: String = "", val keep: List<String> = emptyList(), val accept: List<String> = emptyList())

    @Serializable
    data class Check(val item: String, val pass: Boolean, val note: String = "")

    private val cache = mutableMapOf<String, Profile?>()
    private val changes = MutableStateFlow(0)
    val revision: StateFlow<Int> = changes

    @Synchronized
    fun get(cardId: String): Profile? = cache.getOrPut(cardId) {
        file(cardId).takeIf { it.exists() }?.let { runCatching { json.decodeFromString<Profile>(it.readText()) }.getOrNull() }
    }

    @Synchronized
    fun put(cardId: String, profile: Profile) {
        val file = file(cardId)
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(Profile.serializer(), profile))
        cache[cardId] = profile
        changes.value++
    }

    @Synchronized
    fun delete(cardId: String) {
        file(cardId).delete()
        cache.remove(cardId)
        changes.value++
    }

    private fun file(cardId: String) = File(root, "$cardId.json")

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
