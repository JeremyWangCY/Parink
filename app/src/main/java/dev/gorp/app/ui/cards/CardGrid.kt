package dev.gorp.app.ui.cards

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.foundation.background
import dev.gorp.app.ui.theme.LabelTone
import dev.gorp.app.ui.theme.LocalCraft
import dev.gorp.app.ui.theme.TagPill
import dev.gorp.app.ui.theme.TapeSpot
import dev.gorp.app.ui.theme.softShadow
import dev.gorp.app.ui.theme.tape
import dev.gorp.app.ui.theme.tilt
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.db.CardEntity
import dev.gorp.app.ui.settings.SearchBox
import dev.gorp.app.ui.settings.onChip
import dev.gorp.app.ui.theme.Blank
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Motion
import dev.gorp.app.ui.theme.Notice
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.page
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.serif
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 导入角色卡时文件选择器认的类型。 */
internal val CARD_TYPES = arrayOf("image/png", "application/json", "application/zip", "application/octet-stream")

/**
 * 角色卡页：卡片墙、搜索、标签筛选；点一张打开卡详情（[CardDetailSheet]）。
 *
 * 首页分栏和返回由外层导航负责，这里只画一页。[leading] 是页眉左侧的入口（外层导航给，比如设置），没有就不画。
 */
@Composable
fun CardGrid(
    onOpenChat: (String) -> Unit,
    onConfigureModel: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    model: CardLibraryViewModel = viewModel(),
) {
    val loaded by model.cards.collectAsStateWithLifecycle()
    val cards = loaded.orEmpty()
    val covers by model.covers.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.import(uris)
    }
    val pick = { picker.launch(CARD_TYPES) }
    var query by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    // 标签按出现次数取前几个，做成筛选胶囊。
    val tags = remember(cards) {
        cards.flatMap { card -> card.tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12).map { it.key }
    }
    val shown = remember(cards, query, tag) {
        cards.filter { card ->
            (query.isBlank() || card.name.contains(query.trim(), ignoreCase = true) || card.tags.contains(query.trim(), ignoreCase = true)) &&
                (tag == null || card.tags.split(',').any { it.trim() == tag })
        }
    }

    Column(modifier.fillMaxSize().page()) {
        PageHeader(
            title = "角色卡",
            leading = leading,
            // 页内只有一个操作（导入），直接放按钮，不套只有一项的 ⋮。
            actions = { IconButton(onClick = pick) { Icon(Icons.Outlined.FileDownload, contentDescription = "导入角色卡") } },
        )
        CrashNotice()
        when {
            loaded == null -> CardSkeleton()
            cards.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Blank("还没有角色卡", action = "导入角色卡", onAction = pick, secondAction = "配置模型", onSecondAction = onConfigureModel)
            }
            else -> {
                SearchBox(query, { query = it }, "搜索角色卡", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                if (tags.isNotEmpty()) {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(key = "all") { FilterChip(selected = tag == null, onClick = { tag = null }, label = { Text("全部") }, shape = CircleShape, colors = tagChipColors(null)) }
                        items(tags, key = { it }) { item -> FilterChip(selected = tag == item, onClick = { tag = if (tag == item) null else item }, label = { Text(item) }, shape = CircleShape, colors = tagChipColors(item)) }
                    }
                }
                if (shown.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    // 搜了个词什么都没有时，别留一片空白：给回退动作，清掉条件就回到全部。
                    Blank("没有匹配的角色卡", action = "清除条件", onAction = { query = ""; tag = null })
                } else LazyVerticalGrid(
                    columns = GridCells.Adaptive(150.dp),
                    contentPadding = PaddingValues(16.dp, 18.dp, 16.dp, 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    itemsIndexed(shown, key = { _, card -> card.id }) { index, card -> CardTile(card, card.id in covers, model, index) { model.open(card.id) } }
                }
            }
        }
    }
    CardDetailSheet(cards, covers, model, onOpenChat)
}

/**
 * 上次意外退出过（有没看过的崩溃记录）：页眉下一行提示，点「导出日志」存一份脱敏日志，导出后提示消失。
 * 查记录在 IO 线程。
 */
@Composable
private fun CrashNotice() {
    val context = LocalContext.current
    val app = context.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    var crashed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { crashed = withContext(Dispatchers.IO) { app.crashLog.pending() } }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { app.exportLog(it) } ?: error("写不进去") }
            }.fold({ crashed = false; Feedback.show("已导出日志") }, { Feedback.failure("导出失败", it) })
        }
    }
    if (crashed) {
        Notice(
            "上次意外退出了",
            action = "导出日志",
            onAction = { exporter.launch("GoRP-log-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".txt") },
            warn = true,
        )
    }
}

/** 卡列表第一次查回来之前的占位：和卡片同尺寸的灰块。晚 300ms 才淡入，查得快就不闪。 */
@Composable
private fun CardSkeleton() {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(300); alpha.animateTo(1f, tween(Motion.Panel, easing = EaseOutStrong)) }
    val block = MaterialTheme.colorScheme.surfaceContainerHigh
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 96.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
        userScrollEnabled = false,
        modifier = Modifier.graphicsLayer { this.alpha = alpha.value }.clearAndSetSemantics { },
    ) {
        items(4) {
            Column {
                Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(3.dp)).background(block))
                Box(Modifier.padding(top = 12.dp).fillMaxWidth(0.6f).height(12.dp).clip(CircleShape).background(block))
            }
        }
    }
}

@Composable
private fun CardTile(card: CardEntity, hasCover: Boolean, model: CardLibraryViewModel, index: Int, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    val tones = LocalTones.current
    val craft = LocalCraft.current
    val paper = Radius.lg
    // 一张贴在手帐上的卡：纸底、软阴影、顶上一条斜纹胶带，奇偶轻微歪放；按下缩一点。
    Column(
        Modifier
            .tilt(index)
            .pressScale(press)
            .softShadow(paper)
            .tape(craft.tape, TapeSpot.entries[index % TapeSpot.entries.size])
            .clip(paper)
            .background(tones.raised)
            .clickable(interactionSource = press, indication = LocalIndication.current, onClick = onClick)
            .padding(8.dp),
    ) {
        Cover(card.id, card.name, hasCover, model, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
        Text(
            card.name,
            style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        // 一行小字当副标题：有作者写作者，没有就写第一个标签（标签用柔和色块，同名同色）。
        val firstTag = card.tags.split(',').firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (card.creator.isNotBlank()) {
            Text(card.creator, style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
        } else if (firstTag.isNotBlank()) {
            TagPill(firstTag, craft.labelFor(firstTag), Modifier.padding(top = 3.dp))
        }
    }
}

/** 标签筛选胶囊：选中时换成该标签的柔和色，「全部」固定蜜桃；未选中是纸色描边。 */
@Composable
private fun tagChipColors(tag: String?) = LocalCraft.current.let { craft ->
    val label = craft.label(if (tag == null) LabelTone.Peach else craft.labelFor(tag))
    FilterChipDefaults.filterChipColors(selectedContainerColor = label.bg, selectedLabelColor = label.ink)
}

/**
 * 封面一律 3dp 切角：封面是贴上去的一张图，不需要圆角去「软化」它。
 *
 * [hasCover] 来自 [CardLibraryViewModel.covers]（IO 线程查过文件确实在）：在就画图，加载中先铺同尺寸的淡底，
 * 图到了原地换上，尺寸由调用方的 modifier 定死，卡片墙不跳；不在就是一张贴纸——淡蓝底、细框、衬线首字。
 */
@Composable
internal fun Cover(id: String, name: String, hasCover: Boolean, model: CardLibraryViewModel, modifier: Modifier) {
    val tones = LocalTones.current
    val shape = RoundedCornerShape(8.dp)
    if (hasCover) {
        val wash = ColorPainter(tones.tint)
        AsyncImage(
            model = model.coverFile(id),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            placeholder = wash,
            error = wash,
            modifier = modifier.clip(shape),
        )
    } else {
        // 没有封面：蓝的淡底 + 墨蓝首字，和其他地方的「无图」标记一致，不会被误认成占位失败。
        Box(modifier.clip(shape).background(tones.tint).border(1.dp, tones.rule, shape), contentAlignment = Alignment.Center) {
            Text(name.take(1), style = MaterialTheme.typography.headlineMedium.serif(), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
        }
    }
}

/** 列表行左侧的小封面（对话、工作台）：3:4 竖版，没图退回首字块。 */
@Composable
internal fun SmallCover(id: String, name: String, hasCover: Boolean, model: CardLibraryViewModel, modifier: Modifier = Modifier.width(44.dp).height(58.dp)) {
    val tones = LocalTones.current
    val shape = RoundedCornerShape(4.dp)
    if (hasCover) {
        val wash = ColorPainter(tones.raised)
        AsyncImage(model = model.coverFile(id), contentDescription = null, contentScale = ContentScale.Crop, placeholder = wash, error = wash, modifier = modifier.clip(shape))
    } else {
        Box(modifier.clip(shape).background(tones.raised).border(1.dp, tones.rule, shape), contentAlignment = Alignment.Center) {
            Text(name.take(1), style = MaterialTheme.typography.titleMedium.serif(), color = tones.faint)
        }
    }
}

/** 对话列表的单行预览：和正文同一套（解实体、宏、去标签，见 [OpeningPreview.line]）。 */
internal fun preview(text: String, name: String = "", render: (String) -> String = { it }): String =
    OpeningPreview.line(text, name, render)
