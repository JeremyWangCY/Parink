package dev.gorp.app.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 外观：只剩正文排版。配色固定是手札浅色，没有明暗 / 跟随系统 / 壁纸取色的选项。
 * 旧版本存过的主题偏好（theme_mode、theme_dynamic）读取时一律忽略，启动时顺手清掉。
 */
class Appearance(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    init {
        if (prefs.contains("theme_mode") || prefs.contains("theme_dynamic")) {
            prefs.edit().remove("theme_mode").remove("theme_dynamic").apply()
        }
    }

    /** 正文排版：字号 / 行距 / 衬线。存同一份 ui 首选项，改完立刻作用于所有对话。 */
    private val readingState = MutableStateFlow(
        Reading(
            size = prefs.getInt(READING_SIZE, Reading().size).coerceIn(Reading.MIN, Reading.MAX),
            leading = Reading.Leading.entries.firstOrNull { it.name == prefs.getString(READING_LEADING, null) } ?: Reading.Leading.NORMAL,
            serif = prefs.getBoolean(READING_SERIF, true),
            collapseImages = prefs.getBoolean(READING_COLLAPSE_IMAGES, false),
        ),
    )
    val reading: StateFlow<Reading> = readingState

    fun setReading(value: Reading) {
        val next = value.copy(size = value.size.coerceIn(Reading.MIN, Reading.MAX))
        prefs.edit()
            .putInt(READING_SIZE, next.size)
            .putString(READING_LEADING, next.leading.name)
            .putBoolean(READING_SERIF, next.serif)
            .putBoolean(READING_COLLAPSE_IMAGES, next.collapseImages)
            .apply()
        readingState.value = next
    }

    private companion object {
        const val READING_SIZE = "reading_size"
        const val READING_LEADING = "reading_leading"
        const val READING_SERIF = "reading_serif"
        const val READING_COLLAPSE_IMAGES = "reading_collapse_images"
    }
}
