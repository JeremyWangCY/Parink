package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterBook
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * 对话自己的世界书：原书（卡书 + 初始化改动）只读，对话里改过的条目写时复制，落在 `<root>/<对话 id>/book/entries/<组>/<条目号>.json`，
 * 每个对话互不影响；`index.json` 记目录（条目号、标题、组、触发方式、条件、字数、来源），给界面列表用，以条目文件为准。
 * 没有这个目录的老对话等同只读原书。
 * 记录表也算这本书的 `表格/<表名>` 文件夹，但不落盘：每次从当前的表数据现生成，填表后自然是新的。
 */
class ChatBooks(private val root: File) {
    @Synchronized
    fun overrides(chatId: String): Map<Int, JsonObject> = File(dir(chatId), ENTRIES).walkTopDown()
        .filter { it.isFile && it.name.endsWith(SUFFIX) }
        .mapNotNull { file ->
            val uid = file.name.removeSuffix(SUFFIX).toIntOrNull() ?: return@mapNotNull null
            runCatching { json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()?.let { uid to it }
        }
        .toMap()

    /** 改一条（原书的或对话里新增的）：整条存下来。 */
    @Synchronized
    fun put(chatId: String, uid: Int, raw: JsonObject) {
        File(dir(chatId), ENTRIES).walkTopDown().filter { it.isFile && it.name == "$uid$SUFFIX" }.forEach { it.delete() }
        val file = File(File(File(dir(chatId), ENTRIES), safe(ChatBook.folder(WorldEntry.from(raw)))), "$uid$SUFFIX")
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(raw.toString())
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
    }

    /** 撤销：删掉对话里的副本，回到原书（新增的条目就是删掉）。 */
    @Synchronized
    fun revert(chatId: String, uid: Int): Boolean =
        File(dir(chatId), ENTRIES).walkTopDown().filter { it.isFile && it.name == "$uid$SUFFIX" }.toList().map { it.delete() }.any { it }

    @Synchronized
    fun writeIndex(chatId: String, items: List<ChatBook.Item>) {
        val file = File(dir(chatId), INDEX)
        if (items.none { it.source != ChatBook.Source.ORIGINAL } && !file.exists()) return
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ChatBook.Item.serializer()), items))
    }

    @Synchronized
    fun delete(chatId: String) { dir(chatId).deleteRecursively() }

    /** 分支、复制对话时带上改过的条目。 */
    @Synchronized
    fun copy(from: String, to: String) {
        val source = dir(from)
        if (source.exists()) source.copyRecursively(dir(to), overwrite = true)
    }

    private fun dir(chatId: String) = File(File(root, safe(chatId)), "book")
    private fun safe(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "_" }

    private companion object {
        const val ENTRIES = "entries"
        const val INDEX = "index.json"
        const val SUFFIX = ".json"
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

object ChatBook {
    enum class Source(val label: String) { ORIGINAL("原书"), EDITED("改动"), ADDED("新增"), TABLE("表格") }

    /**
     * 目录里的一条。[id] 是读条目用的编号：世界书条目是条目号，表格是「表格/表名」或「表格/表名/行号」。
     * [title] 不带条件前缀，条件单列在 [cond]；[how] 是触发方式（常驻 / 条件 / 关键词：… / 表格）。
     */
    @Serializable
    data class Item(
        val id: String,
        val folder: String,
        val title: String,
        val cond: String? = null,
        val how: String,
        val chars: Int,
        val source: Source,
        val enabled: Boolean = true,
        /** 蓝灯（常驻）为真、绿灯（关键词）为假；按条件生效的没有灯。 */
        val blue: Boolean? = null,
    )

    const val TABLES = "表格"
    private const val DEFAULT_FOLDER = "设定"

    /** 套上对话里改过的条目：同号的换掉，原书没有的号追加在后面。 */
    fun apply(book: CharacterBook?, overrides: Map<Int, JsonObject>): CharacterBook? {
        if (overrides.isEmpty()) return book
        val base = book ?: CharacterBook("", emptyList())
        val seen = mutableSetOf<Int>()
        val entries = base.entries.map { entry ->
            val uid = WorldBook.uid(base, entry)
            seen += uid
            overrides[uid]?.let(WorldEntry::from) ?: entry
        }
        val added = overrides.filterKeys { it !in seen }.toSortedMap().map { (uid, raw) -> WorldEntry.from(JsonObject(raw + ("id" to JsonPrimitive(uid)))) }
        return base.copy(entries = entries + added)
    }

    /**
     * 对话里删掉原书的一条（卡片脚本整本替换时少了它）：存一份关掉的副本，标上 extensions.gorp_removed。
     * 提示词不用关掉的条目；对话世界书页里还看得到、能撤销，脚本那边（[FrameBooks.view]）当它不存在。
     */
    fun removed(raw: JsonObject): JsonObject {
        val ext = raw["extensions"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(raw + ("enabled" to JsonPrimitive(false)) + ("extensions" to JsonObject(ext + (REMOVED to JsonPrimitive(true)))))
    }

    fun isRemoved(raw: JsonObject): Boolean = ((raw["extensions"] as? JsonObject)?.get(REMOVED) as? JsonPrimitive)?.contentOrNull == "true"

    private const val REMOVED = "gorp_removed"

    /** 新增条目用的号：比书里（含对话里已新增的）都大。 */
    fun nextUid(book: CharacterBook?, overrides: Map<Int, JsonObject>): Int =
        ((book?.entries.orEmpty().mapIndexed { index, entry -> entry.id ?: index }) + overrides.keys).maxOrNull()?.plus(1) ?: 0

    /** 条目所在的组：酒馆的 group 字段，没有就是「设定」。 */
    fun folder(entry: WorldEntry): String =
        ((entry.raw["extensions"] as? JsonObject)?.get("group") as? JsonPrimitive)?.contentOrNull?.split(',')?.firstOrNull()?.trim()?.ifBlank { null }
            ?: (entry.raw["group"] as? JsonPrimitive)?.contentOrNull?.trim()?.ifBlank { null } ?: DEFAULT_FOLDER

    /** 发给模型和目录里看得到的条目：变量规则和模板运行时自己处理的特殊条目不算。 */
    fun visible(entry: WorldEntry) = !WorldBook.isMvuUpdate(entry) && !WorldBook.isSpecial(entry) && WorldBook.content(entry).isNotBlank()

    /** 一条世界书条目的目录项。[original] 是没套对话改动的原书，用来分「原书 / 改动 / 新增」。 */
    fun item(book: CharacterBook, entry: WorldEntry, overrides: Set<Int>, originalCount: Int, conditions: Boolean = true): Item {
        val uid = WorldBook.uid(book, entry)
        val cond = if (conditions) WorldCond.of(entry) else null
        val how = when {
            cond != null -> "条件"
            entry.constant -> "常驻"
            else -> entry.keys.joinToString(",", "关键词：").take(KEYS)
        }
        val source = when {
            uid !in overrides -> Source.ORIGINAL
            book.entries.indexOf(entry) < originalCount -> Source.EDITED
            else -> Source.ADDED
        }
        return Item(uid.toString(), folder(entry), entry.comment, cond?.format(), how, WorldBook.content(entry).length, source, entry.enabled, blue = if (cond != null) null else entry.constant)
    }

    /**
     * 记录表在书里的条目（[TableLights]）：不拆行的表整表一条蓝灯；拆行的表一条蓝灯索引 + 每行一条绿灯（进行中这类常驻行是蓝灯）。
     * 检定建议这类不进世界书的表、空表不出现。
     */
    fun tables(sheets: List<Sheet>, data: TableData): List<Pair<Item, String>> = tables(TableLights.entries(sheets, data))

    fun tables(entries: List<TableLights.Entry>): List<Pair<Item, String>> = entries.map { entry ->
        val folder = "$TABLES/${entry.sheet}"
        val how = when {
            entry.row == null -> "表格·常驻"
            entry.light == TableLights.Light.BLUE -> "表格·常驻行"
            else -> entry.keys.joinToString(",", "表格·关键词：").take(KEYS)
        }
        Item(entry.id, folder, entry.title, null, how, entry.text.length, Source.TABLE, blue = entry.light == TableLights.Light.BLUE) to entry.text
    }

    private const val KEYS = 60
}
