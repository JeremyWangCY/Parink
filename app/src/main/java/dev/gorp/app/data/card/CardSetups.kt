package dev.gorp.app.data.card

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import dev.gorp.app.data.story.StagePresets
import java.io.File

/**
 * 每张卡自己的运行设置：每轮各阶段（构思、正文、填表、总结）用哪个模型和预设，发几轮原文，用不用工作台的改造结果。
 * 存在 setups/<卡 id>.json；卡挂哪些额外世界书仍记在 [Worldbooks.Binding]。
 */
class CardSetups(private val root: File) {
    /**
     * 一个阶段的设置。[model] 为 null 用默认模型。
     * [preset] 只有正文用：null 跟随默认预设、空串不用预设；其他阶段迁移后恒为 null（ST 预设只归正文）。
     * [skills] 这个阶段打开的用户条目（[dev.gorp.app.data.story.StagePresets] 的名字），默认都关。
     * [off] 这个阶段关掉的内置条目和「本卡要求」（[StagePresets.CARD]），默认都开。
     */
    @Serializable
    data class Stage(
        val model: String? = null,
        val preset: String? = null,
        val enabled: Boolean = true,
        val skills: List<String> = emptyList(),
        val off: List<String> = emptyList(),
    )

    /** 正文的叙述人称；null 是没定过（初始化时按卡判断）。 */
    enum class Person(val label: String, val word: String) { FIRST("第一人称", "我"), SECOND("第二人称", "你"), THIRD("第三人称", "他/她") }

    /** 每轮正文的字数区间：下限 [min]、上限 [max]，都在 [LIMITS] 内且 [min] < [max]。null 表示不限制。 */
    @Serializable
    data class Words(val min: Int, val max: Int) {
        val label: String get() = "$min–$max 字"

        /** 写进提示词的一句：只约束正文，不含变量块；明确不许为凑字数注水。 */
        val note: String get() = "【篇幅】每轮正文 $min–$max 字（不含变量块）。按剧情需要取区间内的长度，不要为凑字数重复描写或拖长对白。"

        companion object {
            /** 能设的范围。300 以下是两三句话，6000 以上单轮就吃满上下文。 */
            val LIMITS = 300..6000

            fun of(min: Int?, max: Int?): Words? = if (min != null && max != null && valid(min, max)) Words(min, max) else null

            fun valid(min: Int, max: Int) = min in LIMITS && max in LIMITS && min < max

            /** 设置页的快捷区间。 */
            val PRESETS = listOf(Words(800, 1200), Words(1200, 1800), Words(1500, 2000), Words(2000, 3000))
        }
    }

    @Serializable
    data class Setup(
        val plan: Stage = Stage(),
        val write: Stage = Stage(),
        /** 填表和 MVU 变量结算。 */
        val update: Stage = Stage(),
        val summary: Stage = Stage(),
        /** 正文评审：打分，并就地改掉硬伤、语病、AI 味，统一标签（只输出改动）。默认开：这是比照搬 ST 好的地方。 */
        val review: Stage = Stage(),
        /** 发几轮原文；更早的用总结和表格代替。每攒够这么多轮也总结一次。 */
        val window: Int = DEFAULT_WINDOW,
        /** 有工作台改造结果时是否使用。 */
        val profile: Boolean = true,
        /** 记录表模板名：null 跟随默认模板，空串不填表。工作台改造过的表优先。 */
        val sheets: String? = null,
        /** 构思和正文按需调工具查世界书、变量、记录表和旧剧情。 */
        val tools: Boolean = true,
        /** 工具里加上联网搜索。 */
        val web: Boolean = false,
        /** 每轮写完正文后由插图 agent 挑精彩的瞬间配图。 */
        val image: Boolean = false,
        /** 插图用哪个配置（[dev.gorp.app.data.image.ImageSettings] 里的 id）；null 用默认。 */
        val imageProfile: String? = null,
        /** 插图风格模板名；null 用内置的通用二次元风格。 */
        val imageStyle: String? = null,
        /** 插图 agent 用的文字模型（[dev.gorp.app.data.llm.ModelSettings] 里的 id）；null 同正文。 */
        val imageModel: String? = null,
        /** 两次出图之间至少隔多少秒：上一张画完再等这么久才开下一张，0 不等待。防连点把账户打到限流。 */
        val imageInterval: Int = 0,
        /** 固定的种子，0 表示随机。想稳定构图时填一个数，重画和重抽都照它来。 */
        @Serializable(with = SeedField::class)
        val imageSeed: Long = 0,
        /** 角色外貌库：名字 → 外貌词。插图时照这里画，新出现的人物自动记进来。 */
        val appearances: Map<String, String> = emptyMap(),
        /** 绑定的剧本（[dev.gorp.app.data.story.StoryScripts] 里的名字）；null 自由游玩。 */
        val script: String? = null,
        /** 剧本每轮推进多少字。 */
        val scriptStep: Int = dev.gorp.app.data.story.StoryScripts.DEFAULT_STEP,
        /** 老字段：早期只有正文用 Skill，读进来时并进 [write]。新写的设置只用各阶段自己的 [Stage.skills]。 */
        val skills: List<String> = emptyList(),
        /**
         * 候选行动带不带检定（见 [dev.gorp.app.chat.Checks]）。null 是没选过：按卡和预设里有没有检定、属性、骰子机制定，
         * 初始化时写进来，之后用户随时改。
         */
        val checks: Boolean? = null,
        /** 兼容开关「世界书按原位置」：关着时本轮触发的条目挪到历史末尾（前缀稳定，缓存好命中）；开着照 ST 放回 worldInfoBefore/After。 */
        val worldLegacy: Boolean = false,
        /** 世界书按变量条件激活（见 [dev.gorp.app.chat.WorldCond]）：有条件的条目满足时放在历史之前。关掉和以前一样。 */
        val worldConditions: Boolean = true,
        /** 正文用第几人称；null 跟随初始化判断的默认值（[CardProfiles] 里的 tune），都没有就不提。 */
        val person: Person? = null,
        /** 每轮正文的字数区间；null 跟随初始化的推荐（[CardProfiles] 里的 words），都没有就不限。 */
        val words: Words? = null,
    )

    private val cache = mutableMapOf<String, Setup>()
    private val changes = MutableStateFlow(0)

    /** 任意一张卡的设置改了就加一，界面据此重新渲染。 */
    val revision: StateFlow<Int> = changes

    @Synchronized
    fun get(cardId: String): Setup = cache.getOrPut(cardId) {
        file(cardId).takeIf { it.exists() }?.let { runCatching { json.decodeFromString<Setup>(it.readText()) }.getOrNull() }?.let { setup ->
            // 早期版本只有一张卡级的 Skill 名单，就是正文那条；读进来时并进 write，之后分开存。
            if (setup.write.skills.isEmpty() && setup.skills.isNotEmpty()) setup.copy(write = setup.write.copy(skills = setup.skills)) else setup
        } ?: Setup()
    }

    @Synchronized
    fun put(cardId: String, setup: Setup) {
        val file = file(cardId)
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(Setup.serializer(), setup))
        cache[cardId] = setup
        changes.value++
    }

    /**
     * Skill 分阶段存放后的一次清理：每张卡各阶段的名单里，[valid]（阶段, 名字）认不出的去掉；老的卡级名单并进正文后清空。
     * 只改有变化的卡，重复跑不出错。
     */
    @Synchronized
    fun pruneSkills(valid: (String, String) -> Boolean) {
        root.listFiles().orEmpty().filter { it.extension == "json" }.forEach { file ->
            val id = file.nameWithoutExtension
            val setup = get(id)
            fun Stage.pruned(stage: String) = copy(skills = skills.filter { valid(stage, it) })
            // ST 预设只归正文：别的阶段选过的预设去掉，改用阶段自己的条目。
            fun Stage.aside(stage: String) = pruned(stage).copy(preset = null)
            val next = setup.copy(
                write = setup.write.pruned(StagePresets.WRITE),
                review = setup.review.aside(StagePresets.REVIEW),
                plan = setup.plan.aside(StagePresets.PLAN),
                update = setup.update.aside(StagePresets.UPDATE),
                summary = setup.summary.aside(StagePresets.SUMMARY),
                skills = emptyList(),
            )
            if (next != setup) put(id, next)
        }
    }

    /** 各阶段被哪张卡开过的用户条目名（含老的卡级名单，算正文）。迁移用。 */
    @Synchronized
    fun skillsInUse(): Map<String, Set<String>> {
        val out = StagePresets.STAGES.associateWith { mutableSetOf<String>() }
        root.listFiles().orEmpty().filter { it.extension == "json" }.forEach { file ->
            val setup = get(file.nameWithoutExtension)
            out.getValue(StagePresets.WRITE) += setup.write.skills + setup.skills
            out.getValue(StagePresets.REVIEW) += setup.review.skills
            out.getValue(StagePresets.PLAN) += setup.plan.skills
            out.getValue(StagePresets.UPDATE) += setup.update.skills
            out.getValue(StagePresets.SUMMARY) += setup.summary.skills
        }
        return out
    }

    @Synchronized
    fun delete(cardId: String) {
        file(cardId).delete()
        cache.remove(cardId)
    }

    private fun file(cardId: String) = File(root, "$cardId.json")

    companion object {
        const val DEFAULT_WINDOW = 4
        val WINDOWS = 2..8
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    }
}

/**
 * 种子字段的老版本是布尔开关（按画面里的人物自动算种子），现在是数值（0 随机）。
 * 读老文件时布尔值当 0 处理：那时算出来的种子跟着人物变，没有可对应的数值，宁可回到随机让玩家自己填。
 */
object SeedField : KSerializer<Long> {
    override val descriptor = PrimitiveSerialDescriptor("imageSeed", PrimitiveKind.LONG)

    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)

    override fun deserialize(decoder: Decoder): Long {
        val input = decoder as? JsonDecoder ?: return decoder.decodeLong()
        return when (val element = input.decodeJsonElement()) {
            is JsonPrimitive -> when {
                element.booleanOrNull != null -> 0L
                else -> element.content.toLongOrNull() ?: 0L
            }
            else -> 0L
        }
    }
}
