package dev.gorp.app.data

import android.content.Context
import android.content.Intent
import dev.gorp.app.GoRPApp
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 整库备份：App 私有目录（卡、世界书、预设、插图、记忆……）、数据库和设置打成一个 zip。
 * API Key 不进备份（设置里的密文清空）。恢复会整个替换现有数据，然后重启 App；
 * 本机已有模型和插图设置时保留本机的，免得 Key 被清空。
 */
object Backup {
    private const val MARKER = "gorp-backup.json"
    private const val DB = "gorp.db"
    private val SECRET = Regex("(&quot;apiKey&quot;:&quot;)[^&]*(&quot;)")
    private val KEEP_LOCAL = setOf("model.xml", "image.xml")

    fun export(app: GoRPApp, out: OutputStream) {
        // WAL 里的改动先并回主库，备份只带 gorp.db 一个文件。
        app.database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MARKER))
            zip.write("""{"version":1,"at":${System.currentTimeMillis()}}""".toByteArray())
            zip.closeEntry()
            app.filesDir.walkTopDown().filter { it.isFile }.forEach { file -> zip.add("files/" + file.relativeTo(app.filesDir).invariantSeparatorsPath, file.readBytes()) }
            app.getDatabasePath(DB).takeIf { it.exists() }?.let { zip.add("databases/$DB", it.readBytes()) }
            prefsDir(app).listFiles().orEmpty().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                zip.add("shared_prefs/${file.name}", file.readText().replace(SECRET, "$1$2").toByteArray())
            }
        }
    }

    /** 校验并替换数据，成功后重启 App（这个函数正常情况下不会返回）。 */
    fun restore(app: GoRPApp, input: InputStream) {
        val staging = File(app.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        ZipInputStream(input.buffered()).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry ->
                val target = File(staging, entry.name)
                require(target.canonicalPath.startsWith(staging.canonicalPath + File.separator)) { "备份文件不对" }
                if (entry.isDirectory) target.mkdirs() else { target.parentFile?.mkdirs(); target.outputStream().use { zip.copyTo(it) } }
            }
        }
        require(File(staging, MARKER).exists() && File(staging, "databases/$DB").exists()) { "不是 GoRP 的备份文件" }

        app.database.close()
        app.filesDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        File(staging, "files").takeIf { it.exists() }?.copyRecursively(app.filesDir, overwrite = true)
        val db = app.getDatabasePath(DB)
        listOf("", "-wal", "-shm", "-journal").forEach { File(db.path + it).delete() }
        File(staging, "databases/$DB").copyTo(db, overwrite = true)
        val prefs = prefsDir(app).apply { mkdirs() }
        File(staging, "shared_prefs").listFiles().orEmpty().forEach { file ->
            val local = File(prefs, file.name)
            if (file.name in KEEP_LOCAL && local.exists()) return@forEach
            file.copyTo(local, overwrite = true)
        }
        staging.deleteRecursively()
        restart(app)
    }

    private fun restart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        context.startActivity(Intent.makeRestartActivityTask(launch.component))
        Runtime.getRuntime().exit(0)
    }

    private fun prefsDir(context: Context) = File(context.applicationInfo.dataDir, "shared_prefs")

    private fun ZipOutputStream.add(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }
}
