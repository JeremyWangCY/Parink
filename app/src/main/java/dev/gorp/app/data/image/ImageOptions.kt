package dev.gorp.app.data.image

import kotlin.random.Random

/**
 * 插图设置里的固定选项和按模型代际的判断：NovelAI 的模型、采样器、噪点表、扣 Anlas 的尺寸，以及种子范围。
 * 取值都是 NovelAI 接口本身认的字符串，标签是 GoRP 自己写的。
 */
object ImageOptions {
    data class Option(val value: String, val label: String)

    /** NovelAI 模型的代际：质量词、噪点表、角色参考都按它分。 */
    enum class NaiGen { V3, V4, V45, V5 }

    fun naiGen(model: String): NaiGen {
        val name = model.lowercase()
        return when {
            name.contains("diffusion-5") -> NaiGen.V5
            name.contains("diffusion-4-5") -> NaiGen.V45
            name.contains("diffusion-4") -> NaiGen.V4
            // nai-diffusion-3、nai-diffusion-furry-3 以及更早的都按 V3。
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

    /** 空值是按代际默认：V3~V4.5 发 karras，V5 不发（交给服务端）。 */
    val NAI_NOISE = listOf(
        Option("", "默认"),
        Option("karras", "karras"),
        Option("native", "native"),
        Option("exponential", "exponential"),
        Option("polyexponential", "polyexponential"),
    )

    fun naiNoise(model: String, chosen: String): String? = chosen.ifBlank { if (naiGen(model) == NaiGen.V5) null else "karras" }

    /** 订阅内不扣 Anlas 的像素上限。 */
    const val NAI_FREE_PIXELS = 1024 * 1024

    /** 这个尺寸会不会扣 Anlas（按 64 取整后超过免费档）。 */
    fun naiCostsAnlas(size: String): Boolean = ImageFormats.size(size).let { (w, h) -> (w / 64 * 64) * (h / 64 * 64) > NAI_FREE_PIXELS }

    /** 种子：NovelAI 只收 0~2³²-1，SD 把负数当随机，统一在这个范围里取。 */
    const val MAX_SEED = 4_294_967_295L

    fun seed(random: Random = Random.Default): Long = random.nextLong(0, MAX_SEED + 1)
}
