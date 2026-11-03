package dev.gorp.app.data.image

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.llm.ModelSettings
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** 生图接口。[needsKey] 为 false 的是本地服务，Key 可以不填。 */
enum class ImageApi(val label: String, val defaultBaseUrl: String, val defaultModel: String, val needsKey: Boolean = true) {
    OPENAI("OpenAI 兼容", "https://api.openai.com/v1", "gpt-image-1"),
    SD_WEBUI("SD WebUI", "http://127.0.0.1:7860", "sd_xl_base_1.0", needsKey = false),
    COMFYUI("ComfyUI", "http://127.0.0.1:8188", "sd_xl_base_1.0.safetensors", needsKey = false),
    NOVELAI("NovelAI", "https://image.novelai.net", "nai-diffusion-4-5-full"),
    GEMINI("Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash-image"),
}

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
