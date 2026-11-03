package dev.gorp.app.chat

import java.util.Base64

/**
 * 把对话导出成一页 HTML 小说：玩家的话缩成一行引语，角色的正文按段排，插图按锚点插回原处（base64 内嵌，单文件好分享）。
 * 浏览器打开即可读，也能用「打印 → 另存为 PDF」。
 */
object NovelExport {
    data class Picture(val anchor: String?, val bytes: ByteArray, val mime: String = "image/png")

    data class Floor(val user: Boolean, val text: String, val pictures: List<Picture> = emptyList())

    fun html(title: String, userName: String, floors: List<Floor>): String = buildString {
        append("<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
        append("<title>").append(escape(title)).append("</title><style>")
        append("body{max-width:40em;margin:0 auto;padding:2em 1.2em;font:18px/1.9 serif;color:#222;background:#fbf8f1}")
        append("h1{text-align:center;font-weight:normal;margin-bottom:2em}p{text-indent:2em;margin:.4em 0}")
        append(".you{text-indent:0;color:#777;font-style:italic;margin:1.4em 0}figure{margin:1.4em 0;text-align:center}img{max-width:100%;border-radius:6px}")
        append("@media(prefers-color-scheme:dark){body{background:#1b1a17;color:#ddd}.you{color:#999}}")
        append("</style></head><body><h1>").append(escape(title)).append("</h1>\n")
        for (floor in floors) {
            if (floor.user) {
                floor.text.trim().takeIf(String::isNotEmpty)?.let { append("<p class=\"you\">").append(escape(userName.ifBlank { "我" })).append("：").append(escape(it.replace('\n', ' '))).append("</p>\n") }
                continue
            }
            val pending = floor.pictures.toMutableList()
            for (paragraph in Illustrator.paragraphs(floor.text)) {
                append("<p>").append(escape(paragraph)).append("</p>\n")
                pending.filter { picture -> picture.anchor?.trim()?.takeIf { it.length >= 4 }?.let { paragraph.contains(it) || paragraph.endsWith(it.takeLast(12)) } == true }.forEach { picture ->
                    figure(picture)
                    pending.remove(picture)
                }
            }
            pending.forEach { figure(it) }
        }
        append("</body></html>")
    }

    private fun StringBuilder.figure(picture: Picture) {
        append("<figure><img alt=\"\" src=\"data:").append(picture.mime).append(";base64,").append(Base64.getEncoder().encodeToString(picture.bytes)).append("\"></figure>\n")
    }

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
