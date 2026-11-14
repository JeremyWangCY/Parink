package dev.gorp.app.data.transfer

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.llm.ModelSettings
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File

/** [DbPort] 的 Room（SupportSQLite）实现：只碰 cards / chats / messages 三张表。 */
class RoomDbPort(private val db: SupportSQLiteDatabase) : DbPort {
    private val tables = setOf("cards", "chats", "messages")

    private fun check(table: String) = require(table in tables) { "不认识的表 $table" }

    override fun stats(table: String): Pair<Int, Long> {
        check(table)
        val sql = if (table == "messages") "SELECT COUNT(*), COALESCE(SUM(LENGTH(content)), 0) FROM messages" else "SELECT COUNT(*), COUNT(*) * 400 FROM $table"
        return db.query(sql).use { if (it.moveToFirst()) it.getInt(0) to it.getLong(1) else 0 to 0L }
    }

    override fun chatBytes(): Map<String, Long> =
        db.query("SELECT chatId, COALESCE(SUM(LENGTH(content)), 0) FROM messages GROUP BY chatId").use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getLong(1)) }
        }

    override fun rows(table: String): Sequence<JsonObject> {
        check(table)
        val order = if (table == "messages") "chatId, seq" else "id"
        return sequence {
            db.query("SELECT * FROM $table ORDER BY $order").use { cursor ->
                while (cursor.moveToNext()) yield(row(cursor))
            }
        }
    }

    private fun row(cursor: Cursor): JsonObject = JsonObject(
        buildMap {
            for (i in 0 until cursor.columnCount) {
                val value = when (cursor.getType(i)) {
                    Cursor.FIELD_TYPE_INTEGER -> JsonPrimitive(cursor.getLong(i))
                    Cursor.FIELD_TYPE_FLOAT -> JsonPrimitive(cursor.getDouble(i))
                    Cursor.FIELD_TYPE_STRING -> JsonPrimitive(cursor.getString(i))
                    else -> JsonNull
                }
                put(cursor.getColumnName(i), value)
            }
        },
    )

    override fun ids(table: String): Set<String> {
        check(table)
        return db.query("SELECT id FROM $table").use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    override fun upsert(table: String, row: JsonObject) {
        check(table)
        val values = ContentValues()
        row.forEach { (key, element) ->
            val value = element as? JsonPrimitive
            when {
                value == null || value is JsonNull -> values.putNull(key)
                value.isString -> values.put(key, value.content)
                else -> {
                    val whole = value.longOrNull
                    val fraction = value.doubleOrNull
                    when {
                        whole != null -> values.put(key, whole)
                        fraction != null -> values.put(key, fraction)
                        else -> values.put(key, value.content)
                    }
                }
            }
        }
        val id = (row["id"] as? JsonPrimitive)?.content
        // 不用 REPLACE：它先删旧行，卡 → 对话 → 楼层是级联删除，会把关联的对话一起删掉。有就改，没有才插。
        if (table != "messages" && id != null && db.update(table, SQLiteDatabase.CONFLICT_NONE, values, "id = ?", arrayOf(id)) > 0) return
        db.insert(table, SQLiteDatabase.CONFLICT_ABORT, values)
    }

    override fun deleteMessages(chatId: String) {
        db.delete("messages", "chatId = ?", arrayOf(chatId))
    }
}

/** [ApiPort] 的 ModelSettings 实现。 */
class ModelApiPort(private val models: ModelSettings) : ApiPort {
    override fun exportJson() = models.exportJson()
    override fun profileJson() = models.profileJson()
    override fun importProfile(json: String, policy: ConflictPolicy) = models.importProfile(json, policy)
    override fun hasProfile() = models.hasProfile()
    override fun keys(serviceIds: Set<String>) = models.serviceKeys(serviceIds)
    override fun import(json: String, policy: ConflictPolicy, keys: Map<String, String>) = models.importJson(json, policy, keys)
    override fun localIds() = models.localServiceIds()
    override fun count() = models.services.value.size
}

/** 界面用的一组现成入口：位置、Room 的库、ModelSettings 都从 [GoRPApp] 取。 */
class TransferEnv(val app: GoRPApp) {
    val layout = Layout(app.filesDir, File(app.applicationInfo.dataDir, "shared_prefs"), app.cacheDir)
    val db: DbPort get() = RoomDbPort(app.database.openHelper.writableDatabase)
    val api: ApiPort get() = ModelApiPort(app.settings)
    val dbVersion: Int get() = app.database.openHelper.writableDatabase.version
    val appVersion: String get() = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()
}
