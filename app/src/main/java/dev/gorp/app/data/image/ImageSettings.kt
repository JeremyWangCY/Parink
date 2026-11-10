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
@kotlinx.serialization.Serializable
enum class NaiUc(val label: String, val index: Int) {
    HEAVY("重", 0), LIGHT("轻", 1), HUMAN("人物", 2), NONE("无", 3);

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: HEAVY
    }
}

/**
 * 各后端自己的出图参数，0 / 空表示用后端默认值：
 * - [steps] [cfg] [sampler] 给 SD WebUI、ComfyUI 和 NovelAI（NovelAI 的 cfg 就是 scale）；
 * - [quality] [uc] [cfgRescale] [noise] [characters] [interval] 只给 NovelAI：[noise] 空表示按模型代际用默认噪点表，
 *   [characters] 关掉时人物拼进正向、不走分角色栏，[interval] 是同一账户两张图之间至少隔的秒数（防 429）；
 * - [grade] 是 OpenAI 的 quality（gpt-image：low / medium / high，DALL·E 3：standard / hd）或 Gemini 的 imageSize（1K / 2K / 4K）。
 * 整个对象序列化成服务里模型的 `tuning` 字段，加参数不用再改读写。
 */
@kotlinx.serialization.Serializable
data class ImageTuning(
    val steps: Int = 0,
    val cfg: Double = 0.0,
    val sampler: String = "",
    val quality: Boolean = true,
    val uc: NaiUc = NaiUc.HEAVY,
    val interval: Int = NovelAi.DEFAULT_INTERVAL,
    val cfgRescale: Double = 0.0,
    val noise: String = "",
    val characters: Boolean = true,
    val grade: String = "",
    val vibes: List<VibeRef> = emptyList(),
    val characterRefs: List<CharacterRef> = emptyList(),
    val normalizeVibes: Boolean = true,
)

/**
 * NovelAI 的 vibe（氛围参考）：[id] 是 [ImageReferences] 里的图，[extracted] 是提取多少信息（0~1，越高越贴原图细节），
 * [strength] 是参考强度（0~1）。V4 以后要先编码，编码结果按图 + 模型 + 提取强度缓存。
 */
@kotlinx.serialization.Serializable
data class VibeRef(val id: String, val strength: Double = 0.6, val extracted: Double = 1.0, val enabled: Boolean = true)

/** 角色 / 风格参考（NovelAI V4.5 起的 director reference）参考的是什么：发给接口的 [caption] 和界面上的 [label]。 */
@kotlinx.serialization.Serializable
enum class RefMode(val caption: String, val label: String) {
    CHARACTER("character", "角色"),
    STYLE("style", "风格"),
    BOTH("character&style", "角色+风格"),
}

/**
 * 角色 / 风格参考：[id] 是 [ImageReferences] 里的图；[strength] 是参考强度，[fidelity] 是保真度
 * （越高越贴原图，发给接口的 secondary strength 是 1 - fidelity）。NovelAI 一次只收一张，且不能和 vibe 同时用。
 */
@kotlinx.serialization.Serializable
data class CharacterRef(val id: String, val mode: RefMode = RefMode.BOTH, val strength: Double = 1.0, val fidelity: Double = 1.0, val enabled: Boolean = true)

/**
 * 图生图 / 局部重绘的底图：[image] 是原图字节，[mask] 是蒙版（白色是要重画的地方，null 表示整张图生图），
 * [strength] 是重画强度（0~1，越高离原图越远），[noise] 是额外噪声（NovelAI 用）。
 */
class ImageEdit(val image: ByteArray, val mask: ByteArray? = null, val strength: Double = 0.7, val noise: Double = 0.0)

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

/** 插图：模型来自 [ModelSettings] 里各服务的生图模型，这里只管默认用哪个和画风模板。 */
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
    }
}
