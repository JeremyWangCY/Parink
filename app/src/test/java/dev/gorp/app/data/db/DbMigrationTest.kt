package dev.gorp.app.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager

/**
 * Room 迁移护栏（JVM 上用 sqlite-jdbc 代替 MigrationTestHelper）：
 * - 当前 version 有入库的 schema 文件；
 * - 1 → version 每一步都有迁移；
 * - 每一步从上一版的表结构跑迁移，结果和 Room 导出的下一版 schema 一致；
 * - 旧数据迁移后还在。
 * 全部合成数据。
 */
class DbMigrationTest {

    private val schemaDir: File = listOf("schemas", "app/schemas")
        .map { File(it, GoRPDatabase::class.java.name) }
        .firstOrNull { it.isDirectory }
        ?: error("找不到 Room schema 目录（app/schemas/${GoRPDatabase::class.java.name}）：开了 exportSchema 编译一次会生成，要提交进仓库")

    private val schemas: Map<Int, JsonObject> = schemaDir.listFiles { file -> file.extension == "json" }.orEmpty()
        .associate { file -> file.nameWithoutExtension.toInt() to Json.parseToJsonElement(file.readText()).jsonObject.getValue("database").jsonObject }

    /** 从源码读 @Database 的 version，不用反射拿注解（注解是 CLASS 级保留）。 */
    private val version: Int = run {
        val source = listOf("src/main/java", "app/src/main/java").map { File(it, "dev/gorp/app/data/db/GoRPDatabase.kt") }.first { it.isFile }.readText()
        Regex("""@Database\([^)]*version\s*=\s*(\d+)""").find(source)!!.groupValues[1].toInt()
    }

    @Test fun currentVersionHasCommittedSchema() {
        assertTrue("缺 $version.json：升了版本要把 Room 生成的 schema 一起提交", version in schemas)
        assertEquals("schema 文件比 @Database 的 version 还新", version, schemas.keys.max())
        assertEquals(version, schemas.getValue(version)["version"]!!.jsonPrimitive.int)
    }

    @Test fun everyStepHasExactlyOneMigration() {
        for (from in 1 until version) {
            val steps = DbMigrations.ALL.filter { it.startVersion == from }
            assertEquals("$from → ${from + 1} 应该正好有一步迁移", listOf(from + 1), steps.map { it.endVersion })
        }
        assertTrue(DbMigrations.ALL.all { it.endVersion <= version })
    }

    @Test fun everyStepMigratesToTheExportedSchema() {
        for (from in 1 until version) {
            connect().use { connection ->
                create(connection, from)
                DbMigrations.ALL.single { it.startVersion == from }.migrate(wrap(connection))
                assertSameShape(connection, schemas.getValue(from + 1), "$from → ${from + 1}")
            }
        }
    }

    @Test fun version1RowsSurviveTheUpgrade() {
        connect().use { connection ->
            create(connection, 1)
            connection.createStatement().use { st ->
                st.execute("INSERT INTO cards VALUES ('c1', '合成卡', '作者', '', 0, 'src', 'card', 1, 2)")
                st.execute("INSERT INTO chats VALUES ('t1', 'c1', '标题', 'o1', 3, 4)")
                st.execute("INSERT INTO messages (chatId, seq, role, content, createdAt, variables) VALUES ('t1', 0, 'opening', '开场', 5, '{\"a\":1}')")
            }
            DbMigrations.ALL.filter { it.startVersion < version }.sortedBy { it.startVersion }.forEach { it.migrate(wrap(connection)) }
            connection.createStatement().use { st ->
                st.executeQuery("SELECT content, variables, swipes, swipeId FROM messages WHERE chatId = 't1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("开场", rs.getString(1))
                    assertEquals("{\"a\":1}", rs.getString(2))
                    assertNull(rs.getString(3))
                    assertEquals(0, rs.getInt(4))
                }
            }
        }
    }

    // —— 建库：有导出的 schema 就照它建；1 版早于 exportSchema，没有文件，用 2 版去掉 1→2 加的两列代替 ——

    private fun create(connection: Connection, at: Int) {
        val schema = schemas[at] ?: if (at == 1) version1() else error("缺 $at.json")
        connection.createStatement().use { st ->
            for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.str("tableName")
                st.execute(entity.str("createSql").replace("\${TABLE_NAME}", table))
                entity["indices"]?.jsonArray?.forEach { index -> st.execute(index.jsonObject.str("createSql").replace("\${TABLE_NAME}", table)) }
            }
        }
    }

    private fun version1(): JsonObject {
        val v2 = schemas.getValue(2)
        val entities = v2.getValue("entities").jsonArray.map { element ->
            val entity = element.jsonObject
            if (entity.str("tableName") != "messages") return@map entity
            val sql = entity.str("createSql")
            val stripped = sql.replace(Regex("""`(swipes|swipeId)` [^,]*, """), "")
            assertNotEquals("1 版的表结构是按 2 版推出来的，2 版 messages 的建表语句变了要同步这里", sql, stripped)
            JsonObject(entity + ("createSql" to kotlinx.serialization.json.JsonPrimitive(stripped)))
        }
        return JsonObject(v2 + ("entities" to kotlinx.serialization.json.JsonArray(entities)))
    }

    // —— 核对：列（名、类型、非空、默认值）、主键、索引、外键、表的集合 ——

    private fun assertSameShape(connection: Connection, schema: JsonObject, step: String) {
        val entities = schema.getValue("entities").jsonArray.map { it.jsonObject }
        assertEquals("$step 表的集合", entities.map { it.str("tableName") }.toSet(), tables(connection))
        for (entity in entities) {
            val table = entity.str("tableName")
            val columns = rows(connection, "PRAGMA table_info(`$table`)").associateBy { it["name"] as String }
            val fields = entity.getValue("fields").jsonArray.map { it.jsonObject }
            assertEquals("$step $table 的列", fields.map { it.str("columnName") }.toSet(), columns.keys)
            for (field in fields) {
                val column = columns.getValue(field.str("columnName"))
                assertEquals("$step $table.${field.str("columnName")} 类型", field.str("affinity"), (column["type"] as String).uppercase())
                assertEquals("$step $table.${field.str("columnName")} 非空", field.getValue("notNull").jsonPrimitive.boolean, (column["notnull"] as Number).toInt() == 1)
                field["defaultValue"]?.let { assertEquals("$step $table.${field.str("columnName")} 默认值", it.jsonPrimitive.content, column["dflt_value"]) }
            }
            val primary = entity.getValue("primaryKey").jsonObject.getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }
            assertEquals("$step $table 主键", primary, columns.values.filter { (it["pk"] as Number).toInt() > 0 }.sortedBy { (it["pk"] as Number).toInt() }.map { it["name"] })

            val indexes = rows(connection, "PRAGMA index_list(`$table`)").filter { it["origin"] == "c" }.associateBy { it["name"] as String }
            val expected = entity["indices"]?.jsonArray?.map { it.jsonObject }.orEmpty()
            assertEquals("$step $table 的索引", expected.map { it.str("name") }.toSet(), indexes.keys)
            for (index in expected) {
                val name = index.str("name")
                assertEquals("$step 索引 $name 唯一", index.getValue("unique").jsonPrimitive.boolean, (indexes.getValue(name)["unique"] as Number).toInt() == 1)
                val cols = rows(connection, "PRAGMA index_info(`$name`)").sortedBy { (it["seqno"] as Number).toInt() }.map { it["name"] }
                assertEquals("$step 索引 $name 的列", index.getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }, cols)
            }

            val keys = rows(connection, "PRAGMA foreign_key_list(`$table`)").map { Triple(it["table"], it["from"], it["to"]) to it["on_delete"] }.toSet()
            val wanted = entity["foreignKeys"]?.jsonArray?.flatMap { element ->
                val key = element.jsonObject
                val from = key.getValue("columns").jsonArray.map { it.jsonPrimitive.content }
                val to = key.getValue("referencedColumns").jsonArray.map { it.jsonPrimitive.content }
                from.zip(to).map { (f, t) -> Triple(key.str("table"), f, t) to key.str("onDelete") }
            }.orEmpty().toSet()
            assertEquals("$step $table 的外键", wanted, keys)
        }
    }

    private fun tables(connection: Connection): Set<String> =
        rows(connection, "SELECT name FROM sqlite_master WHERE type = 'table'").map { it["name"] as String }
            .filterNot { it.startsWith("sqlite_") || it == "room_master_table" || it == "android_metadata" }.toSet()

    private fun rows(connection: Connection, sql: String): List<Map<String, Any?>> = connection.createStatement().use { st ->
        st.executeQuery(sql).use { rs ->
            val meta = rs.metaData
            buildList { while (rs.next()) add((1..meta.columnCount).associate { meta.getColumnLabel(it) to rs.getObject(it) }) }
        }
    }

    private fun connect(): Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    /** 迁移只用 execSQL；别的方法被调到就说明迁移写法超出了这层替身，要扩这里。 */
    private fun wrap(connection: Connection): SupportSQLiteDatabase = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "execSQL" -> {
                val sql = args[0] as String
                val bind = (args.getOrNull(1) as? Array<*>).orEmpty()
                connection.prepareStatement(sql).use { st -> bind.forEachIndexed { i, value -> st.setObject(i + 1, value) }; st.execute() }
                null
            }
            "toString" -> "JdbcSupportSQLiteDatabase"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            else -> throw UnsupportedOperationException("迁移测试的数据库替身没实现 ${method.name}")
        }
    } as SupportSQLiteDatabase

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
}
