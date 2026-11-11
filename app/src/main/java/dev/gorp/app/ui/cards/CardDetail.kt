package dev.gorp.app.ui.cards

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.Macros
import dev.gorp.app.chat.Mvu
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.Opening
import dev.gorp.app.data.db.CardEntity
import dev.gorp.app.data.db.ChatSummary
import dev.gorp.app.ui.settings.AddRow
import dev.gorp.app.ui.settings.BottomSheet
import dev.gorp.app.ui.settings.CardSetupSheet
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.theme.EaseInOutStrong
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Motion
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.tabular
import dev.gorp.app.ui.theme.tight
import dev.gorp.app.ui.theme.whenText

/**
 * 卡详情底部面板：[CardLibraryViewModel.opened] 不为空时出现。上面是卡（[CardDetail]），下面是这张卡的对话（[ChatList]）。
 * 属于「单条详情」，按 Kit.kt 顶上的规矩用 BottomSheet。
 */
@Composable
internal fun CardDetailSheet(cards: List<CardEntity>, covers: Set<String>, model: CardLibraryViewModel, onOpenChat: (String) -> Unit) {
    val opened by model.opened.collectAsStateWithLifecycle()
    val chats by model.chats.collectAsStateWithLifecycle()
    val importing = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = opened?.first
        if (uri != null && id != null) model.importChat(id, uri, onOpenChat)
    }
    val (id, card) = opened ?: return
    val entity = cards.firstOrNull { it.id == id } ?: return
    // 用户名改了要跟着重组，不能直接读 StateFlow.value。
    val userName by (LocalContext.current.applicationContext as GoRPApp).settings.userName.collectAsStateWithLifecycle()
    val render: (String) -> String = remember(userName, card?.name, entity.name) {
        val macros = Macros(userName, card?.name ?: entity.name)
        macros::render
    }
    BottomSheet(onDismiss = model::close) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            CardDetail(
                entity, card, id in covers, chats.size, model, render,
                onNew = { opening -> model.newChat(id, opening, onOpenChat) },
                onDelete = { model.delete(id) },
            )
            ChatList(
                chats = chats,
                enabled = card != null,
                onOpen = { chatId -> model.close(); onOpenChat(chatId) },
                onDelete = model::deleteChat,
                onImport = { importing.launch(arrayOf("*/*")) },
                render = render,
                name = userName,
            )
        }
    }
}

/**
 * 卡详情：封面大图做头，名字压在渐变上；下面是数字小块、标签胶囊、开场白横滑卡（点选哪张就用哪张开局）、
 * 主按钮和两个色调圆钮、可展开的简介。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardDetail(
    entity: CardEntity,
    card: CharacterCard?,
    hasCover: Boolean,
    chatCount: Int,
    model: CardLibraryViewModel,
    render: (String) -> String,
    onNew: (Opening?) -> Unit,
    onDelete: () -> Unit,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    var configuring by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val openings = card?.openings.orEmpty()
    var picked by rememberSaveable(entity.id) { mutableIntStateOf(0) }
    // -1 表示没打开预览；点小卡片时设为对应下标。
    var previewing by rememberSaveable(entity.id) { mutableIntStateOf(-1) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri -> uri?.let(model::writeCardExport) }
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))) {
            if (hasCover) {
                AsyncImage(model = model.coverFile(entity.id), contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize().background(scheme.primary))
            } else {
                Box(Modifier.fillMaxSize().background(scheme.primary), contentAlignment = Alignment.Center) {
                    // 图底用实心蓝、字用 onPrimary：深浅两套都能到 5:1 以上，比半透明渐变上压白字稳。
                    Text(entity.name.take(1), style = MaterialTheme.typography.displayMedium, color = scheme.onPrimary.copy(alpha = 0.9f))
                }
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0.35f to Color.Transparent,
                        0.55f to Color.Black.copy(alpha = 0.12f),
                        0.7f to Color.Black.copy(alpha = 0.32f),
                        0.85f to Color.Black.copy(alpha = 0.55f),
                        1f to Color.Black.copy(alpha = 0.72f),
                    ),
                ),
            )
            Box(Modifier.align(Alignment.TopCenter).padding(top = 10.dp).size(36.dp, 4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.7f)))
            Column(Modifier.align(Alignment.BottomStart).padding(20.dp, 16.dp)) {
                Text(entity.name, style = MaterialTheme.typography.headlineSmall.tight(), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (entity.creator.isNotBlank()) Text("@" + entity.creator, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
            }
        }

        card?.let {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat("${it.openings.size}", "开场白", Modifier.weight(1f))
                Stat("${it.book?.entries?.size ?: 0}", "世界书", Modifier.weight(1f))
                Stat("$chatCount", "对话", Modifier.weight(1f))
                Stat(it.spec.removePrefix("chara_card_").uppercase().ifEmpty { "V1" }, "格式", Modifier.weight(1f))
            }
        }

        val tags = entity.tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tags.isNotEmpty()) {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                tags.take(12).forEach { tag ->
                    Text("# $tag", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.clip(CircleShape).background(tones.raised).padding(horizontal = 10.dp, vertical = 4.dp))
                }
            }
        }

        if (openings.size > 1) {
            // 卡片宽度按屏宽自适应，留一点下一张的边提示可横滑；高度给足，长开场白不再被压扁。
            val cardWidth = (LocalConfiguration.current.screenWidthDp.dp - 72.dp).coerceAtMost(320.dp)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(openings.size, key = { index -> openings[index].id }) { index ->
                    OpeningCard(index, openings[index], selected = picked == index, width = cardWidth) {
                        picked = index      // 保留单选
                        previewing = index  // 点一下看全文
                    }
                }
            }
        }

        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onNew(openings.getOrNull(picked)) },
                enabled = card != null,
                shape = CircleShape,
                colors = dev.gorp.app.ui.theme.accentButton(),
                contentPadding = PaddingValues(vertical = 12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(if (openings.size > 1) "从开场白 ${picked + 1} 开始" else "新对话", modifier = Modifier.padding(start = 8.dp))
            }
            if (card != null) FilledTonalIconButton(onClick = { configuring = true }) { Icon(Icons.Outlined.Tune, contentDescription = "卡设置") }
            // 导出和删除都是低频操作，收进 ⋮；删除单独一组、标红，点了还要确认。
            Box {
                FilledTonalIconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "更多") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = Radius.md) {
                    if (card != null) {
                        DropdownMenuItem(text = { Text("导出 PNG") }, leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) }, onClick = { menu = false; model.prepareCardExport(entity.id, png = true, saver::launch) })
                        DropdownMenuItem(text = { Text("导出 JSON") }, leadingIcon = { Icon(Icons.Outlined.DataObject, contentDescription = null) }, onClick = { menu = false; model.prepareCardExport(entity.id, png = false, saver::launch) })
                        HorizontalDivider()
                    }
                    DropdownMenuItem(
                        text = { Text("删除角色卡", color = scheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = scheme.error) },
                        onClick = { menu = false; confirming = true },
                    )
                }
            }
        }

        card?.description?.takeIf { it.isNotBlank() }?.let { text ->
            Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(Radius.lg)
                    .background(tones.raised)
                    .clickable { expanded = !expanded }
                    .animateContentSize(tween(Motion.Panel, easing = EaseInOutStrong))
                    .padding(14.dp, 12.dp),
            ) {
                Text(text.trim(), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = tones.faint,
                    modifier = Modifier.align(Alignment.CenterHorizontally).size(20.dp),
                )
            }
        }
    }
    // 点小卡片打开的全文预览：不触发任何开局副作用；「用这张开局」才复用既有 onNew。
    if (previewing in openings.indices && card != null) {
        OpeningPreviewSheet(
            cardName = entity.name,
            openings = openings,
            index = previewing,
            card = card,
            onStart = { opening ->
                picked = previewing
                previewing = -1
                onNew(opening)
            },
            onDismiss = { previewing = -1 },
            renderMacros = render,
        )
    }
    if (configuring && card != null) CardSetupSheet(entity.id, Mvu.enabled(card), onDismiss = { configuring = false })
    if (confirming) Confirm("删除「${entity.name}」？", note = "连同所有对话一并删除", onConfirm = { confirming = false; onDelete() }, onDismiss = { confirming = false })
}

/** 开场白横滑里的一张：序号、选中勾、前几行摘要；长开场白标出这只是摘要。 */
@Composable
private fun OpeningCard(index: Int, opening: Opening, selected: Boolean, width: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    val press = remember { MutableInteractionSource() }
    // 预览文本只做轻量字符串处理并按正文缓存；重渲染（显示正则 / 拆段 / HTML）只在大预览打开时做一次。
    val preview = remember(opening.text) { OpeningPreview.build(opening.text) }
    Column(
        Modifier
            .pressScale(press)
            .width(width)
            .heightIn(min = 200.dp)
            .clip(Radius.lg)
            .background(if (selected) tones.tint else tones.raised)
            .border(1.5.dp, if (selected) scheme.primary else Color.Transparent, Radius.lg)
            .clickable(interactionSource = press, indication = LocalIndication.current, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}", style = MaterialTheme.typography.labelLarge, color = if (selected) scheme.primary else tones.faint, modifier = Modifier.weight(1f))
            if (selected) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(16.dp))
        }
        Text(preview.text, style = MaterialTheme.typography.bodySmall, maxLines = 7, overflow = TextOverflow.Ellipsis)
        preview.badge?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.primary) }
    }
}

/** 一个数字小块：大号数值、灰色小字。只是读数、点不了，所以不加底色（加了像能点的卡片）。 */
@Composable
private fun Stat(value: String, label: String, modifier: Modifier) {
    Column(modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium.tabular(), maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = LocalTones.current.faint)
    }
}

/** 对话列表：灰底分组，左滑删除（先确认），长按也能删；末尾一行导入聊天记录。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ChatList(
    chats: List<ChatSummary>,
    enabled: Boolean,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onImport: () -> Unit,
    name: String = "",
    render: (String) -> String = { it },
) {
    var deleting by remember { mutableStateOf<ChatSummary?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    Column(Modifier.padding(16.dp, 14.dp, 16.dp, 28.dp).fillMaxWidth().clip(Radius.lg).background(tones.raised)) {
        chats.forEachIndexed { index, chat ->
            androidx.compose.runtime.key(chat.id) {
                if (index > 0) Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(tones.rule))
                val swipe = rememberSwipeToDismissBoxState(confirmValueChange = { value ->
                    if (value == SwipeToDismissBoxValue.EndToStart) deleting = chat
                    false
                })
                SwipeToDismissBox(
                    state = swipe,
                    enableDismissFromStartToEnd = false,
                    backgroundContent = {
                        Box(Modifier.fillMaxSize().background(scheme.errorContainer).padding(end = 20.dp), contentAlignment = Alignment.CenterEnd) {
                            Icon(Icons.Outlined.Delete, contentDescription = null, tint = scheme.error)
                        }
                    },
                ) {
                    Box {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(tones.raised)
                                .combinedClickable(onClick = { onOpen(chat.id) }, onLongClick = { menu = chat.id })
                                .padding(16.dp, 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(chat.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val line = remember(chat.preview, name, render) { chat.preview?.let { preview(it, name, render) }?.takeIf { it != "…" } }
                                line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 10.dp)) {
                                Text(whenText(context, chat.updatedAt), style = MaterialTheme.typography.labelSmall, color = tones.faint)
                                Text(
                                    "${chat.floors}",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = scheme.primary,
                                    modifier = Modifier.padding(top = 4.dp).clip(CircleShape).background(tones.tint).padding(horizontal = 7.dp, vertical = 1.dp),
                                )
                            }
                        }
                        DropdownMenu(expanded = menu == chat.id, onDismissRequest = { menu = null }, shape = Radius.md) {
                            DropdownMenuItem(
                                text = { Text("删除", color = scheme.error) },
                                leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = scheme.error) },
                                onClick = { menu = null; deleting = chat },
                            )
                        }
                    }
                }
            }
        }
        AddRow("导入聊天记录", Icons.Outlined.FileDownload, enabled = enabled, first = chats.isEmpty(), onClick = onImport)
    }
    deleting?.let { chat ->
        Confirm("删除「${chat.title}」？", onConfirm = { onDelete(chat.id); deleting = null }, onDismiss = { deleting = null })
    }
}
