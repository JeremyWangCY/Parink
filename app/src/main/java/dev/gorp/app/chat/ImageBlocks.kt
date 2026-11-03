package dev.gorp.app.chat

import dev.gorp.app.data.image.Caption

/**
 * 正文里直接写好的出图块（NAI V4/V5 那种分角色提示词）：
 * ```
 * 【标题】
 * image###
 * Scene Composition: …;
 * Scene UC: …;
 * Character 1 Prompt: …;
 * Character 1 UC: …;
 * ###
 * ```
 * 前面可以带一段 <imgthink>…</imgthink> 出图思考。原文照存（模型下一轮要看自己之前的写法保持角色一致），
 * 显示时把思考和块去掉、在原处换成图；生成时不经过文字模型改写，直接按块出图。
 */
object ImageBlocks {
    data class Payload(val title: String, val scene: String, val sceneUc: String, val characters: List<Caption>)

    private val THINK = Regex("""<imgthink>[\s\S]*?(?:</imgthink>|$)""")
    /** 标题行（可选）+ 块；没收尾的块（还在流式输出）也吃到结尾。 */
    private val BLOCK = Regex("""(?:【([^】\n]{1,40})】[ \t]*\n\s*)?image###([\s\S]*?)(?:###|$)""")
    private val FIELD = Regex("""^\s*(Scene Composition|Scene UC|Character\s*(\d+)\s*(Prompt|UC))\s*[:：]\s*(.*)$""", RegexOption.IGNORE_CASE)

    /** 写完整了的块，按出现顺序。 */
    fun parse(text: String): List<Payload> = BLOCK.findAll(text.replace(THINK, ""))
        .filter { it.value.endsWith("###") && it.value.length > "image######".length }
        .mapNotNull { payload(it.groupValues[1], it.groupValues[2]) }
        .toList()

    private fun payload(title: String, body: String): Payload? {
        val fields = linkedMapOf<String, StringBuilder>()
        var current: StringBuilder? = null
        body.lines().forEach { line ->
            val match = FIELD.find(line)
            if (match != null) {
                val key = match.groupValues[2].takeIf(String::isNotEmpty)?.let { "c$it.${match.groupValues[3].lowercase()}" } ?: match.groupValues[1].lowercase()
                current = fields.getOrPut(key) { StringBuilder() }.append(match.groupValues[4])
            } else if (line.isNotBlank()) {
                current?.append('\n')?.append(line.trim())
            }
        }
        fun field(key: String) = fields[key]?.toString()?.trim()?.removeSuffix(";")?.trim().orEmpty()
        val scene = field("scene composition")
        if (scene.isEmpty()) return null
        val characters = fields.keys.mapNotNull { Regex("""c(\d+)\.prompt""").matchEntire(it)?.groupValues?.get(1)?.toInt() }.sorted()
            .map { id -> caption(field("c$id.prompt"), field("c$id.uc")) }
            .filter { it.prompt.isNotEmpty() }
        return Payload(title.trim(), scene, field("scene uc"), characters)
    }

    /** 角色栏写法对照 st-chatu8：`提示词|centers:0.3,0.5`；人数 tag 只该在场景里，角色栏里的 1girl/1boy 换成 girl/boy。 */
    private fun caption(prompt: String, uc: String): Caption {
        val center = Regex("""\|\s*centers?\s*[:：]\s*\[?\s*([\d.]+)\s*,\s*([\d.]+)""").find(prompt)
        val text = prompt.substringBefore('|').trim().replace(Regex("""\b1(girl|boy)\b""", RegexOption.IGNORE_CASE), "$1")
        fun coord(value: String?) = value?.toDoubleOrNull()?.coerceIn(0.0, 1.0)
        return Caption(text, uc, coord(center?.groupValues?.get(1)), coord(center?.groupValues?.get(2)))
    }

    /** 显示用：去掉思考，把每个块换成 [CardRegex.Segment.Image]（序号对应 [parse] 的下标）。 */
    fun split(text: String): List<CardRegex.Segment> {
        val source = text.replace(THINK, "")
        if (!source.contains("image###")) return listOf(CardRegex.Segment.Text(source)).filter { source.isNotBlank() }
        val segments = mutableListOf<CardRegex.Segment>()
        var start = 0
        var index = 0
        BLOCK.findAll(source).forEach { match ->
            source.substring(start, match.range.first).trim('\n').takeIf(String::isNotBlank)?.let { segments += CardRegex.Segment.Text(it) }
            if (match.value.endsWith("###")) segments += CardRegex.Segment.Image(index++, match.groupValues[1].trim())
            start = match.range.last + 1
        }
        source.substring(start).trim('\n').takeIf(String::isNotBlank)?.let { segments += CardRegex.Segment.Text(it) }
        return segments
    }

    /** 不支持分角色的接口：场景和各角色拼成一句。 */
    fun flatten(scene: String, characters: List<Caption>): String =
        (listOf(scene) + characters.map { it.prompt }).filter(String::isNotBlank).joinToString(", ")
}
