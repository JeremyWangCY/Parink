package dev.gorp.app.template

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File

/** 全局变量（setGlobalVar 等）：所有卡、所有对话共享，不随楼层回退。存一个 JSON 文件。 */
class GlobalVariables(private val file: File) {
    private val lock = Mutex()

    suspend fun load(): JsonObject = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching { TemplateJson.decodeFromString(JsonObject.serializer(), file.readText()) }.getOrDefault(EMPTY)
        }
    }

    suspend fun save(values: JsonObject) = lock.withLock {
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(TemplateJson.encodeToString(JsonObject.serializer(), values))
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }
}
