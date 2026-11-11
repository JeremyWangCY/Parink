package dev.gorp.app.data.card

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import dev.gorp.app.data.story.StagePresets
import java.io.File

/**
 * 每张卡自己的运行设置：每轮各阶段（构思、正文、填表）用哪个模型和预设，发几轮原文。工作台的适配档案有就一律生效，没有开关。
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
        /** 正文评审：打分，并就地改掉硬伤、语病、AI 味，统一标签（只输出改动）。默认开：这是比照搬 ST 好的地方。 */
        val review: Stage = Stage(),
        /** 插图 agent：模型（null 跟预设里的分镜模型，再跟正文）、Skill、本卡指引。 */
        val imageStage: Stage = Stage(),
        /** 发几轮原文；更早的用表格（含纪要表）代替。定期更新的表每攒够这么多轮跟填表一起写一次。
         * 旧版的 summary（总结阶段）字段读取时被忽略（Json ignoreUnknownKeys）。 */
        val window: Int = DEFAULT_WINDOW,
        /** 逐表的更新频率（每几层一次），键是表名；没列出的按表自己的默认（见 [dev.gorp.app.chat.TableSchedule]）。 */
        val frequencies: Map<String, Int> = emptyMap(),
        /** 自动填表间隔：每张表至少隔这么多层才填一次（和逐表频率取较大的）。1 是每层都填。 */
        val fillEvery: Int = 1,
        /** 最新一层不自动填表：填表落在上一条回复上，重 roll 最新楼层时不用白填一次。 */
        val skipLatest: Boolean = false,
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
     * 旧版有「改造版」开关，磁盘上记成 `"profile": false`。开关已删：读设置时这个字段一律忽略，不再写。
     * 这里列出当年把开关关着的卡，启动时由工作台把它们迁成「档案生效」（见 [dev.gorp.app.chat.Workbench.migrateLegacyProfile]）。
     */
    @Synchronized
    fun legacyProfileOff(): List<String> = root.listFiles().orEmpty().filter { it.extension == "json" }.filter { file ->
        runCatching {
            (Json.parseToJsonElement(file.readText()) as? JsonObject)?.get("profile")?.jsonPrimitive?.booleanOrNull == false
        }.getOrDefault(false)
    }.map { it.nameWithoutExtension }

    /** 把这张卡的设置按新格式重写一遍（不带 profile 字段）。 */
    @Synchronized
    fun dropLegacyProfile(cardId: String) = put(cardId, get(cardId))

    /** 只看内存里已经读过的，不碰磁盘；没读过返回 null。给 [observe] 当初值，界面首帧不用在主线程读文件。 */
    @Synchronized
    fun peek(cardId: String): Setup? = cache[cardId]

    /**
     * 订阅一张卡的设置：先发当前值，之后任意一张卡的设置改动都重读一次，值没变就不发。读文件在 IO 线程。
     *
     * 界面写法：`val setup by store.observe(id).collectAsStateWithLifecycle(store.peek(id) ?: Setup())`，
     * 代替 `remember(revision) { store.get(id) }`（那样首读在主线程，key 漏一个就显示旧值）。
     */
    fun observe(cardId: String): Flow<Setup> = changes.map { get(cardId) }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /**
     * 读改写一步做完：在 IO 线程、持锁执行 [transform] 再落盘，返回写入后的值。
     * 界面的点击回调用它代替 `put(id, get(id).copy(...))`：不在主线程写文件，也不会和别处的写入交错丢改动。
     */
    suspend fun update(cardId: String, transform: (Setup) -> Setup): Setup = withContext(Dispatchers.IO) {
        synchronized(this@CardSetups) { transform(get(cardId)).also { put(cardId, it) } }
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
            out.getValue(StagePresets.IMAGE) += setup.imageStage.skills
        }
        return out
    }

    /**
     * 旧「分镜指令」迁移：实际用 [names] 里某套绘画预设的卡，在插图阶段打开对应的「分镜·预设名」条目。
     * 卡用哪套按 [Illustrator.Styles.resolve]（没选或找不到回落内置默认）。
     */
    @Synchronized
    fun enableImageSkills(styles: List<dev.gorp.app.chat.Illustrator.Style>, names: List<String>) {
        root.listFiles().orEmpty().filter { it.extension == "json" }.forEach { file ->
            val id = file.nameWithoutExtension
            val setup = get(id)
            val used = dev.gorp.app.chat.Illustrator.Styles.resolve(setup.imageStyle, styles).name
            if (used !in names) return@forEach
            val skill = StagePresets.storyboardName(used)
            if (skill !in setup.imageStage.skills) put(id, setup.copy(imageStage = setup.imageStage.copy(skills = setup.imageStage.skills + skill)))
        }
    }

    @Synchronized
    fun delete(cardId: String) {
        file(cardId).delete()
        cache.remove(cardId)
        // 订阅 [observe] 的界面要知道它没了（回到默认设置）。
        changes.value++
    }

    /** 绘画预设改名 / 删除：把选过这套预设的卡一起指到新名字（null 表示改回默认）。 */
    @Synchronized
    fun renameImageStyle(from: String, to: String?) {
        root.listFiles().orEmpty().filter { it.extension == "json" }.forEach { file ->
            val id = file.nameWithoutExtension
            val setup = get(id)
            if (setup.imageStyle == from) put(id, setup.copy(imageStyle = to))
        }
    }

    /**
     * [renameImageStyle] 的挂起版：逐张读写卡设置文件放到 IO 线程。界面（预设改名、删除的点击回调）用这个，
     * 卡多时不卡主线程。
     */
    suspend fun renameImageStyleAsync(from: String, to: String?) = withContext(Dispatchers.IO) { renameImageStyle(from, to) }

    private fun file(cardId: String) = File(root, "$cardId.json")

    companion object {
        const val DEFAULT_WINDOW = 4
        val WINDOWS = 2..8
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    }
}
