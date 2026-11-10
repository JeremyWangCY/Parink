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
        """SELECT c.id, c.title, c.updatedAt, c.cardId, IFNULL(k.name, c.title) AS cardName,
            (SELECT substr(content, 1, 2000) FROM messages m WHERE m.chatId = c.id ORDER BY seq DESC LIMIT 1) AS preview,
            (SELECT COUNT(*) FROM messages m WHERE m.chatId = c.id) AS floors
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

/**
 * 右手边楼层导航用的轻量行：只要 id、楼号和开头几十个字。
 * 几千楼全量正文是几十 MB，导航条用不着；截断的预览总共几百 KB，可以整局常驻。
 */
data class UserFloor(val id: Long, val seq: Int, val preview: String)

/** 正文搜索的轻量命中：楼号、谁说的、命中位置前后一小段。正文不整段读进来。 */
/** 一局里最新的一份变量快照：所在楼号（seq 连续，等于下标）和快照原文。 */
data class VariableSnapshot(val seq: Int, val variables: String)

data class FloorHit(val id: Long, val seq: Int, val role: String, val preview: String)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY seq")
    fun observe(chatId: String): Flow<List<MessageEntity>>

    /**
     * 只订阅最近 [limit] 楼。几千楼的对话整表订阅意味着每次落楼都要重发几百兆字符，
     * 界面还得把每一楼都排版、跑正则——真正压垮内存和帧率的是这里，不是数据库。
     * 更早的楼等用户上滑时用 [before] 再取，取到了也不进提示词。
     */
    @Query("SELECT * FROM (SELECT * FROM messages WHERE chatId = :chatId ORDER BY seq DESC LIMIT :limit) ORDER BY seq")
    fun observeTail(chatId: String, limit: Int): Flow<List<MessageEntity>>

    /** [beforeSeq] 之前的 [limit] 楼，按 seq 正序；上滑翻页用。 */
    @Query("SELECT * FROM (SELECT * FROM messages WHERE chatId = :chatId AND seq < :beforeSeq ORDER BY seq DESC LIMIT :limit) ORDER BY seq")
    suspend fun before(chatId: String, beforeSeq: Int, limit: Int): List<MessageEntity>

    /** 某一楼在这一局里的楼号（seq 连续，等于下标）。 */
    @Query("SELECT seq FROM messages WHERE id = :id")
    suspend fun seqOf(id: Long): Int?

    /** 楼层导航只需要楼号和开头几个字：几千楼不用把正文读进来。 */
    @Query("SELECT id, seq, substr(content, 1, 48) AS preview FROM messages WHERE chatId = :chatId AND role = 'user' ORDER BY seq")
    fun observeUserFloors(chatId: String): Flow<List<UserFloor>>

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY seq")
    suspend fun all(chatId: String): List<MessageEntity>

    /**
     * 按正文检索。几千楼 / 几十万字时这是全表扫描，所以只回前 [limit] 条、每条只带 160 字的预览；
     * 关键词里的 % 和 _ 由调用方转义（[dev.gorp.app.chat.FloorSearch.escape]）。
     */
    @Query(
        """SELECT id, seq, role, substr(content, max(1, instr(content, :q) - 24), 160) AS preview FROM messages
        WHERE chatId = :chatId AND content LIKE '%' || :pattern || '%' ESCAPE '\'
        ORDER BY seq DESC LIMIT :limit""",
    )
    suspend fun search(chatId: String, q: String, pattern: String, limit: Int): List<FloorHit>

    /** 只要楼号，不要正文：几千楼时省掉整表正文的读取和字符串分配。 */
    @Query("SELECT id FROM messages WHERE chatId = :chatId ORDER BY seq")
    suspend fun ids(chatId: String): List<Long>

    /** [ids] 的订阅版：状态面板只要楼号索引（换算「第 N 楼」、认活着的楼），不读正文。 */
    @Query("SELECT id FROM messages WHERE chatId = :chatId ORDER BY seq")
    fun observeIds(chatId: String): Flow<List<Long>>

    /** 最新一份变量快照（只读那一楼的 seq 和 variables 两列）；没有就是 null。 */
    @Query("SELECT seq, variables FROM messages WHERE chatId = :chatId AND variables IS NOT NULL ORDER BY seq DESC LIMIT 1")
    fun observeLatestVariables(chatId: String): Flow<VariableSnapshot?>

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

@Database(entities = [CardEntity::class, ChatEntity::class, MessageEntity::class], version = 2, exportSchema = true)
abstract class GoRPDatabase : RoomDatabase() {
    abstract fun cards(): CardDao
    abstract fun chats(): ChatDao
    abstract fun messages(): MessageDao

    companion object {
        fun open(context: Context): GoRPDatabase =
            Room.databaseBuilder(context, GoRPDatabase::class.java, "gorp.db").addMigrations(*DbMigrations.ALL.toTypedArray()).build()
    }
}
