package dev.gorp.app.data.store

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/** A small JSON document with strict decoding, atomic publication and one last-known-good backup. */
class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val json: Json,
    private val defaultValue: () -> T,
) {
    private val backup = File(file.parentFile, "${file.name}.bak")
    private val temporary = File(file.parentFile, "${file.name}.tmp")
    private val backupTemporary = File(file.parentFile, "${file.name}.bak.tmp")
    private val lock = locks.getOrPut(file.absolutePath) { Any() }

    fun read(): T = synchronized(lock) { readLocked() }

    fun write(value: T) = synchronized(lock) { writeLocked(value) }

    fun update(transform: (T) -> T): T = synchronized(lock) {
        val updated = transform(readLocked())
        writeLocked(updated)
        updated
    }

    private fun readLocked(): T {
        if (file.exists()) {
            try {
                return decode(file)
            } catch (primaryError: Exception) {
                if (backup.exists()) {
                    try {
                        return decode(backup)
                    } catch (backupError: Exception) {
                        primaryError.addSuppressed(backupError)
                    }
                }
                throw JsonStoreException("JSON 文档及其备份均不可读取：${file.name}", primaryError)
            }
        }
        if (backup.exists()) {
            try {
                return decode(backup)
            } catch (backupError: Exception) {
                throw JsonStoreException("JSON 备份不可读取：${backup.name}", backupError)
            }
        }
        return defaultValue()
    }

    private fun writeLocked(value: T) {
        val parent = file.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
            throw JsonStoreException("无法创建 JSON 目录：${parent.absolutePath}")
        }
        val encoded = json.encodeToString(serializer, value)
        try {
            // Never replace a good backup with a primary document that no longer decodes.
            if (file.exists() && runCatching { decode(file) }.isSuccess) {
                writeBytes(backupTemporary, file.readBytes())
                publish(backupTemporary, backup)
            }
            writeBytes(temporary, encoded.toByteArray(Charsets.UTF_8))
            publish(temporary, file)
        } finally {
            temporary.delete()
            backupTemporary.delete()
        }
    }

    private fun decode(source: File): T = json.decodeFromString(serializer, strictUtf8(source))

    private fun strictUtf8(source: File): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(source.readBytes())).toString()
    }

    private fun writeBytes(target: File, bytes: ByteArray) {
        FileOutputStream(target).use { output ->
            output.write(bytes)
            output.flush()
            output.fd.sync()
        }
    }

    private fun publish(source: File, target: File) {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private companion object {
        val locks = ConcurrentHashMap<String, Any>()
    }
}

class JsonStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)
