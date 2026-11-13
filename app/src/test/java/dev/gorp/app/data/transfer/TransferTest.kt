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

    private class FakeApi(var services: MutableMap<String, String> = mutableMapOf(), val keys: Map<String, String> = emptyMap(), var failImport: Boolean = false) : ApiPort {
        var restoredKeys: Map<String, String> = emptyMap()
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
        override fun exportJson() = """[${services.keys.joinToString(",") { """{"id":"$it","name":"${services.getValue(it)}"}""" }}]"""
        override fun keys() = keys
        override fun import(json: String, policy: ConflictPolicy, keys: Map<String, String>): Int {
            if (failImport) throw IOException("合成的 API 导入失败")
            restoredKeys = keys
            Regex(""""id":"([^"]+)","name":"([^"]*)"""").findAll(json).forEach { m ->
                if (policy != ConflictPolicy.SKIP || m.groupValues[1] !in services) services[m.groupValues[1]] = m.groupValues[2]
            }
            return services.size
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

    private fun export(layout: Layout, db: DbPort, api: ApiPort?, selection: Set<Category>, password: CharArray? = null, cancelled: () -> Boolean = { false }): ByteArray =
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
}
