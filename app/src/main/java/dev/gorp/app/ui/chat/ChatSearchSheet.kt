package dev.gorp.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.FloorSearch
import dev.gorp.app.data.db.FloorHit
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import kotlinx.coroutines.delay

/**
 * 整局正文检索：几千楼时靠记忆翻不现实，搜关键词直接跳到那一楼。
 * 只回命中楼的预览，点一条才把那一楼读进列表（[onJump] 走和楼层导航同一条定位逻辑）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatSearchSheet(model: ChatViewModel, onJump: (Long) -> Unit, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    var query by rememberSaveable { mutableStateOf("") }
    /** null 表示还没搜过（空关键词）。 */
    var hits by remember { mutableStateOf<List<FloorHit>?>(null) }
    var searching by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }

    // 打开就聚焦，省一次点击；键盘由系统自己弹。
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.isEmpty()) {
            hits = null
            searching = false
            return@LaunchedEffect
        }
        searching = true
        // 全表扫，防抖 250ms：一边打字一边扫几十万字没必要。
        delay(250)
        hits = runCatching { model.search(q) }.getOrDefault(emptyList())
        searching = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Row(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(tones.raised)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, tint = tones.faint, modifier = Modifier.size(20.dp))
                Box(Modifier.weight(1f).padding(start = 10.dp)) {
                    if (query.isEmpty()) {
                        Text("搜索这一局的正文", style = MaterialTheme.typography.bodyMedium, color = tones.faint)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(field),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).clickable { query = "" },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Close, contentDescription = "清空", tint = tones.faint, modifier = Modifier.size(18.dp)) }
                }
            }

            val list = hits
            when {
                searching && list == null -> Row(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalArrangement = Arrangement.Center,
                ) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                list == null -> Text(
                    "输入关键词，搜的是整局正文（不只是已经加载的楼层）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tones.faint,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                )
                list.isEmpty() -> Text(
                    "没有找到「${query.trim()}」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tones.faint,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                )
                else -> {
                    Text(
                        "找到 ${list.size} 处" + if (list.size >= FloorSearch.LIMIT) "（只显示最近 ${FloorSearch.LIMIT} 处）" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = tones.faint,
                        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp),
                    )
                    LazyColumn(
                        Modifier.heightIn(max = 460.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        items(list, key = { it.id }) { hit ->
                            HitRow(hit, query.trim()) { onJump(hit.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HitRow(hit: FloorHit, query: String, onClick: () -> Unit) {
    val tones = LocalTones.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Radius.md)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "第 ${hit.seq + 1} 楼",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                if (hit.role == "user") " · 我" else " · 角色",
                style = MaterialTheme.typography.labelSmall,
                color = tones.faint,
            )
        }
        Text(
            highlight(FloorSearch.snippet(hit.preview, query), query, MaterialTheme.colorScheme.primary),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 命中词标成主色加粗，扫列表时一眼看到在哪。 */
private fun highlight(text: String, query: String, color: androidx.compose.ui.graphics.Color): AnnotatedString {
    if (query.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var start = 0
        while (start <= text.length) {
            val at = text.indexOf(query, start, ignoreCase = true)
            if (at < 0) {
                append(text.substring(start))
                break
            }
            append(text.substring(start, at))
            withStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold)) {
                append(text.substring(at, at + query.length))
            }
            start = at + query.length
        }
    }
}
