package dev.gorp.app.ui.cards

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.LabelTone
import dev.gorp.app.ui.theme.LocalCraft
import dev.gorp.app.ui.theme.TagPill
import dev.gorp.app.ui.theme.TapeSpot
import dev.gorp.app.ui.theme.softShadow
import dev.gorp.app.ui.theme.tape
import dev.gorp.app.ui.theme.tilt
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.ui.settings.BottomSheet
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.theme.Blank
import dev.gorp.app.ui.theme.Hairline
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.SectionLabel
import dev.gorp.app.ui.theme.page
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.serif
import dev.gorp.app.ui.theme.tabular
import dev.gorp.app.ui.theme.tight

/** 世界书页：每个对话自己的一本（选对话后打开），加独立世界书（点开勾选挂到哪些卡上，长按删除）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookList(
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    model: CardLibraryViewModel = viewModel(),
) {
    val tones = LocalTones.current
    val cards by model.cards.collectAsStateWithLifecycle()
    val covers by model.covers.collectAsStateWithLifecycle()
    val recent by model.recent.collectAsStateWithLifecycle()
    val books by model.books.collectAsStateWithLifecycle()
    val bound by model.bookCards.collectAsStateWithLifecycle()
    val chatBook by model.chatBook.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var chatTitle by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.importBooks(uris)
    }
    LaunchedEffect(Unit) { model.loadBooks() }
    LaunchedEffect(open) { open?.let(model::loadBookCards) }

    Column(modifier.fillMaxSize().page()) {
        PageHeader(
            title = "世界书",
            leading = leading,
            // 导入只留顶栏图标：列表底部再放一行「导入世界书」是重复入口。
            actions = { IconButton(onClick = { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }) { Icon(Icons.Outlined.FileDownload, contentDescription = "导入世界书") } },
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            item(key = "h:chat") { SectionLabel("对话", indent = 0.dp) }
            // 每个对话自己的一本：原书加对话里的改动和记录表。卡名已经显示在每一行，不按卡多走一层。
            item(key = "chat-book") {
                Column(Modifier.padding(vertical = 6.dp).softShadow(Radius.lg).clip(Radius.lg).background(tones.raised)) {
                    Row(Modifier.fillMaxWidth().clickable { picking = true }.padding(horizontal = 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("对话世界书", style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp), modifier = Modifier.weight(1f))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = tones.faint, modifier = Modifier.size(18.dp))
                    }
                }
            }
            item(key = "h:books") { SectionLabel("独立世界书", count = books.size, indent = 0.dp) }
            if (books.isEmpty()) item(key = "empty") { Blank("没有独立世界书", compact = true) }
            items(books, key = { it.first }) { (name, count) ->
                val press = remember { MutableInteractionSource() }
                Column(
                    Modifier.padding(vertical = 6.dp).pressScale(press).softShadow(Radius.lg).clip(Radius.lg).background(tones.raised)
                        .combinedClickable(interactionSource = press, indication = LocalIndication.current, onLongClick = { deleting = name }) { open = name },
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp), modifier = Modifier.weight(1f))
                        TagPill("$count 条", LocalCraft.current.labelFor(name))
                    }
                }
            }
        }
    }
    if (picking) {
        ChatPickSheet(
            recent,
            onPick = { chat -> picking = false; chatTitle = chat.title.ifBlank { chat.cardName }; model.openChatBook(chat.id) },
            onDismiss = { picking = false },
        )
    }
    chatBook?.let { (chatId, view) ->
        ChatBookSheet(
            title = chatTitle,
            view = view,
            onSave = { uid, raw -> model.saveChatEntry(chatId, uid, raw) },
            onRevert = { uid -> model.revertChatEntry(chatId, uid) },
            onDismiss = { model.openChatBook(null) },
        )
    }
    open?.let { name ->
        BottomSheet(onDismiss = { open = null }) {
            Text(name, style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
            LazyColumn(Modifier.heightIn(max = 480.dp), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 24.dp)) {
                items(cards.orEmpty(), key = { it.id }) { card ->
                    Row(
                        Modifier.fillMaxWidth().clip(Radius.md).clickable { model.toggleBook(name, card.id) }.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(card.id, card.name, card.id in covers, model, Modifier.size(32.dp, 44.dp))
                        Text(card.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
                        Checkbox(checked = card.id in bound, onCheckedChange = { model.toggleBook(name, card.id) })
                    }
                }
            }
        }
    }
    deleting?.let { name ->
        Confirm("删除「$name」？", onConfirm = { model.deleteBook(name); deleting = null }, onDismiss = { deleting = null })
    }
}
