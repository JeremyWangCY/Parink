package dev.gorp.app.data.transfer

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
 * 可勾选的导出 / 导入：一个 zip，`gorp-export.json` 是清单（版本、App 版本、各类别条目数和文件校验和），
 * 各类别的内容分文件放：`files/…`（App 私有目录里的文件）、`shared_prefs/…`（设置）、`db/<表>.jsonl`（数据库行）、
 * `api/services.json`（API 配置，不含 Key）、`keys.enc`（密码加密的 Key，可选）。
 *
 * 整库备份（[dev.gorp.app.data.Backup]，`gorp-backup.json`）是另一种文件，老备份照旧只能整体恢复；
 * 这里遇到它抛 [LegacyBackupException]，界面据此转去走整库恢复。
 */
enum class Category(val id: String, val label: String, val hint: String, val defaultOn: Boolean) {
    SETTINGS("settings", "应用设置", "外观、阅读、插件开关等", true),
    CARDS("cards", "角色卡", "卡本身、卡设置（含各阶段条目开关）、初始化结果", true),
    CHATS("chats", "对话楼层文本", "每局的楼层、多版本回复、分支", true),
    DATA("data", "变量、表格、记忆与纪要", "每局的变量、记录表、记忆、纪要、工作台", true),
    TEXTS("texts", "世界书、预设、Skill、剧本", "世界书、提示词预设、记录表模板、Skill、剧本", true),
    IMAGE_STYLES("image-styles", "插图预设与绘画设置", "绘画预设、默认生图模型", true),
    IMAGE_FILES("image-files", "插图图片文件与历史版本", "图片可能很大，默认不选", false),
    API("api", "API 配置", "服务商、模型、地址、参数（不含 Key）", true),
}

/** 一个类别由哪几块东西组成。 */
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

    /** 服务 id → 明文 Key，只在用户勾了「包含 API Key」时读，只进加密载荷。 */
    fun keys(): Map<String, String>

    /** 按 [policy] 合并进现有服务；[keys] 非空时给对应服务设上 Key。返回处理了几个服务。 */
    fun import(json: String, policy: ConflictPolicy, keys: Map<String, String>): Int

    fun count(): Int
}

@Serializable
data class FileEntry(val path: String, val sha256: String, val bytes: Long)

@Serializable
data class CategoryEntry(val count: Int, val bytes: Long, val files: List<FileEntry>)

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

    /** 本机自己的东西，哪个类别都不带：崩溃记录（files/crash）、没发出去的输入草稿（drafts.xml）。 */
    val EXCLUDED_FILES = setOf("crash")
    val EXCLUDED_PREFS = setOf("drafts")

    /** 设置文件里不直接拷、走 [ApiPort] 的：model.xml（服务列表带 Keystore 密文，名字人设默认模型也在里面）。 */
    val PREFS_VIA_PORT = setOf("model")

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 每个类别包含哪些东西。崩溃记录、输入草稿是本机自己的，哪个类别都不带。 */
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
}

/** 导出：估算、打包。 */
object SelectiveExport {
    /** 每类的条目数（第一块的单位数）和估算字节数。 */
    fun estimate(layout: Layout, db: DbPort, api: ApiPort? = null): Map<Category, Estimate> = Category.entries.associateWith { category ->
        var bytes = 0L
        var count = 0
        Transfer.PARTS.getValue(category).forEachIndexed { index, part ->
            val (n, b) = when (part) {
                is Part.Files -> File(layout.files, part.root).let { f ->
                    (if (f.isDirectory) f.listFiles().orEmpty().size else if (f.exists()) 1 else 0) to size(f)
                }
                is Part.Prefs -> File(layout.prefs, part.name).let { f -> (if (f.isFile) 1 else 0) to f.length() }
                is Part.Rows -> db.stats(part.table)
                Part.Api -> (api?.count() ?: 0) to ((api?.count() ?: 0) * 512L)
                Part.Player -> 0 to 200L
            }
            bytes += b
            if (index == 0) count = n
        }
        Estimate(count, bytes)
    }

    private fun size(file: File): Long = if (file.isFile) file.length() else file.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * 打包 [selection]。[password] 非空时把 [api] 的 Key 用它加密写进 `keys.enc`（要求勾了 API 类别）。
     * [cancelled] 在每个文件之前问一次，返回 true 就抛 [CancellationException]（已写出去的部分由调用方丢弃）。
     */
    fun write(
        layout: Layout,
        db: DbPort,
        api: ApiPort?,
        selection: Set<Category>,
        out: OutputStream,
        appVersion: String = "",
        dbVersion: Int = 0,
        password: CharArray? = null,
        now: Long = System.currentTimeMillis(),
        cancelled: () -> Boolean = { false },
        progress: (String) -> Unit = {},
    ): Manifest {
        require(selection.isNotEmpty()) { "没有选任何类别" }
        require(password == null || Category.API in selection) { "包含 Key 要同时导出 API 配置" }
        val categories = linkedMapOf<String, CategoryEntry>()
        var keys = KeysEntry()
        val estimates = estimate(layout, db, api)
        ZipOutputStream(out.buffered()).use { zip ->
            for (category in Category.entries.filter { it in selection }) {
                progress(category.label)
                val files = mutableListOf<FileEntry>()
                val writer = Writer(zip, files, cancelled)
                for (part in Transfer.PARTS.getValue(category)) {
                    when (part) {
                        is Part.Files -> writeFiles(writer, layout, part)
                        is Part.Prefs -> File(layout.prefs, part.name).takeIf { it.isFile }?.let { file ->
                            writer.add("shared_prefs/${part.name}") { it.write(Transfer.stripKeys(file.readText()).toByteArray()) }
                        }
                        is Part.Rows -> writer.add("db/${part.table}.jsonl") { sink -> db.rows(part.table).forEach { sink.write((it.toString() + "\n").toByteArray()) } }
                        Part.Api -> api?.let { port -> writer.add(Transfer.API_FILE) { it.write(port.exportJson().toByteArray()) } }
                        Part.Player -> api?.let { port -> writer.add(Transfer.PLAYER_FILE) { it.write(port.profileJson().toByteArray()) } }
                    }
                }
                categories[category.id] = CategoryEntry(estimates.getValue(category).count, files.sumOf(FileEntry::bytes), files.toList())
            }
            if (password != null && api != null) {
                val payload = Transfer.json.encodeToString(
                    MapSerializer(String.serializer(), MapSerializer(String.serializer(), String.serializer())),
                    mapOf("services" to api.keys()),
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

    private fun writeFiles(writer: Writer, layout: Layout, part: Part.Files) {
        val root = File(layout.files, part.root)
        if (!root.exists()) return
        val list = if (root.isFile) listOf(root) else root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()
        list.forEach { file ->
            val rel = file.relativeTo(layout.files).invariantSeparatorsPath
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
    fun file(path: String) = File(dir, path)
    fun discard() { dir.deleteRecursively() }
}

/** 一项操作的结果类别。 */
enum class Action { ADD, OVERWRITE, SKIP, KEEP_BOTH }

/** 预览：每个类别新增、覆盖、跳过各多少项（文件或数据库行）。 */
data class PlanLine(val category: Category, val add: Int, val overwrite: Int, val skip: Int, val note: String = "")

data class Plan(val lines: List<PlanLine>) {
    val add get() = lines.sumOf { it.add }
    val overwrite get() = lines.sumOf { it.overwrite }
    val skip get() = lines.sumOf { it.skip }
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
        if (!file.isFile) return emptyMap()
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
        class ApiOp(override val category: Category, override val action: Action, val count: Int) : Op
        class ProfileOp(override val category: Category, override val action: Action) : Op
    }

    private fun decide(exists: Boolean, policy: ConflictPolicy, named: Boolean): Action = when {
        !exists -> Action.ADD
        policy == ConflictPolicy.OVERWRITE -> Action.OVERWRITE
        policy == ConflictPolicy.KEEP_BOTH && named -> Action.KEEP_BOTH
        else -> Action.SKIP
    }

    private fun operations(opened: Opened, selection: Set<Category>, policy: ConflictPolicy, layout: Layout, db: DbPort, api: ApiPort?): List<Op> {
        val ops = mutableListOf<Op>()
        for (category in opened.categories.filter { it in selection }) {
            val has = opened.manifest.categories.getValue(category.id).files.map { it.path }.toSet()
            for (part in Transfer.PARTS.getValue(category)) {
                when (part) {
                    is Part.Files -> has.filter { it == "files/${part.root}" || it.startsWith("files/${part.root}/") }.forEach { path ->
                        val rel = path.removePrefix("files/")
                        val dest = File(layout.files, rel)
                        val action = decide(dest.exists(), policy, part.named)
                        ops += Op.Copy(category, action, opened.file(path), if (action == Action.KEEP_BOTH) copyName(dest) else dest)
                    }
                    is Part.Prefs -> "shared_prefs/${part.name}".takeIf { it in has }?.let { path ->
                        val dest = File(layout.prefs, part.name)
                        ops += Op.Copy(category, decide(dest.exists(), policy, false), opened.file(path), dest)
                    }
                    is Part.Rows -> if ("db/${part.table}.jsonl" in has) ops += rowOps(opened, category, part.table, policy, db, ops)
                    Part.Player -> if (Transfer.PLAYER_FILE in has && api != null) {
                        ops += Op.ProfileOp(category, if (!api.hasProfile()) Action.ADD else if (policy == ConflictPolicy.OVERWRITE) Action.OVERWRITE else Action.SKIP)
                    }
                    Part.Api -> if (Transfer.API_FILE in has && api != null) {
                        val incoming = runCatching { Transfer.json.parseToJsonElement(opened.file(Transfer.API_FILE).readText()) }.getOrNull()
                        val n = ((incoming as? kotlinx.serialization.json.JsonArray) ?: ((incoming as? JsonObject)?.get("services") as? kotlinx.serialization.json.JsonArray))?.size ?: 0
                        ops += Op.ApiOp(category, if (api.count() == 0) Action.ADD else if (policy == ConflictPolicy.SKIP) Action.SKIP else Action.OVERWRITE, n)
                    }
                }
            }
        }
        return ops
    }

    private fun rowOps(opened: Opened, category: Category, table: String, policy: ConflictPolicy, db: DbPort, already: List<Op>): List<Op> {
        val rows = opened.file("db/$table.jsonl").readLines().filter { it.isNotBlank() }.map { Transfer.json.parseToJsonElement(it) as JsonObject }
        fun text(row: JsonObject, key: String) = (row[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
        return when (table) {
            "cards" -> {
                val local = db.ids("cards")
                // 卡和对话按 id 认：同 id 的只有「覆盖」才动，「保留两份」对它们等同跳过（id 连着卡目录、对话目录，换 id 要改一串关联）。
                rows.map { row -> Op.Row(category, decide(text(row, "id") in local, policy, false), table, row) }
            }
            "chats" -> {
                val local = db.ids("chats")
                val cards = db.ids("cards") + already.filterIsInstance<Op.Row>().filter { it.table == "cards" && it.action != Action.SKIP }.mapNotNull { text(it.row, "id") }
                rows.map { row ->
                    val orphan = text(row, "cardId") !in cards
                    Op.Row(category, if (orphan) Action.SKIP else decide(text(row, "id") in local, policy, false), table, row, text(row, "id"))
                }
            }
            else -> {
                // messages：跟着它所在的对话走，对话被跳过它们也跳过。
                val chats = already.filterIsInstance<Op.Row>().filter { it.table == "chats" }.associate { it.chatId to it.action }
                val localChats = db.ids("chats")
                rows.map { row ->
                    val chat = text(row, "chatId")
                    val action = chats[chat] ?: if (chat in localChats) Action.SKIP else Action.SKIP
                    Op.Row(category, action, table, row, chat)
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
    fun plan(opened: Opened, selection: Set<Category>, policy: ConflictPolicy, layout: Layout, db: DbPort, api: ApiPort? = null): Plan {
        val ops = operations(opened, selection, policy, layout, db, api)
        val lines = opened.categories.filter { it in selection }.map { category ->
            val mine = ops.filter { it.category == category }
            fun n(vararg actions: Action) = mine.count { op -> op.action in actions }
            val orphans = mine.count { it is Op.Row && it.table == "chats" && it.action == Action.SKIP }
            PlanLine(category, n(Action.ADD, Action.KEEP_BOTH), n(Action.OVERWRITE), n(Action.SKIP), if (orphans > 0 && category == Category.CHATS) "同 id 或缺少对应角色卡的对话会跳过" else "")
        }
        return Plan(lines)
    }

    /**
     * 执行。文件操作前先把要被覆盖的原件挪进 cache/transfer-rollback，数据库在一个事务里；
     * 任一步失败：文件全部退回、事务回滚，原样抛出（消息里写明已退回）。成功后清掉临时目录。
     * [keys] 是已经解开的 Key（没勾或没有就是空），只交给 [ApiPort.import]。
     */
    fun apply(
        opened: Opened,
        selection: Set<Category>,
        policy: ConflictPolicy,
        layout: Layout,
        db: DbPort,
        api: ApiPort? = null,
        keys: Map<String, String> = emptyMap(),
        cancelled: () -> Boolean = { false },
        step: (String) -> Unit = {},
    ) {
        val ops = operations(opened, selection, policy, layout, db, api)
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
                    // 覆盖的对话的消息：在对话行之后写入，所以 messages 的操作保持原顺序即可。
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
                ops.filterIsInstance<Op.ApiOp>().filter { it.action != Action.SKIP }.forEach {
                    if (cancelled()) throw CancellationException("已取消导入")
                    step(it.category.label)
                    api?.import(opened.file(Transfer.API_FILE).readText(), policy, keys)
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
    }
}
