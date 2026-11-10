package dev.gorp.app.data.image

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.llm.ModelSettings
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Base64
import java.util.UUID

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
 * 参考图：[path] 是本地图片的绝对路径（参考图库里的图也记路径，导出导入和旧数据都按它读），[id] 是参考图库里的 id（旧数据为空）。
 * [strength] 是参考强度，[info] 是被提取进提示词的比例；[character] 为 true 走 Character Reference，否则走 Vibe Transfer。
 * 角色参考的 [mode] 是参考角色、风格还是两者（风格就是导演参考），[fidelity] 是保真度。都只给 NovelAI。
 */
@kotlinx.serialization.Serializable
data class Ref(
    val path: String = "",
    val strength: Double = 0.6,
    val info: Double = 1.0,
    val character: Boolean = false,
    val id: String = "",
    val mode: RefMode = RefMode.BOTH,
    val fidelity: Double = 1.0,
)

/** 角色参考（NovelAI V4.5 起的 director reference）参考什么：发给接口的 [caption] 和界面上的 [label]。 */
@kotlinx.serialization.Serializable
enum class RefMode(val caption: String, val label: String) {
    CHARACTER("character", "角色"),
    STYLE("style", "风格"),
    BOTH("character&style", "角色+风格"),
}

/**
 * 图生图 / 局部重绘的底图：[image] 是原图字节，[mask] 是遮罩（白 = 要改，null 是整张图生图），
 * [strength] 是重画幅度（0~1，越高离原图越远），[noise] 是额外噪声（NovelAI 用）。
 */
class ImageEdit(val image: ByteArray, val mask: ByteArray? = null, val strength: Double = 0.55, val noise: Double = 0.0)

/** 参考图的字节和参数（读文件之后才拿得到字节，纯参数留在 [Ref]）。 */
data class RefImage(
    val bytes: ByteArray,
    val strength: Double,
    val info: Double,
    val character: Boolean,
    val mode: RefMode = RefMode.BOTH,
    val fidelity: Double = 1.0,
) {
    override fun equals(other: Any?) = this === other
    override fun hashCode() = bytes.contentHashCode()
}

/**
 * 各后端自己的出图参数，0 / 空 / false 表示用后端默认值：
 * [steps] [cfg] [sampler] [scheduler] 给 SD WebUI、ComfyUI 内置流程和 NovelAI；[quality] [uc] [cfgRescale] [transparent] 只给 NovelAI；
 * [vae] [clipSkip] [hires] 系列 [adetailer] 只给 SD 系（WebUI 与 ComfyUI 内置流程）。
 * [interval] 是 NovelAI 同一账户两张图之间至少隔的秒数（防 429），0 用默认。
 */
data class ImageTuning(
    val steps: Int = 0,
    val cfg: Double = 0.0,
    val sampler: String = "",
    val quality: Boolean = true,
    val uc: NaiUc = NaiUc.HEAVY,
    val interval: Int = NovelAi.DEFAULT_INTERVAL,
    /** 调度器（Karras / Exponential / SGM Uniform…），空用后端默认。 */
    val scheduler: String = "",
    /** VAE 文件名，空用模型自带的。 */
    val vae: String = "",
    /** CLIP Skip：0 用默认，2 是 SD1.5 系列常见的玩法。 */
    val clipSkip: Int = 0,
    /** 高清修复：先按原尺寸出一张，再放大重画一遍。 */
    val hires: Boolean = false,
    val hiresScale: Double = 1.5,
    val hiresUpscaler: String = "",
    val hiresSteps: Int = 0,
    val hiresDenoise: Double = 0.5,
    /** ADetailer：出图后自动检测并重画脸部（需要 WebUI 装了 ADetailer 插件）。 */
    val adetailer: Boolean = false,
    /** NovelAI 的 Prompt Guidance Rescale，0 不缩放。 */
    val cfgRescale: Double = 0.0,
    /** NovelAI 直出透明背景的 PNG。 */
    val transparent: Boolean = false,
    /** NovelAI 的 Furry 数据集：在提示词最前面加 fur dataset。 */
    val furry: Boolean = false,
    /** NovelAI 的噪点表，空按模型代际默认（见 [ImageOptions.naiNoise]）。 */
    val noise: String = "",
    /** NovelAI 分角色：关了人物和各自的负面并进整句，不走角色栏。 */
    val characters: Boolean = true,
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
 * 插图设置：生图模型来自 [ModelSettings] 里各服务的生图模型，这里只管默认用哪个，
 * 以及一套套绘画预设（模型、尺寸、分镜模型、种子、间隔都在预设里）。
 */
class ImageSettings(private val context: Context, private val models: ModelSettings) {
    private val prefs = context.getSharedPreferences("image", Context.MODE_PRIVATE)

    /** 画风模板不含密钥，单独存一份，备份恢复时跟着走（image.xml 恢复时保留本机的）。 */
    private val stylePrefs = context.getSharedPreferences("image_styles", Context.MODE_PRIVATE)
    private val fallback = MutableStateFlow(prefs.getString(DEFAULT, null))

    val profiles: StateFlow<List<ImageConfig>> = models.imageProfiles

    private val customStyles = MutableStateFlow(loadStyles())

    /** 玩家自己存的画风模板；和内置的合起来见 [Illustrator.Styles.all]。 */
    val styles: StateFlow<List<Illustrator.Style>> = customStyles

    /** 插图页选中了哪一套预设。存进 stylePrefs 而不是页面内存：退出页面再进来还得是这一套。 */
    private val selectedState = MutableStateFlow(stylePrefs.getString(SELECTED, null))
    val selected: StateFlow<String?> = selectedState

    fun selectStyle(name: String?) {
        stylePrefs.edit().putString(SELECTED, name).apply()
        selectedState.value = name
    }

    fun saveStyle(style: Illustrator.Style, previous: String? = null) {
        val name = style.name.trim().ifBlank { "未命名" }
        val next = customStyles.value.filterNot { it.name == name || it.name == previous } + style.copy(name = name)
        persistStyles(next)
    }

    fun deleteStyle(name: String) {
        persistStyles(customStyles.value.filterNot { it.name == name })
        if (selectedState.value == name) selectStyle(null)
    }

    /** 改名只动这一套；卡设置里指向旧名字的引用由 CardSetups.renameImageStyle 一起改。 */
    fun renameStyle(from: String, to: String) {
        val name = to.trim().ifBlank { return }
        if (name == from) return
        persistStyles(customStyles.value.map { if (it.name == from) it.copy(name = name) else it })
        if (selectedState.value == from) selectStyle(name)
    }

    /** 导出的预设要能换设备用：把参考图字节按原路径一起装进 JSON。 */
    fun exportStyles(styles: List<Illustrator.Style>): String {
        val paths = styles.flatMap { it.refs.map(Ref::path) }.distinct()
        val data = paths.mapNotNull { path ->
            runCatching { Base64.getEncoder().encodeToString(File(path).readBytes()) }.getOrNull()?.let { path to it }
        }.toMap()
        return PresetArchive.encode(styles, data)
    }

    /** 导入一套或几套：重名另起名字，不覆盖；参考图写回私有目录。返回导入后新预设的名字。 */
    fun importStyles(text: String): List<String> {
        val archive = PresetArchive.decode(text).takeIf { it.valid } ?: throw IllegalArgumentException("文件里没有预设")
        val taken = Illustrator.Styles.all(customStyles.value).map { it.name }.toMutableSet()
        val names = mutableListOf<String>()
        val added = archive.styles.map { style ->
            val name = PresetArchive.uniqueName(style.name, taken)
            taken += name
            names += name
            val dir = File(context.filesDir, "refs").apply { mkdirs() }
            style.copy(
                name = name,
                refs = style.refs.map { ref ->
                    val bytes = archive.refBytes[ref.path]?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                        ?: return@map ref
                    val file = File(dir, "${UUID.randomUUID()}.png")
                    file.writeBytes(bytes)
                    ref.copy(path = file.absolutePath)
                },
            )
        }
        persistStyles(customStyles.value + added)
        names.firstOrNull()?.let { selectStyle(it) }
        return names
    }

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
        const val SELECTED = "selected"
    }
}
