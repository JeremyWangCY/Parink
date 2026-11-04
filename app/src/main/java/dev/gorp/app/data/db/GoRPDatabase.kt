package dev.gorp.app.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface CardDao {
    @Query("SELECT * FROM cards ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<CardEntity>>

    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun get(id: String): CardEntity?

    @Query("SELECT * FROM cards WHERE sourceSha256 = :sha256")
    suspend fun findBySource(sha256: String): List<CardEntity>

    @Insert
    suspend fun insert(card: CardEntity)

    @Query("DELETE FROM cards WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ChatDao {
    @Query(
        """SELECT c.id, c.title, c.updatedAt,
            (SELECT content FROM messages m WHERE m.chatId = c.id ORDER BY seq DESC LIMIT 1) AS preview,
            (SELECT COUNT(*) FROM messages m WHERE m.chatId = c.id) AS floors
        FROM chats c WHERE c.cardId = :cardId ORDER BY c.updatedAt DESC""",
    )
    fun observeForCard(cardId: String): Flow<List<ChatSummary>>

    /** 所有卡的对话，最近的在前；首页抽屉用。 */
    @Query(
        """SELECT c.id, c.title, c.updatedAt, c.cardId, IFNULL(k.name, c.title) AS cardName
        FROM chats c LEFT JOIN cards k ON k.id = c.cardId ORDER BY c.updatedAt DESC LIMIT 200""",
    )
    fun observeRecent(): Flow<List<RecentChat>>

    @Query("SELECT * FROM chats WHERE id = :id")
    suspend fun get(id: String): ChatEntity?

    @Query("SELECT * FROM chats WHERE cardId = :cardId")
    suspend fun forCard(cardId: String): List<ChatEntity>

    @Insert
    suspend fun insert(chat: ChatEntity)

    @Query("UPDATE chats SET updatedAt = :at WHERE id = :id")
    suspend fun touch(id: String, at: Long)

    @Query("UPDATE chats SET openingId = :openingId, title = :title WHERE id = :id")
    suspend fun setOpening(id: String, openingId: String, title: String)

    @Query("DELETE FROM chats WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY seq")
    fun observe(chatId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY seq")
    suspend fun all(chatId: String): List<MessageEntity>

    /** 只要楼号，不要正文：几千楼时省掉整表正文的读取和字符串分配。 */
    @Query("SELECT id FROM messages WHERE chatId = :chatId ORDER BY seq")
    suspend fun ids(chatId: String): List<Long>

    /** 最近 [limit] 楼的窗口（按 seq 正序返回，含 [swipes]）；几千楼的对话只读尾巴，不再整表读一遍。 */
    @Query("SELECT * FROM (SELECT * FROM messages WHERE chatId = :chatId ORDER BY seq DESC LIMIT :limit) ORDER BY seq")
    suspend fun tail(chatId: String, limit: Int): List<MessageEntity>

    @Query("SELECT COALESCE(MAX(seq), -1) FROM messages WHERE chatId = :chatId")
    suspend fun lastSeq(chatId: String): Int

    @Insert
    suspend fun insert(message: MessageEntity): Long

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: Long): MessageEntity?

    @Query("UPDATE messages SET content = :content WHERE id = :id")
    suspend fun updateContent(id: Long, content: String)

    @Query("UPDATE messages SET variables = :variables WHERE id = :id")
    suspend fun updateVariables(id: Long, variables: String?)

    @Query("UPDATE messages SET content = :content, variables = :variables, swipes = :swipes, swipeId = :swipeId WHERE id = :id")
    suspend fun updateSwipe(id: Long, content: String, variables: String?, swipes: String?, swipeId: Int)

    @Query("DELETE FROM messages WHERE chatId = :chatId AND seq >= :seq")
    suspend fun truncate(chatId: String, seq: Int)
}

@Database(entities = [CardEntity::class, ChatEntity::class, MessageEntity::class], version = 2, exportSchema = false)
abstract class GoRPDatabase : RoomDatabase() {
    abstract fun cards(): CardDao
    abstract fun chats(): ChatDao
    abstract fun messages(): MessageDao

    companion object {
        fun open(context: Context): GoRPDatabase =
            Room.databaseBuilder(context, GoRPDatabase::class.java, "gorp.db").addMigrations(SWIPES).build()

        /** 1 → 2：楼层加上重新生成的各版本。 */
        private val SWIPES = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN swipes TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN swipeId INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
