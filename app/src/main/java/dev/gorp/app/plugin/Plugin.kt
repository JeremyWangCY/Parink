package dev.gorp.app.plugin

import dev.gorp.app.data.llm.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI

/** 插件能做的事，安装时列给玩家看。没声明的权限一律拒绝。 */
enum class Permission(val key: String, val label: String) {
    CHAT("chat", "读最近几楼的剧情和变量"),
    PROMPT("prompt", "往这一轮的提示词里加内容"),
    TOOLS("tools", "给构思和正文提供工具"),
    UI("ui", "在对话里显示面板"),
    STORAGE("storage", "保存自己的数据"),
    SEND("send", "填写或发送消息"),
    NET("net", "访问指定网站"),
    MODEL("model", "调用你配置的模型（消耗额度）"),
    ;

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
    }
}

/**
 * 插件清单，写在插件文件开头的 `/*@gorp { ... } */` 里。
 * [hooks] 是要订阅的轮次事件（prompt：正文之前；reply：一轮结束之后），[hosts] 是 net 权限能访问的域名，`*.example.com` 匹配子域。
 */
data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val permissions: Set<Permission>,
    val hooks: Set<String>,
    val hosts: List<String>,
    val tools: List<ToolSpec>,
    /** 内置插件（[BuiltinPlugin]）：不能删，不走 JS 沙箱。 */
    val builtin: Boolean = false,
) {
    fun allows(permission: Permission) = permission in permissions
}

/** 面板的声明式界面：插件返回 JSON，原生界面照着画。按钮点了把各输入框的值一起交回插件。 */
sealed interface PanelNode {
    data class Text(val text: String, val style: String) : PanelNode
    data class Button(val id: String, val label: String) : PanelNode
    data class Input(val id: String, val label: String, val value: String, val lines: Int) : PanelNode
    data class Toggle(val id: String, val label: String, val value: Boolean) : PanelNode
    data class Select(val id: String, val label: String, val options: List<String>, val value: String) : PanelNode
    data class Row(val children: List<PanelNode>) : PanelNode
    data class Column(val children: List<PanelNode>) : PanelNode
    data object Divider : PanelNode
}

/** 插件对宿主的请求效果：弹提示、填输入框、直接发送。 */
sealed interface PluginEffect {
    data class Toast(val text: String) : PluginEffect
    data class Input(val text: String) : PluginEffect
    data class Send(val text: String) : PluginEffect
}

object Plugins {
    val HOOKS = setOf("prompt", "reply")

    private val HEADER = Regex("""^\s*/\*@gorp\s*([\s\S]*?)\*/""")
    private val ID = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
    private val TOOL_NAME = Regex("^[A-Za-z][A-Za-z0-9_]{0,39}$")
    private val HOST = Regex("""^(\*\.)?[a-z0-9-]+(\.[a-z0-9-]+)*$""")
    const val MAX_SOURCE = 1 shl 20

    /** 内置工具的名字，插件不能占用。 */
    val RESERVED_TOOLS = setOf("worldbook_list", "worldbook_grep", "worldbook_read", "read_variables", "read_table", "recall_history", "web_search", "fetch_url", "read_skill")

    /** 读插件文件开头的清单；不合规就抛出说明原因的 IllegalArgumentException。 */
    fun parse(source: String): PluginManifest {
        require(source.length <= MAX_SOURCE) { "插件太大（上限 1MB）" }
        val header = HEADER.find(source)?.groupValues?.get(1) ?: throw IllegalArgumentException("文件开头没有 /*@gorp { ... } */ 清单，不是 GoRP 插件")
        val json = runCatching { Json.parseToJsonElement(header) as JsonObject }.getOrElse { throw IllegalArgumentException("清单不是合法的 JSON 对象") }
        fun string(key: String) = (json[key] as? JsonPrimitive)?.contentOrNull?.trim()
        fun strings(key: String) = (json[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
        val id = string("id").orEmpty()
        require(ID.matches(id)) { "id 只能用小写字母、数字、- 和 _，最长 32 个字符" }
        require(id !in Builtins.IDS) { "id「$id」是内置插件的" }
        val name = string("name")?.take(40)?.ifBlank { null } ?: throw IllegalArgumentException("缺 name")
        val permissions = strings("permissions").map { Permission.of(it) ?: throw IllegalArgumentException("不认识的权限：$it") }.toSet()
        val hooks = strings("hooks").toSet()
        hooks.firstOrNull { it !in HOOKS }?.let { throw IllegalArgumentException("不认识的钩子：$it（只有 prompt、reply）") }
        if ("prompt" in hooks) require(Permission.PROMPT in permissions) { "prompt 钩子要声明 prompt 权限" }
        val hosts = strings("hosts").map { it.lowercase() }
        hosts.firstOrNull { !HOST.matches(it) }?.let { throw IllegalArgumentException("hosts 里的「$it」不是域名") }
        if (hosts.isNotEmpty()) require(Permission.NET in permissions) { "列了 hosts 要声明 net 权限" }
        if (Permission.NET in permissions) require(hosts.isNotEmpty()) { "net 权限要在 hosts 里列出能访问的域名" }
        val tools = (json["tools"] as? JsonArray).orEmpty().map { item ->
            val tool = item as? JsonObject ?: throw IllegalArgumentException("tools 里每项要是对象")
            val toolName = (tool["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            require(TOOL_NAME.matches(toolName)) { "工具名「$toolName」只能用字母、数字和 _，字母开头" }
            require(toolName !in RESERVED_TOOLS) { "工具名「$toolName」和内置工具重名" }
            val description = (tool["description"] as? JsonPrimitive)?.contentOrNull?.take(1000).orEmpty()
            require(description.isNotBlank()) { "工具「$toolName」缺 description" }
            val parameters = tool["parameters"] as? JsonObject ?: JsonObject(mapOf("type" to JsonPrimitive("object"), "properties" to JsonObject(emptyMap())))
            ToolSpec(toolName, description, parameters)
        }
        if (tools.isNotEmpty()) require(Permission.TOOLS in permissions) { "提供工具要声明 tools 权限" }
        require(tools.map { it.name }.toSet().size == tools.size) { "工具名重复" }
        return PluginManifest(id, name, string("version")?.take(20) ?: "0", string("description")?.take(300).orEmpty(), permissions, hooks, hosts, tools)
    }

    /** 插件能不能访问这个网址：必须 https（本机调试可以 http），域名在清单的 hosts 里。 */
    fun hostAllowed(manifest: PluginManifest, url: String): Boolean {
        if (Permission.NET !in manifest.permissions) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        val loopback = host == "localhost" || host == "127.0.0.1"
        if (uri.scheme != "https" && !(uri.scheme == "http" && loopback)) return false
        return manifest.hosts.any { pattern ->
            if (pattern.startsWith("*.")) host.endsWith(pattern.substring(1)) else host == pattern
        }
    }

    /** 插件返回的面板；认不出的节点跳过，层数和数量有上限。 */
    fun panel(element: JsonElement?): List<PanelNode> {
        var budget = MAX_NODES
        fun node(element: JsonElement, depth: Int): PanelNode? {
            if (budget-- <= 0 || depth > MAX_DEPTH) return null
            val item = element as? JsonObject ?: return (element as? JsonPrimitive)?.contentOrNull?.let { PanelNode.Text(it, "body") }
            fun s(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull
            fun children() = (item["children"] as? JsonArray).orEmpty().mapNotNull { node(it, depth + 1) }
            return when (s("type")) {
                "text" -> PanelNode.Text(s("text").orEmpty().take(TEXT_LIMIT), s("style") ?: "body")
                "button" -> s("id")?.let { PanelNode.Button(it, s("label") ?: it) }
                "input" -> s("id")?.let { PanelNode.Input(it, s("label").orEmpty(), s("value").orEmpty(), ((item["lines"] as? JsonPrimitive)?.intOrNull ?: 1).coerceIn(1, 8)) }
                "toggle" -> s("id")?.let { PanelNode.Toggle(it, s("label").orEmpty(), (item["value"] as? JsonPrimitive)?.booleanOrNull ?: false) }
                "select" -> s("id")?.let { id ->
                    val options = (item["options"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    PanelNode.Select(id, s("label").orEmpty(), options, s("value") ?: options.firstOrNull().orEmpty())
                }
                "row" -> PanelNode.Row(children())
                "column" -> PanelNode.Column(children())
                "divider" -> PanelNode.Divider
                else -> null
            }
        }
        return when (element) {
            is JsonArray -> element.mapNotNull { node(it, 0) }
            null -> emptyList()
            else -> listOfNotNull(node(element, 0))
        }
    }

    fun effects(element: JsonElement?): List<PluginEffect> = (element as? JsonArray).orEmpty().mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val text = (obj["text"] as? JsonPrimitive)?.contentOrNull?.take(TEXT_LIMIT) ?: return@mapNotNull null
        when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
            "toast" -> PluginEffect.Toast(text)
            "input" -> PluginEffect.Input(text)
            "send" -> PluginEffect.Send(text)
            else -> null
        }
    }

    private const val MAX_NODES = 200
    private const val MAX_DEPTH = 6
    private const val TEXT_LIMIT = 4000
}
