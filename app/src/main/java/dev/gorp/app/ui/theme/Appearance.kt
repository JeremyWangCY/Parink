package dev.gorp.app.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 外观：深浅色跟随系统或固定；Android 12 起可以跟随壁纸取色。 */
class Appearance(context: Context) {
    enum class Mode(val label: String) { SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色") }

    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val modeState = MutableStateFlow(Mode.entries.firstOrNull { it.name == prefs.getString(MODE, null) } ?: Mode.SYSTEM)
    private val dynamicState = MutableStateFlow(prefs.getBoolean(DYNAMIC, false))
    val mode: StateFlow<Mode> = modeState
    val dynamic: StateFlow<Boolean> = dynamicState

    /** 正文排版：字号 / 行距 / 衬线。存同一份 ui 首选项，改完立刻作用于所有对话。 */
    private val readingState = MutableStateFlow(
        Reading(
            size = prefs.getInt(READING_SIZE, Reading().size).coerceIn(Reading.MIN, Reading.MAX),
            leading = Reading.Leading.entries.firstOrNull { it.name == prefs.getString(READING_LEADING, null) } ?: Reading.Leading.NORMAL,
            serif = prefs.getBoolean(READING_SERIF, false),
            collapseImages = prefs.getBoolean(READING_COLLAPSE_IMAGES, false),
        ),
    )
    val reading: StateFlow<Reading> = readingState

    fun setMode(value: Mode) {
        prefs.edit().putString(MODE, value.name).apply()
        modeState.value = value
    }

    fun setDynamic(value: Boolean) {
        prefs.edit().putBoolean(DYNAMIC, value).apply()
        dynamicState.value = value
    }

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
        const val MODE = "theme_mode"
        const val DYNAMIC = "theme_dynamic"
        const val READING_SIZE = "reading_size"
        const val READING_LEADING = "reading_leading"
        const val READING_SERIF = "reading_serif"
        const val READING_COLLAPSE_IMAGES = "reading_collapse_images"
    }
}
