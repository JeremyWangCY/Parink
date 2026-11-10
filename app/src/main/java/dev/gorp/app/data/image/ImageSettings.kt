package dev.gorp.app.data.image

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.llm.ModelSettings
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** 提示词写法的三大类：SD 系标签、NovelAI 标签（分角色、自己的权重写法）、自然语言。 */
enum class PromptFamily(val label: String) { TAGS("SD 标签"), NOVELAI("NovelAI"), NATURAL("自然语言") }

/** 生图接口。[needsKey] 为 false 的是本地服务，Key 可以不填。 */
enum class ImageApi(val label: String, val defaultBaseUrl: String, val defaultModel: String, val family: PromptFamily, val needsKey: Boolean = true) {
    OPENAI("OpenAI 兼容", "https://api.openai.com/v1", "gpt-image-1", PromptFamily.NATURAL),
    SD_WEBUI("SD WebUI", "http://127.0.0.1:7860", "sd_xl_base_1.0", PromptFamily.TAGS, needsKey = false),
    COMFYUI("ComfyUI", "http://127.0.0.1:8188", "sd_xl_base_1.0.safetensors", PromptFamily.TAGS, needsKey = false),
    NOVELAI("NovelAI", "https://image.novelai.net", "nai-diffusion-4-5-full", PromptFamily.NOVELAI),
    GEMINI("Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash-image", PromptFamily.NATURAL),
}

/** NovelAI 的负面预设：和官网一样由客户端把预设词拼在负面词前面，[index] 记进 ucPreset。 */
enum class NaiUc(val label: String, val index: Int) {
    HEAVY("重", 0), LIGHT("轻", 1), HUMAN("人物", 2), NONE("无", 3);

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: HEAVY
    }
}

/**
 * 各后端自己的出图参数，0 / 空表示用后端默认值：
 * [steps] [cfg] [sampler] 给 SD WebUI、ComfyUI 内置流程和 NovelAI；[quality] [uc] 只给 NovelAI。
 * [interval] 是 NovelAI 同一账户两张图之间至少隔的秒数（防 429），0 用默认。
 */
data class ImageTuning(
    val steps: Int = 0,
    val cfg: Double = 0.0,
    val sampler: String = "",
    val quality: Boolean = true,
    val uc: NaiUc = NaiUc.HEAVY,
    val interval: Int = NovelAi.DEFAULT_INTERVAL,
)

/**
 * 一个插图配置。[size] 形如 1024x1024，[style] 只在 OpenAI 兼容接口用。
 * [workflow] 是 ComfyUI 的 API 格式工作流，留空用内置的文生图流程；里面的 %prompt% %negative% %width% %height% %seed% %model% 会被替换。
 */
data class ImageConfig(
    val api: ImageApi = ImageApi.OPENAI,
    val baseUrl: String = api.defaultBaseUrl,
    val model: String = api.defaultModel,
    val apiKey: String = "",
    val size: String = "1024x1024",
    val style: String = "",
    val workflow: String = "",
    val id: String = "",
    val name: String = "",
    val tuning: ImageTuning = ImageTuning(),
) {
    val ready get() = baseUrl.isNotBlank() && (apiKey.isNotBlank() || !api.needsKey)
    val label get() = name.ifBlank { model.ifBlank { api.label } }
}

/**
 * 插图设置：生图模型来自 [ModelSettings] 里各服务的生图模型，这里只管默认用哪个、画风模板，
 * 以及不分卡的出图参数（分镜模型、尺寸、种子、间隔）。
 */
class ImageSettings(context: Context, private val models: ModelSettings) {
    private val prefs = context.getSharedPreferences("image", Context.MODE_PRIVATE)

    /** 画风模板不含密钥，单独存一份，备份恢复时跟着走（image.xml 恢复时保留本机的）。 */
    private val stylePrefs = context.getSharedPreferences("image_styles", Context.MODE_PRIVATE)
    private val fallback = MutableStateFlow(prefs.getString(DEFAULT, null))

    val profiles: StateFlow<List<ImageConfig>> = models.imageProfiles

    private val customStyles = MutableStateFlow(loadStyles())

    /** 玩家自己存的画风模板；和内置的合起来见 [Illustrator.Styles.all]。 */
    val styles: StateFlow<List<Illustrator.Style>> = customStyles

    fun saveStyle(style: Illustrator.Style, previous: String? = null) {
        val name = style.name.trim().ifBlank { "未命名" }
        val next = customStyles.value.filterNot { it.name == name || it.name == previous } + style.copy(name = name)
        persistStyles(next)
    }

    fun deleteStyle(name: String) = persistStyles(customStyles.value.filterNot { it.name == name })

    private fun persistStyles(styles: List<Illustrator.Style>) {
        stylePrefs.edit().putString(STYLES, Json.encodeToString(ListSerializer(Illustrator.Style.serializer()), styles)).apply()
        customStyles.value = styles
    }

    private fun loadStyles(): List<Illustrator.Style> = stylePrefs.getString(STYLES, null)
        ?.let { runCatching { Json.decodeFromString(ListSerializer(Illustrator.Style.serializer()), it) }.getOrNull() }
        .orEmpty()
    val defaultId: StateFlow<String?> = fallback

    /** 写提示词的分镜模型（[ModelSettings] 里的 id）；null 同正文。 */
    private val storyboard = MutableStateFlow(prefs.getString(STORYBOARD, null))
    val storyboardId: StateFlow<String?> = storyboard

    /** 出图尺寸；空着按生图模型自己的尺寸。 */
    private val pictureSize = MutableStateFlow(prefs.getString(SIZE, "").orEmpty())
    val size: StateFlow<String> = pictureSize

    /** 固定种子；0 交给生图服务随机。 */
    private val pictureSeed = MutableStateFlow(prefs.getLong(SEED, 0L))
    val seed: StateFlow<Long> = pictureSeed

    /** 上一张画完后至少等几秒才开下一张。 */
    private val gap = MutableStateFlow(prefs.getInt(INTERVAL, 0))
    val interval: StateFlow<Int> = gap

    fun setStoryboard(id: String?) {
        prefs.edit().putString(STORYBOARD, id).apply()
        storyboard.value = id
    }

    fun setSize(size: String) {
        prefs.edit().putString(SIZE, size.trim()).apply()
        pictureSize.value = size.trim()
    }

    fun setSeed(seed: Long) {
        prefs.edit().putLong(SEED, seed).apply()
        pictureSeed.value = seed
    }

    fun setInterval(seconds: Int) {
        prefs.edit().putInt(INTERVAL, seconds.coerceAtLeast(0)).apply()
        gap.value = seconds.coerceAtLeast(0)
    }

    /** 默认插图配置；没配过时是空配置（ready 为 false）。 */
    val config: ImageConfig get() = byId(fallback.value) ?: profiles.value.firstOrNull() ?: ImageConfig()

    fun resolve(id: String?): ImageConfig = byId(id) ?: config

    private fun byId(id: String?) = id?.let { wanted -> profiles.value.firstOrNull { it.id == wanted } }

    fun setDefault(id: String?) {
        prefs.edit().putString(DEFAULT, id).apply()
        fallback.value = id
    }

    private companion object {
        const val DEFAULT = "default"
        const val STYLES = "styles"
        const val STORYBOARD = "storyboard"
        const val SIZE = "size"
        const val SEED = "seed"
        const val INTERVAL = "interval"
    }
}
