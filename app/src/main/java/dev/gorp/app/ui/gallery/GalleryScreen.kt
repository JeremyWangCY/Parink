package dev.gorp.app.ui.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.data.image.Record

/**
 * 全局图库页（左侧抽屉「图库」打开）：默认「全部对话」，可下拉选某个对话筛选；
 * 全量网格含历史版本，点图开详情，可从图导航回对应对话那一层。
 * 传 [fixedChatId] 时复用同一套网格与详情，成为「单对话图库」（不显示筛选下拉，导航只在本对话内滚动）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    onOpenChat: (String) -> Unit,
    onBack: () -> Unit,
    fixedChatId: String? = null,
    model: GalleryViewModel = viewModel(),
) {
    val all by model.all.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { model.refresh() }
    DisposableEffect(Unit) { onDispose { model.closeDetail() } }

    val chatIds = remember(all) { all.keys.sorted() }
    val shownChats = when {
        fixedChatId != null -> listOf(fixedChatId)
        filter != null -> listOfNotNull(filter)
        else -> chatIds
    }
    val items: List<Pair<String, Record>> = shownChats
        .flatMap { cid -> all[cid].orEmpty().map { cid to it } }
        .sortedByDescending { (_, r) -> r.createdAt }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (fixedChatId != null) "本对话插图库" else "图库") },
                navigationIcon = { IconButton(onClick = { model.closeDetail(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                actions = {
                    if (fixedChatId == null) Box {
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
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (items.isEmpty()) {
                Text("还没有插图", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
            } else GalleryGrid(
                items = items,
                fileFor = { cid, r -> model.file(cid, r.id) },
                onOpen = { cid, r -> model.openDetail(cid, r) },
                labelFor = { cid, _ -> if (fixedChatId == null) model.title(cid) else "" },
            )
        }
    }

    detail?.let { (chatId, gid) ->
        val group = all[chatId].orEmpty().filter { it.groupId == gid }.sortedBy { it.version }
        IllustrationDetail(
            chatId = chatId,
            group = group,
            fileFor = { model.file(chatId, it.id) },
            onSelect = { r -> model.select(chatId, r.id) },
            onReroll = { r -> model.reroll(chatId, r) },
            onDelete = { r -> model.delete(chatId, r.id) },
            onNavigate = { r ->
                GalleryNav.toRecord(chatId, r)
                model.closeDetail()
                if (fixedChatId == null) onOpenChat(chatId) else onBack()
            },
            onDismiss = model::closeDetail,
        )
    }
}
