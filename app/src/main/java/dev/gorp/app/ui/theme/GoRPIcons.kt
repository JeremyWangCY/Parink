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
 * 画法统一：24×24 网格，内容落在 3–21 内，描边 1.75、圆头圆角、不填充（点用一圈很小的圆代替）；颜色由 Icon 的 tint 给，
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
enum class Glyph(val key: String, @StringRes val desc: Int, val paths: List<String>) {
    Back("back", R.string.icon_back, listOf("M19 12H5", "M11 6l-6 6 6 6")),
    ChevronRight("chevron_right", R.string.icon_chevron_right, listOf("M9 6l6 6-6 6")),
    ChevronLeft("chevron_left", R.string.icon_chevron_left, listOf("M15 6l-6 6 6 6")),
    ChevronDown("chevron_down", R.string.icon_chevron_down, listOf("M6 9l6 6 6-6")),
    ChevronUp("chevron_up", R.string.icon_chevron_up, listOf("M6 15l6-6 6 6")),
    ArrowUp("arrow_up", R.string.icon_arrow_up, listOf("M12 19V5", "M6 11l6-6 6 6")),
    ArrowDown("arrow_down", R.string.icon_arrow_down, listOf("M12 5v14", "M6 13l6 6 6-6")),
    Close("close", R.string.icon_close, listOf("M6 6l12 12", "M18 6L6 18")),
    Check("check", R.string.icon_check, listOf("M5 12.5l4.5 4.5L19 7")),
    Add("add", R.string.icon_add, listOf("M12 5v14", "M5 12h14")),
    Minus("minus", R.string.icon_minus, listOf("M5 12h14")),
    More("more", R.string.icon_more, listOf("M12 4.6a1 1 0 1 0 0 2a1 1 0 1 0 0-2z", "M12 11a1 1 0 1 0 0 2a1 1 0 1 0 0-2z", "M12 17.4a1 1 0 1 0 0 2a1 1 0 1 0 0-2z")),
    Search("search", R.string.icon_search, listOf("M11 4a7 7 0 1 0 0 14a7 7 0 1 0 0-14z", "M16.5 16.5L21 21")),
    Settings("settings", R.string.icon_settings, listOf("M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z", "M12 3v2.5", "M12 18.5V21", "M3 12h2.5", "M18.5 12H21", "M5.6 5.6l1.8 1.8", "M16.6 16.6l1.8 1.8", "M5.6 18.4l1.8-1.8", "M16.6 7.4l1.8-1.8")),
    Sliders("sliders", R.string.icon_sliders, listOf("M4 8h8", "M16 8h4", "M12 8a2 2 0 1 0 4 0a2 2 0 1 0-4 0z", "M4 16h3", "M11 16h9", "M7 16a2 2 0 1 0 4 0a2 2 0 1 0-4 0z")),
    Doc("doc", R.string.icon_doc, listOf("M7 3h7l5 5v11a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M14 3v5h5", "M9 13h6", "M9 17h6")),
    Compose("compose", R.string.icon_compose, listOf("M13 4H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5", "M17.5 3.5a1.6 1.6 0 0 1 2.3 2.3L12 13.6l-3 .7.7-3z")),
    Edit("edit", R.string.icon_edit, listOf("M4 20l.8-3.6L16.5 4.7a1.6 1.6 0 0 1 2.3 0l.5.5a1.6 1.6 0 0 1 0 2.3L7.6 19.2z", "M14.5 6.7l2.8 2.8")),
    Copy("copy", R.string.icon_copy, listOf("M9 9h9a1.5 1.5 0 0 1 1.5 1.5v9A1.5 1.5 0 0 1 18 21H9a1.5 1.5 0 0 1-1.5-1.5v-9A1.5 1.5 0 0 1 9 9z", "M5 15h-.5A1.5 1.5 0 0 1 3 13.5v-9A1.5 1.5 0 0 1 4.5 3h9A1.5 1.5 0 0 1 15 4.5V5")),
    Trash("trash", R.string.icon_trash, listOf("M4 7h16", "M9 7V4.5h6V7", "M6.5 7l1 13h9l1-13", "M10 11v5", "M14 11v5")),
    Sweep("sweep", R.string.icon_sweep, listOf("M14.5 3.5L10.5 11", "M7 11h8l2 8.5H5.5z", "M9.5 15l-.4 4.5", "M12.5 15l.1 4.5")),
    Refresh("refresh", R.string.icon_refresh, listOf("M19 12a7 7 0 1 1-2.1-5", "M19 4v4h-4")),
    Regenerate("regenerate", R.string.icon_regenerate, listOf("M4 11V9a3 3 0 0 1 3-3h11", "M15 3l3 3-3 3", "M20 13v2a3 3 0 0 1-3 3H6", "M9 21l-3-3 3-3")),
    Undo("undo", R.string.icon_undo, listOf("M5 9h9a5 5 0 0 1 0 10H9", "M8 5L4.5 9 8 13")),
    Link("link", R.string.icon_link, listOf("M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1", "M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1")),
    Eye("eye", R.string.icon_eye, listOf("M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z", "M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z")),
    EyeOff("eye_off", R.string.icon_eye_off, listOf("M2.5 12S6 5.5 12 5.5c1.3 0 2.5.3 3.5.8", "M21.5 12S18 18.5 12 18.5c-1.3 0-2.5-.3-3.5-.8", "M4 4l16 16")),
    Lock("lock", R.string.icon_lock, listOf("M6 11h12a1 1 0 0 1 1 1v7a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1v-7a1 1 0 0 1 1-1z", "M8 11V8a4 4 0 0 1 8 0v3")),
    Import("import", R.string.icon_import, listOf("M14 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-4", "M3 12h11", "M10 8l4 4-4 4")),
    Export("export", R.string.icon_export, listOf("M10 4H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h4", "M10 12h11", "M17 8l4 4-4 4")),
    Download("download", R.string.icon_download, listOf("M12 4v11", "M7 11l5 5 5-5", "M5 20h14")),
    Backup("backup", R.string.icon_backup, listOf("M4 5h16v4H4z", "M5.5 9v9a2 2 0 0 0 2 2h9a2 2 0 0 0 2-2V9", "M12 17v-5", "M9.5 14.5L12 12l2.5 2.5")),
    Restore("restore", R.string.icon_restore, listOf("M4 12a8 8 0 1 0 2.5-5.8", "M4 4.5v4h4", "M12 8v4.5l3 1.7")),
    Save("save", R.string.icon_save, listOf("M5 4h11l3.5 3.5V18a2 2 0 0 1-2 2H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z", "M8 4v4.5h7V4", "M7.5 20v-5.5h9V20")),
    SaveAs("save_as", R.string.icon_save_as, listOf("M12 20H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1h11l3.5 3.5V11", "M8 4v4.5h7V4", "M18 14v6", "M15 17h6")),
    NewItem("new_item", R.string.icon_new_item, listOf("M13 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h6", "M13 3l5 5v3", "M13 3v5h5", "M18 15v6", "M15 18h6")),
    Sparkle("sparkle", R.string.icon_sparkle, listOf("M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z", "M18.5 16l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8z")),
    Chat("chat", R.string.icon_chat, listOf("M5 5h14a1.5 1.5 0 0 1 1.5 1.5v9A1.5 1.5 0 0 1 19 17h-8l-5 4v-4H5a1.5 1.5 0 0 1-1.5-1.5v-9A1.5 1.5 0 0 1 5 5z")),
    Cards("cards", R.string.icon_cards, listOf("M9 4h8a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "M4 8v9a2 2 0 0 0 1.5 1.9", "M10 9h6", "M10 12.5h6", "M10 16h3")),
    Wrench("wrench", R.string.icon_wrench, listOf("M20.5 6.5a4.5 4.5 0 0 1-6 4.2L7 18.2a2 2 0 0 1-2.8-2.8l7.5-7.5A4.5 4.5 0 0 1 16 3.5l-2.5 2.5.8 2.7 2.7.8z")),
    Book("book", R.string.icon_book, listOf("M12 6.5C10.5 5 8 4.5 4.5 4.5v13c3.5 0 6 .5 7.5 2 1.5-1.5 4-2 7.5-2v-13c-3.5 0-6 .5-7.5 2z", "M12 6.5v13")),
    BookOut("book_out", R.string.icon_book_out, listOf("M4.5 5.5C7 5.5 8.8 6 10.5 7.5v12C8.8 18 7 17.5 4.5 17.5z", "M10.5 7.5C11.8 6.3 13.2 5.7 15 5.5", "M13 14h8", "M18 11l3 3-3 3")),
    Picture("picture", R.string.icon_picture, listOf("M5.5 4.5h13a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-11a2 2 0 0 1 2-2z", "M9 10a1.5 1.5 0 1 0 0-3a1.5 1.5 0 1 0 0 3z", "M4 17l5-4.5 4 3.5 3-2.5 4 3.5")),
    Braces("braces", R.string.icon_braces, listOf("M9 4H8a2 2 0 0 0-2 2v3a2 2 0 0 1-2 2 2 2 0 0 1 2 2v3a2 2 0 0 0 2 2h1", "M15 4h1a2 2 0 0 1 2 2v3a2 2 0 0 0 2 2 2 2 0 0 0-2 2v3a2 2 0 0 1-2 2h-1")),
    Brush("brush", R.string.icon_brush, listOf("M20 4l-9.5 9.5", "M9 13c-2 0-3.5 1.5-3.5 3.5 0 1-.8 2-2 2.5 3 1 7 .5 7-3.5")),
    Puzzle("puzzle", R.string.icon_puzzle, listOf("M10 4a1.5 1.5 0 0 1 3 0v1.5h4a1 1 0 0 1 1 1V10h-1.5a1.5 1.5 0 0 0 0 3H18v4.5a1 1 0 0 1-1 1h-4V17a1.5 1.5 0 0 0-3 0v1.5H6a1 1 0 0 1-1-1V13h1.5a1.5 1.5 0 0 0 0-3H5V6.5a1 1 0 0 1 1-1h4z")),
    User("user", R.string.icon_user, listOf("M12 4a3.5 3.5 0 1 0 0 7a3.5 3.5 0 1 0 0-7z", "M5 20a7 7 0 0 1 14 0")),
    Chip("chip", R.string.icon_chip, listOf("M8 6h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2z", "M10 10h4v4h-4z", "M9 3v3", "M15 3v3", "M9 18v3", "M15 18v3", "M3 9h3", "M3 15h3", "M18 9h3", "M18 15h3")),
    Table("table", R.string.icon_table, listOf("M5 5h14a1.5 1.5 0 0 1 1.5 1.5v11A1.5 1.5 0 0 1 19 19H5a1.5 1.5 0 0 1-1.5-1.5v-11A1.5 1.5 0 0 1 5 5z", "M3.5 10h17", "M9.5 10v9")),
    TextSize("text_size", R.string.icon_text_size, listOf("M4 18l4.5-11L13 18", "M5.8 14h5.4", "M15 18l3-7 3 7", "M16.1 16h3.8")),
    Bug("bug", R.string.icon_bug, listOf("M9 8a3 3 0 0 1 6 0", "M8 8h8v6a4 4 0 0 1-8 0z", "M12 11v8", "M4 12h4", "M16 12h4", "M5 7l3 2", "M19 7l-3 2", "M5 19l3-2", "M19 19l-3-2")),
    NoEntry("no_entry", R.string.icon_no_entry, listOf("M12 4a8 8 0 1 0 0 16a8 8 0 1 0 0-16z", "M6.3 6.3l11.4 11.4")),
    List("list", R.string.icon_list, listOf("M9 7h11", "M9 12h11", "M9 17h11", "M4.5 7v.01", "M4.5 12v.01", "M4.5 17v.01")),
    Pulse("pulse", R.string.icon_pulse, listOf("M3 12h4l2.5-6 4 12 2.5-6H21")),
    Nodes("nodes", R.string.icon_nodes, listOf("M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z", "M5 5a1.8 1.8 0 1 0 0 3.6a1.8 1.8 0 0 0 0-3.6z", "M19 5a1.8 1.8 0 1 0 0 3.6a1.8 1.8 0 0 0 0-3.6z", "M5 15.4a1.8 1.8 0 1 0 0 3.6a1.8 1.8 0 0 0 0-3.6z", "M19 15.4a1.8 1.8 0 1 0 0 3.6a1.8 1.8 0 0 0 0-3.6z", "M6.5 8l4 2.8", "M17.5 8l-4 2.8", "M6.5 16l4-2.8", "M17.5 16l-4-2.8")),
    Sort("sort", R.string.icon_sort, listOf("M4 7h16", "M4 12h11", "M4 17h6")),
    Voice("voice", R.string.icon_voice, listOf("M12 4a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V7a3 3 0 0 0-3-3z", "M6.5 11.5a5.5 5.5 0 0 0 11 0", "M12 17v3", "M9 20h6")),
    Globe("globe", R.string.icon_globe, listOf("M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z", "M3.5 12h17", "M12 3.5c3 3 3 14 0 17", "M12 3.5c-3 3-3 14 0 17")),
    Dice("dice", R.string.icon_dice, listOf("M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "M8.5 8.5v.01", "M15.5 8.5v.01", "M12 12v.01", "M8.5 15.5v.01", "M15.5 15.5v.01")),
    Grid("grid", R.string.icon_grid, listOf("M4 4h6.5v6.5H4z", "M13.5 4H20v6.5h-6.5z", "M4 13.5h6.5V20H4z", "M13.5 13.5H20V20h-6.5z")),
    Stop("stop", R.string.icon_stop, listOf("M7 7h10v10H7z")),
    Expand("expand", R.string.icon_expand, listOf("M4 9V4h5", "M20 9V4h-5", "M4 15v5h5", "M20 15v5h-5")),
    Collapse("collapse", R.string.icon_collapse, listOf("M9 4v5H4", "M15 4v5h5", "M9 20v-5H4", "M15 20v-5h5")),
    Timeline("timeline", R.string.icon_timeline, listOf("M7 5a2 2 0 1 0 0 4a2 2 0 0 0 0-4z", "M17 15a2 2 0 1 0 0 4a2 2 0 0 0 0-4z", "M9 7h5a3 3 0 0 1 0 6h-4a3 3 0 0 0 0 6h5")),
    Checklist("checklist", R.string.icon_checklist, listOf("M4 7l1.8 1.8L9 5.5", "M4 16l1.8 1.8L9 14.5", "M12 7h8", "M12 16h8")),
    Prompt("prompt", R.string.icon_prompt, listOf("M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z", "M7.5 10l3 2.5-3 2.5", "M13 15h4")),
    Gauge("gauge", R.string.icon_gauge, listOf("M4.5 17a8.5 8.5 0 1 1 15 0", "M12 13l3.5-4.5", "M12 13.5v.01")),
    Branch("branch", R.string.icon_branch, listOf("M7 3.5a1.8 1.8 0 1 0 0 3.6a1.8 1.8 0 0 0 0-3.6z", "M7 16.9a1.8 1.8 0 1 0 0 3.6a1.8 1.8 0 0 0 0-3.6z", "M17 7.4a1.8 1.8 0 1 0 0 3.6a1.8 1.8 0 0 0 0-3.6z", "M7 7.1v9.8", "M17 11a6 6 0 0 1-6 6H8.8")),
    AlertCircle("alert_circle", R.string.icon_alert_circle, listOf("M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z", "M12 8v5", "M12 16v.01")),
    CheckCircle("check_circle", R.string.icon_check_circle, listOf("M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z", "M8 12.3l2.8 2.8L16 9.5")),
    Circle("circle", R.string.icon_circle, listOf("M12 4.5a7.5 7.5 0 1 0 0 15a7.5 7.5 0 1 0 0-15z")),
    Compare("compare", R.string.icon_compare, listOf("M5 4h5a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z", "M14 4h5a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1h-5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z"));

    val vector: ImageVector by lazy { build(key, paths) }

    /** 读屏用的描述（contentDescription）。 */
    @Composable
    fun label(): String = stringResource(desc)

    private companion object {
        fun build(name: String, paths: List<String>): ImageVector =
            ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
                paths.forEach { d ->
                    addPath(
                        PathParser().parsePathString(d).toNodes(),
                        fill = null,
                        stroke = SolidColor(Color.Black),
                        strokeLineWidth = 1.75f,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    )
                }
            }.build()
    }
}

/** 调用点用这个：`Icon(GoRPIcons.Import, contentDescription = ...)`。 */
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
