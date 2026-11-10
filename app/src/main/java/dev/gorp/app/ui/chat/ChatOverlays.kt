package dev.gorp.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.Branches
import dev.gorp.app.chat.Mvu
import dev.gorp.app.chat.Recall
import dev.gorp.app.chat.Tags
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.image.Record
import dev.gorp.app.data.llm.Meter
import dev.gorp.app.plugin.PluginManifest
import dev.gorp.app.ui.settings.BottomSheet
import dev.gorp.app.ui.settings.CardSetupSheet
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.settings.EditSheet
import dev.gorp.app.ui.settings.ReadingSheet
import dev.gorp.app.ui.settings.SheetActions
import dev.gorp.app.ui.theme.Blank
import dev.gorp.app.ui.theme.ContentPage
import dev.gorp.app.ui.theme.EditPage
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import java.io.File

/**
 * 对话页的弹层：按 [overlay] 画当前开着的那一个。确认用 [Confirm]、有输入要保存的用 [EditSheet] / [EditPage]（没保存就关先问），
 * 长文本走整页，不再手写 AlertDialog（见 Kit.kt 顶上的弹层规矩）。按 id 找不回那一楼 / 那张图（被删了、窗口换了）就直接关掉。
 */
@Composable
internal fun ChatOverlays(
    overlay: ChatOverlay?,
    onClose: () -> Unit,
    onOpen: (ChatOverlay) -> Unit,
    model: ChatViewModel,
    app: GoRPApp,
    messages: List<MessageEntity>,
    atLatest: Boolean,
    round: Meter.Round?,
    recalled: List<Recall.Item>,
    gallery: List<Record>,
    panels: List<PluginManifest>,
    tools: List<Tool>,
    onJumpTo: (Long) -> Unit,
    onOpenChat: (String) -> Unit,
    onSettings: () -> Unit,
    fileFor: (String) -> File,
) {
    val chatId = model.chatId
    fun message(id: Long) = messages.firstOrNull { it.id == id }
    fun record(id: String) = gallery.firstOrNull { it.id == id }
    // 本对话插图库、图片菜单「回到那一层」都按插图记录找楼。
    val jumpToRecord = { record: Record ->
        ChatLayout.messageFor(record.messageId, record.floor) { seq -> messages.firstOrNull { it.seq == seq }?.id }?.let(onJumpTo)
    }

    when (overlay) {
        null -> {}
        is ChatOverlay.Debug -> DebugSheet(chatId, overlay.messageId, onClose)
        is ChatOverlay.Review -> ReviewSheet(chatId, overlay.messageId, onClose)
        is ChatOverlay.Audit -> AuditSheet(chatId, overlay.messageId, last = overlay.messageId == messages.lastOrNull()?.id, onDismiss = onClose)
        is ChatOverlay.Plan -> PlanSheet(chatId, overlay.messageId, onClose)
        ChatOverlay.State -> ContentPage(title = "变量与表格", onClose = onClose) {
            // 要看很多行的主内容用统一整页壳：没有小横条、不会下滑误退，表格有整屏宽度。
            StatePanel(chatId, Modifier.fillMaxWidth().weight(1f), embedded = true)
        }
        ChatOverlay.Script -> ScriptSheet(chatId, onClose)
        ChatOverlay.Plugins -> if (panels.isNotEmpty()) PluginSheet(app, chatId, panels, onClose) else Closed(onClose)
        ChatOverlay.Setup -> model.setup?.let { (cardId, mvu) ->
            CardSetupSheet(cardId, mvu, onDismiss = onClose, onAllSettings = { onClose(); onSettings() })
        } ?: Closed(onClose)
        ChatOverlay.ReadingLayout -> ReadingSheet(app.appearance, onClose)
        ChatOverlay.Find -> ChatSearchSheet(model, onJump = { id -> onClose(); onJumpTo(id) }, onDismiss = onClose)
        // 用量面板只在有回合数据时开；没有就关（原来在组合期写状态，审计 B3）。
        ChatOverlay.Stats -> round?.let { RoundSheet(it, recalled, title = "最新一楼用量", onDismiss = onClose) } ?: Closed(onClose)
        ChatOverlay.Toolbox -> if (tools.size > 1) Toolbox(tools, onClose) else Closed(onClose)
        ChatOverlay.Dice -> CheckPanel(model::checkBook, onDismiss = onClose) { model.pendingCheck = it; onClose() }
        ChatOverlay.Gallery -> ChatGallerySheet(
            chatId = chatId,
            model = model,
            onNavigateToFloor = { record -> onClose(); jumpToRecord(record) },
            onDismiss = { onClose(); model.reload() },
            onIllustrate = tools.firstOrNull { it.label == ILLUSTRATE }?.let { tool -> { onClose(); tool.onClick() } },
        )
        ChatOverlay.Branches -> BranchSheet(model, onOpen = { onClose(); onOpenChat(it) }, onDismiss = onClose)
        is ChatOverlay.Select -> message(overlay.messageId)?.let { SelectPage(it, onClose) } ?: Closed(onClose)
        is ChatOverlay.Edit -> message(overlay.messageId)?.let { target ->
            EditFloor(model, target, isLast = atLatest && messages.lastOrNull()?.id == target.id, onClose)
        } ?: Closed(onClose)
        ChatOverlay.Rewrite -> TextSheet(model, "rewrite", "", "重写要求", "重写", onClose) { model.regenerate(it) }
        is ChatOverlay.Refill -> TextSheet(model, "refill:${overlay.messageId}", "", "填错处", "重填", onClose, title = "重填这一楼的记录表") {
            model.refillTables(overlay.messageId, it.trim().ifBlank { null })
        }
        is ChatOverlay.Prompt -> record(overlay.recordId)?.let { target ->
            val draft = model.draft("prompt:${target.id}") { target.prompt }
            EditPage(
                title = "改提示词重画",
                dirty = draft.text != target.prompt,
                onClose = { model.clearDraft(); onClose() },
                onSave = { model.redraw(target, draft.text); model.clearDraft(); onClose() },
                saveEnabled = draft.text.isNotBlank(),
                saveLabel = "重画",
            ) {
                OutlinedTextField(
                    draft.text, { draft.text = it }, shape = Radius.md,
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(16.dp),
                )
            }
        } ?: Closed(onClose)
        is ChatOverlay.DeleteImage -> record(overlay.recordId)?.let { target ->
            val versions = gallery.count { it.slotId == target.slotId }
            Confirm(
                text = if (versions > 1) "删除这一版？" else "删除这张插图？",
                note = "删除后不可恢复",
                onConfirm = { model.deleteIllustration(target); onClose() },
                onDismiss = onClose,
            )
        } ?: Closed(onClose)
        is ChatOverlay.Rewind -> message(overlay.messageId)?.let { target ->
            val after = messages.count { it.seq > target.seq }
            Confirm(
                text = if (after > 0) "删除这一楼和之后的 $after 楼？" else "删除这一楼？",
                onConfirm = { model.rewind(target); onClose() },
                onDismiss = onClose,
            )
        } ?: Closed(onClose)
    }
}

/** 「配一张图」工具的名字：工具箱和插图库空状态共用。 */
internal const val ILLUSTRATE = "配一张图"

/** 弹层要的东西已经没了（楼被删、插件关了）：下一帧关掉，不在组合期改状态。 */
@Composable
private fun Closed(onClose: () -> Unit) {
    LaunchedEffect(Unit) { onClose() }
}

/** 编辑这一楼：长文本走整页（审计 B20），没保存就关先问；草稿在 ViewModel 里，旋转不丢（A6）。 */
@Composable
private fun EditFloor(model: ChatViewModel, message: MessageEntity, isLast: Boolean, onClose: () -> Unit) {
    val draft = model.draft("edit:${message.id}") { message.content }
    // 重算状态只允许最后一楼；中间楼把该项禁掉。
    val recompute = draft.recompute && isLast
    EditPage(
        title = "编辑这一楼",
        dirty = draft.text != message.content || recompute,
        onClose = { model.clearDraft(); onClose() },
        onSave = { model.edit(message, draft.text, recompute); model.clearDraft(); onClose() },
        saveEnabled = true,
    ) {
        Column(Modifier.weight(1f).padding(16.dp)) {
            OutlinedTextField(draft.text, { draft.text = it }, shape = Radius.md, modifier = Modifier.fillMaxWidth().weight(1f))
            // 意思写进单选标签里，下面不再另加一行解释（审计 B27）。
            Choice("仅改文字，不动变量和记录表", selected = !recompute, enabled = true) { draft.recompute = false }
            Choice(if (isLast) "重算变量、记录表和纪要" else "重算状态（只有最后一楼能用）", selected = recompute, enabled = isLast) { draft.recompute = true }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(Radius.md).clickable(enabled = enabled, onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = if (enabled) MaterialTheme.colorScheme.onSurface else LocalTones.current.faint)
    }
}

/** 一句话的要求（重写要求、记录表哪里填错了）：短表单走底部面板，写了字没提交就关先问。 */
@Composable
private fun TextSheet(
    model: ChatViewModel,
    key: String,
    initial: String,
    hint: String,
    action: String,
    onClose: () -> Unit,
    title: String? = null,
    onSubmit: (String) -> Unit,
) {
    val draft = model.draft(key) { initial }
    val close = { model.clearDraft(); onClose() }
    EditSheet(dirty = draft.text != initial, onDismiss = close) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 12.dp)) }
            OutlinedTextField(
                draft.text, { draft.text = it }, placeholder = { Text(hint) }, shape = Radius.md,
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 240.dp),
            )
        }
        SheetActions(onDismiss = close, onSave = { onSubmit(draft.text); close() }, saveLabel = action)
    }
}

/** 选择文字：整楼放进可选中的整页里，挑一句复制；右上角复制全部。 */
@Composable
private fun SelectPage(message: MessageEntity, onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val text = Tags.display(Mvu.strip(message.content))
    ContentPage(
        title = "选择文字",
        onClose = onClose,
        actions = {
            IconButton(onClick = {
                clipboard.setText(AnnotatedString(text))
                Feedback.show("已复制")
                onClose()
            }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "复制全部") }
        },
    ) {
        SelectionContainer(Modifier.weight(1f)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) { RichText(text) }
        }
    }
}

/** 分支树：缩进表示从哪一楼分出来，当前对话加粗，点别的切过去。打开时由 ViewModel 读一次（审计 B8）。 */
@Composable
private fun BranchSheet(model: ChatViewModel, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { model.loadBranches() }
    val nodes by model.branches.collectAsStateWithLifecycle()
    val tones = LocalTones.current
    BottomSheet(onDismiss = onDismiss) {
        Text("分支", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        val list = nodes
        when {
            list == null -> CircularProgressIndicator(Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
            list.size <= 1 -> Blank("无分支", compact = true)
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(list, key = Branches.Node::chatId) { node ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !node.current) { onOpen(node.chatId) }
                            .padding(start = (16 + node.depth * 16).dp, top = 12.dp, bottom = 12.dp, end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            node.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            fontWeight = if (node.current) FontWeight.SemiBold else null,
                        )
                        node.floor?.let { Text("第 ${it + 1} 楼", style = MaterialTheme.typography.labelSmall, color = tones.faint) }
                    }
                }
            }
        }
    }
}
