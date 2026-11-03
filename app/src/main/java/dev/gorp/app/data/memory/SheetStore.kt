package dev.gorp.app.data.memory

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 导入的记录表模板（TavernDB 模板 JSON 转成的 [Sheet] 列表），存在 files/sheets。
 * [active] 是默认模板：卡没有工作台改造过的表、也没另选时用它；没有默认就不填表。
 */
class SheetStore(context: Context, private val dir: File = File(context.filesDir, "sheets")) {
    private val prefs = context.getSharedPreferences("sheets", Context.MODE_PRIVATE)
    private val names = MutableStateFlow(list())
    private val current = MutableStateFlow(prefs.getString(ACTIVE, null))
    private val cache = mutableMapOf<String, List<Sheet>>()

    val all: StateFlow<List<String>> = names
    val active: StateFlow<String?> = current

    @Synchronized
    fun get(name: String): List<Sheet>? = cache[name] ?: File(dir, "$name.json").takeIf { it.exists() }
        ?.let { runCatching { json.decodeFromString(ListSerializer(Sheet.serializer()), it.readText()) }.getOrNull() }
        ?.also { cache[name] = it }

    /** 卡选的模板：null 跟随默认，空串不填表。 */
    fun resolve(name: String?): List<Sheet>? = when (name) {
        null -> current.value?.let(::get)
        "" -> null
        else -> get(name) ?: current.value?.let(::get)
    }

    /** 导入 TavernDB 模板，同名覆盖，导入后设为默认。认不出时抛异常。 */
    @Synchronized
    fun import(fileName: String, bytes: ByteArray): String {
        val sheets = Sheets.importTemplate(bytes.decodeToString())
        val name = fileName.substringBeforeLast('.').replace(UNSAFE, "_").ifBlank { "表格" }
        dir.mkdirs()
        File(dir, "$name.json").writeText(json.encodeToString(ListSerializer(Sheet.serializer()), sheets))
        cache[name] = sheets
        names.value = list()
        select(name)
        return name
    }

    fun select(name: String?) {
        prefs.edit().putString(ACTIVE, name).apply()
        current.value = name
    }

    @Synchronized
    fun delete(name: String) {
        File(dir, "$name.json").delete()
        cache.remove(name)
        names.value = list()
        if (current.value == name) select(null)
    }

    private fun list() = dir.listFiles { file -> file.extension == "json" }.orEmpty().map { it.nameWithoutExtension }.sorted()

    private companion object {
        const val ACTIVE = "active"
        val UNSAFE = Regex("""[\\/:*?"<>|]""")
        val json = Json { ignoreUnknownKeys = true }
    }
}
