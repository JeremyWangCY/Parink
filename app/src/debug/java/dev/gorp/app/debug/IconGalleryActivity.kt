package dev.gorp.app.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SaveAs
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.Tune
import dev.gorp.app.ui.theme.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.gorp.app.ui.theme.Glyph
import dev.gorp.app.ui.theme.GoRPTheme
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.page

/**
 * 仅 debug 包：图标一览——每个新图标连同 contentDescription，左边是它取代的旧 Material 图标（有对应才画），右边是新的。
 * 旧图标只在这里出现；正式代码里已经没有任何 `Icons.*`（DesignRulesTest 守着）。
 */
class IconGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            GoRPTheme {
                val tones = LocalTones.current
                Column(Modifier.fillMaxSize().page().statusBarsPadding()) {
                    Text("图标 ${Glyph.entries.size} 个（左旧 · 中新 · 右新 24dp）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(Glyph.entries.toList(), key = { it.key }) { glyph ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                        OLD[glyph.key]?.let { Icon(it, contentDescription = null, tint = tones.faint, modifier = Modifier.size(24.dp)) }
                                    }
                                    // 新图标两种尺寸：大的看细节，24dp 是界面里的实际大小。
                                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                        Icon(glyph.vector, contentDescription = glyph.label(), modifier = Modifier.size(40.dp))
                                    }
                                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                                        Icon(glyph.vector, contentDescription = null, modifier = Modifier.size(24.dp))
                                    }
                                }
                                Text(glyph.label(), style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }

    private companion object {
        /** 新图标取代的旧 Material 图标（导入 / 导出 / 下载以前是同一个 FileDownload，正是要改的）。 */
        val OLD: Map<String, ImageVector> by lazy {
            mapOf(
                "back" to Icons.AutoMirrored.Filled.ArrowBack, "chevron_right" to Icons.AutoMirrored.Filled.KeyboardArrowRight,
                "chevron_left" to Icons.AutoMirrored.Filled.KeyboardArrowLeft, "chevron_down" to Icons.Filled.ArrowDropDown,
                "chevron_up" to Icons.Filled.ExpandLess, "arrow_up" to Icons.Filled.ArrowUpward, "arrow_down" to Icons.Filled.ArrowDownward,
                "close" to Icons.Filled.Close, "check" to Icons.Filled.Check, "add" to Icons.Outlined.Add, "minus" to Icons.Filled.Remove,
                "more" to Icons.Filled.MoreVert, "search" to Icons.Outlined.Search, "settings" to Icons.Outlined.Settings, "sliders" to Icons.Outlined.Tune,
                "doc" to Icons.Outlined.Description, "compose" to Icons.Outlined.EditNote, "edit" to Icons.Outlined.Edit, "copy" to Icons.Outlined.ContentCopy,
                "trash" to Icons.Outlined.Delete, "sweep" to Icons.Outlined.DeleteSweep, "refresh" to Icons.Outlined.Refresh, "regenerate" to Icons.Outlined.Refresh,
                "undo" to Icons.AutoMirrored.Outlined.Undo, "link" to Icons.Outlined.Link, "eye" to Icons.Filled.Visibility, "eye_off" to Icons.Filled.VisibilityOff,
                "lock" to Icons.Outlined.Lock, "import" to Icons.Outlined.FileDownload, "export" to Icons.Outlined.FileDownload, "download" to Icons.Outlined.FileDownload,
                "backup" to Icons.Outlined.Backup, "restore" to Icons.Outlined.Restore, "save" to Icons.Outlined.SaveAs, "save_as" to Icons.Outlined.SaveAs,
                "new_item" to Icons.Outlined.Add, "sparkle" to Icons.Outlined.AutoAwesome, "chat" to Icons.Outlined.ChatBubbleOutline, "cards" to Icons.Outlined.Style,
                "wrench" to Icons.Outlined.Build, "book" to Icons.AutoMirrored.Outlined.MenuBook, "book_out" to Icons.AutoMirrored.Outlined.MenuBook,
                "picture" to Icons.Outlined.Image, "braces" to Icons.Outlined.DataObject, "brush" to Icons.Outlined.Brush, "puzzle" to Icons.Outlined.Extension,
                "user" to Icons.Outlined.Person, "chip" to Icons.Outlined.SmartToy, "table" to Icons.Outlined.TableChart, "text_size" to Icons.Outlined.FormatSize,
                "bug" to Icons.Outlined.BugReport, "no_entry" to Icons.Outlined.Block, "pulse" to Icons.Outlined.NetworkCheck, "nodes" to Icons.Outlined.Hub,
                "sort" to Icons.Outlined.Sort, "voice" to Icons.Outlined.RecordVoiceOver, "globe" to Icons.Outlined.Language, "dice" to Icons.Outlined.Casino,
                "grid" to Icons.Outlined.GridView, "stop" to Icons.Filled.Stop, "expand" to Icons.Outlined.Fullscreen, "collapse" to Icons.Outlined.FullscreenExit,
                "timeline" to Icons.Outlined.Timeline, "checklist" to Icons.AutoMirrored.Outlined.Rule, "prompt" to Icons.Outlined.Insights,
                "gauge" to Icons.Outlined.Speed, "branch" to Icons.Outlined.AccountTree, "alert_circle" to Icons.Filled.ErrorOutline,
                "check_circle" to Icons.Filled.CheckCircle, "circle" to Icons.Outlined.Circle, "compare" to Icons.Outlined.EditNote,
            )
        }
    }
}
