package dev.gorp.app.data.memory

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 记录表模板（TavernDB 模板 JSON 转成的 [Sheet] 列表）：内置一份 [BUILTIN]（assets/sheets/default.json），导入的存在 files/sheets。
 * [active] 是默认模板：卡没有工作台改造过的表、也没另选时用它；没设过就是内置的，设成空串是不填表。
 * 内置的不能删，可以另存一份副本再改。
 */
class SheetStore(context: Context, private val dir: File = File(context.filesDir, "sheets")) {
    private val prefs = context.getSharedPreferences("sheets", Context.MODE_PRIVATE)
    private val assets = context.applicationContext.assets
    private val names = MutableStateFlow(list())
    private val current = MutableStateFlow(prefs.getString(ACTIVE, null) ?: BUILTIN)
    private val cache = mutableMapOf<String, List<Sheet>>()

    /** 内置的在最前。 */
    val all: StateFlow<List<String>> = names
    /** 默认模板名，空串是不填表。 */
    val active: StateFlow<String> = current

    private val changes = MutableStateFlow(0)
    /** 任意模板内容变了（导入覆盖、另存、删除）就加一；列表据此重读子表名。 */
    val revision: StateFlow<Int> = changes

    @Synchronized
    fun get(name: String): List<Sheet>? = cache[name] ?: (if (name == BUILTIN) builtin() else File(dir, "$name.json").takeIf { it.exists() }
        ?.let { runCatching { json.decodeFromString(ListSerializer(Sheet.serializer()), it.readText()) }.getOrNull() })
        ?.also { cache[name] = it }

    private fun builtin(): List<Sheet>? = runCatching { assets.open(ASSET).use { Sheets.importTemplate(it.readBytes().decodeToString()) } }.getOrNull()

    /** 卡选的模板：null 跟随默认，空串不填表。 */
    fun resolve(name: String?): List<Sheet>? = when (name) {
        null -> current.value.ifEmpty { null }?.let(::get)
        "" -> null
        else -> get(name) ?: current.value.ifEmpty { null }?.let(::get)
    }

    /** 另存一份副本（内置的想改就先存副本），返回新名字。 */
    @Synchronized
    fun copy(name: String): String {
        val sheets = get(name) ?: throw IllegalArgumentException("没有模板「$name」")
        val base = "${name.replace(UNSAFE, "_")} 副本"
        val taken = list().toSet() + BUILTIN
        val target = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in taken }
        dir.mkdirs()
        File(dir, "$target.json").writeText(json.encodeToString(ListSerializer(Sheet.serializer()), sheets))
        cache[target] = sheets
        names.value = list()
        changes.value++
        return target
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
        changes.value++
        select(name)
        return name
    }

    /** 设默认模板；null 是不填表。 */
    fun select(name: String?) {
        prefs.edit().putString(ACTIVE, name.orEmpty()).apply()
        current.value = name.orEmpty()
    }

    @Synchronized
    fun delete(name: String) {
        if (name == BUILTIN) return
        File(dir, "$name.json").delete()
        cache.remove(name)
        names.value = list()
        changes.value++
        if (current.value == name) select(BUILTIN)
    }

    private fun list() = listOf(BUILTIN) + dir.listFiles { file -> file.extension == "json" }.orEmpty().map { it.nameWithoutExtension }.filter { it != BUILTIN }.sorted()

    companion object {
        /** 内置模板的名字。 */
        const val BUILTIN = "默认表格（内置）"
        private const val ASSET = "sheets/default.json"
        private const val ACTIVE = "active"
        private val UNSAFE = Regex("""[\\/:*?"<>|]""")
        private val json = Json { ignoreUnknownKeys = true }
    }
}
