package dev.gorp.app.data.story

import dev.gorp.app.data.card.CardSetups
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 阶段预设：每个 agent（正文、评审、构思、填表、总结）一份，是一组可开关、可编辑的条目，开着的常驻进这个阶段的提示词。
 *
 * - 内置条目（[BUILTIN]）写这个 agent 最核心、可复用的规则（正文的输出格式、评审查什么不改什么、填表只记确凿……），
 *   默认开，只读，卡设置里可以关（记在 [CardSetups.Stage.off]）。
 * - 用户条目存在 skills/<阶段>/<名字>.json，默认关，卡设置里打开（记在 [CardSetups.Stage.skills]）。不同阶段可以同名。
 * - 「本卡要求」（[CARD]）也是列表里的一条，内容在本卡的改造结果里，默认开。
 *
 * 文风这类东西从导入的预设里拆几条放进正文的预设，或用常驻世界书；世界观之类的信息走世界书，不放这里。
 */
class StagePresets(private val root: File) {
    @Serializable
    data class Entry(
        val name: String,
        val description: String = "",
        val body: String = "",
        /** 程序自带：只读，可以开关。 */
        val builtin: Boolean = false,
        /** 只对某一类生图后端生效（[dev.gorp.app.data.image.PromptFamily] 的名字，如 NOVELAI）；空表示不限。 */
        val family: String = "",
    ) {
        /**
         * 插图阶段按后端过滤：写了 [family] 就只对那一类生效；没写但名字里带 NAI 的（自己粘贴进来的 NovelAI 专用条目）也只对 NovelAI 生效。
         * 其他阶段不用这个判断。
         */
        fun appliesTo(api: dev.gorp.app.data.image.PromptFamily): Boolean = when {
            family.isNotBlank() -> family == api.name
            name.contains("NAI", ignoreCase = true) -> api == dev.gorp.app.data.image.PromptFamily.NOVELAI
            else -> true
        }
    }

    private val lists = MutableStateFlow(STAGES.associateWith(::load))

    /** 阶段 → 这个阶段的全部条目（内置在前）。 */
    val all: StateFlow<Map<String, List<Entry>>> = lists

    fun of(stage: String): List<Entry> = lists.value[stage].orEmpty()

    fun get(stage: String, name: String): Entry? = of(stage).firstOrNull { it.name == name }

    fun isBuiltin(stage: String, name: String): Boolean = BUILTIN[stage].orEmpty().any { it.name == name }

    /** 这张卡这个阶段开着的条目（不含本卡要求）：内置的没关就算开，用户的勾了才开。 */
    fun enabled(stage: String, setup: CardSetups.Stage): List<Entry> = of(stage).filter { isOn(it, setup) }

    /** 保存到 [stage] 的目录；[previous] 是改之前的名字（改名时删掉旧文件）。这个阶段内置的名字不许占用。 */
    @Synchronized
    fun save(stage: String, entry: Entry, previous: String? = null) {
        require(stage in STAGES) { "没有阶段「$stage」" }
        val name = clean(entry.name)
        require(!isBuiltin(stage, name) && name != CARD) { "「$name」是内置条目，不能改；换个名字另存" }
        val dir = dir(stage).apply { mkdirs() }
        if (previous != null && previous != name) File(dir, "$previous.json").delete()
        File(dir, "$name.json").writeText(json.encodeToString(Entry.serializer(), entry.copy(name = name, builtin = false)))
        refresh(stage)
    }

    /** 删除 [stage] 里的一条；内置的不删（返回 false）。别的阶段的同名条目不受影响。 */
    @Synchronized
    fun delete(stage: String, name: String): Boolean {
        if (isBuiltin(stage, name)) return false
        File(dir(stage), "$name.json").delete()
        refresh(stage)
        return true
    }

    /**
     * 两次迁移，各写一个标记，只跑一次；中途被杀下次接着做，重复跑不出错。
     *
     * 1. 旧版所有 Skill 都在 skills/ 根目录：用户的移进 write/（卡级的老名单当初也并进了正文）。
     * 2. Skill 改成阶段预设：旧的内置文风条目（[LEGACY]）不再内置，哪张卡开过就转成同名用户条目（开关照旧），
     *    谁都没开过就在原目录留一份 .bak；然后各卡名单去掉这个阶段认不出的名字，正文以外的阶段不再选 ST 预设。
     */
    @Synchronized
    fun migrate(setups: CardSetups) {
        root.mkdirs()
        val stages = File(root, MARKER)
        if (!stages.exists()) {
            moveRoot()
            stages.writeText("1")
        }
        val presets = File(root, PRESETS_MARKER)
        if (presets.exists()) return
        val used = setups.skillsInUse()
        LEGACY.forEach { (stage, entries) ->
            entries.forEach { entry ->
                val file = File(dir(stage).apply { mkdirs() }, "${entry.name}.json")
                if (entry.name in used[stage].orEmpty()) {
                    if (!file.exists()) file.writeText(json.encodeToString(Entry.serializer(), entry.copy(builtin = false)))
                } else {
                    File(file.path + ".bak").takeUnless { it.exists() }?.writeText(json.encodeToString(Entry.serializer(), entry.copy(builtin = false)))
                }
            }
        }
        lists.value = STAGES.associateWith(::load)
        setups.pruneSkills { stage, name -> get(stage, name)?.builtin == false }
        presets.writeText("1")
    }

    /**
     * 插图预设里的「分镜指令」文本框没了：非空的转成插图阶段的同名用户条目「分镜·预设名」，
     * 并在用这套预设的卡里打开（[styleOf] 给出一张卡实际用的预设名）。只跑一次；返回要清空 storyboard 的预设，调用方存回去。
     * 内容原样保留（条目已存在就不覆盖），所以重复跑、中途被杀都不会丢字。
     */
    @Synchronized
    fun migrateStoryboards(styles: List<dev.gorp.app.chat.Illustrator.Style>, setups: CardSetups): List<dev.gorp.app.chat.Illustrator.Style> {
        root.mkdirs()
        val marker = File(root, STORYBOARD_MARKER)
        if (marker.exists()) return emptyList()
        val old = styles.filter { it.storyboard.isNotBlank() }
        old.forEach { style ->
            val name = storyboardName(style.name)
            if (get(IMAGE, name) == null) {
                save(IMAGE, Entry(name, "从插图预设「${style.name}」的分镜指令迁移而来", style.storyboard.trim()))
            }
        }
        if (old.isNotEmpty()) setups.enableImageSkills(styles, old.map { it.name })
        marker.writeText("1")
        return old
    }

    private fun moveRoot() {
        val legacy = root.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }
        if (legacy.isEmpty()) return
        val target = dir(WRITE).apply { mkdirs() }
        legacy.forEach { file ->
            val entry = runCatching { json.decodeFromString<Entry>(file.readText()) }.getOrNull()
            if (entry == null || entry.builtin || isBuiltin(WRITE, entry.name)) { file.delete(); return@forEach }
            var dest = File(target, file.name)
            // write/ 里已经有同名的（上次迁移到一半）：内容一样就直接丢掉旧的，不一样另起个名字，两份都不丢。
            if (dest.exists() && dest.readText() != file.readText()) {
                var n = 2
                while (File(target, "${file.nameWithoutExtension}($n).json").exists()) n++
                dest = File(target, "${file.nameWithoutExtension}($n).json")
                dest.writeText(json.encodeToString(Entry.serializer(), entry.copy(name = dest.nameWithoutExtension)))
            } else if (!dest.exists()) {
                file.copyTo(dest)
            }
            file.delete()
        }
    }

    private fun refresh(stage: String) {
        lists.value = lists.value + (stage to load(stage))
    }

    private fun dir(stage: String) = File(root, stage)

    private fun load(stage: String): List<Entry> = BUILTIN[stage].orEmpty() + dir(stage).listFiles().orEmpty().filter { it.extension == "json" }
        .mapNotNull { runCatching { json.decodeFromString<Entry>(it.readText()) }.getOrNull() }
        .filterNot { it.builtin || isBuiltin(stage, it.name) }
        .sortedBy { it.name }

    companion object {
        const val WRITE = "write"
        const val REVIEW = "review"
        const val PLAN = "plan"
        const val UPDATE = "update"
        const val SUMMARY = "summary"
        const val IMAGE = "image"

        /** 各阶段的目录名。 */
        val STAGES = listOf(WRITE, REVIEW, PLAN, UPDATE, SUMMARY, IMAGE)

        /** 列表里「本卡要求」那一条的名字（开关记在 [CardSetups.Stage.off]）。 */
        const val CARD = "本卡要求"

        /** 常驻条目超过这么多 token，面板上提示一下。 */
        const val TOKEN_HINT = 3000

        /** 界面上的阶段名。 */
        fun label(stage: String) = when (stage) {
            WRITE -> "正文"
            REVIEW -> "评审"
            PLAN -> "构思"
            UPDATE -> "填表"
            SUMMARY -> "总结"
            IMAGE -> "插图"
            else -> stage
        }

        fun isOn(entry: Entry, setup: CardSetups.Stage): Boolean =
            if (entry.builtin) entry.name !in setup.off else entry.name in setup.skills

        /** 本卡要求开没开。 */
        fun cardOn(setup: CardSetups.Stage): Boolean = CARD !in setup.off

        /** 开着的条目拼成一段，放进阶段提示词最前面的常驻部分。 */
        fun block(entries: List<Entry>): String? =
            entries.filter { it.body.isNotBlank() }.takeIf { it.isNotEmpty() }?.joinToString("\n\n") { "【${it.name}】\n${it.body.trim()}" }

        private const val MARKER = ".stages"
        private const val PRESETS_MARKER = ".presets"

        private val json = Json { ignoreUnknownKeys = true }

        fun clean(name: String) = name.trim().replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "未命名" }

        /** 各 agent 最核心、可复用的规则：默认开，只读。 */
        val BUILTIN: Map<String, List<Entry>> = mapOf(
            WRITE to listOf(
                Entry(
                    "输出格式",
                    "正文的输出格式和统一标签。",
                    """
- 小说正文包在 <content></content> 里；要先想就把思考写在最前面的 <think></think> 里，界面不显示也不回传。
- 候选行动由填表写进记录表，正文里不输出 <options>；变量更新、状态栏、出图块照卡的规则写，名字不改。
- 不输出标题、说明、免责声明，也不替玩家说话或做决定。
""".trimIndent(),
                    builtin = true,
                ),
            ),
            REVIEW to listOf(
                Entry(
                    "评审范围",
                    "评审该查什么、不能改什么。",
                    """
- 查：错别字、病句、指代不清、重复用词、翻译腔和总结腔、成段排比；和设定或前文矛盾的地方；替玩家说话或行动的越权。
- 不改：情节走向、人物对白的原意、场景顺序、作者刻意留的含糊；标签和协议块（变量、状态栏、选项、出图块）一个字都不动。
- 正文里的 <options> 选项块不归评审管：有记录表时候选行动以表为准、程序不显示这一块，不用当问题提，也不要删。
- 改动尽量小，能删一个词就不重写一句；改完读起来要还是同一段故事。
""".trimIndent(),
                    builtin = true,
                ),
            ),
            PLAN to listOf(
                Entry(
                    "构思结构",
                    "构思要给出的结构。",
                    """
- 本轮走向写清起点、冲突或阻碍、转折、落点，一轮只推进一件主要的事。
- 在场的人各写一句动机和接下来的反应，不替玩家决定。
- 用到的世界书、前情要点写在相关前情里，正文只看构思不再查资料。
- 收在一个留给玩家的选择点上。
""".trimIndent(),
                    builtin = true,
                ),
            ),
            UPDATE to listOf(
                Entry(
                    "填表只记确凿",
                    "只记录正文里明确发生的变化，不推测、不补完。",
                    """
- 只写正文里写出来的事：说出口的话、做出来的动作、明确给出的时间地点。
- 内心活动、猜测、暗示不写进表；没提到的人物状态保持原样，不要顺手补全。
- 数值只在正文有依据时改；一次只改确实动了的那几列。
- 表里已有的行只更新、不重复插入；拿不准就不写这一行。
""".trimIndent(),
                    builtin = true,
                ),
            ),
            SUMMARY to listOf(
                Entry(
                    "保留因果和伏笔",
                    "纪要要留下后面写作用得上的东西。",
                    """
- 按时间顺序写清每件事的起因、经过、结果。
- 人物关系和状态的变化写明是谁对谁、因为什么。
- 没解决的伏笔、承诺、悬念单独列出来，一条一行。
- 关键对白只记要义；不评价，不推测后续。
""".trimIndent(),
                    builtin = true,
                ),
            ),
            IMAGE to listOf(
                Entry(
                    "挑镜头",
                    "插图 agent 怎么挑瞬间：1~N 个、角色一致、有人物时保底一张。",
                    dev.gorp.app.chat.Illustrator.PICK,
                    builtin = true,
                ),
                Entry(
                    "NAI V5 提示词",
                    "仅 NovelAI V5 生效：danbooru 标签骨架 + 中文自然语言、分角色栏、权重语法；其他后端自动不套用。",
                    """
- 标签为骨、中文为肉：人数、景别、发色瞳色服装等离散属性、场景名词用英文 danbooru 标签；复杂动作链、「A 对 B 做了什么」、氛围、英文难译的概念可以用一句中文。
- 人数标签只写在 scene；每个人物各写一行 characters，只写自己的外貌、服装、动作、表情和朝向，用 boy / girl，不写人数。人物之间的动作用 source# / target# / mutual# 标明谁对谁。
- 人物名字用固定的英文标识，写在这个人物提示词开头，不加权重，不进 scene 和负面词；同一个人物每张图拼写一致，外貌每次写全。
- 权重：1.1~1.3 是常用强调区，1.5 以上少用；{} 约 ×1.05，[] 约 ×0.95；数字权重必须写闭合 ::。
- 质量词由预设按模型版本自动加，不要自己写；negative 只补这张图特有的要避开的东西。
- 每段别写太长：scene 一两句加几个标签，每个人物三四十到一百字，越重要的越靠前。
""".trimIndent(),
                    builtin = true,
                    family = "NOVELAI",
                ),
            ),
        )

        /** 老预设「分镜指令」转成的 Skill 名；一个预设一条。 */
        fun storyboardName(style: String) = "分镜·$style"

        private const val STORYBOARD_MARKER = ".storyboard"

        /** 旧版内置、现在不再内置的条目：迁移时开过的转成用户条目，没开过的留 .bak。 */
        val LEGACY: Map<String, List<Entry>> = mapOf(
            WRITE to listOf(
                Entry(
                    "文风·克制",
                    "写正文时用。句子短、形容词少，情绪靠动作和对白带出来。",
                    """
- 一段只做一件事：人物动一下、说一句、看一个地方，不要一段里连翻三件事。
- 情绪不直说。「他很难过」改成他做了什么、没做成什么。
- 形容词一次最多连用两个；比喻一年难得用一次，用就用生活里的东西。
- 对白像说话：句子可以断，可以答非所问；不要每句都带解释性的后缀。
- 不总结。段落收在动作或一句话上，不写「这一刻他明白了……」这类收束。
""".trimIndent(),
                ),
                Entry(
                    "收尾留钩",
                    "写正文的最后两段时用。不要收束，留一个没做完的动作或没答完的话。",
                    """
- 最后一段不解决问题：留一个动作没做完、一句问话没回答、一个东西刚出现还没看清。
- 不要用「于是」「从这天起」「他不知道的是」这类预告句式，钩子要落在具体画面上。
- 结尾那一句尽量短，五个字到二十个字之间。
- 想收的时候先停一拍：把最有分量的信息放在倒数第二段，最后一段只给反应。
""".trimIndent(),
                ),
            ),
            REVIEW to listOf(
                Entry(
                    "评审只改硬伤",
                    "评审阶段用。只改错字、病句、指代不清和机器味，情节人物不动。",
                    """
- 可以改：错别字、标点、病句、重复用词、指代不清、生硬的翻译腔、成段的排比和总结腔。
- 不要改：情节走向、人物说的话的意思、场景顺序、作者刻意留的含糊。
- 一次改动尽量小，能删一个词就不重写一句。
- 改完判断：读者读起来和原来是不是同一段故事。不是就退回去。
""".trimIndent(),
                ),
            ),
        )
    }
}
