package dev.gorp.app.plugin

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * 装好的插件：`<id>.js` 是插件原文，`<id>.storage.json` 是它自己存的数据，`enabled.json` 记哪些开着。
 * 新装的插件默认关着，玩家看过权限再打开。内置插件（[builtins]）排在最前、默认开着，关掉的记在 `disabled.json`。
 *
 * 例外是 [Builtins.DEFAULT_OFF] 里的内置插件（骰子）：默认关着、打开后记在 `enabled.json`。
 * 两个文件都认，开关状态只有一份——否则同一个 id 在两边出现时没法判断谁算数。
 */
class PluginStore(private val dir: File, private val builtins: List<PluginManifest> = emptyList()) {
    data class Installed(val manifest: PluginManifest, val enabled: Boolean)

    private val state = MutableStateFlow(load())
    val all: StateFlow<List<Installed>> = state

    fun enabled() = state.value.filter { it.enabled }.map { it.manifest }

    fun isEnabled(id: String) = state.value.any { it.manifest.id == id && it.enabled }

    fun source(id: String): String? = file(id).takeIf { it.exists() }?.readText()

    /** 装上或更新（同 id 覆盖，保留开关和数据）。 */
    @Synchronized
    fun install(source: String): PluginManifest {
        val manifest = Plugins.parse(source)
        dir.mkdirs()
        write(file(manifest.id), source)
        state.value = load()
        return manifest
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        val offByDefault = id in Builtins.DEFAULT_OFF
        val builtin = builtins.any { it.id == id }
        // 默认关的内置插件和外部插件一样按"开着的"记，其余内置插件按"关掉的"记，两个文件不会同时写同一个 id。
        val byEnabled = !builtin || offByDefault
        val ids = if (byEnabled) {
            state.value.filter { it.enabled && (!it.manifest.builtin || it.manifest.id in Builtins.DEFAULT_OFF) }.map { it.manifest.id }.toMutableSet().apply { if (enabled) add(id) else remove(id) }
        } else {
            state.value.filter { it.manifest.builtin && !it.enabled && it.manifest.id !in Builtins.DEFAULT_OFF }.map { it.manifest.id }.toMutableSet().apply { if (enabled) remove(id) else add(id) }
        }
        dir.mkdirs()
        write(File(dir, if (byEnabled) ENABLED else DISABLED), JsonArray(ids.sorted().map(::JsonPrimitive)).toString())
        state.value = load()
    }

    @Synchronized
    fun uninstall(id: String) {
        require(builtins.none { it.id == id }) { "内置插件不能删除" }
        setEnabled(id, false)
        file(id).delete()
        storageFile(id).delete()
        state.value = load()
    }

    fun storage(id: String): String = storageFile(id).takeIf { it.exists() }?.readText() ?: "{}"

    @Synchronized
    fun saveStorage(id: String, json: String) {
        require(json.length <= MAX_STORAGE) { "插件数据超过 ${MAX_STORAGE / 1024}KB" }
        if (file(id).exists()) write(storageFile(id), json)
    }

    private fun load(): List<Installed> {
        val enabled = ids(ENABLED)
        val disabled = ids(DISABLED)
        return builtins.map { Installed(it, if (it.id in Builtins.DEFAULT_OFF) it.id in enabled else it.id !in disabled) } +
            dir.listFiles { file -> file.name.endsWith(".js") }.orEmpty().mapNotNull { file ->
                runCatching { Plugins.parse(file.readText()) }.getOrNull()?.takeIf { "${it.id}.js" == file.name }
            }.sortedBy { it.name }.map { Installed(it, it.id in enabled) }
    }

    private fun ids(name: String) = runCatching {
        (Json.parseToJsonElement(File(dir, name).readText()) as JsonArray).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
    }.getOrDefault(emptySet())

    private fun file(id: String) = File(dir, "$id.js")
    private fun storageFile(id: String) = File(dir, "$id.storage.json")

    private fun write(file: File, text: String) {
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
    }

    private companion object {
        const val ENABLED = "enabled.json"
        const val DISABLED = "disabled.json"
        const val MAX_STORAGE = 256 * 1024
    }
}
