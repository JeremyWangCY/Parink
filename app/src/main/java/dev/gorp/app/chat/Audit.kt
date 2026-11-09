package dev.gorp.app.chat

import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 验收：一轮跑完之后单独读一遍，看正文、变量、记录表、插图这四样对不对得上。
 * 和评审分工不同：评审改正文（所以必须在落楼前），验收只读（所以放最后），只报告不动任何东西。
 * 报告里的动作由引擎在一轮末尾自动执行（只做一轮，不再验第二次），面板只是回看，不弹给玩家。
 */
object Audit {
    /** 报告里的一件要做的事：[kind] 决定面板上给哪个按钮。 */
    data class Action(val kind: String, val target: String, val why: String) {
        val fix: Fix? get() = of(kind)
    }

    data class Report(val score: Int, val issues: List<String>, val actions: List<Action>)

    /** 能一键重做的三样：记录表、变量（连带表整楼重算）、插图。 */
    enum class Fix { Tables, Variables, Image }

    const val TABLES = "tables"
    const val VARIABLES = "variables"
    const val IMAGE = "image"

    /** 分数到这个数才算四样对得上；低于它面板上的分数标红。 */
    const val HEALTHY = 8

    private val KIND_TABLES = setOf(TABLES, "table", "sheet")
    private val KIND_VARIABLES = setOf(VARIABLES, "variable", "mvu")
    private val KIND_IMAGE = setOf(IMAGE, "illustration", "picture")

    internal fun of(kind: String): Fix? = when {
        kind in KIND_TABLES -> Fix.Tables
        kind in KIND_VARIABLES -> Fix.Variables
        kind in KIND_IMAGE -> Fix.Image
        else -> null
    }

    const val SYSTEM = """你是这一楼的核对员。正文、变量、记录表、插图都已经产出，你只负责找出它们对不上的地方，不评价文笔，不改任何东西。
怎么查：
- 正文里明确发生的事：受伤、得到或失去物品、换地点、时间推进、人物关系变化。该记进表或变量的有没有记；
- 同一个状态在变量和表里写法不同时，数值和描述是否一致（变量里体力 2，表里却写满血，就是不一致）；
- 表里出现的名字、地点、时间，与正文和卡设定有没有矛盾；
- 插图：画的是不是正文里的瞬间，人物外貌、衣着、在场人数与正文写的是否一致（空镜或只画景物时只看地点和光线）。
只报确凿的问题，不猜、不补剧情；没有把握就不写。正文是定稿，不要建议改正文。插图可能还在生成：这一段写着「没有图」就跳过插图，不要据此报问题，也不要建议补图。
只输出 JSON：
{"score": 0到10的整数, "issues": ["一句一条：第几段 / 哪张表哪一列 / 差在哪"], "actions": [{"kind": "tables|variables|image", "target": "哪张表、哪个变量或第几张图", "why": "为什么该重做"}]}
分数：10 完全对得上；8 只有无关紧要的小出入；5 有明显不一致但不影响接着玩；3 以下自相矛盾。没有要重做的就给空 actions。"""

    fun prompt(story: String, stat: JsonObject?, tables: String, images: List<String>): Prompt = Prompt(
        SYSTEM,
        listOf(
            PromptMessage(
                "user",
                buildString {
                    append("【正文】\n").append(story.trim())
                    stat?.takeIf { it.isNotEmpty() }?.let { append("\n\n【变量】\n").append(Mvu.withoutMeta(it)) }
                    append("\n\n【记录表】\n").append(tables.ifBlank { "（这张卡没有记录表）" })
                    append("\n\n【插图】\n").append(if (images.isEmpty()) "（这一楼没有图）" else images.joinToString("\n"))
                },
            ),
        ),
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(reply: String): Report {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) throw IllegalArgumentException("回复里没有验收报告")
        val obj = json.parseToJsonElement(reply.substring(start, end + 1)) as? JsonObject
            ?: throw IllegalArgumentException("验收报告应该是 JSON 对象")
        val score = (obj["score"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }?.coerceIn(0, 10)
            ?: throw IllegalArgumentException("验收报告没有 score")
        val issues = (obj["issues"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        val actions = (obj["actions"] as? JsonArray).orEmpty().mapNotNull { item ->
            val fix = item as? JsonObject ?: return@mapNotNull null
            val kind = (fix["kind"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return@mapNotNull null
            Action(
                kind,
                (fix["target"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty(),
                (fix["why"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty(),
            )
        }
        return Report(score, issues, actions)
    }

    /** 面板上给某个动作的叫法。重填表和重算都只支持最后一楼（重跑中间楼会打乱后面的表），插图哪楼都能重画。 */
    fun label(fix: Fix, last: Boolean): String = when {
        fix == Fix.Image -> "重画本楼插图"
        !last -> "只能对最后一楼重做"
        fix == Fix.Tables -> "重填本楼记录表"
        else -> "重算本楼状态"
    }
}
