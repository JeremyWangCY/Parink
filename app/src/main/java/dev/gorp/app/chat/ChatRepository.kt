package dev.gorp.app.chat

import androidx.room.withTransaction
import dev.gorp.app.data.db.ChatEntity
import dev.gorp.app.data.db.ChatStateEntity
import dev.gorp.app.data.db.GoRPDatabase
import dev.gorp.app.data.db.MessageEntity
import java.util.UUID

/** All multi-step chat writes are committed as one Room transaction. */
class ChatRepository(private val db: GoRPDatabase) {

    suspend fun create(cardId: String, title: String, opening: String): ChatEntity = db.withTransaction {
        val id = UUID.randomUUID().toString()
        val chat = ChatEntity(
            id = id,
            cardId = cardId,
            title = title.ifBlank { "新对话" },
            floor = if (opening.isBlank()) 0 else 1,
            updatedAt = System.currentTimeMillis(),
        )
        db.chats().insert(chat)
        if (opening.isNotBlank()) {
            db.messages().insert(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    chatId = id,
                    seq = 1,
                    role = "assistant",
                    content = opening,
                ),
            )
            db.states().insert(ChatStateEntity(chatId = id, floor = 1))
        }
        chat
    }

    suspend fun importChat(chat: ChatEntity, floors: List<Pair<String, String>>): ChatEntity = db.withTransaction {
        db.chats().insert(chat)
        floors.forEachIndexed { index, (role, content) ->
            db.messages().insert(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    chatId = chat.id,
                    seq = index + 1,
                    role = role,
                    content = content,
                ),
            )
        }
        chat
    }

    suspend fun append(
        chatId: String,
        role: String,
        content: String,
        variablesJson: String = "{}",
    ): MessageEntity = db.withTransaction {
        val seq = db.messages().lastSeq(chatId) + 1
        val message = MessageEntity(
            id = UUID.randomUUID().toString(),
            chatId = chatId,
            seq = seq,
            role = role,
            content = content,
            variablesJson = variablesJson,
        )
        db.messages().insert(message)
        touch(chatId, seq)
        message
    }

    /**
     * A generated replacement is published only after text exists. The previous current
     * response remains durable until this transaction and is retained as a swipe.
     */
    suspend fun commitGenerated(
        chatId: String,
        seq: Int,
        replace: MessageEntity?,
        text: String,
    ): MessageEntity = db.withTransaction {
        val message = if (replace == null) {
            MessageEntity(
                id = UUID.randomUUID().toString(),
                chatId = chatId,
                seq = db.messages().lastSeq(chatId) + 1,
                role = "assistant",
                content = text,
            )
        } else {
            replace.copy(
                content = text,
                variablesJson = "{}",
                swipes = Swipes.encode(Swipes.decode(replace.swipes) + replace.content),
                createdAt = System.currentTimeMillis(),
            )
        }
        if (replace == null) {
            db.messages().insert(message)
        } else {
            db.messages().update(message)
            db.states().truncateFrom(chatId, seq)
        }
        touch(chatId, message.seq)
        message
    }

    suspend fun truncateFrom(chatId: String, seq: Int) = db.withTransaction {
        db.messages().truncateFrom(chatId, seq)
        db.states().truncateFrom(chatId, seq)
        touch(chatId, (seq - 1).coerceAtLeast(0))
    }

    private suspend fun touch(chatId: String, floor: Int) {
        db.chats().get(chatId)?.let { chat ->
            db.chats().update(chat.copy(floor = floor, updatedAt = System.currentTimeMillis()))
        }
    }
}
