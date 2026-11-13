package dev.gorp.app.data

import android.content.Context
import android.content.Intent
import dev.gorp.app.GoRPApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 整库备份：App 私有目录（卡、世界书、预设、插图、记忆……）、数据库和设置打成一个 zip。
 * API Key 不进备份（设置里的密文清空）。恢复会整个替换现有数据，然后重启 App；
 * 本机已有模型和插图设置时保留本机的，免得 Key 被清空。
 *
 * 导出逐个文件流式拷贝，插图再多也不整文件读进内存。备份标记里写数据库版本，恢复时备份比本机新就拒绝（请先升级 App）。
 * 恢复先整个解到 cacheDir/restore 校验，再把现有数据挪到 cacheDir/rollback，最后整体换入；换入任何一步失败都挪回原样。
 */
object Backup {
    private const val MARKER = "gorp-backup.json"
    private const val DB = "gorp.db"
    private const val FORMAT = 2
    private val SECRET = Regex("(&quot;apiKey&quot;:&quot;)[^&]*(&quot;)")
    private val KEEP_LOCAL = setOf("model.xml", "image.xml")

    /** 本机自己的东西，不进备份，恢复时也留着本机的：崩溃记录。 */
    private val LOCAL_ONLY = setOf("crash")
    private val DB_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
    private val json = Json { ignoreUnknownKeys = true }

    /** 备份和恢复要动的几个位置。测试里换成临时目录。 */
    data class Layout(val files: File, val db: File, val prefs: File, val cache: File)

    /** 备份里的标记。老备份（第 1 版）没有 dbVersion，就读库文件头里的版本号。 */
    data class Marker(val format: Int, val dbVersion: Int?)

    private fun layout(app: GoRPApp) = Layout(app.filesDir, app.getDatabasePath(DB), prefsDir(app), app.cacheDir)

    fun export(app: GoRPApp, out: OutputStream) {
        // WAL 里的改动先并回主库，备份只带 gorp.db 一个文件。
        val db = app.database.openHelper.writableDatabase
        db.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }
        write(layout(app), db.version, out)
    }

    /** 打包：标记、files/、databases/gorp.db、shared_prefs/（Key 清空）。文件逐个流式写入。 */
    fun write(layout: Layout, dbVersion: Int, out: OutputStream, now: Long = System.currentTimeMillis()) {
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MARKER))
            zip.write("""{"version":$FORMAT,"dbVersion":$dbVersion,"at":$now}""".toByteArray())
            zip.closeEntry()
            layout.files.walkTopDown()
                .onEnter { dir -> dir == layout.files || dir.relativeTo(layout.files).invariantSeparatorsPath.substringBefore('/') !in LOCAL_ONLY }
                .filter { it.isFile }
                .forEach { file -> zip.addFile("files/" + file.relativeTo(layout.files).invariantSeparatorsPath, file) }
            layout.db.takeIf { it.exists() }?.let { zip.addFile("databases/$DB", it) }
            // 设置文件都很小，读成文字清掉 Key 再写。
            layout.prefs.listFiles().orEmpty().filter { it.isFile && it.extension == "xml" }.sortedBy { it.name }.forEach { file ->
                zip.putNextEntry(ZipEntry("shared_prefs/${file.name}"))
                zip.write(file.readText().replace(SECRET, "$1$2").toByteArray())
                zip.closeEntry()
            }
        }
    }

    /** 校验并替换数据，成功后重启 App（这个函数正常情况下不会返回）。 */
    fun restore(app: GoRPApp, input: InputStream) {
        val layout = layout(app)
        val local = app.database.openHelper.readableDatabase.version
        val staging = unpack(input, layout.cache, local)
        app.database.close()
        install(staging, layout)
        restart(app)
    }

    /**
     * 解到 cache/restore 并校验：路径不许跑出目录，必须有标记和库文件，库版本不能比本机 [localDbVersion] 新。
     * 返回解好的目录；不合格就删掉它并抛出。
     */
    fun unpack(input: InputStream, cache: File, localDbVersion: Int): File {
        val staging = File(cache, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            val root = staging.canonicalPath + File.separator
            ZipInputStream(input.buffered()).use { zip ->
                try {
                    generateSequence { zip.nextEntry }.forEach { entry ->
                        val target = File(staging, entry.name)
                        if (!target.canonicalPath.startsWith(root)) throw IOException("备份文件不对：里面有跑出目录的路径")
                        if (entry.isDirectory) target.mkdirs() else { target.parentFile?.mkdirs(); target.outputStream().use { zip.copyTo(it) } }
                    }
                } catch (e: ZipException) {
                    // 真机上 `../` 这类条目在解压时就被系统拒掉（SafeZipPathValidatorCallback），
                    // 抛的是英文 ZipException，上面那条中文判断轮不到；其它解压错误（包坏了、没传完）也从这走。
                    throw IOException(
                        if (e.message?.contains("zip entry path") == true) "备份文件不对：里面有跑出目录的路径"
                        else "备份文件坏了，重新导出一份再试",
                    )
                } catch (e: EOFException) {
                    // 传到一半断掉：条目头在，内容不够。
                    throw IOException("备份文件不完整（可能没传完），重新导出一份再试")
                }
            }
            val markerFile = File(staging, MARKER)
            val dbFile = File(staging, "databases/$DB")
            if (!markerFile.exists() || !dbFile.exists()) throw IOException("不是 GoRP 的备份文件")
            val marker = marker(markerFile.readText())
            val version = marker.dbVersion ?: sqliteVersion(dbFile)
            if (version != null && version > localDbVersion) {
                throw IOException("这份备份来自更新版本的 GoRP（数据库第 $version 版，本机第 $localDbVersion 版），请先升级 App 再恢复")
            }
            return staging
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    fun marker(text: String): Marker {
        val obj = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return Marker(1, null)
        return Marker((obj["version"] as? JsonPrimitive)?.intOrNull ?: 1, (obj["dbVersion"] as? JsonPrimitive)?.intOrNull)
    }

    /** SQLite 文件头第 60 字节起的 4 字节（大端）是 user_version，Room 把库版本写在这里。读不出返回 null。 */
    fun sqliteVersion(file: File): Int? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(16)
            raf.readFully(head)
            if (String(head, 0, 15, Charsets.US_ASCII) != "SQLite format 3") return null
            raf.seek(60)
            raf.readInt()
        }
    }.getOrNull()

    /**
     * 换入：现有 files（崩溃记录除外）和库文件挪到 cache/rollback，要被覆盖的设置先复制一份过去，再把 [staging] 整体拷进来。
     * 任一步失败：清掉拷了一半的，把 rollback 里的挪回去，原样抛出。[step] 在每步之前调用，测试用它在中途注入失败。
     */
    fun install(staging: File, layout: Layout, step: (String) -> Unit = {}) {
        val rollback = File(layout.cache, "rollback").apply { deleteRecursively(); mkdirs() }
        val savedFiles = File(rollback, "files").apply { mkdirs() }
        val savedDb = File(rollback, "databases").apply { mkdirs() }
        val savedPrefs = File(rollback, "shared_prefs").apply { mkdirs() }
        val newPrefs = mutableListOf<File>()
        // 挪完之前出错，目录里剩下的还是原件，不能清。
        var moved = false
        val incomingPrefs = File(staging, "shared_prefs").listFiles().orEmpty().filter { it.isFile }
            .filterNot { it.name in KEEP_LOCAL && File(layout.prefs, it.name).exists() }
        try {
            step("move")
            layout.files.mkdirs()
            layout.files.listFiles().orEmpty().filter { it.name !in LOCAL_ONLY }.forEach { move(it, File(savedFiles, it.name)) }
            DB_SUFFIXES.map { File(layout.db.path + it) }.filter { it.exists() }.forEach { move(it, File(savedDb, it.name)) }
            incomingPrefs.forEach { file ->
                val local = File(layout.prefs, file.name)
                if (local.exists()) local.copyTo(File(savedPrefs, file.name), overwrite = true) else newPrefs += local
            }
            moved = true

            step("files")
            File(staging, "files").listFiles().orEmpty().filter { it.name !in LOCAL_ONLY }.forEach { it.copyRecursively(File(layout.files, it.name), overwrite = true) }
            step("db")
            layout.db.parentFile?.mkdirs()
            File(staging, "databases/$DB").copyTo(layout.db, overwrite = true)
            step("prefs")
            layout.prefs.mkdirs()
            incomingPrefs.forEach { it.copyTo(File(layout.prefs, it.name), overwrite = true) }
            step("done")
        } catch (e: Exception) {
            runCatching {
                if (moved) layout.files.listFiles().orEmpty().filter { it.name !in LOCAL_ONLY }.forEach { it.deleteRecursively() }
                savedFiles.listFiles().orEmpty().forEach { move(it, File(layout.files, it.name)) }
                if (moved) DB_SUFFIXES.forEach { File(layout.db.path + it).delete() }
                savedDb.listFiles().orEmpty().forEach { move(it, File(layout.db.parentFile, it.name)) }
                savedPrefs.listFiles().orEmpty().forEach { it.copyTo(File(layout.prefs, it.name), overwrite = true) }
                newPrefs.forEach { it.delete() }
            }.onSuccess { rollback.deleteRecursively() }
            staging.deleteRecursively()
            throw IOException("恢复失败，已退回原来的数据：${e.message ?: e.javaClass.simpleName}", e)
        }
        staging.deleteRecursively()
        rollback.deleteRecursively()
    }

    /** 挪动：同一分区直接改名，改名不成就复制后删掉原件。 */
    private fun move(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (to.exists()) to.deleteRecursively()
        if (from.renameTo(to)) return
        if (!from.copyRecursively(to, overwrite = true)) throw IOException("挪不动 ${from.name}")
        from.deleteRecursively()
    }

    /** 重启 App（导入、恢复后让所有缓存重新读盘）。 */
    fun restart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        context.startActivity(Intent.makeRestartActivityTask(launch.component))
        Runtime.getRuntime().exit(0)
    }

    private fun prefsDir(context: Context) = File(context.applicationInfo.dataDir, "shared_prefs")

    private fun ZipOutputStream.addFile(name: String, file: File) {
        putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(this) }
        closeEntry()
    }
}
