package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gorp.app.ui.theme.Blank

/**
 * 带搜索的选择器：选项多了（超过 [SEARCH_THRESHOLD] 个）下拉菜单要滚半天，换成底部面板，
 * 顶上一个搜索框实时过滤。选项少的地方继续用平铺的下拉 / 分段，不套这个。
 *
 * 每一项是「前导图标 + 名称 + 一行能力小字」；搜索同时匹配名称和小字（能力标签），
 * 多个词用空格分开，要同时命中。
 */
internal const val SEARCH_THRESHOLD = 8

/** 一个可选项。[hint] 是名称下面的灰色小字，同时参与搜索；[leading] 是前导（首字图标之类）。 */
internal class PickerOption<T>(
    val key: T,
    val label: String,
    val hint: String? = null,
    val leading: (@Composable () -> Unit)? = null,
)

/** 选项数超过阈值才值得搜索。 */
internal fun needsSearch(count: Int): Boolean = count > SEARCH_THRESHOLD

/** 按名称和小字过滤；查询词为空返回全部，多个词（空格分开）要全部命中，不分大小写。 */
internal fun <T> filterOptions(options: List<PickerOption<T>>, query: String): List<PickerOption<T>> {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return options
    return options.filter { option ->
        val haystack = option.label + " " + option.hint.orEmpty()
        words.all { haystack.contains(it, ignoreCase = true) }
    }
}

/**
 * 底部面板里的搜索选择。搜索词用 rememberSaveable：转屏、改字号后还在。
 * 选中项带勾；点一项立刻回调并由调用方关面板。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SearchablePicker(
    options: List<PickerOption<T>>,
    selected: T?,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    hint: String = "搜索 ${options.size} 项",
) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = filterOptions(options, query)
    BottomSheet(onDismiss = onDismiss) {
        Column {
            SearchBox(query, { query = it }, hint, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
            if (shown.isEmpty()) {
                Blank("没有匹配的", note = "换个词试试", compact = true)
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Group {
                            shown.forEachIndexed { index, option ->
                                GroupRow(
                                    option.label,
                                    first = index == 0,
                                    subtitle = option.hint,
                                    leading = option.leading,
                                    trailing = if (option.key == selected) ({
                                        Icon(Icons.Filled.Check, contentDescription = "当前", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp))
                                    }) else null,
                                    onClick = { onSelect(option.key) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
