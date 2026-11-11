package dev.gorp.app.ui.nav

import androidx.compose.ui.graphics.vector.ImageVector
import dev.gorp.app.ui.theme.GoRPIcons

/**
 * 设置的分页，顺序就是总列表里的顺序（前五个一组，后三个一组）。
 * 路由参数用 [name]；不要再按下标跳。
 */
enum class SettingsPage(val label: String, val icon: ImageVector) {
    MODELS("模型", GoRPIcons.Chip),
    PRESETS("预设", GoRPIcons.Doc),
    SHEETS("表格", GoRPIcons.Table),
    IMAGES("插图", GoRPIcons.Picture),
    WRITING("写作", GoRPIcons.Compose),
    PLUGINS("插件", GoRPIcons.Puzzle),
    USER("用户", GoRPIcons.User),
    GENERAL("通用", GoRPIcons.Settings),
    ;

    companion object {
        fun parse(name: String?): SettingsPage? = entries.firstOrNull { it.name == name }

        /**
         * 旧的分页下标（卡库抽屉还按 Int 跳）：0..7 依次对应上面八页；8 曾是图库，现在是独立页面，见 [Routes.LEGACY_GALLERY_INDEX]。
         * 卡库改成直接传 [SettingsPage] 后删掉。
         */
        fun fromIndex(index: Int): SettingsPage? = entries.getOrNull(index)
    }
}

/**
 * 页面路由。页面之间只按这里的函数拼地址，不手写字符串。
 *
 * - 卡库：[LIBRARY]，起始页。
 * - 对话：`chat/{id}?mid={mid}`，[mid] 是要定位到的那一楼的消息 id（图库「回到那一层」用），没有就不带。
 * - 设置：`settings?page={page}`，不带 page 进总列表。
 * - 图库：[GALLERY]。
 */
object Routes {
    const val LIBRARY = "library"
    const val CHAT = "chat/{id}?mid={mid}"
    const val SETTINGS = "settings?page={page}"
    const val GALLERY = "gallery"

    const val ARG_ID = "id"
    const val ARG_MID = "mid"
    const val ARG_PAGE = "page"

    /** [ARG_MID] 的「没有」：导航参数不能是可空 Long，用负数表示。 */
    const val NO_MESSAGE = -1L

    /** 卡库抽屉里「图库」的旧下标。 */
    const val LEGACY_GALLERY_INDEX = 8

    fun chat(id: String, mid: Long? = null): String =
        "chat/" + encode(id) + (mid?.takeIf { it >= 0 }?.let { "?mid=$it" } ?: "")

    fun settings(page: SettingsPage? = null): String = if (page == null) "settings" else "settings?page=${page.name}"

    /** 路径段里的保留字符转义。对话 id 是 UUID，一般用不上；防的是导入时带进来的奇怪 id。 */
    private fun encode(segment: String): String =
        java.net.URLEncoder.encode(segment, Charsets.UTF_8.name()).replace("+", "%20")
}
