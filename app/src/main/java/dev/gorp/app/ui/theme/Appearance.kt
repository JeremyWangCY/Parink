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

    fun setMode(value: Mode) {
        prefs.edit().putString(MODE, value.name).apply()
        modeState.value = value
    }

    fun setDynamic(value: Boolean) {
        prefs.edit().putBoolean(DYNAMIC, value).apply()
        dynamicState.value = value
    }

    private companion object {
        const val MODE = "theme_mode"
        const val DYNAMIC = "theme_dynamic"
    }
}
