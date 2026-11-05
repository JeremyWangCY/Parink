package dev.gorp.app.data.memory

import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** JVM 单测用的 [SqlDriver]：sqlite-jdbc 的内存库。[TableSql.driver] 在非 Android 环境按类名找到它。 */
object JdbcSqlDriver : SqlDriver {
    override fun open(): SqlDb = JdbcDb(DriverManager.getConnection("jdbc:sqlite::memory:"))

    private class JdbcDb(private val connection: Connection) : SqlDb {
        override fun exec(sql: String) = wrap { connection.createStatement().use { it.execute(sql) }; Unit }

        override fun run(sql: String, args: List<Any?>): Int = wrap {
            connection.prepareStatement(sql).use { statement ->
                args.forEachIndexed { i, value -> statement.setObject(i + 1, value) }
                statement.executeUpdate()
            }
        }

        override fun query(sql: String): SqlResult = wrap {
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { rs ->
                    val meta = rs.metaData
                    val columns = (1..meta.columnCount).map { meta.getColumnLabel(it) }
                    val rows = mutableListOf<List<String?>>()
                    while (rs.next()) {
                        rows += columns.indices.map { i ->
                            when (val value = rs.getObject(i + 1)) {
                                null -> null
                                is ByteArray -> "[BLOB]"
                                is Int -> value.toLong().toString()
                                else -> value.toString()
                            }
                        }
                    }
                    SqlResult(columns, rows)
                }
            }
        }

        override fun <T> transaction(block: () -> T): T {
            connection.autoCommit = false
            try {
                val result = block()
                connection.commit()
                return result
            } catch (e: Throwable) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }

        override fun close() = connection.close()

        private inline fun <T> wrap(block: () -> T): T = try {
            block()
        } catch (e: SQLException) {
            // sqlite-jdbc 的消息形如「[SQLITE_CONSTRAINT_CHECK] A CHECK constraint failed (CHECK constraint failed: importance)」，取括号里的原话。
            val message = e.message.orEmpty()
            val inner = if (message.startsWith("[") && message.endsWith(")")) message.substringAfter(" (").dropLast(1) else message
            throw SqlException(inner.trim())
        }
    }
}
