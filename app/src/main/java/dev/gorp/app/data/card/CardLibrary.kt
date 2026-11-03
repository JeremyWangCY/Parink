package dev.gorp.app.data.card

import dev.gorp.app.data.db.CardDao
import dev.gorp.app.data.db.CardEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * 角色卡库：cards/<id>/card.json 是卡的原始 JSON（权威），cover 是封面原图。
 * 同一个文件再导入、且库里那张卡没改过时，直接返回已有的卡（dsh-tavern card-import-identity.js）。
 */
class CardLibrary(private val root: File, private val dao: CardDao) {
    class Imported(val card: CardEntity, val duplicate: Boolean)

    fun observe(): Flow<List<CardEntity>> = dao.observeAll()

    fun coverFile(id: String) = File(dir(id), COVER)

    suspend fun import(bytes: ByteArray): Imported = withContext(Dispatchers.IO) {
        val sourceSha256 = sha256(bytes)
        dao.findBySource(sourceSha256).firstOrNull { existing ->
            File(dir(existing.id), CARD).takeIf { it.exists() }?.let { sha256(it.readBytes()) } == existing.cardSha256
        }?.let { return@withContext Imported(it, duplicate = true) }

        val file = CardFiles.read(bytes)
        val id = UUID.randomUUID().toString()
        val dir = dir(id).apply { mkdirs() }
        val cardBytes = file.json.toByteArray()
        try {
            File(dir, CARD).writeBytes(cardBytes)
            file.cover?.let { File(dir, COVER).writeBytes(it) }
            val now = System.currentTimeMillis()
            val entity = CardEntity(
                id = id,
                name = file.card.name,
                creator = file.card.creator,
                tags = file.card.tags.joinToString(","),
                hasCover = file.cover != null,
                sourceSha256 = sourceSha256,
                cardSha256 = sha256(cardBytes),
                importedAt = now,
                updatedAt = now,
            )
            dao.insert(entity)
            Imported(entity, duplicate = false)
        } catch (error: Throwable) {
            dir.deleteRecursively()
            throw error
        }
    }

    suspend fun load(id: String): CharacterCard = withContext(Dispatchers.IO) {
        val text = File(dir(id), CARD).readText()
        CardFiles.read(text.toByteArray()).card
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        dao.delete(id)
        dir(id).deleteRecursively()
    }

    private fun dir(id: String) = File(root, id)

    private companion object {
        const val CARD = "card.json"
        const val COVER = "cover"

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
