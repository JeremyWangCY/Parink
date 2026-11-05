package dev.gorp.app.data.story

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 阶段 Skill：一份按场景使用的写法（文风、收尾、填表口径、评审尺度……）。
 * [Skill.description] 写清什么场景用，正文和构思先看简介决定要不要读 [Skill.body] 全文；填表、总结、评审没有工具，直接给全文。
 *
 * 每个阶段一个目录：skills/<阶段>/<名字>.json（阶段见 [STAGES]），互不混用，不同阶段可以有同名的。
 * 内置的几条（[BUILTIN]）归在各自的阶段，由程序提供：不能改、不能删，只能在那个阶段的设置里开关。
 */
class WritingSkills(private val root: File) {
    @Serializable
    data class Skill(
        val name: String,
        val description: String = "",
        val body: String = "",
        /** 程序自带：只读，可以开关。 */
        val builtin: Boolean = false,
    )

    private val lists = MutableStateFlow(STAGES.associateWith(::load))

    /** 阶段 → 这个阶段的全部 Skill（内置在前）。 */
    val all: StateFlow<Map<String, List<Skill>>> = lists

    fun of(stage: String): List<Skill> = lists.value[stage].orEmpty()

    fun get(stage: String, name: String): Skill? = of(stage).firstOrNull { it.name == name }

    fun isBuiltin(stage: String, name: String): Boolean = BUILTIN[stage].orEmpty().any { it.name == name }

    /** 保存到 [stage] 的目录；[previous] 是改之前的名字（改名时删掉旧文件）。这个阶段内置的名字不许占用。 */
    @Synchronized
    fun save(stage: String, skill: Skill, previous: String? = null) {
        require(stage in STAGES) { "没有阶段「$stage」" }
        val name = clean(skill.name)
        require(!isBuiltin(stage, name)) { "「$name」是内置 Skill，不能改；换个名字另存" }
        val dir = dir(stage).apply { mkdirs() }
        if (previous != null && previous != name) File(dir, "$previous.json").delete()
        File(dir, "$name.json").writeText(json.encodeToString(Skill.serializer(), skill.copy(name = name, builtin = false)))
        refresh(stage)
    }

    /** 删除 [stage] 里的一条；内置的不删（返回 false）。别的阶段的同名 Skill 不受影响。 */
    @Synchronized
    fun delete(stage: String, name: String): Boolean {
        if (isBuiltin(stage, name)) return false
        File(dir(stage), "$name.json").delete()
        refresh(stage)
        return true
    }

    /**
     * 旧版所有 Skill 都在 skills/ 根目录、各阶段从同一个池子挑。迁移：根目录的用户 Skill 移进 write/
     * （卡级的老 Skill 名单当初也并进了正文），再由 [prune] 去掉各卡阶段名单里在该阶段目录找不到的名字。
     * 做完写一个标记，只跑一次；中途被杀下次接着做，重复跑不出错。
     */
    @Synchronized
    fun migrate(prune: ((String, String) -> Boolean) -> Unit) {
        val marker = File(root, MARKER)
        if (marker.exists()) return
        val legacy = root.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }
        if (legacy.isNotEmpty()) {
            val target = dir(WRITE).apply { mkdirs() }
            legacy.forEach { file ->
                val skill = runCatching { json.decodeFromString<Skill>(file.readText()) }.getOrNull()
                if (skill == null || skill.builtin || isBuiltin(WRITE, skill.name)) { file.delete(); return@forEach }
                var dest = File(target, file.name)
                // write/ 里已经有同名的（上次迁移到一半）：内容一样就直接丢掉旧的，不一样另起个名字，两份都不丢。
                if (dest.exists() && dest.readText() != file.readText()) {
                    var n = 2
                    while (File(target, "${file.nameWithoutExtension}($n).json").exists()) n++
                    dest = File(target, "${file.nameWithoutExtension}($n).json")
                    dest.writeText(json.encodeToString(Skill.serializer(), skill.copy(name = dest.nameWithoutExtension)))
                } else if (!dest.exists()) {
                    file.copyTo(dest)
                }
                file.delete()
            }
        }
        lists.value = STAGES.associateWith(::load)
        prune { stage, name -> get(stage, name) != null }
        root.mkdirs()
        marker.writeText("1")
    }

    private fun refresh(stage: String) {
        lists.value = lists.value + (stage to load(stage))
    }

    private fun dir(stage: String) = File(root, stage)

    private fun load(stage: String): List<Skill> = BUILTIN[stage].orEmpty() + dir(stage).listFiles().orEmpty().filter { it.extension == "json" }
        .mapNotNull { runCatching { json.decodeFromString<Skill>(it.readText()) }.getOrNull() }
        .filterNot { it.builtin || isBuiltin(stage, it.name) }
        .sortedBy { it.name }

    companion object {
        const val WRITE = "write"
        const val REVIEW = "review"
        const val PLAN = "plan"
        const val UPDATE = "update"
        const val SUMMARY = "summary"

        /** 各阶段的目录名。 */
        val STAGES = listOf(WRITE, REVIEW, PLAN, UPDATE, SUMMARY)

        /** 界面上的阶段名。 */
        fun label(stage: String) = when (stage) {
            WRITE -> "正文"
            REVIEW -> "评审"
            PLAN -> "构思"
            UPDATE -> "填表"
            SUMMARY -> "总结"
            else -> stage
        }

        private const val MARKER = ".stages"

        private val json = Json { ignoreUnknownKeys = true }

        fun clean(name: String) = name.trim().replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "未命名" }

        /** 内置的保底写法，按阶段归：默认不开，卡设置里在那个阶段打开。 */
        val BUILTIN: Map<String, List<Skill>> = mapOf(
            WRITE to listOf(
                Skill(
                    "文风·克制",
                    "写正文时用。句子短、形容词少，情绪靠动作和对白带出来。",
                    """
- 一段只做一件事：人物动一下、说一句、看一个地方，不要一段里连翻三件事。
- 情绪不直说。「他很难过」改成他做了什么、没做成什么。
- 形容词一次最多连用两个；比喻一年难得用一次，用就用生活里的东西。
- 对白像说话：句子可以断，可以答非所问；不要每句都带解释性的后缀。
- 不总结。段落收在动作或一句话上，不写「这一刻他明白了……」这类收束。
""".trimIndent(),
                    builtin = true,
                ),
                Skill(
                    "收尾留钩",
                    "写正文的最后两段时用。不要收束，留一个没做完的动作或没答完的话。",
                    """
- 最后一段不解决问题：留一个动作没做完、一句问话没回答、一个东西刚出现还没看清。
- 不要用「于是」「从这天起」「他不知道的是」这类预告句式，钩子要落在具体画面上。
- 结尾那一句尽量短，五个字到二十个字之间。
- 想收的时候先停一拍：把最有分量的信息放在倒数第二段，最后一段只给反应。
""".trimIndent(),
                    builtin = true,
                ),
            ),
            UPDATE to listOf(
                Skill(
                    "填表只记确凿",
                    "填表阶段用。只记录正文里明确发生的变化，不推测、不补完。",
                    """
- 只写正文里写出来的事：说出口的话、做出来的动作、明确给出的时间地点。
- 内心活动、猜测、暗示不写进表；没提到的人物状态保持原样，不要顺手补全。
- 数值只在正文有依据时改；一次只改确实动了的那几列。
- 表里已有的行只更新、不重复插入；拿不准就不写这一行。
""".trimIndent(),
                    builtin = true,
                ),
            ),
            REVIEW to listOf(
                Skill(
                    "评审只改硬伤",
                    "评审阶段用。只改错字、病句、指代不清和机器味，情节人物不动。",
                    """
- 可以改：错别字、标点、病句、重复用词、指代不清、生硬的翻译腔、成段的排比和总结腔。
- 不要改：情节走向、人物说的话的意思、场景顺序、作者刻意留的含糊。
- 一次改动尽量小，能删一个词就不重写一句。
- 改完判断：读者读起来和原来是不是同一段故事。不是就退回去。
""".trimIndent(),
                    builtin = true,
                ),
            ),
        )
    }
}
