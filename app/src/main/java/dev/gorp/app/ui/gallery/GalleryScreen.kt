package dev.gorp.app.ui.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.ui.chat.IllustrationDetail
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.theme.IconAction
import dev.gorp.app.ui.theme.Blank

/** 占用大小：不到 1MB 用 KB，再往上留一位小数。 */
private fun sizeText(bytes: Long): String =
    if (bytes < 1024 * 1024) "${bytes / 1024} KB" else String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0)

/**
 * 全局图库（方案 A：设置页第 9 个分页内容，外层 SettingsScreen 提供标题栏与返回）。
 * 默认「全部对话」，可下拉按 chatId 筛选（标题取 ChatEntity.title）；全量网格含历史版本，
 * 点图开共用的 [IllustrationDetail]，可从图导航回对应对话那一层（[onOpenChat] 传 chatId + messageId）。
 */
@Composable
fun GalleryScreen(
    onOpenChat: (String, Long?) -> Unit = { _, _ -> },
    model: GalleryViewModel = viewModel(),
) {
    val all by model.all.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
    val detailRecordId by model.detailRecordId.collectAsStateWithLifecycle()
    val usage by model.usage.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var pruning by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { model.refresh() }
    DisposableEffect(Unit) { onDispose { model.closeDetail() } }

    val chatIds = remember(all) { all.keys.sorted() }
    val shownChats = if (filter != null) listOfNotNull(filter) else chatIds
    val items = shownChats
        .flatMap { cid -> all[cid].orEmpty().map { cid to it } }
        .sortedByDescending { (_, r) -> r.createdAt }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                TextButton(onClick = { menu = true }) {
                    Text(filter?.let { model.title(it) } ?: "全部对话")
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("全部对话") }, onClick = { menu = false; filter = null })
                    chatIds.forEach { cid ->
                        DropdownMenuItem(text = { Text(model.title(cid)) }, onClick = { menu = false; filter = cid })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                "${usage.first} 张 · ${sizeText(usage.second)}",
                style = MaterialTheme.typography.labelSmall,
                color = dev.gorp.app.ui.theme.LocalTones.current.faint,
            )
            IconAction(Icons.Outlined.DeleteSweep, "清理历史版本", onClick = { pruning = true })
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize().weight(1f), contentAlignment = Alignment.Center) {
                Blank("还没有插图", note = "在对话里配图")
            }
        } else GalleryGrid(
            items = items,
            fileFor = { cid, r -> model.file(cid, r.id) },
            onOpen = { cid, r -> model.openDetail(cid, r) },
            labelFor = { cid, _ -> model.title(cid) },
            modifier = Modifier.weight(1f),
        )
    }

    if (pruning) {
        Confirm(
            "清理所有对话的历史版本、没画成的图和多余文件？每个槽位当前生效的那张会保留。",
            action = "清理",
            onConfirm = { pruning = false; model.prune() },
            onDismiss = { pruning = false },
        )
    }

    detail?.let { (chatId, slotId) ->
        val versions = all[chatId].orEmpty().filter { it.slotId == slotId }.sortedBy { it.createdAt }
        IllustrationDetail(
            chatId = chatId,
            versions = versions,
            fileFor = { model.file(chatId, it.id) },
            onSelect = { r -> model.select(chatId, r.id) },
            onReroll = { r -> model.reroll(chatId, r) },
            onDelete = { r -> model.delete(chatId, r.id) },
            onDeleteSlot = { r -> model.deleteSlot(chatId, r.slotId) },
            onNavigate = { r ->
                model.closeDetail()
                onOpenChat(chatId, r.messageId)
            },
            onDismiss = model::closeDetail,
            initialId = detailRecordId,
            onInpaint = { record, mask, prompt, strength -> model.inpaint(chatId, record, mask, prompt, strength) },
            onAnimate = { model.animate(chatId, it) },
        )
    }
}
