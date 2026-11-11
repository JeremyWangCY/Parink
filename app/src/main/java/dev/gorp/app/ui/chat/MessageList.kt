package dev.gorp.app.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.gorp.app.ui.theme.softShadow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.CardFrames
import dev.gorp.app.chat.CardRegex
import dev.gorp.app.chat.Generation
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.chat.Mvu
import dev.gorp.app.chat.Swipes
import dev.gorp.app.chat.Tags
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.image.Record
import dev.gorp.app.data.llm.Meter
import dev.gorp.app.ui.settings.Collapsible
import dev.gorp.app.ui.settings.FailedBlock
import dev.gorp.app.ui.settings.PendingBlock
import dev.gorp.app.ui.theme.EaseInOutStrong
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.Hairline
import dev.gorp.app.ui.theme.LocalReading
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Motion
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.isDark
import dev.gorp.app.ui.theme.serif
import dev.gorp.app.ui.theme.tabular
import dev.gorp.app.ui.theme.tracked
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File

/**
 * 正文列表：倒排的 LazyColumn。排在楼层前面的几行（回合操作区、生成中、用量行）由 [head] 决定，
 * 跳楼的下标换算用的是同一份（[ChatLayout.Head]）。
 */
@Composable
internal fun MessageList(
    model: ChatViewModel,
    chatId: String,
    list: LazyListState,
    messages: List<MessageEntity>,
    generation: Generation?,
    round: Meter.Round?,
    head: ChatLayout.Head,
    replayable: MessageEntity?,
    onOverlay: (ChatOverlay) -> Unit,
    onJumpTo: (Long) -> Unit,
    onOpenChat: (String) -> Unit,
    fileFor: (String) -> File,
    modifier: Modifier = Modifier,
) {
    val illustrations by model.illustrations.collectAsStateWithLifecycle()
    val present by model.present.collectAsStateWithLifecycle()
    // 楼层号查一次表就够：原来每渲染一楼都要 messages.indexOf(message)，几千楼时是平方级扫描。
    val indexById = remember(messages) { messages.withIndex().associate { it.value.id to it.index } }
    val seqIndex = remember(messages) { messages.associate { it.seq to it.id } }
    LazyColumn(
        state = list,
        reverseLayout = true,
        // 右侧多留 12dp：楼层导轨贴在屏幕右缘，不然它会压住用户气泡的圆角。
        // 底部（reverseLayout 下就是 bottom）留够「回到底部」浮钮的高度，末尾一行不被它压住。
        contentPadding = PaddingValues(16.dp, 12.dp, 28.dp, 72.dp),
        modifier = modifier.fillMaxSize(),
    ) {
        // 回合操作区：紧贴正文末尾，跟着正文滚。它们作用的对象是「上一楼」，所以必须和上一楼挨着，
        // 而不是钉在屏幕底部——那儿是输入框的地盘。从上到下依次是选项、脚本按钮、快捷操作。
        if (head.tail) item(key = "tail") {
            val quick = ChatLayout.quick(generation != null, generation?.running == true, model.input.isBlank(), messages.lastOrNull()?.role)
            Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                if (model.options.isNotEmpty()) Chips(model.options, model.checked, onPick = model::pickOption, onDismiss = model::dismissOptions)
                // 「配图」在输入区和楼层长按菜单里都有，这里不再重复；「继续」写明是让 AI 接着往下写。
                val commands = if (quick) listOf("让 AI 接着写" to { model.input = "继续"; model.send() }) else emptyList()
                if (model.scriptButtons.isNotEmpty() || commands.isNotEmpty()) {
                    ScriptButtons(model.scriptButtons, model::clickScriptButton, commands)
                }
            }
        }
        if (head.generation) generation?.let { current ->
            item(key = "generation") {
                Box(Modifier.padding(top = 20.dp)) {
                    when {
                        current.error != null -> ErrorRow(current.error, onRetry = model::retry, onDismiss = model::dismissError)
                        else -> StreamingBody(current)
                    }
                }
            }
        }
        if (head.round) round?.let { current ->
            item(key = "round") {
                Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.CenterStart) {
                    RoundPill(current, onClick = { onOverlay(ChatOverlay.Stats) })
                }
            }
        }
        val frameData = model.frameData
        val reversed = messages.asReversed()
        itemsIndexed(reversed, key = { _, it -> it.id }) { index, message ->
            // 换轮（回复 → 下一条玩家消息）留大间距，同一轮内部留小间距。
            val newer = reversed.getOrNull(index - 1)
            val gap = if (newer == null) 0.dp else if (newer.role == "user") 28.dp else 14.dp
            // 正则还没跑到的楼层用原文兜底：scripts 给空表，但清洗顺序仍走同一条链。按楼缓存，别每次重组都重跑。
            // 兜底也走同一套切分：原来直接塞成一个 Text，卡留下的 HTML 面板会连同落单的 </details> 一起显示成字。
            val plain = remember(message.id, message.content) {
                CardRegex.displaySegments(CardRegex.shown(message.content, user = message.role == "user"))
            }
            MessageItem(
                message,
                shown = model.shown[message.id] ?: plain,
                frame = { html ->
                    frameData?.let {
                        key(html) {
                            CardFrame(html, CardFrames.forMessage(it, indexById[message.id] ?: 0), model::frameAction)
                        }
                    }
                },
                canRegenerate = message == replayable,
                onRegenerate = if (message.role == "user") model::retry else { { model.regenerate() } },
                onRewrite = { onOverlay(ChatOverlay.Rewrite) },
                onRefillTables = { onOverlay(ChatOverlay.Refill(message.id)) },
                onRefillPeriodic = { model.refillPeriodic() },
                onSwipe = { step -> model.swipe(message, step) },
                onIllustrate = if (message.role == "user" || generation != null) null else { { model.illustrate(message) } },
                onDebug = { onOverlay(ChatOverlay.Debug(message.id)) },
                onReview = { onOverlay(ChatOverlay.Review(message.id)) },
                onAudit = { onOverlay(ChatOverlay.Audit(message.id)) },
                onPlan = { onOverlay(ChatOverlay.Plan(message.id)) },
                images = illustrations[message.id].orEmpty().map { fileFor(it.id) to it },
                present = present,
                onImage = { image -> model.openDetail(image.second) },
                onImageAction = { record, action ->
                    when (action) {
                        ImageAction.Reroll -> model.reroll(record)
                        ImageAction.Prompt -> onOverlay(ChatOverlay.Prompt(record.id))
                        ImageAction.Detail -> model.openDetail(record)
                        ImageAction.Navigate -> ChatLayout.messageFor(record.messageId, record.floor) { seqIndex[it] }?.let(onJumpTo)
                        ImageAction.Save -> model.saveToGallery(record)
                        ImageAction.Delete -> onOverlay(ChatOverlay.DeleteImage(record.id))
                        ImageAction.Retry -> model.retryIllustration(record)
                    }
                },
                onEdit = { onOverlay(ChatOverlay.Edit(message.id)) },
                onSelectText = { onOverlay(ChatOverlay.Select(message.id)) },
                onRewind = { onOverlay(ChatOverlay.Rewind(message.id)) },
                onFork = { model.fork(message, onOpenChat) },
                modifier = Modifier.padding(bottom = gap),
            )
        }
    }
}

/**
 * 流式中的正文。按 ~14fps 取样再渲染：每个 token 都整段重跑 Markdown 解析和排版，几千字的长楼层会一路抖；
 * 取样只影响显示，落库的仍是完整正文。用 snapshotFlow 跟着变化走，没新字时不空转（审计 B1）。
 */
@Composable
private fun StreamingBody(current: Generation) {
    val latest = rememberUpdatedState(current)
    val streamed by produceState(current.text to current.draft) {
        snapshotFlow { latest.value.text to latest.value.draft }.distinctUntilChanged().collect {
            value = it
            delay(70)
        }
    }
    // 流式中的正文也过统一标签表；只剩思维链、选项这类隐藏块时仍显示等待。
    val shown = remember(streamed.first) { Tags.display(Mvu.strip(streamed.first)) }
    if (shown.isEmpty()) {
        // 评审开着时正文不推到这里，只有进度；草稿默认收起，想看再点开（只读，评审后会换成改过的）。
        Collapsible("看草稿", available = current.draft.isNotBlank(), header = { Breathing(current.phase) }) {
            val draft = remember(streamed.second) { Tags.display(Mvu.strip(streamed.second)) }
            RichText(draft)
        }
    } else RichText(shown)
}

/** 候选行动：编号清单，点一下填进输入框；默认露 4 条，其余可展开；「×」只对这一楼关掉。 */
@Composable
private fun Chips(items: List<String>, checked: Set<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    var all by remember(items) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).animateContentSize(tween(Motion.Panel, easing = EaseInOutStrong))) {
        // 右上角「×」：只对这一楼关掉候选选项，下一轮新楼自然重新出现。
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("候选行动", style = MaterialTheme.typography.labelSmall.tracked(0.12f), color = tones.faint, modifier = Modifier.weight(1f))
            IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = "关闭候选", tint = tones.faint, modifier = Modifier.size(18.dp)) }
        }
        // 做成编号清单而不是一叠卡片：四条候选占的高度少一半，也不会和正文抢注意力。
        Hairline()
        val shown = if (all) items else items.take(4)
        shown.forEachIndexed { index, item ->
            if (index > 0) Hairline()
            Row(
                Modifier.fillMaxWidth().clickable { onPick(item) }.padding(vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "%02d".format(index + 1),
                    style = MaterialTheme.typography.labelSmall.tabular().serif(),
                    color = tones.faint.copy(alpha = 0.8f),
                    modifier = Modifier.width(26.dp),
                )
                // 「要检定」写成文字标签放行尾：原来是行首 14dp 骰子，长得像输入区的检定按钮，还让没骰子的行和其他行错位。
                Text(item, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (item.trim() in checked) Text("要检定", style = MaterialTheme.typography.labelSmall, color = tones.faint, modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (items.size > 4) {
            Hairline()
            // 整行可点，内容本身就撑到 48dp（24dp 图标 + 上下各 12dp），不只靠 heightIn：复查实测这一行只有 43dp。
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).clickable { all = !all }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (all) "收起" else "还有 ${items.size - 4} 条", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Icon(if (all) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/** 酒馆助手脚本的按钮和回合操作，一行横排。 */
@Composable
private fun ScriptButtons(
    buttons: Map<String, List<String>>,
    onClick: (String, String) -> Unit,
    /** 回合操作（继续）：和脚本按钮一样是「对当前这一楼的命令」，所以排同一行，不再另起一排。 */
    extra: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val tones = LocalTones.current
    // 描边在纸上是发丝线，在深色里只有 1.6:1——按钮读起来像没有边界。这里按明暗各给一条能看见的线。
    val outline = if (tones.isDark) tones.faint.copy(alpha = 0.45f) else tones.rule
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        buttons.forEach { (script, names) ->
            names.forEach { name ->
                Text(
                    name,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .border(1.dp, outline, RoundedCornerShape(4.dp))
                        .clickable { onClick(script, name) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        extra.forEach { (label, action) ->
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .border(1.dp, outline, RoundedCornerShape(4.dp))
                    .clickable(onClick = action)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/** 等首字时：小转圈、在跑哪一步、这一步已经多少秒，放在一个浅灰胶囊里。秒数按阶段（「正文 · 1.2k 字」取「正文」）重新计。 */
@Composable
private fun Breathing(phase: String?) {
    val tones = LocalTones.current
    val stage = phase?.substringBefore(" · ")
    var seconds by remember(stage) { mutableIntStateOf(0) }
    LaunchedEffect(stage) { while (true) { delay(1000); seconds++ } }
    Row(
        Modifier.clip(CircleShape).background(tones.raised).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
        Text(
            listOfNotNull(phase ?: "思考中", "${seconds} 秒".takeIf { seconds > 0 }).joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = tones.faint,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageItem(
    message: MessageEntity,
    shown: List<CardRegex.Segment>,
    /** 这一楼的插图：文件和记录。 */
    images: List<Pair<File, Record>>,
    /** 文件已经在盘上的插图 id。 */
    present: Set<String>,
    frame: @Composable (String) -> Unit,
    canRegenerate: Boolean,
    onRegenerate: () -> Unit,
    onRewrite: () -> Unit,
    /** AI 重填这一楼的记录表 / 重算纪要类周期表。 */
    onRefillTables: () -> Unit,
    onRefillPeriodic: () -> Unit,
    /** 切上一版 / 下一版；最后一版再往右就重新生成。 */
    onSwipe: (Int) -> Unit,
    onIllustrate: (() -> Unit)?,
    onDebug: () -> Unit,
    onReview: () -> Unit,
    onAudit: () -> Unit,
    onPlan: () -> Unit,
    onImage: (Pair<File, Record>) -> Unit,
    onImageAction: (Record, ImageAction) -> Unit,
    onEdit: () -> Unit,
    onSelectText: () -> Unit,
    onRewind: () -> Unit,
    onFork: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val user = message.role == "user"
    val copy = {
        // 复制的就是看到的正文：隐藏块（构思、吐槽、备忘）不带出去。
        clipboard.setText(AnnotatedString(Tags.display(Mvu.strip(message.content))))
        Feedback.show("已复制")
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        Box {
            val press = Modifier.combinedClickable(onClick = {}, onLongClick = { menu = true })
            if (user) {
                // 用户气泡：淡赭（琥珀）底加软阴影，右下角切小——一个小直角标出「谁在说话」，不需要头像和箭头。
                val bubble = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 5.dp, bottomStart = 16.dp)
                Surface(
                    color = LocalTones.current.tint,
                    shape = bubble,
                    modifier = Modifier.padding(start = 40.dp).widthIn(max = 360.dp).softShadow(bubble).clip(bubble).then(press),
                ) {
                    Column(Modifier.padding(16.dp, 10.dp)) { Segments(shown, frame) }
                }
            } else {
                // 阅读宽度上限：平板和折叠屏上正文不拉到整屏宽，一行别超过 40 来个汉字。
                Column(
                    Modifier.widthIn(max = 680.dp).fillMaxWidth().then(press),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val show: @Composable (Pair<File, Record>) -> Unit = { image ->
                        Illustration(image.first, image.second, present = image.second.id in present, onClick = { onImage(image) }, onAction = { onImageAction(image.second, it) })
                    }
                    // 插图 agent 的图按锚点插在那一段后面；正文自带出图块的图在块原处；都找不到位置的放楼尾。
                    val (pieces, loose) = remember(shown, images) {
                        Illustrator.weave(shown, images.filter { it.second.block == null && it.second.anchor != null }.map { it.second.anchor!! to it })
                    }
                    pieces.forEach { piece ->
                        when (piece) {
                            is Illustrator.Piece.Picture -> show(piece.image)
                            is Illustrator.Piece.Part -> Segments(listOf(piece.segment), frame) { block ->
                                images.firstOrNull { it.second.block == block.index }?.let { show(it) }
                                    ?: Text(block.title.ifBlank { "插图" }, style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint)
                            }
                        }
                    }
                    (images.filter { (it.second.block == null && it.second.anchor == null) || (it.second.block != null && shown.none { segment -> segment is CardRegex.Segment.Image && segment.index == it.second.block }) } + loose).forEach { show(it) }
                }
            }
            // 按「文字 / 查看 / 生成 / 分支 / 删除」分组：查看类不花调用，生成类要调模型，分开放；
            // 删除会连带删掉后面所有楼，单独一组、标红，点了还有确认框。
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = Radius.md) {
                DropdownMenuItem(text = { Text("复制") }, onClick = { copy(); menu = false })
                DropdownMenuItem(text = { Text("选择文字") }, onClick = { onSelectText(); menu = false })
                DropdownMenuItem(text = { Text("编辑") }, onClick = { onEdit(); menu = false })
                MenuRule()
                if (!user) DropdownMenuItem(text = { Text("构思原文") }, onClick = { onPlan(); menu = false })
                DropdownMenuItem(text = { Text("评审对照") }, onClick = { onReview(); menu = false })
                if (!user) DropdownMenuItem(text = { Text("验收") }, onClick = { onAudit(); menu = false })
                DropdownMenuItem(text = { Text("诊断") }, onClick = { onDebug(); menu = false })
                val rewrite = canRegenerate && !user
                if (rewrite || onIllustrate != null || !user) MenuRule()
                if (rewrite) DropdownMenuItem(text = { Text("按要求重写") }, onClick = { onRewrite(); menu = false })
                onIllustrate?.let { DropdownMenuItem(text = { Text("配图") }, onClick = { it(); menu = false }) }
                if (!user) {
                    DropdownMenuItem(text = { Text("重填本楼记录表") }, onClick = { onRefillTables(); menu = false })
                    DropdownMenuItem(text = { Text("重写纪要表") }, onClick = { onRefillPeriodic(); menu = false })
                }
                MenuRule()
                DropdownMenuItem(text = { Text("从这里分支") }, onClick = { onFork(); menu = false })
                MenuRule()
                DropdownMenuItem(text = { Text("从这里删除", color = MaterialTheme.colorScheme.error) }, onClick = { onRewind(); menu = false })
            }
        }
        if (canRegenerate) {
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (user) Action(Icons.Outlined.Refresh, "重试", onRegenerate)
                else {
                    Action(Icons.Outlined.ContentCopy, "复制", copy)
                    Action(Icons.Outlined.EditNote, "按要求重写", onRewrite)
                    // 「重新生成」和「再生成一版」是同一件事（最后一版往右翻就是再生成），合成一个：
                    // 有多版时 ‹ n/m › 翻页，翻到最后一版，右边那颗换成刷新图标，点了再生成一版。
                    val count = Swipes.decode(message.swipes).size.coerceAtLeast(1)
                    val current = message.swipeId.coerceIn(0, count - 1)
                    if (count > 1) {
                        Action(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上一版", { onSwipe(-1) }, enabled = current > 0)
                        Text("${current + 1}/$count", style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint, modifier = Modifier.align(Alignment.CenterVertically))
                    }
                    if (current < count - 1) Action(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下一版", { onSwipe(1) })
                    else Action(Icons.Outlined.Refresh, "重新生成", { onSwipe(1) })
                }
            }
        } else if (!user && Swipes.decode(message.swipes).size > 1) {
            // 历史楼存过多版也能左右切：ChatEngine.swipe 本来就支持任意 messageId，原来只放行最后一楼。
            val count = Swipes.decode(message.swipes).size
            val current = message.swipeId.coerceIn(0, count - 1)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Action(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上一版", { onSwipe(-1) }, enabled = current > 0)
                Text("${current + 1}/$count", style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint)
                // 最后一版往右不调 onSwipe(1)：model.swipe 失败时会去重新生成最后一楼，那是历史楼不该触发的。
                Action(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下一版", { onSwipe(1) }, enabled = current < count - 1)
            }
        }
    }
}

/** 菜单里的分组线，比整块留白省高度。 */
@Composable
internal fun MenuRule() {
    HorizontalDivider(color = LocalTones.current.rule, modifier = Modifier.padding(vertical = 4.dp, horizontal = 8.dp))
}

enum class ImageAction { Reroll, Prompt, Detail, Navigate, Save, Delete, Retry }

/** 一张楼层插图：圆角、限高；点开看大图，长按重新抽卡、改提示词、看详情/切版本、回到那一层、存相册、删除。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Illustration(file: File, record: Record, present: Boolean, onClick: () -> Unit, onAction: (ImageAction) -> Unit) {
    // 先占位再画：还在画的转圈，没画成的给错误原文和重试；画好一张换一张。
    when (record.status) {
        Record.PENDING -> { PendingBlock("画图中"); return }
        Record.FAILED -> { FailedBlock("这张没画成", record.error, onRetry = { onAction(ImageAction.Retry) }, onDelete = { onAction(ImageAction.Delete) }); return }
    }
    // 文件在不在由 ViewModel 读索引时一并算好（[ChatViewModel.present]），这里不碰磁盘。
    if (!present) return
    var menu by remember { mutableStateOf(false) }
    // 收起：一楼几张图时正文会被撑得很长，收成一行随时展开。
    // 初值跟阅读设置走（新图默认折叠），状态再跟着这张图记；玩家手动展开过就不再被设置改回去。
    val defaultCollapsed = LocalReading.current.collapseImages
    var collapsed by rememberSaveable(record.id) { mutableStateOf(defaultCollapsed) }
    if (collapsed) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Radius.sm)
                .background(LocalTones.current.raised)
                .clickable { collapsed = false }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.Image, contentDescription = null, tint = LocalTones.current.faint, modifier = Modifier.size(16.dp))
            Text("插图", style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint, modifier = Modifier.weight(1f))
            Text("展开", style = MaterialTheme.typography.labelSmall, color = LocalTones.current.faint)
        }
        return
    }
    Box {
        coil.compose.AsyncImage(
            // 重画后文件名不变，按时间换缓存键。
            model = coil.request.ImageRequest.Builder(LocalContext.current).data(file).memoryCacheKey("${record.id}:${record.createdAt}").diskCacheKey("${record.id}:${record.createdAt}").build(),
            contentDescription = record.prompt,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .background(LocalTones.current.raised)
                .clip(Radius.lg)
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }),
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = Radius.md) {
            listOf(
                ImageAction.Reroll to "重新抽卡", ImageAction.Prompt to "改提示词重画", ImageAction.Detail to "看详情/切版本",
                ImageAction.Navigate to "回到那一层", ImageAction.Save to "存到相册", ImageAction.Delete to "删除",
            ).forEach { (action, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { onAction(action); menu = false })
            }
            DropdownMenuItem(text = { Text("收起") }, onClick = { collapsed = true; menu = false })
        }
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    // 48dp 是 Material 的最小点按区；原来 44 实测成了 46×48，补齐。
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(icon, contentDescription = label, tint = LocalTones.current.faint.copy(alpha = if (enabled) 1f else 0.35f), modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun Segments(segments: List<CardRegex.Segment>, frame: @Composable (String) -> Unit, image: @Composable (CardRegex.Segment.Image) -> Unit = {}) {
    segments.forEach { segment ->
        when (segment) {
            is CardRegex.Segment.Text -> RichText(segment.text)
            is CardRegex.Segment.Html -> frame(segment.html)
            is CardRegex.Segment.Image -> image(segment)
        }
    }
}

@Composable
private fun ErrorRow(error: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = Radius.md) {
        Column(Modifier.padding(16.dp, 12.dp, 8.dp, 4.dp)) {
            Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text("关闭") }
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}
