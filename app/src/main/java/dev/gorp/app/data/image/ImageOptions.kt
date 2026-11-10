package dev.gorp.app.data.image

import kotlin.random.Random

/**
 * 插图设置页上的固定选项：各后端的模型、采样器、噪点表、尺寸档、质量档。
 * 取值都是各家接口本身认的字符串（NovelAI 的模型 id、采样器名等），标签是 GoRP 自己写的。
 */
object ImageOptions {
    /** 一个选项：发给接口的 [value] 和界面上的 [label]。 */
    data class Option(val value: String, val label: String)

    /** NovelAI 模型的代际：质量词、噪点表、分角色栏都按它分。 */
    enum class NaiGen { V3, V4, V45, V5 }

    fun naiGen(model: String): NaiGen {
        val name = model.lowercase()
        return when {
            name.contains("diffusion-5") -> NaiGen.V5
            name.contains("diffusion-4-5") -> NaiGen.V45
            name.contains("diffusion-4") -> NaiGen.V4
            // nai-diffusion-3、nai-diffusion-furry-3 以及更早的都按 V3 处理。
            else -> NaiGen.V3
        }
    }

    val NAI_MODELS = listOf(
        Option("nai-diffusion-4-5-full", "V4.5 Full"),
        Option("nai-diffusion-4-5-curated", "V4.5 Curated"),
        Option("nai-diffusion-5-full", "V5"),
        Option("nai-diffusion-4-full", "V4 Full"),
        Option("nai-diffusion-4-curated-preview", "V4 Curated"),
        Option("nai-diffusion-3", "V3"),
        Option("nai-diffusion-furry-3", "Furry V3"),
    )

    val NAI_SAMPLERS = listOf(
        Option("k_euler_ancestral", "Euler Ancestral"),
        Option("k_euler", "Euler"),
        Option("k_dpmpp_2s_ancestral", "DPM++ 2S Ancestral"),
        Option("k_dpmpp_2m_sde", "DPM++ 2M SDE"),
        Option("k_dpmpp_2m", "DPM++ 2M"),
        Option("k_dpmpp_sde", "DPM++ SDE"),
    )

    /** 空值表示按代际用默认：V3~V4.5 发 karras，V5 不发（让服务端自己选）。 */
    val NAI_NOISE = listOf(
        Option("", "默认"),
        Option("karras", "karras"),
        Option("native", "native"),
        Option("exponential", "exponential"),
        Option("polyexponential", "polyexponential"),
    )

    fun naiNoise(model: String, chosen: String): String? = chosen.ifBlank { if (naiGen(model) == NaiGen.V5) null else "karras" }

    /** 官网免费档的像素上限（订阅内不扣 Anlas）。 */
    const val NAI_FREE_PIXELS = 1024 * 1024

    /** NovelAI 尺寸档：前三个是官网默认的竖 / 横 / 方，后面的小图、大图、壁纸超出或低于免费档。 */
    val NAI_SIZES = listOf(
        Option("832x1216", "竖"),
        Option("1216x832", "横"),
        Option("1024x1024", "方"),
        Option("512x768", "小竖"),
        Option("768x512", "小横"),
        Option("1024x1536", "大竖"),
        Option("1536x1024", "大横"),
        Option("1088x1920", "壁纸竖"),
        Option("1920x1088", "壁纸横"),
    )

    /** 这个尺寸会不会扣 Anlas（超过免费档的像素数）。 */
    fun naiCostsAnlas(size: String): Boolean = ImageFormats.size(size).let { (w, h) -> (w / 64 * 64) * (h / 64 * 64) > NAI_FREE_PIXELS }

    /** 各后端的尺寸档。OpenAI 官方模型只收固定几档；Gemini 只认宽高比，这里给几个常用比例对应的尺寸。 */
    fun sizes(api: ImageApi, model: String): List<Option> {
        val name = model.lowercase()
        return when (api) {
            ImageApi.NOVELAI -> NAI_SIZES
            ImageApi.OPENAI -> when {
                name.startsWith("dall-e-3") -> listOf(Option("1024x1792", "竖"), Option("1792x1024", "横"), Option("1024x1024", "方"))
                name.startsWith("dall-e-2") -> listOf(Option("1024x1024", "方"))
                else -> listOf(Option("1024x1536", "竖"), Option("1536x1024", "横"), Option("1024x1024", "方"))
            }
            ImageApi.GEMINI -> listOf(Option("896x1152", "3:4"), Option("768x1344", "9:16"), Option("1024x1024", "1:1"), Option("1152x896", "4:3"), Option("1344x768", "16:9"))
            ImageApi.SD_WEBUI, ImageApi.COMFYUI -> listOf(Option("832x1216", "竖"), Option("1216x832", "横"), Option("1024x1024", "方"), Option("768x1344", "长竖"), Option("1344x768", "长横"))
        }
    }

    /** OpenAI 的 quality / Gemini 的 imageSize 可选档；空列表表示这个模型不收这个参数。第一项（空值）是默认。 */
    fun grades(api: ImageApi, model: String): List<Option> {
        val name = model.lowercase()
        return when {
            api == ImageApi.OPENAI && name.startsWith("gpt-image") -> listOf(Option("", "自动"), Option("low", "低"), Option("medium", "中"), Option("high", "高"))
            api == ImageApi.OPENAI && name.startsWith("dall-e-3") -> listOf(Option("", "标准"), Option("hd", "高清"))
            api == ImageApi.GEMINI -> listOf(Option("", "默认"), Option("1K", "1K"), Option("2K", "2K"), Option("4K", "4K"))
            else -> emptyList()
        }
    }

    /** 种子：NovelAI 只收 0~2³²-1，SD 把负数当随机，统一在这个范围里取。 */
    const val MAX_SEED = 4_294_967_295L

    fun seed(random: Random = Random.Default): Long = random.nextLong(0, MAX_SEED + 1)
}
