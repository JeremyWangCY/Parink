package dev.gorp.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 角色卡库里的一张卡。卡的原始 JSON 与封面存文件（cards/<id>/），这里只放列表要用的摘要。
 * [sourceSha256] 是导入文件的摘要，[cardSha256] 是导入时卡 JSON 的摘要：两者都没变才算"同一张卡再导入"。
 */
@Entity(tableName = "cards", indices = [Index("sourceSha256")])
data class CardEntity(
    @PrimaryKey val id: String,
    val name: String,
    val creator: String,
    val tags: String,
    val hasCover: Boolean,
    val sourceSha256: String,
    val cardSha256: String,
    val importedAt: Long,
    val updatedAt: Long,
)

/** 一局游戏：绑定一张卡，消息按 [MessageEntity.seq] 排列。 */
@Entity(
    tableName = "chats",
    foreignKeys = [ForeignKey(entity = CardEntity::class, parentColumns = ["id"], childColumns = ["cardId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("cardId")],
)
data class ChatEntity(
    @PrimaryKey val id: String,
    val cardId: String,
    val title: String,
    val openingId: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 一楼消息。role 取 user / assistant / opening（开场白）。
 * [variables] 是该楼结算后的 MVU 变量快照（JSON），没有变量的卡为 null。
 * [swipes] 是重新生成留下的各个版本（[dev.gorp.app.chat.Swipes] 的 JSON），[swipeId] 是当前显示哪一个；没重写过为 null。
 */
@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(entity = ChatEntity::class, parentColumns = ["id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["chatId", "seq"], unique = true)],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chatId: String,
    val seq: Int,
    val role: String,
    val content: String,
    val createdAt: Long,
    val variables: String? = null,
    val swipes: String? = null,
    val swipeId: Int = 0,
)

/** 对话列表的一行：最后一楼的内容做预览。 */
data class RecentChat(
    val id: String, val title: String, val updatedAt: Long, val cardId: String, val cardName: String,
    /** 最近 6 楼正文的前段，用 char(30) / char(31) 拼成一串（见 OpeningPreview.chatLine）；只有标签的楼往前找有正文的。 */
    val preview: String? = null,
    val floors: Int = 0,
)

data class ChatSummary(val id: String, val title: String, val updatedAt: Long, val preview: String?, val floors: Int)
