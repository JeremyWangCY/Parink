package dev.gorp.app.data.story

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 阶段 Skill：一份按场景使用的写法（文风、收尾、填表口径、评审尺度……）。
 * [description] 写清什么场景用，正文和构思先看简介决定要不要读 [body] 全文；填表、总结、评审没有工具，直接给全文。
 *
 * 存在 skills/<名字>.json。内置的几条（[BUILTIN]）由程序提供：不能改、不能删，只能在各阶段的设置里开关，
 * 关掉就是不用，当作保底。卡设置里每个阶段单独勾选自己用哪几条。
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

    private val list = MutableStateFlow(BUILTIN + scan())

    val all: StateFlow<List<Skill>> = list

    fun get(name: String): Skill? = list.value.firstOrNull { it.name == name }

    fun isBuiltin(name: String): Boolean = BUILTIN.any { it.name == name }

    /** 保存；[previous] 是改之前的名字（改名时删掉旧文件）。内置的名字不许占用。 */
    @Synchronized
    fun save(skill: Skill, previous: String? = null) {
        val name = skill.name.trim().replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "未命名" }
        require(!isBuiltin(name)) { "「$name」是内置 Skill，不能改；换个名字另存" }
        root.mkdirs()
        if (previous != null && previous != name) file(previous).delete()
        file(name).writeText(json.encodeToString(Skill.serializer(), skill.copy(name = name, builtin = false)))
        list.value = BUILTIN + scan()
    }

    /** 删除；内置的不删（返回 false，界面照旧显示）。 */
    @Synchronized
    fun delete(name: String): Boolean {
        if (isBuiltin(name)) return false
        file(name).delete()
        list.value = BUILTIN + scan()
        return true
    }

    private fun file(name: String) = File(root, "$name.json")

    private fun scan(): List<Skill> = root.listFiles().orEmpty().filter { it.extension == "json" }
        .mapNotNull { runCatching { json.decodeFromString<Skill>(it.readText()) }.getOrNull() }
        .filterNot { it.builtin || isBuiltin(it.name) }
        .sortedBy { it.name }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        /** 内置的保底写法：默认不开，卡设置里按阶段打开。 */
        val BUILTIN = listOf(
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
        )
    }
}
