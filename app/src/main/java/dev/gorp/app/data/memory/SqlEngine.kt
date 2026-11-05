package dev.gorp.app.data.memory

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement

/**
 * 记录表的 SQL 执行引擎：只是一个临时的内存 SQLite 库，持久格式仍是按楼层的 [TableData] JSON 快照。
 * 抽成接口是因为 JVM 单测里没有 Android 的 SQLite：App 用 [AndroidSqlDriver]，单测用 sqlite-jdbc 实现同一接口。
 */
interface SqlDriver {
    fun open(): SqlDb
}

/** 一个打开的内存库。所有出错都包成 [SqlException]，消息是 SQLite 的原话（如「CHECK constraint failed: importance」）。 */
interface SqlDb : AutoCloseable {
    /** 不返回行、不关心改了几行的语句：建表、PRAGMA。 */
    fun exec(sql: String)

    /** 执行一条增删改，返回改动的行数（sqlite3_changes）。 */
    fun run(sql: String, args: List<Any?> = emptyList()): Int

    /** 执行一条查询。值一律转成文本，NULL 为 null。 */
    fun query(sql: String): SqlResult

    /** 在一个事务里跑 [block]：抛异常就整体回滚。 */
    fun <T> transaction(block: () -> T): T

    override fun close()
}

class SqlResult(val columns: List<String>, val rows: List<List<String?>>)

class SqlException(message: String) : IllegalArgumentException(message)

/** Android 自带的 SQLite（API 26 起是 3.18）。不需要 Context：直接开 :memory:。 */
object AndroidSqlDriver : SqlDriver {
    override fun open(): SqlDb = AndroidDb(
        // 不要本地化排序：否则每次打开都会建 android_metadata 表、加载 ICU。
        SQLiteDatabase.openDatabase(":memory:", null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS),
    )

    private class AndroidDb(private val db: SQLiteDatabase) : SqlDb {
        override fun exec(sql: String) = wrap { db.execSQL(sql) }

        override fun run(sql: String, args: List<Any?>): Int = wrap {
            val statement = db.compileStatement(sql)
            try {
                args.forEachIndexed { i, value -> bind(statement, i + 1, value) }
                statement.executeUpdateDelete()
            } finally {
                statement.close()
            }
        }

        override fun query(sql: String): SqlResult = wrap {
            db.rawQuery(sql, null).use { cursor ->
                val columns = cursor.columnNames.toList()
                val rows = mutableListOf<List<String?>>()
                while (cursor.moveToNext()) rows += columns.indices.map { cursor.text(it) }
                SqlResult(columns, rows)
            }
        }

        // 不能用 Android 的嵌套事务模拟 SAVEPOINT（子事务失败会连带整个外层失败），所以每条语句自己一个事务，
        // 外面不再包一层：内存库里这和「每条一个 SAVEPOINT」效果一样。
        override fun <T> transaction(block: () -> T): T {
            wrap { db.beginTransaction() }
            try {
                val result = block()
                db.setTransactionSuccessful()
                return result
            } finally {
                wrap { db.endTransaction() }
            }
        }

        override fun close() = db.close()

        private fun bind(statement: SQLiteStatement, index: Int, value: Any?) = when (value) {
            null -> statement.bindNull(index)
            is Long -> statement.bindLong(index, value)
            is Int -> statement.bindLong(index, value.toLong())
            is Double -> statement.bindDouble(index, value)
            else -> statement.bindString(index, value.toString())
        }

        private fun Cursor.text(i: Int): String? = when (getType(i)) {
            Cursor.FIELD_TYPE_NULL -> null
            Cursor.FIELD_TYPE_INTEGER -> getLong(i).toString()
            Cursor.FIELD_TYPE_FLOAT -> getDouble(i).toString()
            Cursor.FIELD_TYPE_BLOB -> "[BLOB]"
            else -> getString(i)
        }

        private inline fun <T> wrap(block: () -> T): T = try {
            block()
        } catch (e: android.database.SQLException) {
            // Android 的消息形如「CHECK constraint failed: importance (code 275 SQLITE_CONSTRAINT_CHECK)」，去掉错误码那截。
            throw SqlException(e.message.orEmpty().substringBefore(" (code").substringBefore("\n").trim().ifBlank { e.javaClass.simpleName })
        }
    }
}
