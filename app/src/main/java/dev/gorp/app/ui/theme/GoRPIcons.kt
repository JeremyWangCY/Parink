package dev.gorp.app.ui.theme

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.gorp.app.R

/**
 * 全 App 唯一的一套图标：手札线稿。
 *
 * 画法统一：24×24 网格，内容落在 3–21 内，描边 1.75、圆头圆角；主体都是描边，只有「点」（更多的三点、骰子的点数、感叹号的点、停止键）用小面积填充点缀，规则全套一致（路径以 `f:` 开头的是填充）；颜色由 Icon 的 tint 给，
 * 这里不写任何色号。每个图标都有一条 contentDescription 字符串（res 里的 `icon_<key>`），[Glyph.label] 取它；
 * DesignRulesTest / GoRPIconsTest 钉住「每个都有文案、不重复定义」。新图标先在这里加一条，不要再直接用 `Icons.*`。
 *
 * 语义规则（别混用）：
 * - 导入 [GoRPIcons.Import]：箭头从外面往右进到盒子里；导出 [GoRPIcons.Export]：箭头从盒子里往右出去；两个都不用「向下」。
 * - 下载 [GoRPIcons.Download]：向下箭头落到底线，只给真的下载网络文件的地方。
 * - 备份 [GoRPIcons.Backup]（归档盒加上箭头）和恢复 [GoRPIcons.Restore]（回溯的钟）各是各的。
 * - 添加 [GoRPIcons.Add]（一枚加号）和新建 [GoRPIcons.NewItem]（带加号的纸页）；保存 [GoRPIcons.Save] 和另存为 [GoRPIcons.SaveAs]。
 * - 更多 [GoRPIcons.More]（三点）和设置 [GoRPIcons.Settings]（齿轮）；删除 [GoRPIcons.Trash] 和清理 [GoRPIcons.Sweep]（扫帚）。
 * - 刷新 [GoRPIcons.Refresh]（单箭头转圈，重读数据）和重新生成 [GoRPIcons.Regenerate]（双箭头循环，让模型再来一遍）。
 * 含义容易混的图标旁边写字（顶栏用 [dev.gorp.app.ui.theme.HeaderAction]，菜单、列表行本来就带字）。
 */
/** 图标可用的六个第二色（语义见各图标的注释表；颜色值在 [IconHues]）。 */
enum class IconHue(val key: String) { Red("red"), Sage("sage"), Peach("peach"), Sky("sky"), Butter("butter"), Gray("gray") }

/** 图标可用的六个第二色（语义见各图标的注释表；颜色值在 [IconHues]）。 */
enum class IconHue(val key: String) { Red("red"), Sage("sage"), Peach("peach"), Sky("sky"), Butter("butter"), Gray("gray") }

enum class Glyph(val key: String, @StringRes val desc: Int, val paths: List<String>) {
    Back("back", R.string.icon_back, listOf("M19.5 12H5.5", "M11.2 5.8 5.2 12l6 6.2")),
    ChevronRight("chevron_right", R.string.icon_chevron_right, listOf("M9.2 5.8 15.4 12l-6.2 6.2")),
    ChevronLeft("chevron_left", R.string.icon_chevron_left, listOf("M14.8 5.8 8.6 12l6.2 6.2")),
    ChevronDown("chevron_down", R.string.icon_chevron_down, listOf("M5.8 9.2 12 15.4l6.2-6.2")),
    ChevronUp("chevron_up", R.string.icon_chevron_up, listOf("M5.8 14.8 12 8.6l6.2 6.2")),
    ArrowUp("arrow_up", R.string.icon_arrow_up, listOf("M12 19.5v-15", "M5.8 10.6 12 4.4l6.2 6.2")),
    ArrowDown("arrow_down", R.string.icon_arrow_down, listOf("M12 4.5v15", "M5.8 13.4 12 19.6l6.2-6.2")),
    Close("close", R.string.icon_close, listOf("M6.2 6.2 17.8 17.8", "M17.8 6.2 6.2 17.8")),
    Check("check", R.string.icon_check, listOf("s:sage:M5 12.6 9.8 17.4 19 7.2")),
    Add("add", R.string.icon_add, listOf("s:sage:M12 5v14", "s:sage:M5 12h14")),
    Minus("minus", R.string.icon_minus, listOf("M5 12h14")),
    More("more", R.string.icon_more, listOf("h:gray:M12 4.4a1.6 1.6 0 1 0 0 3.2 1.6 1.6 0 0 0 0-3.2z", "h:gray:M12 10.4a1.6 1.6 0 1 0 0 3.2 1.6 1.6 0 0 0 0-3.2z", "h:gray:M12 16.4a1.6 1.6 0 1 0 0 3.2 1.6 1.6 0 0 0 0-3.2z")),
    Search("search", R.string.icon_search, listOf("M10.8 4.2a6.6 6.6 0 1 0 0 13.2 6.6 6.6 0 0 0 0-13.2z", "M15.8 15.8 20.2 20.2", "h:butter:M10.8 4.2a6.6 6.6 0 1 0 0 13.2 6.6 6.6 0 0 0 0-13.2z")),
    Settings("settings", R.string.icon_settings, listOf("M10.26 5.01L10.55 2.81L13.45 2.81L13.74 5.01A7.2 7.2 0 0 1 15.71 5.83L17.47 4.48L19.52 6.53L18.17 8.29A7.2 7.2 0 0 1 18.99 10.26L21.19 10.55L21.19 13.45L18.99 13.74A7.2 7.2 0 0 1 18.17 15.71L19.52 17.47L17.47 19.52L15.71 18.17A7.2 7.2 0 0 1 13.74 18.99L13.45 21.19L10.55 21.19L10.26 18.99A7.2 7.2 0 0 1 8.29 18.17L6.53 19.52L4.48 17.47L5.83 15.71A7.2 7.2 0 0 1 5.01 13.74L2.81 13.45L2.81 10.55L5.01 10.26A7.2 7.2 0 0 1 5.83 8.29L4.48 6.53L6.53 4.48L8.29 5.83A7.2 7.2 0 0 1 10.26 5.01z", "M12 9.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6z", "h:gray:M12 9.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6z")),
    Sliders("sliders", R.string.icon_sliders, listOf("M4 8h8.2", "M16.8 8H20", "M12.2 8a2.3 2.3 0 1 0 4.6 0 2.3 2.3 0 0 0-4.6 0z", "M4 16h3.2", "M11.8 16H20", "M7.2 16a2.3 2.3 0 1 0 4.6 0 2.3 2.3 0 0 0-4.6 0z", "h:gray:M12.2 8a2.3 2.3 0 1 0 4.6 0 2.3 2.3 0 0 0-4.6 0z", "h:gray:M7.2 16a2.3 2.3 0 1 0 4.6 0 2.3 2.3 0 0 0-4.6 0z")),
    Doc("doc", R.string.icon_doc, listOf("M7.5 3.5h6.2L19 8.8V18a2.5 2.5 0 0 1-2.5 2.5h-9A2.5 2.5 0 0 1 5 18V6a2.5 2.5 0 0 1 2.5-2.5z", "M13.5 3.9v3.6a1.3 1.3 0 0 0 1.3 1.3h3.8", "s:sky:M8.5 13.2h7", "s:sky:M8.5 16.6h4.5")),
    Compose("compose", R.string.icon_compose, listOf("M12.5 4H7.5A2.5 2.5 0 0 0 5 6.5v11A2.5 2.5 0 0 0 7.5 20h9a2.5 2.5 0 0 0 2.5-2.5V12", "M17.2 3.6a1.9 1.9 0 0 1 2.7 2.7l-6.9 6.9-3.5.8.8-3.5z", "M15.8 5l2.8 2.8", "h:peach:M17.2 3.6a1.9 1.9 0 0 1 2.7 2.7l-6.9 6.9-3.5.8.8-3.5z")),
    Edit("edit", R.string.icon_edit, listOf("M5 19l.9-3.9L16.6 4.4a2 2 0 0 1 2.8 0l.2.2a2 2 0 0 1 0 2.8L8.9 18.1z", "M14.8 6.3l2.9 2.9", "h:butter:M5 19l.9-3.9L16.6 4.4a2 2 0 0 1 2.8 0l.2.2a2 2 0 0 1 0 2.8L8.9 18.1z")),
    Copy("copy", R.string.icon_copy, listOf("M9.5 8.5h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-8a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2z", "s:sky:M5 15.5H4.5a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2V5")),
    Trash("trash", R.string.icon_trash, listOf("M4.5 7h15", "M9.2 7l.5-2.2h4.6l.5 2.2", "M6.7 7l.9 11.3a2 2 0 0 0 2 1.7h4.8a2 2 0 0 0 2-1.7L17.3 7", "s:red:M10.2 10.8v5.4", "s:red:M13.8 10.8v5.4")),
    Sweep("sweep", R.string.icon_sweep, listOf("M16.8 3.2 11.8 11", "M7.4 11.7c2.6.7 5.6.7 8.2 0l1.9 7.8c-3.3 1-8.7 1-12 0z", "M9.7 14.8l-.4 3.8", "M12 15.1v3.8", "M14.3 14.8l.4 3.8", "h:peach:M7.4 11.7c2.6.7 5.6.7 8.2 0l1.9 7.8c-3.3 1-8.7 1-12 0z")),
    Refresh("refresh", R.string.icon_refresh, listOf("M19.5 12a7.5 7.5 0 1 1-2.4-5.5", "s:sky:M19.7 4.3v4.3h-4.3")),
    Regenerate("regenerate", R.string.icon_regenerate, listOf("M5 11.5v-1A3.5 3.5 0 0 1 8.5 7h10", "s:peach:M16 4.5l2.7 2.5-2.7 2.5", "M19 12.5v1a3.5 3.5 0 0 1-3.5 3.5h-10", "s:peach:M8 19.5 5.3 17 8 14.5")),
    Undo("undo", R.string.icon_undo, listOf("M9.2 6 4.8 10.4l4.4 4.4", "M5.2 10.4h8.4a5 5 0 0 1 0 10h-3.6")),
    Link("link", R.string.icon_link, listOf("M10.2 13.8a3.6 3.6 0 0 0 5.1 0l3-3a3.6 3.6 0 0 0-5.1-5.1l-1.1 1.1", "s:sky:M13.8 10.2a3.6 3.6 0 0 0-5.1 0l-3 3a3.6 3.6 0 0 0 5.1 5.1l1.1-1.1")),
    Eye("eye", R.string.icon_eye, listOf("M2.8 12c2-3.8 5.2-6 9.2-6s7.2 2.2 9.2 6c-2 3.8-5.2 6-9.2 6s-7.2-2.2-9.2-6z", "M12 9.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6z", "h:sky:M12 9.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6z")),
    EyeOff("eye_off", R.string.icon_eye_off, listOf("M4.8 9.2C3.9 10 3.3 11 2.8 12c2 3.8 5.2 6 9.2 6 1.3 0 2.5-.3 3.6-.8", "M9.9 6.2c.7-.1 1.4-.2 2.1-.2 4 0 7.2 2.2 9.2 6-.6 1.1-1.3 2.1-2.2 3", "M9.9 9.9a2.8 2.8 0 0 0 4.2 4.2", "s:red:M4 4l16 16")),
    Lock("lock", R.string.icon_lock, listOf("M7 11h10a2 2 0 0 1 2 2v5.5a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V13a2 2 0 0 1 2-2z", "M8.5 11V8.5a3.5 3.5 0 0 1 7 0V11", "f:M12 14.1a1.3 1.3 0 1 0 0 2.6 1.3 1.3 0 0 0 0-2.6z", "h:butter:M7 11h10a2 2 0 0 1 2 2v5.5a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V13a2 2 0 0 1 2-2z")),
    Import("import", R.string.icon_import, listOf("M13.5 4.5h4A2.5 2.5 0 0 1 20 7v10a2.5 2.5 0 0 1-2.5 2.5h-4", "s:sky:M3.5 12H14", "s:sky:M10.2 8.2 14 12l-3.8 3.8")),
    Export("export", R.string.icon_export, listOf("M10.5 4.5h-4A2.5 2.5 0 0 0 4 7v10a2.5 2.5 0 0 0 2.5 2.5h4", "s:peach:M10 12h10.5", "s:peach:M16.8 8.2 20.5 12l-3.7 3.8")),
    Download("download", R.string.icon_download, listOf("s:sage:M12 4.5v10", "s:sage:M8 10.8l4 4 4-4", "M5 14.5V17a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-2.5")),
    Backup("backup", R.string.icon_backup, listOf("M4.5 5.5h15a1 1 0 0 1 1 1V9a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1V6.5a1 1 0 0 1 1-1z", "M5.5 10v7.5a2 2 0 0 0 2 2h9a2 2 0 0 0 2-2V10", "M12 17v-4.6", "M9.8 14.6 12 12.4l2.2 2.2", "h:gray:M4.5 5.5h15a1 1 0 0 1 1 1V9a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1V6.5a1 1 0 0 1 1-1z")),
    Restore("restore", R.string.icon_restore, listOf("M4.2 12A7.8 7.8 0 1 0 6.5 6.5", "s:sky:M4.2 4.8v3.8h3.8", "M12 8v4.2l2.8 1.7")),
    Save("save", R.string.icon_save, listOf("M5.5 4h10.5l3.5 3.5V18a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V5.5A1.5 1.5 0 0 1 5.5 4z", "M8 4v4.5h7V4", "M7.5 20v-5.5h9V20", "h:butter:M7.5 20v-5.5h9V20z")),
    SaveAs("save_as", R.string.icon_save_as, listOf("M12 20H6a2 2 0 0 1-2-2V5.5A1.5 1.5 0 0 1 5.5 4H16l3.5 3.5V11", "M8 4v4.5h7V4", "s:sage:M18 14.2v6", "s:sage:M15 17.2h6", "h:butter:M8 4v4.5h7V4z")),
    NewItem("new_item", R.string.icon_new_item, listOf("M12.8 3.5H7.5A2.5 2.5 0 0 0 5 6v12a2.5 2.5 0 0 0 2.5 2.5h5.3", "M12.8 3.5 18.5 9.2V11", "M12.8 3.8v3.7a1.3 1.3 0 0 0 1.3 1.3h4", "s:sage:M18 14.8v6", "s:sage:M15 17.8h6")),
    Sparkle("sparkle", R.string.icon_sparkle, listOf("M10.5 3.5c.6 3.8 1.9 5.1 5.7 5.7-3.8.6-5.1 1.9-5.7 5.7-.6-3.8-1.9-5.1-5.7-5.7 3.8-.6 5.1-1.9 5.7-5.7z", "h:peach:M18.5 14.2c.3 1.6.9 2.2 2.5 2.5-1.6.3-2.2.9-2.5 2.5-.3-1.6-.9-2.2-2.5-2.5 1.6-.3 2.2-.9 2.5-2.5z", "h:butter:M10.5 3.5c.6 3.8 1.9 5.1 5.7 5.7-3.8.6-5.1 1.9-5.7 5.7-.6-3.8-1.9-5.1-5.7-5.7 3.8-.6 5.1-1.9 5.7-5.7z")),
    Chat("chat", R.string.icon_chat, listOf("M7 4.5h10A3 3 0 0 1 20 7.5v6A3 3 0 0 1 17 16.5h-5.2L8 20v-3.5H7A3 3 0 0 1 4 13.5v-6A3 3 0 0 1 7 4.5z", "h:peach:M8.6 9.5a.9.9 0 1 0 0 1.8.9.9 0 0 0 0-1.8z", "h:peach:M12 9.5a.9.9 0 1 0 0 1.8.9.9 0 0 0 0-1.8z", "h:peach:M15.4 9.5a.9.9 0 1 0 0 1.8.9.9 0 0 0 0-1.8z")),
    Cards("cards", R.string.icon_cards, listOf("M9.5 5h8A2.5 2.5 0 0 1 20 7.5v10a2.5 2.5 0 0 1-2.5 2.5h-8A2.5 2.5 0 0 1 7 17.5v-10A2.5 2.5 0 0 1 9.5 5z", "M4.5 8.2v8.8a2.5 2.5 0 0 0 1.1 2.1", "s:peach:M10.5 10.5h6", "s:peach:M10.5 14h3.5")),
    Wrench("wrench", R.string.icon_wrench, listOf("M20.5 6.5a4.5 4.5 0 0 1-6 4.2L7 18.2a2 2 0 0 1-2.8-2.8l7.5-7.5A4.5 4.5 0 0 1 16 3.5l-2.5 2.5.8 2.7 2.7.8z")),
    Book("book", R.string.icon_book, listOf("M12 6.5C10.5 5 8 4.5 4.5 4.5v13c3.5 0 6 .5 7.5 2 1.5-1.5 4-2 7.5-2v-13c-3.5 0-6 .5-7.5 2z", "s:red:M12 6.5v13")),
    BookOut("book_out", R.string.icon_book_out, listOf("M4.5 5.5C7 5.5 8.8 6 10.5 7.5v12C8.8 18 7 17.5 4.5 17.5z", "M10.5 7.5C11.8 6.3 13.2 5.7 15 5.5", "s:peach:M13 14h8", "s:peach:M18 11l3 3-3 3")),
    Picture("picture", R.string.icon_picture, listOf("M6.5 4.5h11a2.5 2.5 0 0 1 2.5 2.5v10a2.5 2.5 0 0 1-2.5 2.5h-11A2.5 2.5 0 0 1 4 17V7a2.5 2.5 0 0 1 2.5-2.5z", "M9 10.2a1.6 1.6 0 1 0 0-3.2 1.6 1.6 0 0 0 0 3.2z", "s:sky:M4.2 16.5l4.8-4.3 3.8 3.3 2.7-2.3 4.3 3.6", "h:butter:M9 10.2a1.6 1.6 0 1 0 0-3.2 1.6 1.6 0 0 0 0 3.2z")),
    Braces("braces", R.string.icon_braces, listOf("M9 4H8a2 2 0 0 0-2 2v3a2 2 0 0 1-2 2 2 2 0 0 1 2 2v3a2 2 0 0 0 2 2h1", "M15 4h1a2 2 0 0 1 2 2v3a2 2 0 0 0 2 2 2 2 0 0 0-2 2v3a2 2 0 0 1-2 2h-1")),
    Brush("brush", R.string.icon_brush, listOf("M20 4l-9.5 9.5", "M9.6 13.2c-2.1-.3-3.8 1.2-3.8 3.2 0 1.1-.7 2.2-2.1 2.7 3.7 1.3 8.4.5 8.4-3.3", "h:peach:M9.6 13.2c-2.1-.3-3.8 1.2-3.8 3.2 0 1.1-.7 2.2-2.1 2.7 3.7 1.3 8.4.5 8.4-3.3z")),
    Puzzle("puzzle", R.string.icon_puzzle, listOf("M10 4a1.5 1.5 0 0 1 3 0v1.5h4a1 1 0 0 1 1 1V10h-1.5a1.5 1.5 0 0 0 0 3H18v4.5a1 1 0 0 1-1 1h-4V17a1.5 1.5 0 0 0-3 0v1.5H6a1 1 0 0 1-1-1V13h1.5a1.5 1.5 0 0 0 0-3H5V6.5a1 1 0 0 1 1-1h4z")),
    User("user", R.string.icon_user, listOf("M12 4a3.6 3.6 0 1 0 0 7.2A3.6 3.6 0 0 0 12 4z", "M4.8 20c.6-3.6 3.6-5.8 7.2-5.8s6.6 2.2 7.2 5.8", "h:peach:M12 4a3.6 3.6 0 1 0 0 7.2A3.6 3.6 0 0 0 12 4z")),
    Chip("chip", R.string.icon_chip, listOf("M8.5 6h7a2.5 2.5 0 0 1 2.5 2.5v7a2.5 2.5 0 0 1-2.5 2.5h-7A2.5 2.5 0 0 1 6 15.5v-7A2.5 2.5 0 0 1 8.5 6z", "M10.3 10.3h3.4v3.4h-3.4z", "M9.5 3v3", "M14.5 3v3", "M9.5 18v3", "M14.5 18v3", "M3 9.5h3", "M3 14.5h3", "M18 9.5h3", "M18 14.5h3", "h:gray:M10.3 10.3h3.4v3.4h-3.4z")),
    Table("table", R.string.icon_table, listOf("M6 5h12a2.5 2.5 0 0 1 2.5 2.5v9A2.5 2.5 0 0 1 18 19H6a2.5 2.5 0 0 1-2.5-2.5v-9A2.5 2.5 0 0 1 6 5z", "M3.5 10h17", "M9.5 10v9", "h:sky:M6 5h12a2.5 2.5 0 0 1 2.5 2.5V10h-17V7.5A2.5 2.5 0 0 1 6 5z")),
    TextSize("text_size", R.string.icon_text_size, listOf("M4 18l4.5-11L13 18", "M5.8 14h5.4", "s:peach:M15 18l3-7 3 7", "s:peach:M16.1 16h3.8")),
    Bug("bug", R.string.icon_bug, listOf("M9.2 7.8a2.8 2.8 0 0 1 5.6 0", "M8 8.3h8v5.7a4 4 0 0 1-8 0z", "M12 11v8", "M4 12h4", "M16 12h4", "M5 7l3 2", "M19 7l-3 2", "M5 19l3-2", "M19 19l-3-2", "h:peach:M8 8.3h8v5.7a4 4 0 0 1-8 0z")),
    NoEntry("no_entry", R.string.icon_no_entry, listOf("M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16z", "s:red:M6.4 6.4l11.2 11.2")),
    List("list", R.string.icon_list, listOf("M9.5 7h10.5", "M9.5 12h10.5", "M9.5 17h10.5", "h:sage:M5.5 6a1.1 1.1 0 1 0 0 2.2 1.1 1.1 0 0 0 0-2.2z", "h:sage:M5.5 10.9a1.1 1.1 0 1 0 0 2.2 1.1 1.1 0 0 0 0-2.2z", "h:sage:M5.5 15.9a1.1 1.1 0 1 0 0 2.2 1.1 1.1 0 0 0 0-2.2z")),
    Pulse("pulse", R.string.icon_pulse, listOf("s:sky:M3 12h4l2.5-6 4 12 2.5-6H21")),
    Nodes("nodes", R.string.icon_nodes, listOf("M12 9.6a2.4 2.4 0 1 0 0 4.8 2.4 2.4 0 0 0 0-4.8z", "M5.2 4.8a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "M18.8 4.8a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "M5.2 15.6a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "M18.8 15.6a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "M6.6 8l3.8 2.9", "M17.4 8l-3.8 2.9", "M6.6 16l3.8-2.9", "M17.4 16l-3.8-2.9", "h:sage:M12 9.6a2.4 2.4 0 1 0 0 4.8 2.4 2.4 0 0 0 0-4.8z")),
    Sort("sort", R.string.icon_sort, listOf("M4 7h16", "M4 12h11", "M4 17h6")),
    Voice("voice", R.string.icon_voice, listOf("M12 3.8a3 3 0 0 0-3 3V12a3 3 0 0 0 6 0V6.8a3 3 0 0 0-3-3z", "M6.5 11.5a5.5 5.5 0 0 0 11 0", "M12 17v3", "M9 20h6", "h:peach:M12 3.8a3 3 0 0 0-3 3V12a3 3 0 0 0 6 0V6.8a3 3 0 0 0-3-3z")),
    Globe("globe", R.string.icon_globe, listOf("M12 3.5a8.5 8.5 0 1 0 0 17 8.5 8.5 0 0 0 0-17z", "M3.5 12h17", "s:sky:M12 3.5c3 3 3 14 0 17", "s:sky:M12 3.5c-3 3-3 14 0 17")),
    Dice("dice", R.string.icon_dice, listOf("M7 4h10a3 3 0 0 1 3 3v10a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V7a3 3 0 0 1 3-3z", "h:peach:M8.6 7.3a1.2 1.2 0 1 0 0 2.4 1.2 1.2 0 0 0 0-2.4z", "h:peach:M15.4 7.3a1.2 1.2 0 1 0 0 2.4 1.2 1.2 0 0 0 0-2.4z", "h:peach:M12 10.8a1.2 1.2 0 1 0 0 2.4 1.2 1.2 0 0 0 0-2.4z", "h:peach:M8.6 14.3a1.2 1.2 0 1 0 0 2.4 1.2 1.2 0 0 0 0-2.4z", "h:peach:M15.4 14.3a1.2 1.2 0 1 0 0 2.4 1.2 1.2 0 0 0 0-2.4z")),
    Grid("grid", R.string.icon_grid, listOf("M5.5 4h4a1.5 1.5 0 0 1 1.5 1.5v4A1.5 1.5 0 0 1 9.5 11h-4A1.5 1.5 0 0 1 4 9.5v-4A1.5 1.5 0 0 1 5.5 4z", "M14.5 4h4A1.5 1.5 0 0 1 20 5.5v4a1.5 1.5 0 0 1-1.5 1.5h-4A1.5 1.5 0 0 1 13 9.5v-4A1.5 1.5 0 0 1 14.5 4z", "M5.5 13h4a1.5 1.5 0 0 1 1.5 1.5v4A1.5 1.5 0 0 1 9.5 20h-4A1.5 1.5 0 0 1 4 18.5v-4A1.5 1.5 0 0 1 5.5 13z", "M14.5 13h4a1.5 1.5 0 0 1 1.5 1.5v4a1.5 1.5 0 0 1-1.5 1.5h-4a1.5 1.5 0 0 1-1.5-1.5v-4a1.5 1.5 0 0 1 1.5-1.5z", "h:butter:M5.5 4h4A1.5 1.5 0 0 1 11 5.5v4A1.5 1.5 0 0 1 9.5 11h-4A1.5 1.5 0 0 1 4 9.5v-4A1.5 1.5 0 0 1 5.5 4z", "h:sky:M14.5 13h4a1.5 1.5 0 0 1 1.5 1.5v4a1.5 1.5 0 0 1-1.5 1.5h-4a1.5 1.5 0 0 1-1.5-1.5v-4a1.5 1.5 0 0 1 1.5-1.5z")),
    Stop("stop", R.string.icon_stop, listOf("h:red:M8.5 6.5h7A2 2 0 0 1 17.5 8.5v7a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z")),
    Expand("expand", R.string.icon_expand, listOf("M4 9V5.5A1.5 1.5 0 0 1 5.5 4H9", "M20 9V5.5A1.5 1.5 0 0 0 18.5 4H15", "M4 15v3.5A1.5 1.5 0 0 0 5.5 20H9", "M20 15v3.5a1.5 1.5 0 0 1-1.5 1.5H15")),
    Collapse("collapse", R.string.icon_collapse, listOf("M9 4v3.5A1.5 1.5 0 0 1 7.5 9H4", "M15 4v3.5A1.5 1.5 0 0 0 16.5 9H20", "M9 20v-3.5A1.5 1.5 0 0 0 7.5 15H4", "M15 20v-3.5a1.5 1.5 0 0 1 1.5-1.5H20")),
    Timeline("timeline", R.string.icon_timeline, listOf("M7 5a2 2 0 1 0 0 4 2 2 0 0 0 0-4z", "M17 15a2 2 0 1 0 0 4 2 2 0 0 0 0-4z", "M9.2 7h4.8a3 3 0 0 1 0 6h-4a3 3 0 0 0 0 6h5", "h:sky:M7 5a2 2 0 1 0 0 4 2 2 0 0 0 0-4z", "h:sky:M17 15a2 2 0 1 0 0 4 2 2 0 0 0 0-4z")),
    Checklist("checklist", R.string.icon_checklist, listOf("s:sage:M4 7l1.8 1.8L9 5.5", "s:sage:M4 16l1.8 1.8L9 14.5", "M12.5 7h7.5", "M12.5 16h7.5")),
    Prompt("prompt", R.string.icon_prompt, listOf("M6 5h12a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V8a3 3 0 0 1 3-3z", "s:sky:M7.5 10l3 2.5-3 2.5", "M13 15h4")),
    Gauge("gauge", R.string.icon_gauge, listOf("M4.5 17a8.5 8.5 0 1 1 15 0", "s:red:M12 13.2l3.5-4.5", "f:M12 12a1.3 1.3 0 1 0 0 2.6A1.3 1.3 0 0 0 12 12z")),
    Branch("branch", R.string.icon_branch, listOf("M7 3.5a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "M7 16.9a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "M17 7.4a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "M7 7.1v9.8", "M17 11a6 6 0 0 1-6 6H8.8", "h:sage:M7 3.5a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z", "h:peach:M17 7.4a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 0 0 0-3.6z")),
    AlertCircle("alert_circle", R.string.icon_alert_circle, listOf("M12 3.5a8.5 8.5 0 1 0 0 17 8.5 8.5 0 0 0 0-17z", "s:red:M12 8v4.5", "h:red:M12 15.2a1.1 1.1 0 1 0 0 2.2 1.1 1.1 0 0 0 0-2.2z")),
    CheckCircle("check_circle", R.string.icon_check_circle, listOf("M12 3.5a8.5 8.5 0 1 0 0 17 8.5 8.5 0 0 0 0-17z", "s:sage:M8 12.3l2.8 2.8L16 9.5")),
    Circle("circle", R.string.icon_circle, listOf("M12 4.5a7.5 7.5 0 1 0 0 15 7.5 7.5 0 0 0 0-15z")),
    Compare("compare", R.string.icon_compare, listOf("M6 4h4a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "M14 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-4a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z", "h:sky:M6 4h4a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "h:peach:M14 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-4a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z"));

    /** 墨线层：暖深棕，颜色由 Icon 的 tint 给（禁用 / 灰态跟着变）。名字带 `gorp:` 前缀，[theme.Icon] 据此找回第二色层。 */
    val vector: ImageVector by lazy { build("$NAME_PREFIX$key", paths.filter(::isInk)) }

    /** 第二色层：画在墨线下面；没有第二色的图标是 null。颜色取自主题的 [IconHues]。 */
    val hue: ImageVector? by lazy { paths.filterNot(::isInk).takeIf { it.isNotEmpty() }?.let { build("gorp-hue:$key", it) } }

    /** 读屏用的描述（contentDescription）。 */
    @Composable
    fun label(): String = stringResource(desc)

    companion object {
        private const val NAME_PREFIX = "gorp:"
        private const val FILL = "f:"
        private const val STROKE_HUE = "s:"
        private const val FILL_HUE = "h:"

        private val byName: Map<String, Glyph> by lazy { entries.associateBy { NAME_PREFIX + it.key } }

        /** 墨线层的 ImageVector 反查图标（不是我们的图标返回 null）。 */
        fun of(vector: ImageVector): Glyph? = byName[vector.name]

        /** 路径是墨线（含墨色小填充点），不是第二色。 */
        fun isInk(path: String): Boolean = !(path.startsWith(STROKE_HUE) || path.startsWith(FILL_HUE))

        /** 第二色路径用到的色名，单测用：`s:red:M…` → red。 */
        fun hueOf(path: String): String? =
            if (isInk(path)) null else path.substringAfter(':').substringBefore(':')

        private fun dataOf(path: String): String = when {
            path.startsWith(FILL) -> path.removePrefix(FILL)
            isInk(path) -> path
            else -> path.substringAfter(':').substringAfter(':')
        }

        private fun build(name: String, paths: List<String>): ImageVector =
            ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
                // 整个图标都是第二色（比如「添加」的加号）时墨线层是空的：放一个看不见的点，别让空 vector 出问题。
                if (paths.isEmpty()) addPath(PathParser().parsePathString("M12 12h0").toNodes(), fill = null, stroke = SolidColor(Color.Transparent), strokeLineWidth = 0.01f)
                paths.forEach { path ->
                    val nodes = PathParser().parsePathString(dataOf(path)).toNodes()
                    val hue = hueOf(path)?.let { key -> LightCraft.icons.of(key) }
                    when {
                        path.startsWith(FILL_HUE) -> addPath(nodes, fill = SolidColor(hue!!))
                        path.startsWith(STROKE_HUE) -> addPath(nodes, fill = null, stroke = SolidColor(hue!!), strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
                        path.startsWith(FILL) -> addPath(nodes, fill = SolidColor(Color.Black))
                        else -> addPath(nodes, fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
                    }
                }
            }.build()
    }
}

/** 调用点用这个：`Icon(GoRPIcons.Import, contentDescription = ...)`（Icon 用 theme 里的那个，会把第二色层叠上去）。 */
object GoRPIcons {
    val Back: ImageVector get() = Glyph.Back.vector
    val ChevronRight: ImageVector get() = Glyph.ChevronRight.vector
    val ChevronLeft: ImageVector get() = Glyph.ChevronLeft.vector
    val ChevronDown: ImageVector get() = Glyph.ChevronDown.vector
    val ChevronUp: ImageVector get() = Glyph.ChevronUp.vector
    val ArrowUp: ImageVector get() = Glyph.ArrowUp.vector
    val ArrowDown: ImageVector get() = Glyph.ArrowDown.vector
    val Close: ImageVector get() = Glyph.Close.vector
    val Check: ImageVector get() = Glyph.Check.vector
    val Add: ImageVector get() = Glyph.Add.vector
    val Minus: ImageVector get() = Glyph.Minus.vector
    val More: ImageVector get() = Glyph.More.vector
    val Search: ImageVector get() = Glyph.Search.vector
    val Settings: ImageVector get() = Glyph.Settings.vector
    val Sliders: ImageVector get() = Glyph.Sliders.vector
    val Doc: ImageVector get() = Glyph.Doc.vector
    val Compose: ImageVector get() = Glyph.Compose.vector
    val Edit: ImageVector get() = Glyph.Edit.vector
    val Copy: ImageVector get() = Glyph.Copy.vector
    val Trash: ImageVector get() = Glyph.Trash.vector
    val Sweep: ImageVector get() = Glyph.Sweep.vector
    val Refresh: ImageVector get() = Glyph.Refresh.vector
    val Regenerate: ImageVector get() = Glyph.Regenerate.vector
    val Undo: ImageVector get() = Glyph.Undo.vector
    val Link: ImageVector get() = Glyph.Link.vector
    val Eye: ImageVector get() = Glyph.Eye.vector
    val EyeOff: ImageVector get() = Glyph.EyeOff.vector
    val Lock: ImageVector get() = Glyph.Lock.vector
    val Import: ImageVector get() = Glyph.Import.vector
    val Export: ImageVector get() = Glyph.Export.vector
    val Download: ImageVector get() = Glyph.Download.vector
    val Backup: ImageVector get() = Glyph.Backup.vector
    val Restore: ImageVector get() = Glyph.Restore.vector
    val Save: ImageVector get() = Glyph.Save.vector
    val SaveAs: ImageVector get() = Glyph.SaveAs.vector
    val NewItem: ImageVector get() = Glyph.NewItem.vector
    val Sparkle: ImageVector get() = Glyph.Sparkle.vector
    val Chat: ImageVector get() = Glyph.Chat.vector
    val Cards: ImageVector get() = Glyph.Cards.vector
    val Wrench: ImageVector get() = Glyph.Wrench.vector
    val Book: ImageVector get() = Glyph.Book.vector
    val BookOut: ImageVector get() = Glyph.BookOut.vector
    val Picture: ImageVector get() = Glyph.Picture.vector
    val Braces: ImageVector get() = Glyph.Braces.vector
    val Brush: ImageVector get() = Glyph.Brush.vector
    val Puzzle: ImageVector get() = Glyph.Puzzle.vector
    val User: ImageVector get() = Glyph.User.vector
    val Chip: ImageVector get() = Glyph.Chip.vector
    val Table: ImageVector get() = Glyph.Table.vector
    val TextSize: ImageVector get() = Glyph.TextSize.vector
    val Bug: ImageVector get() = Glyph.Bug.vector
    val NoEntry: ImageVector get() = Glyph.NoEntry.vector
    val List: ImageVector get() = Glyph.List.vector
    val Pulse: ImageVector get() = Glyph.Pulse.vector
    val Nodes: ImageVector get() = Glyph.Nodes.vector
    val Sort: ImageVector get() = Glyph.Sort.vector
    val Voice: ImageVector get() = Glyph.Voice.vector
    val Globe: ImageVector get() = Glyph.Globe.vector
    val Dice: ImageVector get() = Glyph.Dice.vector
    val Grid: ImageVector get() = Glyph.Grid.vector
    val Stop: ImageVector get() = Glyph.Stop.vector
    val Expand: ImageVector get() = Glyph.Expand.vector
    val Collapse: ImageVector get() = Glyph.Collapse.vector
    val Timeline: ImageVector get() = Glyph.Timeline.vector
    val Checklist: ImageVector get() = Glyph.Checklist.vector
    val Prompt: ImageVector get() = Glyph.Prompt.vector
    val Gauge: ImageVector get() = Glyph.Gauge.vector
    val Branch: ImageVector get() = Glyph.Branch.vector
    val AlertCircle: ImageVector get() = Glyph.AlertCircle.vector
    val CheckCircle: ImageVector get() = Glyph.CheckCircle.vector
    val Circle: ImageVector get() = Glyph.Circle.vector
    val Compare: ImageVector get() = Glyph.Compare.vector
}
