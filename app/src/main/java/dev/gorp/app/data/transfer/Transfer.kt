package dev.gorp.app.data.transfer

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 可勾选的导出 / 导入：一个 zip，`gorp-export.json` 是清单（版本、App 版本、各类别的条目列表和文件校验和），
 * 各类别的内容分文件放：`files/…`（App 私有目录里的文件）、`shared_prefs/…`（设置）、`db/<表>.jsonl`（数据库行）、
 * `api/services.json`（API 配置，不含 Key）、`settings/player.json`（玩家资料）、`keys.enc`（密码加密的 Key，可选）。
 *
 * 勾选分两层：类别（[Category]）下面是条目（[Item]）——一张卡、一局对话、一条世界书、一个模型……
 * 类别勾选 = 选中其下全部条目，部分选中是半选。清单里记下每个条目的名称、id、大小和它对应的文件，导入页据此逐项展示。
 * 没有条目列表的老导出（第一版清单）按「整个类别」导入。
 *
 * 整库备份（[dev.gorp.app.data.Backup]，`gorp-backup.json`）是另一种文件，老备份照旧只能整体恢复；
 * 这里遇到它抛 [LegacyBackupException]，界面据此转去走整库恢复。
 */
enum class Category(val id: String, val label: String, val hint: String, val defaultOn: Boolean) {
    SETTINGS("settings", "应用设置", "外观、阅读、插件开关、玩家资料", true),
    CARDS("cards", "角色卡", "卡本身、卡设置（含各阶段条目开关）、初始化结果", true),
    CHATS("chats", "对话楼层文本", "每局的楼层、多版本回复、对话世界书、分支", true),
    DATA("data", "变量、表格、记忆与纪要", "每局的变量、记录表、记忆、纪要、工作台", true),
    TEXTS("texts", "世界书、预设、Skill、剧本", "世界书、提示词预设、记录表模板、Skill、剧本", true),
    IMAGE_STYLES("image-styles", "插图预设与绘画设置", "绘画预设、默认生图模型、参考图库", true),
    IMAGE_FILES("image-files", "插图图片文件与历史版本", "图片可能很大，默认不选", false),
    API("api", "API 配置", "服务商、模型、地址、参数、默认模型选择（Key 另外勾）", true),
}

/** 一个类别由哪几块东西组成。这张表是「覆盖盘点」的登记处（[TransferCoverageTest] 对着源码核对），条目的具体划分在 [Catalog]。 */
sealed interface Part {
    /** `files/` 下的文件或目录；[named] 为 true 是按名字存放的资源，「保留两份」时可以改名另存。 */
    data class Files(val root: String, val named: Boolean = false) : Part

    /** `shared_prefs/` 下的设置文件。 */
    data class Prefs(val name: String) : Part

    /** 数据库一张表。 */
    data class Rows(val table: String) : Part

    /** API 配置：服务、模型、默认模型选择（走 [ApiPort]，不碰设置文件，免得覆盖本机的 Key 密文）。 */
    object Api : Part

    /** 玩家资料：{{user}} 的名字和人设（也走 [ApiPort]，它们和服务列表存在同一个设置文件里）。 */
    object Player : Part
}

/** 导出、导入要读写的几个位置。测试里换成临时目录。 */
data class Layout(val files: File, val prefs: File, val cache: File)

/** 冲突策略：同名（同 id）的东西怎么处理。 */
enum class ConflictPolicy(val label: String) { OVERWRITE("覆盖同名"), SKIP("跳过同名"), KEEP_BOTH("保留两份") }

/** 数据库读写的抽象：Android 上用 Room 的库实现，测试里用内存实现。 */
interface DbPort {
    /** （行数, 估算字节数）。 */
    fun stats(table: String): Pair<Int, Long>

    /** 每局对话的楼层文字大小（字节估算），给条目大小用。 */
    fun chatBytes(): Map<String, Long>

    fun rows(table: String): Sequence<JsonObject>

    /** 这张表现有的主键（卡、对话）。 */
    fun ids(table: String): Set<String>

    /** 在一个事务里做完：抛异常就全部不算。 */
    fun <T> transaction(block: () -> T): T

    /** 按主键插入或替换；messages 的行不带 id（自增）。 */
    fun upsert(table: String, row: JsonObject)

    fun deleteMessages(chatId: String)
}

/** API 配置的读写：Android 上由 ModelSettings 实现。 */
interface ApiPort {
    /** 服务列表（地址、模型、参数……）加默认模型选择的 JSON，不含任何 Key。 */
    fun exportJson(): String

    /** 玩家名字和人设的 JSON。 */
    fun profileJson(): String

    /** 按 [policy] 合并玩家资料：覆盖直接换；跳过 / 保留两份只给本机还空着的项补上。 */
    fun importProfile(json: String, policy: ConflictPolicy)

    /** 本机有没有填过玩家名字或人设。 */
    fun hasProfile(): Boolean

    /** 只读 [serviceIds] 这几个服务的明文 Key（服务 id → Key），只在用户勾了「包含 API Key」时读，直接进加密载荷；没勾的服务的 Key 一个都不读。 */
    fun keys(serviceIds: Set<String>): Map<String, String>

    /**
     * 按 [policy] 合并进现有服务，逐个服务的处理方式见 [Transfer.serviceAction]（本机没有就新增；同 id 按策略覆盖、跳过或另存一份）。
     * [keys] 里的 Key 设给对应服务；**空 Key 永远不覆盖本机已有的 Key**。返回每个服务实际怎么处理的、哪些没有 Key。
     */
    fun import(json: String, policy: ConflictPolicy, keys: Map<String, String>): ApiResult

    /** 本机现有的服务 id，预览按它判断哪些是新增、哪些同 id。 */
    fun localIds(): Set<String>

    fun count(): Int
}

/** 一个服务实际的导入结果：[models] 是它带来的模型名，[missingKey] 为 true 是导入后这个服务没有 Key（需要手动填）。 */
data class ApiServiceResult(val id: String, val name: String, val action: Action, val models: List<String>, val missingKey: Boolean)

data class ApiResult(val services: List<ApiServiceResult> = emptyList()) {
    /** 没有 Key 的模型名（服务下的模型），结果页说「X 个模型没有 Key，需要手动填写」。 */
    val missingKeyModels: List<String> get() = services.filter { it.missingKey }.flatMap { it.models.ifEmpty { listOf(it.name) } }
    fun count(vararg actions: Action) = services.count { it.action in actions }
}

/** 一个条目：导出页和导入页里「一行」。[files] 是 `files/` 下的路径（文件或目录），[prefs] 是设置文件名。 */
data class Item(
    val id: String,
    val label: String,
    val group: String = "",
    val bytes: Long = 0,
    val files: List<String> = emptyList(),
    val prefs: List<String> = emptyList(),
    val cardId: String? = null,
    val chatId: String? = null,
    /** API 条目：`服务 id|模型 id`（模型 id 为空是没有模型的服务）。 */
    val api: String? = null,
    val player: Boolean = false,
)

/** 勾选结果：类别 → 选中的条目 id。类别下一个都没选就是没选这个类别。 */
data class Selection(val items: Map<Category, Set<String>>) {
    val categories: Set<Category> get() = items.filterValues { it.isNotEmpty() }.keys

    /** [category] 是全选、半选还是没选，给界面画复选框。 */
    fun state(category: Category, total: Int): Tri = when {
        (items[category]?.size ?: 0) == 0 -> Tri.NONE
        (items[category]?.size ?: 0) >= total -> Tri.ALL
        else -> Tri.SOME
    }

    companion object {
        /** 把 [categories]（默认全部）下的所有条目都选上。 */
        fun all(catalog: Map<Category, List<Item>>, categories: Set<Category> = catalog.keys): Selection =
            Selection(categories.associateWith { c -> catalog[c].orEmpty().map { it.id }.toSet() })

        /** 导入用：文件里有的类别下全部条目。 */
        fun whole(opened: Opened, categories: Set<Category>): Selection =
            Selection(categories.filter { it in opened.categories }.associateWith { c -> opened.items(c).map { it.id }.toSet() })
    }
}

enum class Tri { NONE, SOME, ALL }

@Serializable
data class FileEntry(val path: String, val sha256: String, val bytes: Long)

/** 清单里的条目：名称、id、大小和它对应的 zip 文件，导入页据此逐项展示。不含任何 Key 或密文。 */
@Serializable
data class ItemEntry(
    val id: String,
    val label: String,
    val group: String = "",
    val bytes: Long = 0,
    val files: List<String> = emptyList(),
    val cardId: String? = null,
    val chatId: String? = null,
    val api: String? = null,
    val player: Boolean = false,
)

@Serializable
data class CategoryEntry(val count: Int, val bytes: Long, val files: List<FileEntry>, val items: List<ItemEntry> = emptyList())

@Serializable
data class KeysEntry(val present: Boolean = false, val kdf: String = "", val iterations: Int = 0)

@Serializable
data class Manifest(
    val format: String = Transfer.FORMAT,
    val version: Int = Transfer.VERSION,
    val appVersion: String = "",
    val dbVersion: Int = 0,
    val createdAt: Long = 0,
    val categories: Map<String, CategoryEntry> = emptyMap(),
    val keys: KeysEntry = KeysEntry(),
)

data class Estimate(val count: Int, val bytes: Long)

/** 老的整库备份文件：交给 Backup.restore。 */
class LegacyBackupException : IOException("这是整库备份文件，只能整体恢复")

object Transfer {
    const val FORMAT = "gorp-selective"
    const val VERSION = 1
    const val MANIFEST = "gorp-export.json"
    const val LEGACY_MARKER = "gorp-backup.json"
    const val KEYS_FILE = "keys.enc"
    const val API_FILE = "api/services.json"
    const val PLAYER_FILE = "settings/player.json"

    /** 老导出（清单里没有条目列表）里代表「整个类别」的那一个伪条目。 */
    const val WHOLE = "*"

    /** 本机自己的东西，哪个类别都不带：崩溃记录（files/crash）、没发出去的输入草稿（drafts.xml）。 */
    val EXCLUDED_FILES = setOf("crash")
    val EXCLUDED_PREFS = setOf("drafts")

    /** 设置文件里不直接拷、走 [ApiPort] 的：model.xml（服务列表带 Keystore 密文，名字人设默认模型也在里面）。 */
    val PREFS_VIA_PORT = setOf("model")

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 每个类别包含哪些东西（覆盖盘点的登记表）。 */
    val PARTS: Map<Category, List<Part>> = mapOf(
        Category.SETTINGS to listOf(Part.Prefs("ui.xml"), Part.Files("plugins"), Part.Player),
        Category.CARDS to listOf(Part.Files("cards"), Part.Files("setups"), Part.Files("profiles"), Part.Rows("cards")),
        Category.CHATS to listOf(Part.Rows("chats"), Part.Rows("messages"), Part.Files("chats"), Part.Files("branches.json")),
        Category.DATA to listOf(Part.Files("memory"), Part.Files("variables"), Part.Files("notes"), Part.Files("workbench")),
        Category.TEXTS to listOf(
            Part.Files("worldbooks", named = true), Part.Files("skills", named = true), Part.Files("scripts", named = true),
            Part.Files("presets", named = true), Part.Files("sheets", named = true),
            Part.Prefs("preset.xml"), Part.Prefs("sheets.xml"),
        ),
        // 绘画预设按 id 引用参考图库里的参考图（旧数据按 refs/ 下的路径），所以参考图跟预设走，不跟默认不选的图片文件走。
        Category.IMAGE_STYLES to listOf(Part.Prefs("image_styles.xml"), Part.Prefs("image.xml"), Part.Files("image-refs"), Part.Files("refs")),
        Category.IMAGE_FILES to listOf(Part.Files("illustrations")),
        Category.API to listOf(Part.Api),
    )

    private val SECRET = Regex("(&quot;apiKey&quot;:&quot;)[^&]*(&quot;)")

    /** 设置文件里残留的 Key 密文一律清空（image.xml 里可能有）。 */
    fun stripKeys(text: String): String = text.replace(SECRET, "$1$2")

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun category(id: String): Category? = Category.entries.firstOrNull { it.id == id }

    /** 导入时一个东西怎么处理：本机没有就新增；有的按策略覆盖、跳过，按名字存放的资源「保留两份」可以另存。 */
    fun decide(exists: Boolean, policy: ConflictPolicy, named: Boolean): Action = when {
        !exists -> Action.ADD
        policy == ConflictPolicy.OVERWRITE -> Action.OVERWRITE
        policy == ConflictPolicy.KEEP_BOTH && named -> Action.KEEP_BOTH
        else -> Action.SKIP
    }

    /** 一个服务的处理方式：预览和 [ApiPort.import] 都用这一个函数，数字才对得上。服务可以另存（换新 id 存一份「(导入)」）。 */
    fun serviceAction(existsLocally: Boolean, policy: ConflictPolicy): Action = decide(existsLocally, policy, named = true)

    /** 服务列表 JSON 里每个服务的（id, 显示名, 模型名）。 */
    fun serviceList(text: String): List<Triple<String, String, List<String>>> {
        val services = servicesOf(runCatching { json.parseToJsonElement(text) }.getOrNull()).orEmpty()
        return services.mapNotNull { element ->
            val service = element as? JsonObject ?: return@mapNotNull null
            val sid = (service["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val name = (service["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: (service["vendor"] as? JsonPrimitive)?.contentOrNull.orEmpty().ifBlank { sid.take(8) }
            val models = (service["models"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("model") as? JsonPrimitive)?.contentOrNull }
            Triple(sid, name, models)
        }
    }

    /** 某个路径是否 files/ 下按名字存放的资源（保留两份时可以改名另存）。 */
    fun named(path: String): Boolean {
        val root = path.removePrefix("files/").substringBefore('/')
        return PARTS.values.flatten().filterIsInstance<Part.Files>().any { it.root.substringBefore('/') == root && it.named }
    }

    /** 服务列表 JSON（数组，或 `{services, defaults}`）里取出服务数组。 */
    private fun servicesOf(root: JsonElement?): JsonArray? = (root as? JsonArray) ?: ((root as? JsonObject)?.get("services") as? JsonArray)

    /**
     * 只留 [refs]（`服务 id|模型 id`）选中的服务和模型：服务下没被选中的模型去掉，整个服务都没选的去掉；
     * 默认模型选择原样保留（导入时只在引用的模型存在才用）。
     */
    fun filterApi(text: String, refs: Set<String>): String {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return text
        val services = servicesOf(root) ?: return text
        val kept = services.mapNotNull { element ->
            val service = element as? JsonObject ?: return@mapNotNull null
            val sid = (service["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val models = refs.filter { it.substringBefore('|') == sid }.map { it.substringAfter('|', "") }
            if (models.isEmpty()) return@mapNotNull null
            val all = (service["models"] as? JsonArray).orEmpty()
            if (all.isEmpty()) service
            else JsonObject(service + ("models" to JsonArray(all.filter { m -> ((m as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull in models })))
        }
        val array = JsonArray(kept)
        return if (root is JsonObject) JsonObject(root + ("services" to array)).toString() else array.toString()
    }

    /** API 的条目：每个模型一条（按服务分组）；没有模型的服务单独一条。 */
    fun apiItems(text: String): List<Item> {
        val services = servicesOf(runCatching { json.parseToJsonElement(text) }.getOrNull()).orEmpty()
        return services.flatMap { element ->
            val service = element as? JsonObject ?: return@flatMap emptyList()
            val sid = (service["id"] as? JsonPrimitive)?.contentOrNull ?: return@flatMap emptyList()
            val name = (service["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: (service["vendor"] as? JsonPrimitive)?.contentOrNull.orEmpty().ifBlank { sid.take(8) }
            val models = (service["models"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            if (models.isEmpty()) listOf(Item("api:$sid|", name, group = name, bytes = 512, api = "$sid|"))
            else models.mapNotNull { model ->
                val mid = (model["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val label = (model["model"] as? JsonPrimitive)?.contentOrNull ?: mid
                Item("api:$sid|$mid", label, group = name, bytes = 512, api = "$sid|$mid")
            }
        }
    }
}

/** 按类别、按条目列出能导出的东西。 */
object Catalog {
    fun build(layout: Layout, db: DbPort, api: ApiPort? = null): Map<Category, List<Item>> {
        val cards = db.rows("cards").toList()
        val chats = db.rows("chats").toList()
        fun text(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val cardName = cards.associate { text(it, "id") to text(it, "name").ifBlank { text(it, "id").take(8) } }
        val chatBytes = db.chatBytes()
        fun path(rel: String) = File(layout.files, rel)
        fun exists(rel: String) = path(rel).exists()
        fun size(rel: String): Long = path(rel).let { f -> if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        fun rel(file: File) = file.relativeTo(layout.files).invariantSeparatorsPath
        fun filesUnder(root: String): List<String> = path(root).let { f -> if (f.isFile) listOf(root) else f.walkTopDown().filter { it.isFile }.map(::rel).sorted().toList() }
        fun chatLabel(row: JsonObject) = text(row, "title").ifBlank { text(row, "id").take(8) }
        val chatIds = chats.map { text(it, "id") }.toSet()
        val cardIds = cardName.keys

        val settings = listOfNotNull(
            Item("set:ui", "外观、阅读等界面设置", bytes = File(layout.prefs, "ui.xml").length(), prefs = listOf("ui.xml")).takeIf { File(layout.prefs, "ui.xml").isFile },
            Item("set:plugins", "插件及其开关", bytes = size("plugins"), files = listOf("plugins")).takeIf { exists("plugins") },
            Item("set:player", "玩家名字与人设", bytes = 200, player = true),
        )

        val cardItems = cards.map { row ->
            val id = text(row, "id")
            val files = listOf("cards/$id", "setups/$id.json", "profiles/$id.json").filter(::exists)
            Item("card:$id", cardName.getValue(id), bytes = files.sumOf(::size) + 400, files = files, cardId = id)
        }.sortedBy { it.label }
        // 目录里有、数据库里没有的卡文件（半路退出留下的）：不丢，归到「其他」。
        val strayCards = listOf("cards", "setups", "profiles").flatMap { root ->
            path(root).listFiles().orEmpty().filter { it.nameWithoutExtension !in cardIds }.map { rel(it) }
        }
        val cardsAll = cardItems + listOfNotNull(Item("card:other", "其他卡文件", bytes = strayCards.sumOf(::size), files = strayCards).takeIf { strayCards.isNotEmpty() })

        val chatItems = chats.map { row ->
            val id = text(row, "id")
            val files = listOf("chats/$id").filter(::exists)
            Item("chat:$id", chatLabel(row), group = cardName[text(row, "cardId")].orEmpty(), bytes = (chatBytes[id] ?: 0L) + files.sumOf(::size), files = files, chatId = id)
        }.sortedWith(compareBy({ it.group }, { it.label }))
        val strayChats = path("chats").listFiles().orEmpty().filter { it.name !in chatIds }.map { rel(it) }
        val chatsAll = chatItems +
            listOfNotNull(Item("chat:branches", "分支关系", bytes = size("branches.json"), files = listOf("branches.json")).takeIf { exists("branches.json") }) +
            listOfNotNull(Item("chat:other", "其他对话文件", bytes = strayChats.sumOf(::size), files = strayChats).takeIf { strayChats.isNotEmpty() })

        val perChat = chats.map { row ->
            val id = text(row, "id")
            val files = listOf("memory/$id.json", "notes/threads/$id.json", "notes/reviews/$id.json").filter(::exists)
            Item("data:$id", chatLabel(row), group = cardName[text(row, "cardId")].orEmpty(), bytes = files.sumOf(::size), files = files)
        }.filter { it.files.isNotEmpty() }.sortedWith(compareBy({ it.group }, { it.label }))
        val claimed = perChat.flatMap { it.files }.toSet()
        val globalFiles = (filesUnder("variables") + filesUnder("workbench") + filesUnder("memory") + filesUnder("notes")).filter { it !in claimed }
        val data = perChat + listOfNotNull(Item("data:global", "全局变量、工作台与其他笔记", bytes = globalFiles.sumOf(::size), files = globalFiles).takeIf { globalFiles.isNotEmpty() })

        val textRoots = listOf("worldbooks" to "世界书", "skills" to "Skill", "scripts" to "剧本", "presets" to "提示词预设", "sheets" to "记录表模板")
        val texts = textRoots.flatMap { (root, label) ->
            filesUnder(root).map { rel ->
                val sub = rel.removePrefix("$root/").substringBeforeLast('/', "")
                Item("file:$rel", File(rel).nameWithoutExtension, group = if (sub.isEmpty()) label else "$label · $sub", bytes = size(rel), files = listOf(rel))
            }
        } + listOfNotNull(
            Item("pref:preset", "预设选择与偏好", group = "设置文件", bytes = File(layout.prefs, "preset.xml").length(), prefs = listOf("preset.xml")).takeIf { File(layout.prefs, "preset.xml").isFile },
            Item("pref:sheets", "记录表选择与偏好", group = "设置文件", bytes = File(layout.prefs, "sheets.xml").length(), prefs = listOf("sheets.xml")).takeIf { File(layout.prefs, "sheets.xml").isFile },
        )

        val imageStyles = listOfNotNull(
            Item("img:styles", "绘画预设", bytes = File(layout.prefs, "image_styles.xml").length(), prefs = listOf("image_styles.xml")).takeIf { File(layout.prefs, "image_styles.xml").isFile },
            Item("img:defaults", "默认生图模型等", bytes = File(layout.prefs, "image.xml").length(), prefs = listOf("image.xml")).takeIf { File(layout.prefs, "image.xml").isFile },
            Item("img:refs", "参考图库", bytes = size("image-refs") + size("refs"), files = listOf("image-refs", "refs").filter(::exists)).takeIf { exists("image-refs") || exists("refs") },
        )

        val pictures = path("illustrations").listFiles().orEmpty().map { dir ->
            val chat = chats.firstOrNull { text(it, "id") == dir.name }
            Item(
                "pics:${dir.name}", chat?.let(::chatLabel) ?: dir.name,
                group = chat?.let { cardName[text(it, "cardId")] }.orEmpty().ifBlank { "已删除的对话" },
                bytes = size(rel(dir)), files = listOf(rel(dir)),
            )
        }.sortedWith(compareBy({ it.group }, { it.label }))

        val apiItems = api?.let { Transfer.apiItems(it.exportJson()) }.orEmpty().sortedWith(compareBy({ it.group }, { it.label }))

        return mapOf(
            Category.SETTINGS to settings, Category.CARDS to cardsAll, Category.CHATS to chatsAll, Category.DATA to data,
            Category.TEXTS to texts, Category.IMAGE_STYLES to imageStyles, Category.IMAGE_FILES to pictures, Category.API to apiItems,
        )
    }
}

/** 导出：估算、打包。 */
object SelectiveExport {
    /** 每类的条目数和估算字节数。 */
    fun estimate(layout: Layout, db: DbPort, api: ApiPort? = null): Map<Category, Estimate> =
        Catalog.build(layout, db, api).mapValues { (_, items) -> Estimate(items.size, items.sumOf { it.bytes }) }

    /** 把 [categories] 下所有条目都选上（不分条目的导出，测试和「全选」用）。 */
    fun everything(layout: Layout, db: DbPort, api: ApiPort?, categories: Set<Category>): Selection =
        Selection.all(Catalog.build(layout, db, api), categories)

    /**
     * 打包 [selection] 里选中的条目。[password] 非空时把选中的 API 条目所属服务的 Key 用它加密写进 `keys.enc`
     * （要求选了 API 条目；没选中的服务的 Key 一个都不读）。
     * [cancelled] 在每个文件之前问一次，返回 true 就抛 [CancellationException]（已写出去的部分由调用方丢弃）。
     */
    fun write(
        layout: Layout,
        db: DbPort,
        api: ApiPort?,
        selection: Selection,
        out: OutputStream,
        appVersion: String = "",
        dbVersion: Int = 0,
        password: CharArray? = null,
        now: Long = System.currentTimeMillis(),
        cancelled: () -> Boolean = { false },
        progress: (String) -> Unit = {},
    ): Manifest {
        val catalog = Catalog.build(layout, db, api)
        val chosen = Category.entries.associateWith { c -> catalog.getValue(c).filter { it.id in selection.items[c].orEmpty() } }.filterValues { it.isNotEmpty() }
        require(chosen.isNotEmpty()) { "没有选任何内容" }
        val apiRefs = chosen[Category.API].orEmpty().mapNotNull { it.api }.toSet()
        require(password == null || apiRefs.isNotEmpty()) { "包含 Key 要同时选中要导出的模型" }
        val categories = linkedMapOf<String, CategoryEntry>()
        var keys = KeysEntry()
        ZipOutputStream(out.buffered()).use { zip ->
            for ((category, items) in chosen) {
                progress(category.label)
                val files = mutableListOf<FileEntry>()
                val writer = Writer(zip, files, cancelled)
                val written = mutableSetOf<String>()
                val entries = mutableListOf<ItemEntry>()
                for (item in items) {
                    val before = files.size
                    item.files.forEach { writeFiles(writer, layout, it, written) }
                    item.prefs.forEach { name ->
                        File(layout.prefs, name).takeIf { it.isFile }?.let { file ->
                            writer.add("shared_prefs/$name") { it.write(Transfer.stripKeys(file.readText()).toByteArray()) }
                        }
                    }
                    entries += ItemEntry(item.id, item.label, item.group, item.bytes, files.subList(before, files.size).map { it.path }, item.cardId, item.chatId, item.api, item.player)
                }
                val cardIds = items.mapNotNull { it.cardId }.toSet()
                val chatIds = items.mapNotNull { it.chatId }.toSet()
                if (cardIds.isNotEmpty()) writer.add("db/cards.jsonl") { sink -> db.rows("cards").filter { rowText(it, "id") in cardIds }.forEach { sink.write((it.toString() + "\n").toByteArray()) } }
                if (chatIds.isNotEmpty()) {
                    writer.add("db/chats.jsonl") { sink -> db.rows("chats").filter { rowText(it, "id") in chatIds }.forEach { sink.write((it.toString() + "\n").toByteArray()) } }
                    writer.add("db/messages.jsonl") { sink -> db.rows("messages").filter { rowText(it, "chatId") in chatIds }.forEach { sink.write((it.toString() + "\n").toByteArray()) } }
                }
                if (category == Category.API && api != null) writer.add(Transfer.API_FILE) { it.write(Transfer.filterApi(api.exportJson(), apiRefs).toByteArray()) }
                if (items.any { it.player } && api != null) writer.add(Transfer.PLAYER_FILE) { it.write(api.profileJson().toByteArray()) }
                categories[category.id] = CategoryEntry(items.size, files.sumOf(FileEntry::bytes), files.toList(), entries)
            }
            if (password != null && api != null) {
                val ids = apiRefs.map { it.substringBefore('|') }.toSet()
                val payload = Transfer.json.encodeToString(
                    MapSerializer(String.serializer(), MapSerializer(String.serializer(), String.serializer())),
                    mapOf("services" to api.keys(ids)),
                )
                val blob = KeyVault.encrypt(payload.toByteArray(), password)
                zip.putNextEntry(ZipEntry(Transfer.KEYS_FILE))
                zip.write(blob)
                zip.closeEntry()
                val params = KeyVault.params(blob)
                keys = KeysEntry(true, params?.kdf.orEmpty(), params?.iterations ?: 0)
            }
            val manifest = Manifest(appVersion = appVersion, dbVersion = dbVersion, createdAt = now, categories = categories, keys = keys)
            zip.putNextEntry(ZipEntry(Transfer.MANIFEST))
            zip.write(Transfer.json.encodeToString(Manifest.serializer(), manifest).toByteArray())
            zip.closeEntry()
            return manifest
        }
    }

    private fun rowText(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun writeFiles(writer: Writer, layout: Layout, rootPath: String, written: MutableSet<String>) {
        val root = File(layout.files, rootPath)
        if (!root.exists()) return
        val list = if (root.isFile) listOf(root) else root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()
        list.forEach { file ->
            val rel = file.relativeTo(layout.files).invariantSeparatorsPath
            if (!written.add(rel)) return@forEach
            writer.add("files/$rel") { sink -> file.inputStream().use { it.copyTo(sink) } }
        }
    }

    /** 写一个 zip 条目并同时算 SHA-256。 */
    private class Writer(val zip: ZipOutputStream, val files: MutableList<FileEntry>, val cancelled: () -> Boolean) {
        fun add(name: String, body: (OutputStream) -> Unit) {
            if (cancelled()) throw CancellationException("已取消导出")
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            zip.putNextEntry(ZipEntry(name))
            val sink = object : OutputStream() {
                override fun write(b: Int) { digest.update(b.toByte()); bytes++; zip.write(b) }
                override fun write(b: ByteArray, off: Int, len: Int) { digest.update(b, off, len); bytes += len; zip.write(b, off, len) }
            }
            body(sink)
            zip.closeEntry()
            files += FileEntry(name, Transfer.hex(digest.digest()), bytes)
        }
    }
}

/** 解开并校验过的导出文件（在 cache 里）。 */
class Opened(val manifest: Manifest, val dir: File) {
    val categories: List<Category> get() = Category.entries.filter { it.id in manifest.categories }

    /** [category] 里的条目；老导出没有条目列表，就给一个代表整个类别的伪条目（[Transfer.WHOLE]）。 */
    fun items(category: Category): List<ItemEntry> {
        val entry = manifest.categories[category.id] ?: return emptyList()
        return entry.items.ifEmpty { listOf(ItemEntry(Transfer.WHOLE, category.label, bytes = entry.bytes)) }
    }

    fun file(path: String) = File(dir, path)
    fun discard() { dir.deleteRecursively() }
}

/** 一项操作的结果类别。 */
enum class Action { ADD, OVERWRITE, SKIP, KEEP_BOTH }

/** 预览：每个类别新增、覆盖、跳过各多少项（文件或数据库行）。 */
data class PlanLine(val category: Category, val add: Int, val saved: Int, val overwrite: Int, val skip: Int, val note: String = "") {
    /** 「新增 N · 另存 N · 覆盖 N · 跳过 N」，预览和结果页同一句话。 */
    val text: String get() = "新增 $add · 另存 $saved · 覆盖 $overwrite · 跳过 $skip"
}

data class Plan(val lines: List<PlanLine>) {
    val add get() = lines.sumOf { it.add }
    val saved get() = lines.sumOf { it.saved }
    val overwrite get() = lines.sumOf { it.overwrite }
    val skip get() = lines.sumOf { it.skip }
}

/** 导入完成后的结果摘要：每类实际新增、另存、覆盖、跳过各多少；API 类按服务统计，并列出没有 Key 的模型。 */
data class ImportReport(val lines: List<PlanLine>, val api: ApiResult? = null) {
    val missingKeyModels: List<String> get() = api?.missingKeyModels.orEmpty()
}

/** 导入：打开校验、预览、执行（失败回滚）。 */
object SelectiveImport {
    /**
     * 解到 cache/transfer-import 并校验：路径不许跑出目录；清单必须读得出、版本不能更高；清单列的每个文件都要在、校验和要对。
     * 老整库备份抛 [LegacyBackupException]。不合格就删掉解出来的东西并抛 [IOException]（消息是给人看的）。
     */
    fun open(input: InputStream, cache: File): Opened {
        val staging = File(cache, "transfer-import").apply { deleteRecursively(); mkdirs() }
        try {
            val root = staging.canonicalPath + File.separator
            ZipInputStream(input.buffered()).use { zip ->
                try {
                    generateSequence { zip.nextEntry }.forEach { entry ->
                        val target = File(staging, entry.name)
                        if (!target.canonicalPath.startsWith(root)) throw IOException("导出文件不对：里面有跑出目录的路径")
                        if (entry.isDirectory) target.mkdirs() else { target.parentFile?.mkdirs(); target.outputStream().use { zip.copyTo(it) } }
                    }
                } catch (e: ZipException) {
                    throw IOException(if (e.message?.contains("zip entry path") == true) "导出文件不对：里面有跑出目录的路径" else "导出文件坏了，重新导出一份再试")
                } catch (e: EOFException) {
                    throw IOException("导出文件不完整（可能没传完），重新导出一份再试")
                }
            }
            val manifestFile = File(staging, Transfer.MANIFEST)
            if (!manifestFile.exists()) {
                if (File(staging, Transfer.LEGACY_MARKER).exists()) throw LegacyBackupException()
                throw IOException("不是 GoRP 的导出文件")
            }
            val manifest = runCatching { Transfer.json.decodeFromString(Manifest.serializer(), manifestFile.readText()) }
                .getOrElse { throw IOException("导出文件的清单读不出来，文件可能坏了") }
            if (manifest.format != Transfer.FORMAT) throw IOException("不是 GoRP 的导出文件")
            if (manifest.version > Transfer.VERSION) {
                throw IOException("这份文件来自更新版本的 GoRP（格式第 ${manifest.version} 版，本机只认第 ${Transfer.VERSION} 版），请先升级 App 再导入")
            }
            manifest.categories.values.flatMap { it.files }.forEach { entry ->
                val file = File(staging, entry.path)
                if (!file.canonicalPath.startsWith(root) || !file.isFile) throw IOException("导出文件缺少「${entry.path}」，文件可能不完整")
                if (Transfer.hex(sha256(file)) != entry.sha256) throw IOException("「${entry.path}」校验失败，文件已损坏，重新导出一份再试")
            }
            return Opened(manifest, staging)
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest()
    }

    /** 解开 `keys.enc`：密码不对抛 [WrongPasswordException]。 */
    fun keys(opened: Opened, password: CharArray): Map<String, String> {
        val file = opened.file(Transfer.KEYS_FILE)
        if (!file.isFile) throw IOException("这份文件里没有 Key 数据")
        val plain = KeyVault.decrypt(file.readBytes(), password)
        val map = runCatching {
            Transfer.json.decodeFromString(MapSerializer(String.serializer(), MapSerializer(String.serializer(), String.serializer())), String(plain))
        }.getOrElse { throw IOException("Key 文件内容读不出来") }
        return map["services"].orEmpty()
    }

    /** 一项具体操作：复制一个文件，或写一行数据库。 */
    private sealed interface Op {
        val category: Category
        val action: Action

        class Copy(override val category: Category, override val action: Action, val from: File, val to: File) : Op
        class Row(override val category: Category, override val action: Action, val table: String, val row: JsonObject, val chatId: String? = null) : Op
        /** 一个服务的处理（只用来数预览和结果，真正的导入是下面的 [ApiRun] 一次做完）。 */
        class ApiService(override val category: Category, override val action: Action, val id: String, val name: String, val models: List<String>) : Op
        class ApiRun(override val category: Category, override val action: Action, val json: String) : Op
        class ProfileOp(override val category: Category, override val action: Action) : Op
    }

    private fun decide(exists: Boolean, policy: ConflictPolicy, named: Boolean) = Transfer.decide(exists, policy, named)

    /** 一个类别里选中了什么：[all] 为 true 是整类（老导出，或选了伪条目）。 */
    private class Chosen(val all: Boolean, val paths: Set<String>, val cardIds: Set<String>, val chatIds: Set<String>, val apiRefs: Set<String>, val player: Boolean)

    private fun chosen(opened: Opened, category: Category, ids: Set<String>): Chosen {
        val entry = opened.manifest.categories.getValue(category.id)
        if (entry.items.isEmpty() || Transfer.WHOLE in ids) return Chosen(true, emptySet(), emptySet(), emptySet(), emptySet(), true)
        val picked = entry.items.filter { it.id in ids }
        return Chosen(
            false, picked.flatMap { it.files }.toSet(), picked.mapNotNull { it.cardId }.toSet(), picked.mapNotNull { it.chatId }.toSet(),
            picked.mapNotNull { it.api }.toSet(), picked.any { it.player },
        )
    }

    private fun operations(opened: Opened, selection: Selection, policy: ConflictPolicy, layout: Layout, db: DbPort, api: ApiPort?): List<Op> {
        val ops = mutableListOf<Op>()
        for (category in opened.categories.filter { it in selection.categories }) {
            val pick = chosen(opened, category, selection.items.getValue(category))
            val entry = opened.manifest.categories.getValue(category.id)
            for (file in entry.files) {
                val path = file.path
                when {
                    path.startsWith("files/") -> if (pick.all || path in pick.paths) {
                        val dest = File(layout.files, path.removePrefix("files/"))
                        val action = decide(dest.exists(), policy, Transfer.named(path))
                        ops += Op.Copy(category, action, opened.file(path), if (action == Action.KEEP_BOTH) copyName(dest) else dest)
                    }
                    path.startsWith("shared_prefs/") -> if (pick.all || path in pick.paths) {
                        val dest = File(layout.prefs, path.removePrefix("shared_prefs/"))
                        ops += Op.Copy(category, decide(dest.exists(), policy, false), opened.file(path), dest)
                    }
                    path == "db/cards.jsonl" -> ops += rowOps(opened, category, "cards", policy, db, ops, pick)
                    path == "db/chats.jsonl" -> ops += rowOps(opened, category, "chats", policy, db, ops, pick)
                    path == "db/messages.jsonl" -> ops += rowOps(opened, category, "messages", policy, db, ops, pick)
                    path == Transfer.PLAYER_FILE -> if (pick.all || pick.player) {
                        if (api != null) ops += Op.ProfileOp(category, if (!api.hasProfile()) Action.ADD else if (policy == ConflictPolicy.OVERWRITE) Action.OVERWRITE else Action.SKIP)
                    }
                    path == Transfer.API_FILE -> if (api != null && (pick.all || pick.apiRefs.isNotEmpty())) {
                        val text = opened.file(path).readText()
                        val json = if (pick.all) text else Transfer.filterApi(text, pick.apiRefs)
                        val local = api.localIds()
                        val services = Transfer.serviceList(json).map { (id, name, models) -> Op.ApiService(category, Transfer.serviceAction(id in local, policy), id, name, models) }
                        ops += services
                        // 只有有事可做才跑一次导入（全是「跳过」且没有 Key 要补就不用）。
                        ops += Op.ApiRun(category, if (services.all { it.action == Action.SKIP }) Action.SKIP else Action.ADD, json)
                    }
                }
            }
        }
        return ops
    }

    private fun rowOps(opened: Opened, category: Category, table: String, policy: ConflictPolicy, db: DbPort, already: List<Op>, pick: Chosen): List<Op> {
        val rows = opened.file("db/$table.jsonl").readLines().filter { it.isNotBlank() }.map { Transfer.json.parseToJsonElement(it) as JsonObject }
        fun text(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.content
        return when (table) {
            "cards" -> {
                val local = db.ids("cards")
                // 卡和对话按 id 认：同 id 的只有「覆盖」才动，「保留两份」对它们等同跳过（id 连着卡目录、对话目录，换 id 要改一串关联）。
                rows.filter { pick.all || text(it, "id") in pick.cardIds }.map { row -> Op.Row(category, decide(text(row, "id") in local, policy, false), table, row) }
            }
            "chats" -> {
                val local = db.ids("chats")
                val cards = db.ids("cards") + already.filterIsInstance<Op.Row>().filter { it.table == "cards" && it.action != Action.SKIP }.mapNotNull { text(it.row, "id") }
                rows.filter { pick.all || text(it, "id") in pick.chatIds }.map { row ->
                    val orphan = text(row, "cardId") !in cards
                    Op.Row(category, if (orphan) Action.SKIP else decide(text(row, "id") in local, policy, false), table, row, text(row, "id"))
                }
            }
            else -> {
                // messages：跟着它所在的对话走，对话被跳过它们也跳过。
                val chats = already.filterIsInstance<Op.Row>().filter { it.table == "chats" }.associate { it.chatId to it.action }
                rows.filter { pick.all || text(it, "chatId") in pick.chatIds }.map { row ->
                    val chat = text(row, "chatId")
                    Op.Row(category, chats[chat] ?: Action.SKIP, table, row, chat)
                }
            }
        }
    }

    private fun copyName(dest: File): File {
        val base = dest.nameWithoutExtension
        val ext = dest.extension.let { if (it.isEmpty()) "" else ".$it" }
        var n = 1
        var next = File(dest.parentFile, "$base (导入)$ext")
        while (next.exists()) next = File(dest.parentFile, "$base (导入 ${++n})$ext")
        return next
    }

    /** 预览：不动任何东西，只数一遍会发生什么。 */
    fun plan(opened: Opened, selection: Selection, policy: ConflictPolicy, layout: Layout, db: DbPort, api: ApiPort? = null): Plan {
        val ops = operations(opened, selection, policy, layout, db, api)
        val lines = opened.categories.filter { it in selection.categories }.map { category ->
            val mine = ops.filter { it.category == category && it !is Op.ApiRun }
            fun n(vararg actions: Action) = mine.count { op -> op.action in actions }
            val orphans = mine.count { it is Op.Row && it.table == "chats" && it.action == Action.SKIP }
            PlanLine(category, n(Action.ADD), n(Action.KEEP_BOTH), n(Action.OVERWRITE), n(Action.SKIP), if (orphans > 0 && category == Category.CHATS) "同 id 或缺少对应角色卡的对话会跳过" else "")
        }
        return Plan(lines)
    }

    /** 选整类（每类下全部条目）的便捷写法。 */
    fun plan(opened: Opened, categories: Set<Category>, policy: ConflictPolicy, layout: Layout, db: DbPort, api: ApiPort? = null): Plan =
        plan(opened, Selection.whole(opened, categories), policy, layout, db, api)

    fun apply(
        opened: Opened,
        categories: Set<Category>,
        policy: ConflictPolicy,
        layout: Layout,
        db: DbPort,
        api: ApiPort? = null,
        keys: Map<String, String> = emptyMap(),
        cancelled: () -> Boolean = { false },
        step: (String) -> Unit = {},
    ): ImportReport = apply(opened, Selection.whole(opened, categories), policy, layout, db, api, keys, cancelled, step)

    /**
     * 执行。文件操作前先把要被覆盖的原件挪进 cache/transfer-rollback，数据库在一个事务里；
     * 任一步失败：文件全部退回、事务回滚，原样抛出（消息里写明已退回）。成功后清掉临时目录。
     * [keys] 是已经解开的 Key（没勾或没有就是空），只交给 [ApiPort.import]。
     */
    fun apply(
        opened: Opened,
        selection: Selection,
        policy: ConflictPolicy,
        layout: Layout,
        db: DbPort,
        api: ApiPort? = null,
        keys: Map<String, String> = emptyMap(),
        cancelled: () -> Boolean = { false },
        step: (String) -> Unit = {},
    ): ImportReport {
        val ops = operations(opened, selection, policy, layout, db, api)
        var apiResult: ApiResult? = null
        val rollback = File(layout.cache, "transfer-rollback").apply { deleteRecursively(); mkdirs() }
        val replaced = mutableListOf<Pair<File, File>>()
        val created = mutableListOf<File>()
        try {
            db.transaction {
                // 先数据库（事务能整体回滚），再文件。
                ops.filterIsInstance<Op.Row>().filter { it.action == Action.ADD || it.action == Action.OVERWRITE }.forEach { op ->
                    if (cancelled()) throw CancellationException("已取消导入")
                    step(op.category.label)
                    if (op.table == "chats" && op.action == Action.OVERWRITE) db.deleteMessages(op.chatId!!)
                    val row = if (op.table == "messages") JsonObject(op.row - "id") else op.row
                    db.upsert(op.table, row)
                }
                ops.filterIsInstance<Op.Copy>().filter { it.action != Action.SKIP }.forEach { op ->
                    if (cancelled()) throw CancellationException("已取消导入")
                    step(op.category.label)
                    if (op.to.exists()) {
                        val saved = File(rollback, replaced.size.toString())
                        op.to.copyTo(saved, overwrite = true)
                        replaced += op.to to saved
                    } else {
                        created += op.to
                    }
                    op.to.parentFile?.mkdirs()
                    op.from.copyTo(op.to, overwrite = true)
                }
                // 玩家资料：跳过 / 保留两份时 importProfile 只补本机空着的项，所以这里每次都交给它。
                ops.filterIsInstance<Op.ProfileOp>().forEach {
                    if (cancelled()) throw CancellationException("已取消导入")
                    step(it.category.label)
                    api?.importProfile(opened.file(Transfer.PLAYER_FILE).readText(), policy)
                }
                // 空 Key 永远不交给导入：没解开、没填、解不开的 Key 一律当没有，本机已有的 Key 不会被覆盖成空。
                val usable = keys.filterValues { it.isNotBlank() }
                // 全是「跳过」也要跑一次：带了 Key 时给本机还没有 Key 的服务补上。
                ops.filterIsInstance<Op.ApiRun>().filter { it.action != Action.SKIP || usable.isNotEmpty() }.forEach {
                    if (cancelled()) throw CancellationException("已取消导入")
                    step(it.category.label)
                    apiResult = api?.import(it.json, policy, usable)
                }
            }
        } catch (e: Exception) {
            runCatching {
                replaced.forEach { (target, saved) -> saved.copyTo(target, overwrite = true) }
                created.forEach { it.delete() }
            }
            rollback.deleteRecursively()
            if (e is CancellationException) throw e
            throw IOException("导入失败，已退回原来的数据：${e.message ?: e.javaClass.simpleName}", e)
        }
        rollback.deleteRecursively()
        opened.discard()
        return report(opened, selection, ops, apiResult)
    }

    /** 实际做完的结果摘要：文件和数据库行按操作数，API 类按 [ApiPort.import] 实际返回的逐服务结果。 */
    private fun report(opened: Opened, selection: Selection, ops: List<Op>, api: ApiResult?): ImportReport {
        val lines = opened.categories.filter { it in selection.categories }.map { category ->
            val mine = ops.filter { it.category == category && it !is Op.ApiService && it !is Op.ApiRun }
            fun n(vararg actions: Action) = mine.count { op -> op.action in actions }
            if (category == Category.API && api != null) {
                PlanLine(category, api.count(Action.ADD), api.count(Action.KEEP_BOTH), api.count(Action.OVERWRITE), api.count(Action.SKIP))
            } else if (category == Category.API) {
                val planned = ops.filterIsInstance<Op.ApiService>().filter { it.category == category }
                PlanLine(category, planned.count { it.action == Action.ADD }, planned.count { it.action == Action.KEEP_BOTH }, planned.count { it.action == Action.OVERWRITE }, planned.count { it.action == Action.SKIP })
            } else {
                PlanLine(category, n(Action.ADD), n(Action.KEEP_BOTH), n(Action.OVERWRITE), n(Action.SKIP))
            }
        }
        return ImportReport(lines, api)
    }
}
