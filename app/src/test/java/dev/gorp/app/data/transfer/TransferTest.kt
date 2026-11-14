package dev.gorp.app.data.transfer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 可勾选的导出 / 导入：往返、Key 加密、冲突策略、校验、取消、回滚。全部合成数据，Key 是假字符串。 */
class TransferTest {
    @get:Rule val temp = TemporaryFolder()

    private val fakeKey = "sk-FAKE-synthetic-key-0123456789"

    /** 内存数据库：每张表一个行列表；事务失败时整体退回。 */
    private class FakeDb : DbPort {
        val tables = mutableMapOf("cards" to mutableListOf<JsonObject>(), "chats" to mutableListOf(), "messages" to mutableListOf())
        override fun stats(table: String) = tables.getValue(table).size to tables.getValue(table).sumOf { it.toString().length }.toLong()
        override fun chatBytes(): Map<String, Long> = tables.getValue("messages").groupBy { (it["chatId"] as JsonPrimitive).content }
            .mapValues { (_, rows) -> rows.sumOf { (it["content"] as? JsonPrimitive)?.content?.length ?: 0 }.toLong() }
        override fun rows(table: String) = tables.getValue(table).asSequence()
        override fun ids(table: String) = tables.getValue(table).mapNotNull { (it["id"] as? JsonPrimitive)?.content }.toSet()
        override fun <T> transaction(block: () -> T): T {
            val before = tables.mapValues { it.value.toMutableList() }
            return try { block() } catch (e: Throwable) {
                tables.clear(); tables.putAll(before); throw e
            }
        }
        override fun upsert(table: String, row: JsonObject) {
            val list = tables.getValue(table)
            val id = (row["id"] as? JsonPrimitive)?.content
            if (table != "messages" && id != null) list.removeAll { (it["id"] as? JsonPrimitive)?.content == id }
            list += row
        }
        override fun deleteMessages(chatId: String) { tables.getValue("messages").removeAll { (it["chatId"] as? JsonPrimitive)?.content == chatId } }
    }

    private class FakeApi(
        var services: MutableMap<String, String> = mutableMapOf(),
        val keys: Map<String, String> = emptyMap(),
        var failImport: Boolean = false,
        /** 服务 id → 它下面的模型（模型 id 到模型名）。 */
        val models: Map<String, List<Pair<String, String>>> = emptyMap(),
    ) : ApiPort {
        var restoredKeys: Map<String, String> = emptyMap()
        /** 每次读 Key 时被问到的服务 id：没勾的服务不该出现在这里。 */
        val keyReads = mutableListOf<Set<String>>()
        var lastImported: String = ""
        var player: Pair<String, String> = "" to ""
        override fun profileJson() = """{"userName":"${player.first}","persona":"${player.second}"}"""
        override fun hasProfile() = player.first.isNotBlank() || player.second.isNotBlank()
        override fun importProfile(json: String, policy: ConflictPolicy) {
            val name = Regex(""""userName":"([^"]*)"""").find(json)?.groupValues?.get(1).orEmpty()
            val persona = Regex(""""persona":"([^"]*)"""").find(json)?.groupValues?.get(1).orEmpty()
            val overwrite = policy == ConflictPolicy.OVERWRITE
            player = (if (name.isNotBlank() && (overwrite || player.first.isBlank())) name else player.first) to
                (if (persona.isNotBlank() && (overwrite || player.second.isBlank())) persona else player.second)
        }
        override fun exportJson() = """[${services.keys.joinToString(",") { id ->
            val ms = models[id].orEmpty().joinToString(",") { (mid, name) -> """{"id":"$mid","model":"$name"}""" }
            """{"id":"$id","name":"${services.getValue(id)}","models":[$ms]}"""
        }}]"""
        override fun keys(serviceIds: Set<String>): Map<String, String> { keyReads += serviceIds; return keys.filterKeys { it in serviceIds } }
        /** 本机现在存着的 Key（服务 id → Key）；导入按和 ModelSettings 一样的规则改它。 */
        val localKeys = mutableMapOf<String, String>()
        override fun localIds() = services.keys.toSet()
        override fun import(json: String, policy: ConflictPolicy, keys: Map<String, String>): ApiResult {
            if (failImport) throw IOException("合成的 API 导入失败")
            restoredKeys = keys
            lastImported = json
            return ApiResult(
                Transfer.serviceList(json).map { (id, name, modelNames) ->
                    val action = Transfer.serviceAction(id in services, policy)
                    val key = keys[id].orEmpty()
                    val finalKey: String
                    when (action) {
                        Action.ADD -> { services[id] = name; localKeys[id] = key; finalKey = key }
                        Action.SKIP -> { if (key.isNotEmpty() && localKeys[id].isNullOrEmpty()) localKeys[id] = key; finalKey = localKeys[id].orEmpty() }
                        Action.KEEP_BOTH -> {
                            val copy = "$id#copy"
                            services[copy] = "$name (导入)"
                            finalKey = key.ifEmpty { localKeys[id].orEmpty() }
                            localKeys[copy] = finalKey
                        }
                        Action.OVERWRITE -> { services[id] = name; if (key.isNotEmpty()) localKeys[id] = key; finalKey = localKeys[id].orEmpty() }
                    }
                    ApiServiceResult(id, name, action, modelNames, missingKey = finalKey.isEmpty())
                },
            )
        }
        override fun count() = services.size
    }

    private fun device(name: String): Layout {
        val root = temp.newFolder(name)
        return Layout(File(root, "files"), File(root, "shared_prefs"), File(root, "cache")).also {
            it.files.mkdirs(); it.prefs.mkdirs(); it.cache.mkdirs()
        }
    }

    private fun put(file: File, text: String) { file.parentFile.mkdirs(); file.writeText(text) }

    private fun filled(name: String, tag: String): Pair<Layout, FakeDb> {
        val layout = device(name)
        put(File(layout.prefs, "ui.xml"), "<map><string name=\"mode\">$tag</string></map>")
        put(File(layout.prefs, "preset.xml"), "<map><string name=\"p\">$tag</string></map>")
        put(File(layout.prefs, "image_styles.xml"), "<map><string name=\"s\">$tag</string></map>")
        put(File(layout.prefs, "image.xml"), "<map><string name=\"services\">[{&quot;apiKey&quot;:&quot;CIPHERTEXT-$tag&quot;}]</string></map>")
        put(File(layout.prefs, "drafts.xml"), "<map>草稿$tag</map>")
        put(File(layout.files, "cards/c1/card.json"), """{"name":"$tag 卡"}""")
        put(File(layout.files, "setups/c1.json"), """{"plan":{"off":["构思结构"]}}""")
        put(File(layout.files, "memory/chat1/mem.json"), """{"m":"$tag"}""")
        put(File(layout.files, "worldbooks/世界.json"), """{"book":"$tag"}""")
        put(File(layout.files, "skills/plan/伏笔.json"), """{"name":"伏笔"}""")
        put(File(layout.files, "illustrations/chat1/1.png"), "PNG-$tag")
        put(File(layout.files, "presets/ST预设.json"), """{"preset":"$tag"}""")
        put(File(layout.files, "sheets/记录表.json"), """{"sheet":"$tag"}""")
        put(File(layout.files, "image-refs/a.bin"), "REF-$tag")
        put(File(layout.files, "refs/b.png"), "OLD-$tag")
        put(File(layout.files, "crash/crash-1.txt"), "崩溃$tag")
        val db = FakeDb()
        db.tables.getValue("cards") += buildJsonObject { put("id", "c1"); put("name", "$tag 卡") }
        db.tables.getValue("chats") += buildJsonObject { put("id", "chat1"); put("cardId", "c1"); put("title", "$tag 局") }
        db.tables.getValue("messages") += buildJsonObject { put("id", 7); put("chatId", "chat1"); put("seq", 0); put("content", "$tag 开场") }
        db.tables.getValue("messages") += buildJsonObject { put("id", 8); put("chatId", "chat1"); put("seq", 1); put("content", "$tag 第一楼") }
        return layout to db
    }

    private fun export(layout: Layout, db: DbPort, api: ApiPort?, categories: Set<Category>, password: CharArray? = null, cancelled: () -> Boolean = { false }): ByteArray =
        exportSel(layout, db, api, SelectiveExport.everything(layout, db, api, categories), password, cancelled)

    private fun exportSel(layout: Layout, db: DbPort, api: ApiPort?, selection: Selection, password: CharArray? = null, cancelled: () -> Boolean = { false }): ByteArray =
        ByteArrayOutputStream().also { SelectiveExport.write(layout, db, api, selection, it, appVersion = "9.9", dbVersion = 5, password = password, now = 1L, cancelled = cancelled) }.toByteArray()

    private fun entries(zip: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(zip)).use { input ->
        generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
    }

    private fun open(zip: ByteArray, layout: Layout) = SelectiveImport.open(ByteArrayInputStream(zip), layout.cache)

    // ---- 往返 ----
    @Test fun everyCategoryRoundTripsOnItsOwn() {
        val (source, sourceDb) = filled("src", "甲")
        val api = FakeApi(mutableMapOf("s1" to "服务甲")).also { it.player = "玩家甲" to "人设甲" }
        for (category in Category.entries) {
            val zip = export(source, sourceDb, api, setOf(category))
            val target = device("t-${category.id}")
            val targetDb = FakeDb()
            val targetApi = FakeApi()
            val opened = open(zip, target)
            assertEquals(listOf(category), opened.categories)
            SelectiveImport.apply(opened, setOf(category), ConflictPolicy.OVERWRITE, target, targetDb, targetApi)
            when (category) {
                Category.SETTINGS -> {
                    assertEquals("<map><string name=\"mode\">甲</string></map>", File(target.prefs, "ui.xml").readText())
                    assertEquals("玩家甲" to "人设甲", targetApi.player)
                }
                Category.CARDS -> {
                    assertEquals("""{"name":"甲 卡"}""", File(target.files, "cards/c1/card.json").readText())
                    assertEquals(setOf("c1"), targetDb.ids("cards"))
                    assertTrue(File(target.files, "setups/c1.json").exists())
                }
                Category.CHATS -> assertTrue("没有角色卡的对话不导入（外键）", targetDb.ids("chats").isEmpty())
                Category.DATA -> assertEquals("""{"m":"甲"}""", File(target.files, "memory/chat1/mem.json").readText())
                Category.TEXTS -> {
                    assertEquals("""{"preset":"甲"}""", File(target.files, "presets/ST预设.json").readText())
                    assertEquals("""{"sheet":"甲"}""", File(target.files, "sheets/记录表.json").readText())
                    assertEquals("""{"book":"甲"}""", File(target.files, "worldbooks/世界.json").readText())
                    assertTrue(File(target.files, "skills/plan/伏笔.json").exists())
                    assertTrue(File(target.prefs, "preset.xml").exists())
                }
                Category.IMAGE_STYLES -> {
                    assertEquals("REF-甲", File(target.files, "image-refs/a.bin").readText())
                    assertEquals("OLD-甲", File(target.files, "refs/b.png").readText())
                    assertTrue(File(target.prefs, "image_styles.xml").exists())
                    assertFalse("image.xml 里的 Key 密文不进导出", File(target.prefs, "image.xml").readText().contains("CIPHERTEXT"))
                }
                Category.IMAGE_FILES -> assertEquals("PNG-甲", File(target.files, "illustrations/chat1/1.png").readText())
                Category.API -> assertEquals(mapOf("s1" to "服务甲"), targetApi.services)
            }
            // 本机自己的东西哪个类别都不带。
            assertFalse(File(target.files, "crash").exists())
            assertFalse(File(target.prefs, "drafts.xml").exists())
        }
    }

    @Test fun cardsChatsAndDataRoundTripTogether() {
        val (source, sourceDb) = filled("src", "甲")
        val all = setOf(Category.CARDS, Category.CHATS, Category.DATA, Category.TEXTS, Category.SETTINGS)
        val zip = export(source, sourceDb, null, all)
        val target = device("dst")
        val targetDb = FakeDb()
        SelectiveImport.apply(open(zip, target), all, ConflictPolicy.OVERWRITE, target, targetDb)
        assertEquals(setOf("c1"), targetDb.ids("cards"))
        assertEquals(setOf("chat1"), targetDb.ids("chats"))
        assertEquals(listOf(0, 1), targetDb.tables.getValue("messages").map { (it["seq"] as JsonPrimitive).content.toInt() })
        // messages 的 id 是自增的，导入时不带原 id。
        assertTrue(targetDb.tables.getValue("messages").none { "id" in it })
    }

    // ---- 清单与校验 ----
    @Test fun manifestListsCategoriesCountsAndChecksums() {
        val (source, db) = filled("src", "甲")
        val zip = export(source, db, FakeApi(mutableMapOf("s" to "x")), setOf(Category.CARDS, Category.API))
        val manifest = Transfer.json.decodeFromString(Manifest.serializer(), String(entries(zip).getValue(Transfer.MANIFEST)))
        assertEquals(Transfer.FORMAT, manifest.format)
        assertEquals(1, manifest.version)
        assertEquals("9.9", manifest.appVersion)
        assertEquals(setOf("cards", "api"), manifest.categories.keys)
        assertEquals(1, manifest.categories.getValue("cards").count)
        assertTrue(manifest.categories.getValue("cards").files.all { it.sha256.length == 64 })
        assertFalse(manifest.keys.present)
    }

    @Test fun corruptedFileIsRejectedWithClearMessage() {
        val (source, db) = filled("src", "甲")
        val good = entries(export(source, db, null, setOf(Category.TEXTS)))
        val tampered = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                good.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(if (name == "files/worldbooks/世界.json") "被改过".toByteArray() else bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val error = assertThrows(IOException::class.java) { open(tampered, device("t")) }
        assertTrue(error.message!!.contains("校验失败"))
        assertFalse("坏文件不留半截解压", File(device("t2").cache, "transfer-import").exists())
    }

    @Test fun missingFileAndGarbageAndNewerVersionAreFriendlyErrors() {
        val (source, db) = filled("src", "甲")
        val good = entries(export(source, db, null, setOf(Category.TEXTS)))
        fun zipOf(map: Map<String, ByteArray>) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> map.forEach { (n, b) -> zip.putNextEntry(ZipEntry(n)); zip.write(b); zip.closeEntry() } }
        }.toByteArray()
        assertTrue(assertThrows(IOException::class.java) { open(zipOf(good - "files/worldbooks/世界.json"), device("a")) }.message!!.contains("缺少"))
        assertThrows(IOException::class.java) { open("这不是 zip".toByteArray(), device("b")) }
        assertTrue(assertThrows(IOException::class.java) { open(zipOf(mapOf("x.txt" to "x".toByteArray())), device("c")) }.message!!.contains("不是 GoRP"))
        val newer = Transfer.json.encodeToString(Manifest.serializer(), Manifest(version = 99))
        assertTrue(assertThrows(IOException::class.java) { open(zipOf(mapOf(Transfer.MANIFEST to newer.toByteArray())), device("d")) }.message!!.contains("升级"))
        assertTrue(assertThrows(IOException::class.java) { open(zipOf(mapOf(Transfer.MANIFEST to "{坏的".toByteArray())), device("e")) }.message!!.contains("清单"))
        val traversal = zipOf(mapOf("../evil.txt" to "x".toByteArray()))
        assertThrows(IOException::class.java) { open(traversal, device("f")) }
    }

    @Test fun legacyWholeLibraryBackupIsRecognisedNotCrashed() {
        val legacy = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry(Transfer.LEGACY_MARKER)); zip.write("""{"version":2,"dbVersion":5,"at":1}""".toByteArray()); zip.closeEntry()
                zip.putNextEntry(ZipEntry("databases/gorp.db")); zip.write(ByteArray(10)); zip.closeEntry()
            }
        }.toByteArray()
        assertThrows(LegacyBackupException::class.java) { open(legacy, device("l")) }
    }

    // ---- Key 加密 ----
    @Test fun keysRoundTripWithPasswordAndWrongPasswordOnlyAffectsKeys() {
        val (source, db) = filled("src", "甲")
        val api = FakeApi(mutableMapOf("s1" to "服务甲"), keys = mapOf("s1" to fakeKey))
        val zip = export(source, db, api, setOf(Category.API, Category.TEXTS), password = "correct horse".toCharArray())
        val target = device("dst")
        val opened = open(zip, target)
        assertTrue(opened.manifest.keys.present)
        assertEquals("PBKDF2WithHmacSHA256", opened.manifest.keys.kdf)
        assertTrue(opened.manifest.keys.iterations >= 100_000)
        assertThrows(WrongPasswordException::class.java) { SelectiveImport.keys(opened, "wrong".toCharArray()) }
        // 密码错只影响 Key：其他类别照常导入。
        val targetApi = FakeApi()
        SelectiveImport.apply(opened, setOf(Category.API, Category.TEXTS), ConflictPolicy.OVERWRITE, target, FakeDb(), targetApi)
        assertTrue(targetApi.restoredKeys.isEmpty())
        assertEquals("""{"book":"甲"}""", File(target.files, "worldbooks/世界.json").readText())
        // 对的密码解得开。
        val again = open(zip, device("dst2"))
        assertEquals(mapOf("s1" to fakeKey), SelectiveImport.keys(again, "correct horse".toCharArray()))
    }

    @Test fun exportNeverContainsPlaintextKeyAnywhere() {
        val (source, db) = filled("src", "甲")
        put(File(source.prefs, "image.xml"), "<map><string name=\"k\">[{&quot;apiKey&quot;:&quot;$fakeKey&quot;}]</string></map>")
        val api = FakeApi(mutableMapOf("s1" to "服务甲"), keys = mapOf("s1" to fakeKey))
        for (password in listOf<CharArray?>(null, "pw".toCharArray())) {
            val zip = export(source, db, api, Category.entries.toSet(), password = password)
            assertFalse("原始 zip 字节里不能出现明文 Key", String(zip, Charsets.ISO_8859_1).contains(fakeKey))
            entries(zip).forEach { (name, bytes) -> assertFalse("$name 里不能出现明文 Key", String(bytes, Charsets.ISO_8859_1).contains(fakeKey)) }
        }
    }

    @Test fun keyVaultHeaderIsAuthenticatedAndSaltsAreRandom() {
        val a = KeyVault.encrypt("秘密".toByteArray(), "pw".toCharArray(), iterations = 1000)
        val b = KeyVault.encrypt("秘密".toByteArray(), "pw".toCharArray(), iterations = 1000)
        assertFalse(a.contentEquals(b))
        assertEquals("秘密", String(KeyVault.decrypt(a, "pw".toCharArray())))
        val params = KeyVault.params(a)!!
        assertEquals(1000, params.iterations)
        assertEquals("AES-256-GCM", params.alg)
        // 改头里的迭代次数：GCM 的附加认证数据对不上，解不开。
        val text = String(a, Charsets.ISO_8859_1).replace("\"iter\":1000", "\"iter\":1001")
        assertThrows(WrongPasswordException::class.java) { KeyVault.decrypt(text.toByteArray(Charsets.ISO_8859_1), "pw".toCharArray()) }
        assertThrows(IOException::class.java) { KeyVault.decrypt("乱七八糟".toByteArray(), "pw".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { KeyVault.encrypt("x".toByteArray(), CharArray(0)) }
    }

    @Test fun keysRequireApiCategory() {
        val (source, db) = filled("src", "甲")
        assertThrows(IllegalArgumentException::class.java) { export(source, db, FakeApi(), setOf(Category.TEXTS), password = "pw".toCharArray()) }
    }

    // ---- 冲突策略与预览 ----
    @Test fun conflictPoliciesOverwriteSkipKeepBoth() {
        val (source, sourceDb) = filled("src", "新")
        val zip = export(source, sourceDb, null, setOf(Category.TEXTS, Category.CARDS))
        fun target(): Pair<Layout, FakeDb> {
            val (layout, db) = filled("old-${System.nanoTime()}", "旧")
            return layout to db
        }
        // 覆盖。
        target().let { (layout, db) ->
            SelectiveImport.apply(open(zip, layout), setOf(Category.TEXTS, Category.CARDS), ConflictPolicy.OVERWRITE, layout, db)
            assertEquals("""{"book":"新"}""", File(layout.files, "worldbooks/世界.json").readText())
            assertEquals("新 卡", (db.tables.getValue("cards").single()["name"] as JsonPrimitive).content)
        }
        // 跳过。
        target().let { (layout, db) ->
            SelectiveImport.apply(open(zip, layout), setOf(Category.TEXTS, Category.CARDS), ConflictPolicy.SKIP, layout, db)
            assertEquals("""{"book":"旧"}""", File(layout.files, "worldbooks/世界.json").readText())
            assertEquals("旧 卡", (db.tables.getValue("cards").single()["name"] as JsonPrimitive).content)
        }
        // 保留两份：按名字存放的资源另存一份；按 id 认的卡对同 id 的等同跳过。
        target().let { (layout, db) ->
            SelectiveImport.apply(open(zip, layout), setOf(Category.TEXTS, Category.CARDS), ConflictPolicy.KEEP_BOTH, layout, db)
            assertEquals("""{"book":"旧"}""", File(layout.files, "worldbooks/世界.json").readText())
            assertEquals("""{"book":"新"}""", File(layout.files, "worldbooks/世界 (导入).json").readText())
            assertEquals("旧 卡", (db.tables.getValue("cards").single()["name"] as JsonPrimitive).content)
        }
    }

    @Test fun planCountsAddOverwriteSkipWithoutTouchingAnything() {
        val (source, sourceDb) = filled("src", "新")
        val zip = export(source, sourceDb, null, setOf(Category.TEXTS))
        val (layout, db) = filled("old", "旧")
        File(layout.files, "worldbooks/世界.json").delete()
        val opened = open(zip, layout)
        val overwrite = SelectiveImport.plan(opened, setOf(Category.TEXTS), ConflictPolicy.OVERWRITE, layout, db).lines.single()
        assertEquals(1, overwrite.add) // 世界书本机没有 → 新增
        assertTrue(overwrite.overwrite >= 2) // skill、预设文件 → 覆盖
        val skip = SelectiveImport.plan(opened, setOf(Category.TEXTS), ConflictPolicy.SKIP, layout, db).lines.single()
        assertEquals(0, skip.overwrite)
        assertTrue(skip.skip >= 2)
        assertFalse("预览不改任何东西", File(layout.files, "worldbooks/世界.json").exists())
    }

    // ---- 取消与回滚 ----
    @Test fun cancelledExportAndImportLeaveNothingHalfDone() {
        val (source, db) = filled("src", "甲")
        assertThrows(CancellationException::class.java) { export(source, db, null, Category.entries.toSet(), cancelled = { true }) }
        val zip = export(source, db, null, setOf(Category.TEXTS, Category.DATA))
        val target = device("dst")
        val opened = open(zip, target)
        var calls = 0
        assertThrows(CancellationException::class.java) {
            SelectiveImport.apply(opened, setOf(Category.TEXTS, Category.DATA), ConflictPolicy.OVERWRITE, target, FakeDb(), cancelled = { ++calls > 2 })
        }
        // 取消时已经复制的文件也退回。
        assertFalse(File(target.files, "worldbooks/世界.json").exists() && File(target.files, "memory/chat1/mem.json").exists())
        assertEquals(0, target.files.walkTopDown().count { it.isFile })
    }

    @Test fun failureRollsBackFilesAndDatabase() {
        val (source, sourceDb) = filled("src", "新")
        val zip = export(source, sourceDb, FakeApi(mutableMapOf("s" to "x")), setOf(Category.CARDS, Category.TEXTS, Category.API))
        val (layout, db) = filled("old", "旧")
        val beforeBook = File(layout.files, "worldbooks/世界.json").readText()
        val beforeCards = db.tables.getValue("cards").toList()
        val error = assertThrows(IOException::class.java) {
            SelectiveImport.apply(open(zip, layout), setOf(Category.CARDS, Category.TEXTS, Category.API), ConflictPolicy.OVERWRITE, layout, db, FakeApi(failImport = true))
        }
        assertTrue(error.message!!.contains("已退回"))
        assertEquals(beforeBook, File(layout.files, "worldbooks/世界.json").readText())
        assertEquals("""{"name":"旧 卡"}""", File(layout.files, "cards/c1/card.json").readText())
        assertEquals(beforeCards, db.tables.getValue("cards").toList())
        assertFalse(File(layout.cache, "transfer-rollback").exists())
    }

    // ---- 其他 ----
    @Test fun imageFilesAreOffByDefaultAndEstimateShowsSize() {
        assertFalse(Category.IMAGE_FILES.defaultOn)
        assertTrue(Category.IMAGE_STYLES.defaultOn)
        val (source, db) = filled("src", "甲")
        put(File(source.files, "illustrations/chat1/big.png"), "x".repeat(5000))
        val estimate = SelectiveExport.estimate(source, db).getValue(Category.IMAGE_FILES)
        assertTrue(estimate.bytes >= 5000)
        assertEquals(1, estimate.count)
        assertNotNull(SelectiveExport.estimate(source, db)[Category.CHATS])
        assertEquals(2, SelectiveExport.estimate(source, db).getValue(Category.CARDS).let { it.count + 1 })
    }

    @Test fun playerProfileFollowsConflictPolicy() {
        val (source, sourceDb) = filled("src", "新")
        val sourceApi = FakeApi().also { it.player = "新玩家" to "新人设" }
        val zip = export(source, sourceDb, sourceApi, setOf(Category.SETTINGS))
        fun import(local: Pair<String, String>, policy: ConflictPolicy): Pair<String, String> {
            val target = device("t-${policy.name}-${local.first}-${local.second}")
            val api = FakeApi().also { it.player = local }
            SelectiveImport.apply(open(zip, target), setOf(Category.SETTINGS), policy, target, FakeDb(), api)
            return api.player
        }
        assertEquals("新玩家" to "新人设", import("" to "", ConflictPolicy.SKIP))
        assertEquals("新玩家" to "新人设", import("旧玩家" to "旧人设", ConflictPolicy.OVERWRITE))
        assertEquals("旧玩家" to "旧人设", import("旧玩家" to "旧人设", ConflictPolicy.SKIP))
        assertEquals("旧玩家" to "旧人设", import("旧玩家" to "旧人设", ConflictPolicy.KEEP_BOTH))
        // 只有名字、没有人设的本机：补上空着的人设，名字不动。
        assertEquals("旧玩家" to "新人设", import("旧玩家" to "", ConflictPolicy.SKIP))
    }

    @Test fun emptySelectionIsRejected() {
        val (source, db) = filled("src", "甲")
        assertThrows(IllegalArgumentException::class.java) { export(source, db, null, emptySet()) }
        assertArrayEquals(byteArrayOf(), ByteArray(0))
    }

    // ---- 条目级勾选 ----
    private fun apiWorld() = FakeApi(
        services = mutableMapOf("s1" to "服务一", "s2" to "服务二", "s3" to "服务三"),
        keys = mapOf("s1" to "sk-FAKE-one-111111", "s2" to "sk-FAKE-two-222222", "s3" to "sk-FAKE-three-333333"),
        models = mapOf("s1" to listOf("m1" to "gpt-a", "m2" to "gpt-b"), "s2" to listOf("m3" to "claude-c"), "s3" to listOf("m4" to "gemini-d")),
    )

    private fun select(vararg pairs: Pair<Category, Set<String>>) = Selection(mapOf(*pairs))

    @Test fun exportingOneModelWithKeyContainsOnlyThatModelsKey() {
        val (source, db) = filled("src", "甲")
        val api = apiWorld()
        val zip = exportSel(source, db, api, select(Category.API to setOf("api:s2|m3")), password = "pw-pw-pw".toCharArray())
        // 只读了被勾模型所属服务的 Key，别的服务的 Key 一次都没碰过。
        assertEquals(listOf(setOf("s2")), api.keyReads)
        val parts = entries(zip)
        val services = String(parts.getValue(Transfer.API_FILE))
        assertTrue(services.contains("\"s2\"") && services.contains("claude-c"))
        listOf("\"s1\"", "\"s3\"", "gpt-a", "gpt-b", "gemini-d", "m1", "m4").forEach { assertFalse("$it 不该在导出里", services.contains(it)) }
        val opened = open(zip, device("dst"))
        assertEquals(mapOf("s2" to "sk-FAKE-two-222222"), SelectiveImport.keys(opened, "pw-pw-pw".toCharArray()))
        // 其余模型的假 Key 在整个文件里（原始字节和每个条目）都搜不到，被选中的那个也只在密文里。
        val everything = listOf(String(zip, Charsets.ISO_8859_1)) + parts.values.map { String(it, Charsets.ISO_8859_1) }
        listOf("sk-FAKE-one-111111", "sk-FAKE-three-333333", "sk-FAKE-two-222222").forEach { key ->
            everything.forEach { assertFalse("$key 不能明文出现", it.contains(key)) }
        }
        assertEquals(1, opened.items(Category.API).size)
    }

    @Test fun oneModelOfAServiceKeepsServiceButDropsItsOtherModels() {
        val (source, db) = filled("src", "甲")
        val api = apiWorld()
        val zip = exportSel(source, db, api, select(Category.API to setOf("api:s1|m2")), password = "pw-pw-pw".toCharArray())
        val services = String(entries(zip).getValue(Transfer.API_FILE))
        assertTrue(services.contains("gpt-b"))
        assertFalse(services.contains("gpt-a"))
        assertEquals(listOf(setOf("s1")), api.keyReads)
        // 导入时也能再从文件里挑：只导入这一个模型（文件里本来就只有它）。
        val target = FakeApi()
        SelectiveImport.apply(open(zip, device("dst")), select(Category.API to setOf("api:s1|m2")), ConflictPolicy.OVERWRITE, device("dst2"), FakeDb(), target)
        assertTrue(target.lastImported.contains("gpt-b") && !target.lastImported.contains("gpt-a"))
    }

    @Test fun apiItemsAreListedPerModelGroupedByService() {
        val (source, db) = filled("src", "甲")
        val items = Catalog.build(source, db, apiWorld()).getValue(Category.API)
        assertEquals(setOf("api:s1|m1", "api:s1|m2", "api:s2|m3", "api:s3|m4"), items.map { it.id }.toSet())
        assertEquals(setOf("服务一", "服务二", "服务三"), items.map { it.group }.toSet())
        assertEquals(setOf("gpt-a", "gpt-b", "claude-c", "gemini-d"), items.map { it.label }.toSet())
    }

    private fun threeCards(name: String): Pair<Layout, FakeDb> {
        val layout = device(name)
        val db = FakeDb()
        for (n in 1..3) {
            put(File(layout.files, "cards/c$n/card.json"), """{"name":"卡$n"}""")
            put(File(layout.files, "setups/c$n.json"), """{"n":$n}""")
            put(File(layout.files, "memory/chat$n.json"), """{"m":$n}""")
            put(File(layout.files, "illustrations/chat$n/1.png"), "PNG$n")
            db.tables.getValue("cards") += buildJsonObject { put("id", "c$n"); put("name", "卡$n") }
            db.tables.getValue("chats") += buildJsonObject { put("id", "chat$n"); put("cardId", "c$n"); put("title", "局$n") }
            db.tables.getValue("messages") += buildJsonObject { put("id", n); put("chatId", "chat$n"); put("seq", 0); put("content", "第$n 局开场") }
        }
        put(File(layout.files, "memory/stray.json"), """{"x":1}""")
        put(File(layout.files, "variables/global.json"), """{"g":1}""")
        return layout to db
    }

    @Test fun exportingTwoOfThreeCardsLeavesTheThirdOutEverywhere() {
        val (source, db) = threeCards("src")
        val zip = exportSel(source, db, null, select(Category.CARDS to setOf("card:c1", "card:c3"), Category.CHATS to setOf("chat:chat1", "chat:chat3")))
        val parts = entries(zip)
        assertTrue(parts.keys.none { it.contains("c2") || it.contains("chat2") })
        assertFalse(String(parts.getValue("db/cards.jsonl")).contains("卡2"))
        assertFalse(String(parts.getValue("db/messages.jsonl")).contains("第2 局"))
        val target = device("dst")
        val targetDb = FakeDb()
        SelectiveImport.apply(open(zip, target), setOf(Category.CARDS, Category.CHATS), ConflictPolicy.OVERWRITE, target, targetDb)
        assertEquals(setOf("c1", "c3"), targetDb.ids("cards"))
        assertEquals(setOf("chat1", "chat3"), targetDb.ids("chats"))
        assertTrue(File(target.files, "cards/c3/card.json").exists() && !File(target.files, "cards/c2").exists())
    }

    @Test fun importPageCanPickAmongWhatTheFileHolds() {
        val (source, db) = threeCards("src")
        val zip = exportSel(source, db, null, SelectiveExport.everything(source, db, null, setOf(Category.CARDS, Category.CHATS)))
        val opened = open(zip, device("dst"))
        assertEquals(setOf("card:c1", "card:c2", "card:c3", "card:other").intersect(opened.items(Category.CARDS).map { it.id }.toSet()), setOf("card:c1", "card:c2", "card:c3"))
        val target = device("dst2")
        val targetDb = FakeDb()
        val only = select(Category.CARDS to setOf("card:c2"), Category.CHATS to setOf("chat:chat2"))
        val plan = SelectiveImport.plan(opened, only, ConflictPolicy.OVERWRITE, target, targetDb)
        assertEquals(setOf(Category.CARDS, Category.CHATS), plan.lines.map { it.category }.toSet())
        SelectiveImport.apply(opened, only, ConflictPolicy.OVERWRITE, target, targetDb)
        assertEquals(setOf("c2"), targetDb.ids("cards"))
        assertEquals(setOf("chat2"), targetDb.ids("chats"))
        assertEquals(1, targetDb.tables.getValue("messages").size)
        assertFalse(File(target.files, "cards/c1").exists())
    }

    @Test fun chatItemWithoutItsCardIsSkippedNotCrashed() {
        val (source, db) = threeCards("src")
        val zip = exportSel(source, db, null, select(Category.CHATS to setOf("chat:chat1")))
        val target = device("dst")
        val targetDb = FakeDb()
        val opened = open(zip, target)
        assertTrue(SelectiveImport.plan(opened, setOf(Category.CHATS), ConflictPolicy.OVERWRITE, target, targetDb).lines.single().skip >= 1)
        SelectiveImport.apply(opened, setOf(Category.CHATS), ConflictPolicy.OVERWRITE, target, targetDb)
        assertTrue(targetDb.ids("chats").isEmpty())
    }

    @Test fun dataItemsSplitPerChatAndGlobalLeftovers() {
        val (source, db) = threeCards("src")
        val data = Catalog.build(source, db).getValue(Category.DATA)
        assertEquals(setOf("data:chat1", "data:chat2", "data:chat3", "data:global"), data.map { it.id }.toSet())
        val global = data.single { it.id == "data:global" }
        assertTrue(global.files.containsAll(listOf("memory/stray.json", "variables/global.json")))
        assertEquals(listOf("卡1"), data.single { it.id == "data:chat1" }.group.let { listOf(it) })
        val zip = exportSel(source, db, null, select(Category.DATA to setOf("data:chat2")))
        assertEquals(setOf("files/memory/chat2.json"), entries(zip).keys.filter { it.startsWith("files/") }.toSet())
    }

    @Test fun picturesAreChosenPerChatAndGroupedByCard() {
        val (source, db) = threeCards("src")
        val pics = Catalog.build(source, db).getValue(Category.IMAGE_FILES)
        assertEquals(setOf("pics:chat1", "pics:chat2", "pics:chat3"), pics.map { it.id }.toSet())
        assertEquals(setOf("卡1", "卡2", "卡3"), pics.map { it.group }.toSet())
        val zip = exportSel(source, db, null, select(Category.IMAGE_FILES to setOf("pics:chat3")))
        assertEquals(setOf("files/illustrations/chat3/1.png"), entries(zip).keys.filter { it.startsWith("files/") }.toSet())
    }

    @Test fun textsAreChosenPerEntryWithGroups() {
        val (source, db) = filled("src", "甲")
        put(File(source.files, "worldbooks/第二本.json"), "{}")
        val texts = Catalog.build(source, db).getValue(Category.TEXTS)
        assertTrue(texts.any { it.id == "file:worldbooks/世界.json" && it.group == "世界书" })
        assertTrue(texts.any { it.id == "file:skills/plan/伏笔.json" && it.group == "Skill · plan" })
        val zip = exportSel(source, db, null, select(Category.TEXTS to setOf("file:worldbooks/第二本.json")))
        assertEquals(setOf("files/worldbooks/第二本.json"), entries(zip).keys.filter { it.startsWith("files/") }.toSet())
    }

    @Test fun selectionStateIsNoneSomeOrAll() {
        val selection = select(Category.CARDS to setOf("card:c1"), Category.CHATS to setOf("a", "b"), Category.DATA to emptySet())
        assertEquals(Tri.SOME, selection.state(Category.CARDS, 3))
        assertEquals(Tri.ALL, selection.state(Category.CHATS, 2))
        assertEquals(Tri.NONE, selection.state(Category.DATA, 4))
        assertEquals(Tri.NONE, selection.state(Category.TEXTS, 4))
        assertEquals(setOf(Category.CARDS, Category.CHATS), selection.categories)
    }

    @Test fun firstVersionExportWithoutItemListFallsBackToWholeCategories() {
        val (source, db) = threeCards("src")
        val modern = entries(exportSel(source, db, null, SelectiveExport.everything(source, db, null, setOf(Category.CARDS, Category.DATA))))
        val manifest = Transfer.json.decodeFromString(Manifest.serializer(), String(modern.getValue(Transfer.MANIFEST)))
        val old = manifest.copy(categories = manifest.categories.mapValues { it.value.copy(items = emptyList()) })
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                modern.forEach { (name, bytes) ->
                    z.putNextEntry(ZipEntry(name))
                    z.write(if (name == Transfer.MANIFEST) Transfer.json.encodeToString(Manifest.serializer(), old).toByteArray() else bytes)
                    z.closeEntry()
                }
            }
        }.toByteArray()
        val target = device("dst")
        val targetDb = FakeDb()
        val opened = open(zip, target)
        assertEquals(listOf(Transfer.WHOLE), opened.items(Category.CARDS).map { it.id })
        val plan = SelectiveImport.plan(opened, setOf(Category.CARDS, Category.DATA), ConflictPolicy.OVERWRITE, target, targetDb)
        assertTrue(plan.add > 0)
        SelectiveImport.apply(opened, setOf(Category.CARDS, Category.DATA), ConflictPolicy.OVERWRITE, target, targetDb)
        assertEquals(setOf("c1", "c2", "c3"), targetDb.ids("cards"))
        assertTrue(File(target.files, "memory/stray.json").exists() && File(target.files, "variables/global.json").exists())
    }

    @Test fun everyFileInFilesDirBelongsToSomeItemSoNothingIsSilentlyLeftOut() {
        val (source, db) = threeCards("src")
        put(File(source.files, "branches.json"), "[]")
        put(File(source.files, "chats/chat1/book/1.json"), "{}")
        put(File(source.files, "chats/ghost/book/1.json"), "{}")
        put(File(source.files, "plugins/web-chats.json"), "{}")
        put(File(source.files, "workbench/state.json"), "{}")
        put(File(source.files, "cards/ghost/card.json"), "{}")
        put(File(source.files, "crash/x.txt"), "本机")
        val items = Catalog.build(source, db).values.flatten()
        val covered = items.flatMap { it.files }
        val all = source.files.walkTopDown().filter { it.isFile }.map { it.relativeTo(source.files).invariantSeparatorsPath }
        val missing = all.filter { rel -> rel.substringBefore('/') !in Transfer.EXCLUDED_FILES && covered.none { rel == it || rel.startsWith("$it/") } }.toList()
        assertTrue("这些文件没归入任何条目：$missing", missing.isEmpty())
    }

    // ---- Key 安全与预览一致 ----
    private fun twoServices(keys: Map<String, String> = emptyMap()) = FakeApi(
        services = mutableMapOf("s1" to "服务一", "s2" to "服务二"),
        keys = keys,
        models = mapOf("s1" to listOf("m1" to "gpt-a", "m2" to "gpt-b"), "s2" to listOf("m3" to "claude-c")),
    )

    @Test fun wrongEmptyAndCorruptKeyFilesAreRejectedNotSilentlyIgnored() {
        val (source, db) = filled("src", "甲")
        val api = twoServices(mapOf("s1" to "sk-FAKE-aaa", "s2" to "sk-FAKE-bbb"))
        val zip = export(source, db, api, setOf(Category.API), password = "right-pass".toCharArray())
        val opened = open(zip, device("dst"))
        assertThrows(WrongPasswordException::class.java) { SelectiveImport.keys(opened, "wrong-pass".toCharArray()) }
        assertThrows(WrongPasswordException::class.java) { SelectiveImport.keys(opened, CharArray(0)) }
        val keysFile = opened.file(Transfer.KEYS_FILE)
        val good = keysFile.readBytes()
        // 密文被改：GCM 认证失败，和密码错同一个异常。
        keysFile.writeBytes(good.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x55).toByte() })
        assertThrows(WrongPasswordException::class.java) { SelectiveImport.keys(opened, "right-pass".toCharArray()) }
        // 文件头坏了：认不出格式。
        keysFile.writeBytes("乱码".toByteArray())
        assertThrows(IOException::class.java) { SelectiveImport.keys(opened, "right-pass".toCharArray()) }
        // 文件没了。
        keysFile.delete()
        assertTrue(assertThrows(IOException::class.java) { SelectiveImport.keys(opened, "right-pass".toCharArray()) }.message!!.contains("没有 Key"))
        keysFile.writeBytes(good)
        assertEquals(setOf("s1", "s2"), SelectiveImport.keys(opened, "right-pass".toCharArray()).keys)
    }

    @Test fun importNeverOverwritesALocalKeyWithAnEmptyOne() {
        val (source, db) = filled("src", "甲")
        val zip = export(source, db, twoServices(), setOf(Category.API))
        for (policy in ConflictPolicy.entries) {
            for (keys in listOf<Map<String, String>>(emptyMap(), mapOf("s1" to ""), mapOf("s1" to "   "))) {
                val target = device("t-${policy.name}-${keys.size}-${keys.values.joinToString()}".replace(' ', '_'))
                val local = twoServices().also { it.localKeys["s1"] = "LOCAL-KEY-1"; it.localKeys["s2"] = "LOCAL-KEY-2" }
                val report = SelectiveImport.apply(open(zip, target), setOf(Category.API), policy, target, FakeDb(), local, keys)
                assertEquals("LOCAL-KEY-1", local.localKeys["s1"])
                assertEquals("LOCAL-KEY-2", local.localKeys["s2"])
                // 本机已有的服务保留原 Key，所以不会被标成「没有 Key」。
                assertTrue("$policy $keys", report.missingKeyModels.isEmpty())
            }
        }
    }

    @Test fun newServiceWithoutKeyIsFlaggedAndNamedInTheReport() {
        val (source, db) = filled("src", "甲")
        val zip = export(source, db, twoServices(), setOf(Category.API))
        val target = device("dst")
        val empty = FakeApi()
        val report = SelectiveImport.apply(open(zip, target), setOf(Category.API), ConflictPolicy.SKIP, target, FakeDb(), empty)
        assertEquals(setOf("gpt-a", "gpt-b", "claude-c"), report.missingKeyModels.toSet())
        assertEquals("", empty.localKeys["s1"])
        // 同一份文件带 Key 导入：不再有没 Key 的模型。
        val again = device("dst2")
        val withKeys = FakeApi()
        val ok = SelectiveImport.apply(open(zip, again), setOf(Category.API), ConflictPolicy.SKIP, again, FakeDb(), withKeys, mapOf("s1" to "sk-FAKE-1", "s2" to "sk-FAKE-2"))
        assertTrue(ok.missingKeyModels.isEmpty())
        assertEquals("sk-FAKE-1", withKeys.localKeys["s1"])
    }

    @Test fun skipFillsAMissingLocalKeyButNeverReplacesOne() {
        val (source, db) = filled("src", "甲")
        val zip = export(source, db, twoServices(), setOf(Category.API))
        val target = device("dst")
        val local = twoServices().also { it.localKeys["s1"] = "KEEP-ME" }
        SelectiveImport.apply(open(zip, target), setOf(Category.API), ConflictPolicy.SKIP, target, FakeDb(), local, mapOf("s1" to "NEW-1", "s2" to "NEW-2"))
        assertEquals("KEEP-ME", local.localKeys["s1"])
        assertEquals("NEW-2", local.localKeys["s2"])
    }

    @Test fun previewCountsMatchWhatApiImportActuallyDoesForEveryPolicy() {
        val (source, db) = filled("src", "甲")
        val zip = export(source, db, twoServices(), setOf(Category.API))
        fun run(policy: ConflictPolicy): Triple<PlanLine, PlanLine, FakeApi> {
            val target = device("t-${policy.name}")
            val local = FakeApi(services = mutableMapOf("s1" to "旧服务一"))
            val opened = open(zip, target)
            val planned = SelectiveImport.plan(opened, setOf(Category.API), policy, target, FakeDb(), local).lines.single()
            val report = SelectiveImport.apply(opened, setOf(Category.API), policy, target, FakeDb(), local)
            return Triple(planned, report.lines.single(), local)
        }
        // 本机有 s1、没有 s2：s2 一定是新增；s1 按策略。
        run(ConflictPolicy.OVERWRITE).let { (plan, done, local) ->
            assertEquals("新增 1 · 另存 0 · 覆盖 1 · 跳过 0", plan.text)
            assertEquals(plan.text, done.text)
            assertEquals("服务一", local.services["s1"])
        }
        run(ConflictPolicy.SKIP).let { (plan, done, local) ->
            assertEquals("新增 1 · 另存 0 · 覆盖 0 · 跳过 1", plan.text)
            assertEquals(plan.text, done.text)
            assertEquals("旧服务一", local.services["s1"])
        }
        run(ConflictPolicy.KEEP_BOTH).let { (plan, done, local) ->
            assertEquals("新增 1 · 另存 1 · 覆盖 0 · 跳过 0", plan.text)
            assertEquals(plan.text, done.text)
            assertEquals("旧服务一", local.services["s1"])
            assertEquals("服务一 (导入)", local.services["s1#copy"])
        }
    }

    @Test fun previewCountsMatchForFilesToo() {
        val (source, sourceDb) = filled("src", "新")
        val zip = export(source, sourceDb, null, setOf(Category.TEXTS))
        for (policy in ConflictPolicy.entries) {
            val (layout, db) = filled("old-${policy.name}", "旧")
            File(layout.files, "worldbooks/世界.json").delete()
            val opened = open(zip, layout)
            val planned = SelectiveImport.plan(opened, setOf(Category.TEXTS), policy, layout, db).lines.single()
            val done = SelectiveImport.apply(opened, setOf(Category.TEXTS), policy, layout, db).lines.single()
            assertEquals("$policy", planned.text, done.text)
            // 世界书本机没有 → 新增；同名的 Skill / 预设按策略；保留两份时按名字存放的另存，设置文件（不按名字）跳过。
            assertEquals(1, done.add)
        }
        val (layout, db) = filled("old-both", "旧")
        val opened = open(zip, layout)
        val line = SelectiveImport.plan(opened, setOf(Category.TEXTS), ConflictPolicy.KEEP_BOTH, layout, db).lines.single()
        assertTrue("按名字存放的资源另存，单独成一列", line.saved >= 3)
        assertEquals(1, line.skip)
    }

    @Test fun reportListsCategoriesAndSkips() {
        val (source, sourceDb) = threeCards("src")
        val zip = exportSel(source, sourceDb, null, SelectiveExport.everything(source, sourceDb, null, setOf(Category.CARDS, Category.CHATS)))
        val (layout, db) = threeCards("dst")
        val report = SelectiveImport.apply(open(zip, layout), setOf(Category.CARDS, Category.CHATS), ConflictPolicy.SKIP, layout, db)
        assertEquals(setOf(Category.CARDS, Category.CHATS), report.lines.map { it.category }.toSet())
        assertTrue(report.lines.all { it.skip > 0 && it.add == 0 })
        assertTrue(report.missingKeyModels.isEmpty())
    }
}
