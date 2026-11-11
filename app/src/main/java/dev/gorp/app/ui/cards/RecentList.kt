package dev.gorp.app.ui.cards

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import dev.gorp.app.ui.theme.Sticker
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.LabelTone
import dev.gorp.app.ui.theme.LocalCraft
import dev.gorp.app.ui.theme.TagPill
import dev.gorp.app.ui.theme.TapeSpot
import dev.gorp.app.ui.theme.softShadow
import dev.gorp.app.ui.theme.tape
import dev.gorp.app.ui.theme.tilt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.Macros
import dev.gorp.app.data.db.RecentChat
import dev.gorp.app.ui.settings.SearchBox
import dev.gorp.app.ui.theme.Blank
import dev.gorp.app.ui.theme.Hairline
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.SectionLabel
import dev.gorp.app.ui.theme.page
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.serif
import dev.gorp.app.ui.theme.tabular
import dev.gorp.app.ui.theme.whenText

/**
 * 对话页：所有卡的最近对话，按今天 / 昨天 / 7 天内 / 30 天内 / 更早分组。每行是竖版封面、卡名、标题、最后一句、时间和楼数。
 * [onBrowseCards] 是空状态的出口（去角色卡页挑一张）。
 */
@Composable
fun RecentList(
    onOpenChat: (String) -> Unit,
    onBrowseCards: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    model: CardLibraryViewModel = viewModel(),
) {
    val recent by model.recent.collectAsStateWithLifecycle()
    val covers by model.covers.collectAsStateWithLifecycle()
    val tones = LocalTones.current
    val context = LocalContext.current
    val userName by (context.applicationContext as GoRPApp).settings.userName.collectAsStateWithLifecycle()
    // 对话多了只能按日期翻；按卡名、标题、最后一句搜。
    var query by rememberSaveable { mutableStateOf("") }
    val matched = remember(recent, query) {
        val q = query.trim()
        if (q.isEmpty()) recent else recent.filter { q in it.cardName || q in it.title || it.preview?.contains(q) == true }
    }
    val groups = remember(matched) { groupByAge(matched) }
    Column(modifier.fillMaxSize().page()) {
        PageHeader(title = "对话", leading = leading)
        if (recent.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Blank("还没有对话", action = "挑一张角色卡", onAction = onBrowseCards)
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            item(key = "search") { SearchBox(query, { query = it }, "搜索对话", Modifier.padding(vertical = 4.dp)) }
            if (matched.isEmpty()) item(key = "none") {
                Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    Blank("没有匹配的对话", action = "清除条件", onAction = { query = "" })
                }
            }
            groups.forEach { (label, chats) ->
                item(key = "h:$label") { SectionLabel(label, count = chats.size, indent = 0.dp) }
                itemsIndexed(chats, key = { _, chat -> chat.id }) { index, chat ->
                    val press = remember { MutableInteractionSource() }
                    val craft = LocalCraft.current
                    // 一周内还在动的对话盖「连载中」贴纸；整张卡是一页贴在手帐上的纸。
                    val serial = chat.floors > 0 && System.currentTimeMillis() - chat.updatedAt < 7 * 24 * 3600 * 1000L
                    Box(Modifier.padding(top = 12.dp, bottom = 6.dp)) {
                        Column(
                            Modifier.fillMaxWidth()
                                .tilt(index)
                                .pressScale(press)
                                .softShadow(Radius.lg)
                                .tape(craft.tape, TapeSpot.entries[index % TapeSpot.entries.size])
                                .clip(Radius.lg)
                                .background(tones.raised)
                                .clickable(interactionSource = press, indication = LocalIndication.current) { onOpenChat(chat.id) },
                        ) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 78.dp).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            SmallCover(chat.cardId, chat.cardName, chat.cardId in covers, model)
                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                Text(chat.cardName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp))
                                chat.title.takeIf { it != chat.cardName }?.let {
                                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = tones.faint, modifier = Modifier.padding(top = 1.dp))
                                }
                                // 同一张卡的几段对话靠最后一句区分；和卡详情的对话列表同一套预览处理。
                                val line = remember(chat.preview, userName, chat.cardName) {
                                    chat.preview?.let { raw -> preview(raw, userName) { Macros(userName, chat.cardName).render(it) } }?.takeIf { it != "…" }
                                }
                                line?.let {
                                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                            Column(Modifier.padding(start = 10.dp), horizontalAlignment = Alignment.End) {
                                Text(whenText(context, chat.updatedAt), style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint)
                                if (chat.floors > 0) Text("${chat.floors} 楼", style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint, modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                        }
                        if (serial) Sticker("连载中", Modifier.align(Alignment.BottomEnd).offset(x = 2.dp, y = 10.dp))
                    }
                }
            }
        }
    }
}

/** 按更新时间分组，组的顺序就是列表顺序（输入已按时间倒序）。 */
private fun groupByAge(chats: List<RecentChat>): List<Pair<String, List<RecentChat>>> {
    val now = System.currentTimeMillis()
    val day = 24 * 3600 * 1000L
    val midnight = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    return chats.groupBy {
        when {
            it.updatedAt >= midnight -> "今天"
            it.updatedAt >= midnight - day -> "昨天"
            now - it.updatedAt < 7 * day -> "7 天内"
            now - it.updatedAt < 30 * day -> "30 天内"
            else -> "更早"
        }
    }.toList()
}
