package dev.gorp.app.data.preset

import android.content.Context
import dev.gorp.app.chat.Preset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * 导入的对话补全预设：原 JSON 原样存在 files/presets 下，开关条目时直接改文件里的 prompt_order（和 ST 保存预设一样）。
 * [active] 是默认预设（名字放 SharedPreferences），卡可以另选；都没有时用内置的续写提示词。
 */
class PresetStore(context: Context, private val dir: File = File(context.filesDir, "presets")) {
    private val prefs = context.getSharedPreferences("preset", Context.MODE_PRIVATE)
    private val names = MutableStateFlow(list())
    private val current = MutableStateFlow(prefs.getString(ACTIVE, null)?.let(::load))

    private val cache = mutableMapOf<String, Preset>()
    private val changes = MutableStateFlow(0)

    val all: StateFlow<List<String>> = names
    val active: StateFlow<Preset?> = current
    /** 任意一份预设的内容变了（导入、开关条目、删除）就加一。 */
    val revision: StateFlow<Int> = changes

    /** 卡选的预设：null 跟随默认，空串不用预设，指定的那份已删时也回到默认。 */
    fun resolve(name: String?): Preset? = when (name) {
        null -> current.value
        "" -> null
        else -> get(name) ?: current.value
    }

    @Synchronized
    fun get(name: String): Preset? = cache[name] ?: load(name)?.also { cache[name] = it }

    /** 导入一份预设，同名覆盖，导入后选中它。不是预设 JSON 时抛异常。 */
    fun import(fileName: String, bytes: ByteArray): String {
        val raw = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        require(raw["prompts"] is JsonArray) { "不是对话补全预设（缺少 prompts）" }
        val name = fileName.substringBeforeLast('.').replace(UNSAFE, "_").ifBlank { "预设" }
        dir.mkdirs()
        File(dir, "$name.json").writeBytes(bytes)
        changed(name)
        names.value = list()
        select(name)
        return name
    }

    fun select(name: String?) {
        prefs.edit().putString(ACTIVE, name).apply()
        current.value = name?.let(::get)
    }

    fun delete(name: String) {
        File(dir, "$name.json").delete()
        changed(name)
        names.value = list()
        if (current.value?.name == name) select(null)
    }

    /** 开关预设 [name] 里的一个条目，写回文件。 */
    fun toggle(name: String, identifier: String, enabled: Boolean) {
        val file = File(dir, "$name.json")
        if (!file.exists()) return
        val raw = Json.parseToJsonElement(file.readText()).jsonObject
        val orders = (raw["prompt_order"] as? JsonArray) ?: return
        val updated = JsonArray(
            orders.map { order ->
                val obj = order as? JsonObject ?: return@map order
                val list = obj["order"] as? JsonArray ?: return@map order
                JsonObject(
                    obj + ("order" to JsonArray(
                        list.map { entry ->
                            val item = entry as? JsonObject
                            if (item != null && (item["identifier"] as? JsonPrimitive)?.content == identifier) JsonObject(item + ("enabled" to JsonPrimitive(enabled))) else entry
                        },
                    )),
                )
            },
        )
        file.writeText(JsonObject(raw + ("prompt_order" to updated)).toString())
        changed(name)
        if (current.value?.name == name) current.value = get(name)
    }

    @Synchronized
    private fun changed(name: String) {
        cache.remove(name)
        changes.value++
    }

    private fun list(): List<String> = dir.listFiles { file -> file.extension == "json" }.orEmpty().map { it.nameWithoutExtension }.sorted()

    private fun load(name: String): Preset? = runCatching {
        Preset.parse(name, Json.parseToJsonElement(File(dir, "$name.json").readText()).jsonObject)
    }.getOrNull()

    private companion object {
        const val ACTIVE = "active"
        val UNSAFE = Regex("[\\\\/:*?\"<>|]")
    }
}
