package dev.gorp.app.data.store

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@Serializable
private data class StoreFixture(val version: Int, val text: String = "")

class JsonFileStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private fun store(file: File) = JsonFileStore(
        file = file,
        serializer = StoreFixture.serializer(),
        json = json,
        defaultValue = { StoreFixture(version = 0) },
    )

    @Test
    fun `missing document uses default without creating a file`() {
        val file = File(temporaryFolder.root, "state.json")
        assertEquals(StoreFixture(version = 0), store(file).read())
        assertEquals(false, file.exists())
    }

    @Test
    fun `update persists the complete document`() {
        val file = File(temporaryFolder.root, "state.json")
        val store = store(file)
        store.update { StoreFixture(version = it.version + 1, text = "hello") }
        store.update { it.copy(version = it.version + 1) }
        assertEquals(StoreFixture(version = 2, text = "hello"), store.read())
    }

    @Test
    fun `damaged primary recovers the last known good backup`() {
        val file = File(temporaryFolder.root, "state.json")
        val store = store(file)
        store.write(StoreFixture(version = 1, text = "retained"))
        store.write(StoreFixture(version = 2, text = "current"))
        file.writeText("{broken")
        assertEquals(StoreFixture(version = 1, text = "retained"), store.read())
    }

    @Test
    fun `damaged primary without backup is not treated as empty data`() {
        val file = File(temporaryFolder.root, "state.json")
        file.writeText("{broken")
        assertThrows(JsonStoreException::class.java) { store(file).read() }
    }

    @Test
    fun `malformed utf8 is rejected`() {
        val file = File(temporaryFolder.root, "state.json")
        file.writeBytes(byteArrayOf(0xC3.toByte()))
        assertThrows(JsonStoreException::class.java) { store(file).read() }
    }
}
