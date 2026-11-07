package dev.gorp.app.ui.cards

import dev.gorp.app.ui.settings.BottomSheet
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import dev.gorp.app.ui.theme.EaseOutStrong
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.gorp.app.ui.settings.onChip
import dev.gorp.app.ui.settings.Tag
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import dev.gorp.app.ui.theme.pressScale
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.gorp.app.ui.theme.EaseInOutStrong
import dev.gorp.app.ui.theme.tabular
import dev.gorp.app.ui.theme.tight
import dev.gorp.app.ui.theme.whenText
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Brush
import dev.gorp.app.ui.settings.AddRow
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.graphics.Color
import dev.gorp.app.ui.settings.CardSetupSheet
import dev.gorp.app.chat.Mvu
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Blank
import dev.gorp.app.ui.theme.Hairline
import dev.gorp.app.ui.theme.NavBar
import dev.gorp.app.ui.theme.NavItem
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.SectionLabel
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.page
import dev.gorp.app.ui.theme.serif
import dev.gorp.app.ui.theme.tracked
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import android.text.format.DateUtils
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.Opening
import dev.gorp.app.data.db.CardEntity
import dev.gorp.app.data.db.ChatSummary
import dev.gorp.app.data.db.RecentChat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.SolidColor
import kotlinx.coroutines.launch
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.Checkbox
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardLibraryScreen(onOpenChat: (String) -> Unit, onSettings: (Int) -> Unit, model: CardLibraryViewModel = viewModel()) {
    val loaded by model.cards.collectAsStateWithLifecycle()
    val cards = loaded.orEmpty()
    val opened by model.opened.collectAsStateWithLifecycle()
    val chats by model.chats.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.import(uris)
    }
    val pick = { picker.launch(arrayOf("image/png", "application/json", "application/zip", "application/octet-stream")) }

    LaunchedEffect(model) { model.messages.collect { snackbar.showSnackbar(it) } }

    val recent by model.recent.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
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
    val grid = rememberLazyGridState()
    val expanded by remember { derivedStateOf { grid.firstVisibleItemIndex == 0 } }

    var home by rememberSaveable { mutableIntStateOf(HOME_CARDS) }
    var bench by remember { mutableStateOf<String?>(null) }
    val bookPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.importBooks(uris)
    }
    val pickBooks = { bookPicker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
    LaunchedEffect(home) { if (home == HOME_BOOKS) model.loadBooks() }

    // 上次崩溃过（有没看过的崩溃记录）：首页顶上一行提示，点「导出日志」存一份脱敏的日志，导出后提示消失。
    val app = LocalContext.current.applicationContext as dev.gorp.app.GoRPApp
    val context = LocalContext.current
    var crashed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { crashed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.crashLog.pending() } }
    val crashExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { app.exportLog(it) } ?: error("写不进去") }
            }
            if (result.isSuccess) crashed = false
            snackbar.showSnackbar(result.fold({ "已导出日志" }, { "导出失败：${it.message}" }))
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        // 默认的 scrim 几乎看不见，抽屉打开时后面的卡片墙还是清清楚楚，看着像两栏错位。
        scrimColor = Color.Black.copy(alpha = 0.38f),
        drawerContent = { SettingsDrawer(onPick = { tab -> scope.launch { drawer.close() }; onSettings(tab) }) },
    ) {
    Scaffold(
        containerColor = Color.Transparent,
        modifier = Modifier.page(),
        topBar = {
            Column {
            PageHeader(
                title = HOME[home].first,
                leading = { IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Outlined.Menu, contentDescription = "导航") } },
                // 每页只有一个页内操作（角色卡页导入卡，世界书页导入世界书），直接放按钮，不套只有一项的 ⋮。
                actions = {
                    if (home == HOME_CARDS) IconButton(onClick = pick) { Icon(Icons.Outlined.FileDownload, contentDescription = "导入角色卡") }
                    if (home == HOME_BOOKS) IconButton(onClick = pickBooks) { Icon(Icons.Outlined.FileDownload, contentDescription = "导入世界书") }
                },
            )
            if (crashed && home == HOME_CARDS) {
                dev.gorp.app.ui.theme.Notice(
                    "上次意外退出了",
                    action = "导出日志",
                    onAction = { crashExporter.launch("GoRP-log-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".txt") },
                    warn = true,
                )
            }
            }
        },
        bottomBar = {
            NavBar(
                items = HOME.map { (label, icon) -> NavItem(label, icon) },
                selected = home,
                onSelect = { home = it },
                modifier = Modifier.navigationBarsPadding(),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (home) {
                HOME_CHATS -> RecentList(recent, model, onOpenChat, onStart = { home = HOME_CARDS })
                HOME_BENCH -> if (loaded != null) BenchList(cards, model, onImport = pick) { bench = it }
                HOME_BOOKS -> BookList(cards, recent, model, onImport = pickBooks)
                else -> if (loaded != null && cards.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Blank("还没有角色卡", action = "导入角色卡", onAction = pick)
                    }
                } else Column {
                    SearchPill(query, { query = it }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    if (tags.isNotEmpty()) {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { FilterChip(selected = tag == null, onClick = { tag = null }, label = { Text("全部") }, shape = CircleShape, colors = onChip()) }
                            items(tags) { item -> FilterChip(selected = tag == item, onClick = { tag = if (tag == item) null else item }, label = { Text(item) }, shape = CircleShape, colors = onChip()) }
                        }
                    }
                    if (loaded == null) CardSkeleton()
                    else if (shown.isEmpty()) Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        // 搜了个词什么都没有时，别留一片空白：给回退动作，清掉条件就回到全部。
                        Blank(
                            "没有匹配的角色卡",
                            action = "清除条件",
                            onAction = { query = ""; tag = null },
                        )
                    } else LazyVerticalGrid(
                        columns = GridCells.Adaptive(150.dp),
                        state = grid,
                        contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        items(shown, key = { it.id }) { card -> CardTile(card, model) { model.open(card.id) } }
                    }
                }
            }
        }
    }
    }
    bench?.let { id -> dev.gorp.app.ui.settings.WorkbenchSheet(id) { bench = null } }

    val importing = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = opened?.first
        if (uri != null && id != null) model.importChat(id, uri, onOpenChat)
    }
    opened?.let { (id, card) ->
        val entity = cards.firstOrNull { it.id == id } ?: return@let
        val userName = (LocalContext.current.applicationContext as dev.gorp.app.GoRPApp).settings.userName.value
        val render: (String) -> String = remember(userName, card?.name, entity.name) {
            val macros = dev.gorp.app.chat.Macros(userName, card?.name ?: entity.name)
            macros::render
        }
        BottomSheet(onDismiss = model::close) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CardDetail(
                    entity, card, chats.size, model,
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
                )
            }
        }
    }
}

/** 搜索行：全应用统一用设置页那个胶囊 [dev.gorp.app.ui.settings.SearchBox]（原来这里是下划线样式，提示词页又是描边框，三种）。 */
@Composable
private fun SearchPill(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "搜索角色卡") {
    dev.gorp.app.ui.settings.SearchBox(value, onChange, hint, modifier)
}

/** 抽屉：所有卡的对话按今天、昨天、7 天内、30 天内、更早分组，底部是设置。 */
private const val HOME_CHATS = 0
private const val HOME_CARDS = 1
private const val HOME_BENCH = 2
private const val HOME_BOOKS = 3
private val HOME = listOf(
    "对话" to Icons.Outlined.ChatBubbleOutline, "角色卡" to Icons.Outlined.Style,
    "工作台" to Icons.Outlined.Build, "世界书" to Icons.AutoMirrored.Outlined.MenuBook,
)

/** 设置页的分页下标，和 SettingsScreen 的顺序一致。 */
private const val SETTINGS_GENERAL = 7
/** 图库是设置页第 9 个分页（方案 A：复用 onPick→onSettings→SettingsScreen 链，MainActivity 抽屉链不动）。 */
private const val SETTINGS_GALLERY = 8

/** 左侧抽屉：一次设好就少动的东西，点了直接进设置的对应分页。 */
@Composable
private fun SettingsDrawer(onPick: (Int) -> Unit) {
    val tones = LocalTones.current
    // 分两层：上面是「写故事用的东西」（预设、表格、写作、素材、角色），下面是「接哪家、装什么」。
    // 九项平铺成一列时，找「插件」要在九个一样重的项目里扫一遍。
    val sections = listOf(
        "内容" to listOf(
            Triple("预设", Icons.Outlined.Description, 1),
            Triple("表格", Icons.Outlined.TableChart, 2),
            Triple("写作", Icons.Outlined.EditNote, 4),
            Triple("插图", Icons.Outlined.Image, 3),
            Triple("图库", Icons.Outlined.PhotoLibrary, SETTINGS_GALLERY),
            Triple("用户", Icons.Outlined.Person, 6),
        ),
        "系统" to listOf(
            Triple("模型", Icons.Outlined.SmartToy, 0),
            Triple("插件", Icons.Outlined.Extension, 5),
            Triple("通用", Icons.Outlined.Settings, SETTINGS_GENERAL),
        ),
    )
    ModalDrawerSheet(drawerContainerColor = tones.raised, drawerShape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp), modifier = Modifier.widthIn(max = 288.dp)) {
        Text("GoRP", style = MaterialTheme.typography.titleLarge.serif().tracked(0.02f), modifier = Modifier.padding(start = 20.dp, top = 22.dp, bottom = 2.dp))
        Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 16.dp)) {
            sections.forEach { (title, pages) ->
                SectionLabel(title, indent = 12.dp, rule = false)
                pages.forEach { (label, icon, tab) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { onPick(tab) }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(icon, contentDescription = null, tint = tones.faint, modifier = Modifier.size(18.dp))
                        Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp), modifier = Modifier.padding(start = 14.dp))
                    }
                }
            }
        }
    }
}

/** 对话页：所有卡的最近对话，按时间分组。每组是一份目录：编号、竖版封面、书名、时间。 */
@Composable
private fun RecentList(recent: List<RecentChat>, model: CardLibraryViewModel, onOpen: (String) -> Unit, onStart: () -> Unit) {
    val tones = LocalTones.current
    val context = LocalContext.current
    val userName = (context.applicationContext as dev.gorp.app.GoRPApp).settings.userName.value
    // 对话多了只能按日期翻；按卡名、标题、最后一句搜（和角色卡页同一个搜索框）。
    var query by rememberSaveable { mutableStateOf("") }
    val matched = remember(recent, query) {
        val q = query.trim()
        if (q.isEmpty()) recent else recent.filter { q in it.cardName || q in it.title || it.preview?.contains(q) == true }
    }
    val groups = remember(matched) {
        val now = System.currentTimeMillis()
        val day = 24 * 3600 * 1000L
        val midnight = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        matched.groupBy {
            when {
                it.updatedAt >= midnight -> "今天"
                it.updatedAt >= midnight - day -> "昨天"
                now - it.updatedAt < 7 * day -> "7 天内"
                now - it.updatedAt < 30 * day -> "30 天内"
                else -> "更早"
            }
        }.toList()
    }
    if (recent.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Blank("还没有对话", action = "挑一张角色卡", onAction = onStart)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        item(key = "search") { SearchPill(query, { query = it }, Modifier.padding(vertical = 4.dp), hint = "搜索对话") }
        if (matched.isEmpty()) item(key = "none") {
            Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                Blank("没有匹配的对话", action = "清除条件", onAction = { query = "" })
            }
        }
        groups.forEach { (label, chats) ->
            item(key = "h:$label") { SectionLabel(label, count = chats.size, indent = 0.dp) }
            items(chats, key = { chat -> chat.id }) { chat ->
                val press = remember { MutableInteractionSource() }
                Column(Modifier.pressScale(press).clickable(interactionSource = press, indication = LocalIndication.current) { onOpen(chat.id) }) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 78.dp).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ChatAvatar(chat, model)
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(
                                chat.cardName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp),
                            )
                            chat.title.takeIf { it != chat.cardName }?.let {
                                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = tones.faint, modifier = Modifier.padding(top = 1.dp))
                            }
                            // 同一张卡的几段对话靠最后一句区分；和卡详情的对话列表同一套预览处理。
                            val line = remember(chat.preview, userName, chat.cardName) {
                                chat.preview?.let { raw -> preview(raw) { dev.gorp.app.chat.Macros(userName, chat.cardName).render(it) } }?.takeIf { it != "…" }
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
                    Hairline(start = 44.dp + 14.dp)
                }
            }
        }
    }
}

/** 对话列表左侧的封面：有图就用卡的封面裁成 3:4 竖版，没有就退回首字块。 */
@Composable
private fun ChatAvatar(chat: RecentChat, model: CardLibraryViewModel) {
    val file = remember(chat.cardId) { model.coverFile(chat.cardId).takeIf { it.exists() } }
    val shape = RoundedCornerShape(4.dp)
    val box = Modifier.width(44.dp).height(58.dp)
    if (file != null) {
        AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Crop, modifier = box.clip(shape))
    } else {
        Box(box.clip(shape).background(LocalTones.current.raised).border(1.dp, LocalTones.current.rule, shape), contentAlignment = Alignment.Center) {
            Text(chat.cardName.take(1), style = MaterialTheme.typography.titleMedium.serif(), color = LocalTones.current.faint)
        }
    }
}

/** 工作台页：每张卡一行，带状态，点开工作台。 */
@Composable
private fun BenchList(cards: List<CardEntity>, model: CardLibraryViewModel, onImport: () -> Unit, onOpen: (String) -> Unit) {
    val tones = LocalTones.current
    val app = LocalContext.current.applicationContext as dev.gorp.app.GoRPApp
    val status by app.workbench.status.collectAsStateWithLifecycle()
    val revision by app.profiles.revision.collectAsStateWithLifecycle()
    val initialized = remember(cards, revision) { cards.filter { app.profiles.get(it.id) != null }.map { it.id }.toSet() }
    if (cards.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Blank("还没有角色卡", action = "导入角色卡", onAction = onImport)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        // 只有一组，不挂「角色卡 n」分组标题；顶上留出原来标题的间距。
        item(key = "h:bench") { Spacer(Modifier.height(8.dp)) }
        items(cards, key = { it.id }) { card ->
            val press = remember { MutableInteractionSource() }
            Row(
                Modifier.fillMaxWidth().pressScale(press).clickable(interactionSource = press, indication = LocalIndication.current) { onOpen(card.id) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(card, model, Modifier.size(40.dp, 56.dp))
                Text(
                    card.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp),
                    modifier = Modifier.weight(1f).padding(start = 14.dp),
                )
                // 三种状态都要有字：原来没初始化的一行右边全空着，看着像少了点什么。
                val state = status[card.id]
                val label = when {
                    state?.running == true -> state.step?.label ?: "运行中"
                    state?.error != null -> "出错"
                    card.id in initialized -> "已初始化"
                    else -> "未初始化"
                }
                // 已初始化 / 出错用徽标，未初始化只留灰字：原来四种状态只靠灰度深浅分，一眼分不出。
                when {
                    state?.running == true -> Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    state?.error != null -> Tag(label, warn = true)
                    card.id in initialized -> Tag(label)
                    else -> Text(label, style = MaterialTheme.typography.labelSmall, color = tones.faint)
                }
            }
            Hairline(start = 54.dp)
        }
    }
}

/** 世界书页：全局世界书，点开勾选挂到哪些卡上，长按删除。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun BookList(cards: List<CardEntity>, recent: List<RecentChat>, model: CardLibraryViewModel, onImport: () -> Unit) {
    val tones = LocalTones.current
    val books by model.books.collectAsStateWithLifecycle()
    val bound by model.bookCards.collectAsStateWithLifecycle()
    val chatBook by model.chatBook.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    // 选对话：null 是没在选，"" 是从全部对话里选，否则只列这张卡的对话。
    var picking by remember { mutableStateOf<String?>(null) }
    var chatTitle by remember { mutableStateOf("") }
    val cardBooks by model.cardBooks.collectAsStateWithLifecycle()
    LaunchedEffect(cards) { model.loadCardBooks(cards.map { it.id }) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        item(key = "h:chat") { SectionLabel("对话", indent = 0.dp) }
        // 每个对话自己的一本：原书加对话里的改动和记录表。
        item(key = "chat-book") {
            Column {
                Row(
                    Modifier.fillMaxWidth().clickable { picking = "" }.padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("对话世界书", style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp))
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = tones.faint, modifier = Modifier.size(18.dp))
                }
                Hairline()
            }
        }
        // 卡自带的世界书：每个对话各有一份副本（改动只落在那个对话里），点开先选这张卡的哪个对话。
        if (cardBooks.isNotEmpty()) {
            item(key = "h:cardbooks") { SectionLabel("角色卡世界书", count = cardBooks.size, indent = 0.dp) }
            items(cardBooks, key = { "cb:" + it.first }) { (id, count) ->
                val card = cards.firstOrNull { it.id == id } ?: return@items
                Column(Modifier.clickable { picking = id }) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            card.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp),
                            modifier = Modifier.weight(1f),
                        )
                        Text("$count 条", style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = tones.faint, modifier = Modifier.padding(start = 6.dp).size(18.dp))
                    }
                    Hairline()
                }
            }
        }
        item(key = "h:books") { SectionLabel("独立世界书", count = books.size, indent = 0.dp) }
        if (books.isEmpty()) {
            item(key = "empty") {
                Text(
                    "没有独立世界书",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tones.faint,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            }
            item(key = "import") {
                Row(
                    Modifier.fillMaxWidth().clickable(onClick = onImport).padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null, tint = tones.faint, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("导入世界书", style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        items(books, key = { it.first }) { (name, count) ->
            val press = remember { MutableInteractionSource() }
            Column(
                Modifier.pressScale(press)
                    .combinedClickable(interactionSource = press, indication = LocalIndication.current, onLongClick = { deleting = name }) { open = name; model.loadBookCards(name) },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp),
                        modifier = Modifier.weight(1f),
                    )
                    Text("$count 条", style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint)
                }
                Hairline()
            }
        }
    }
    picking?.let { only ->
        ChatPickSheet(
            if (only.isEmpty()) recent else recent.filter { it.cardId == only },
            onPick = { chat -> picking = null; chatTitle = chat.title.ifBlank { chat.cardName }; model.openChatBook(chat.id) },
            onDismiss = { picking = null },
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
                items(cards, key = { it.id }) { card ->
                    Row(
                        Modifier.fillMaxWidth().clip(Radius.md).clickable { model.toggleBook(name, card.id) }.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(card, model, Modifier.size(32.dp, 44.dp))
                        Text(card.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
                        Checkbox(checked = card.id in bound, onCheckedChange = { model.toggleBook(name, card.id) })
                    }
                }
            }
        }
    }
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除「$name」？") },
            confirmButton = { TextButton(onClick = { model.deleteBook(name); deleting = null }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

/** 卡列表第一次查回来之前的占位：和卡片同尺寸的灰块。晚 300ms 才淡入，查得快就不闪。 */
@Composable
private fun CardSkeleton() {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(300); alpha.animateTo(1f, tween(220, easing = EaseOutStrong)) }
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
private fun CardTile(card: CardEntity, model: CardLibraryViewModel, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    val tones = LocalTones.current
    Column(Modifier.pressScale(press).clip(Radius.xs).clickable(interactionSource = press, indication = LocalIndication.current, onClick = onClick)) {
        Cover(card, model, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
        Text(
            card.name,
            style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 15.sp, lineHeight = 22.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        // 一行小字当副标题：有作者写作者，没有就写第一个标签。目录条目总要有个第二行才立得住。
        val sub = card.creator.ifBlank { card.tags.split(',').firstOrNull { it.isNotBlank() }?.trim().orEmpty() }
        if (sub.isNotBlank()) {
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall,
                color = tones.faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

/** 封面一律 3dp 切角：封面是贴上去的一张图，不需要圆角去「软化」它。没图时是一张贴纸——白底、细框、衬线首字。 */
@Composable
private fun Cover(card: CardEntity, model: CardLibraryViewModel, modifier: Modifier) {
    val tones = LocalTones.current
    val shape = RoundedCornerShape(3.dp)
    if (card.hasCover) {
        AsyncImage(model = model.coverFile(card.id), contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.clip(shape))
    } else {
        // 没有封面：原来铺的是 raised（近白）+ 发丝线，和纸底几乎同色，看着像图没加载出来。
        // 换成蓝的淡底 + 墨蓝首字，和其他地方的「无图」标记一致，也不会被误认成占位失败。
        Box(modifier.clip(shape).background(tones.tint).border(1.dp, tones.rule, shape), contentAlignment = Alignment.Center) {
            Text(card.name.take(1), style = MaterialTheme.typography.headlineMedium.serif(), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
        }
    }
}

/**
 * 卡详情：封面大图做头，名字压在渐变上；下面是数字小块、标签胶囊、开场白横滑卡（点选哪张就用哪张开局）、
 * 主按钮和三个色调圆钮、可展开的简介。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardDetail(entity: CardEntity, card: CharacterCard?, chatCount: Int, model: CardLibraryViewModel, onNew: (Opening?) -> Unit, onDelete: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    var configuring by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val openings = card?.openings.orEmpty()
    var picked by remember(entity.id) { mutableIntStateOf(0) }
    // -1 表示没打开预览；点小卡片时设为对应下标。
    var previewing by remember(entity.id) { mutableIntStateOf(-1) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri -> uri?.let(model::writeCardExport) }
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))) {
            if (entity.hasCover) {
                AsyncImage(model = model.coverFile(entity.id), contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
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
                items(openings.size) { index ->
                    val selected = picked == index
                    val press = remember { MutableInteractionSource() }
                    // 预览文本只做轻量字符串处理并按正文缓存；重渲染（显示正则 / 拆段 / HTML）只在大预览打开时做一次。
                    val preview = remember(openings[index].text) { OpeningPreview.build(openings[index].text) }
                    Column(
                        Modifier
                            .pressScale(press)
                            .width(cardWidth)
                            .heightIn(min = 200.dp)
                            .clip(Radius.lg)
                            .background(if (selected) tones.tint else tones.raised)
                            .border(1.5.dp, if (selected) scheme.primary else Color.Transparent, Radius.lg)
                            .clickable(interactionSource = press, indication = LocalIndication.current) {
                                picked = index      // 保留单选
                                previewing = index  // 点一下看全文
                            }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${index + 1}", style = MaterialTheme.typography.labelLarge, color = if (selected) scheme.primary else tones.faint, modifier = Modifier.weight(1f))
                            if (selected) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            preview.text,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 7,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // 长开场白明确标出这是摘要，别让人以为已经看完了全文。
                        preview.badge?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.primary)
                        }
                    }
                }
            }
        }

        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onNew(openings.getOrNull(picked)) },
                enabled = card != null,
                shape = CircleShape,
                contentPadding = PaddingValues(vertical = 12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(if (openings.size > 1) "从开场白 ${picked + 1} 开始" else "新对话", modifier = Modifier.padding(start = 8.dp))
            }
            if (card != null) FilledTonalIconButton(onClick = { configuring = true }) { Icon(Icons.Outlined.Tune, contentDescription = "卡设置") }
            // 导出和删除都是低频操作，收进 ⋮；删除单独一组、标红，点了还要确认。
            Box {
                FilledTonalIconButton(onClick = { exporting = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "更多") }
                DropdownMenu(expanded = exporting, onDismissRequest = { exporting = false }, shape = Radius.md) {
                    if (card != null) {
                        DropdownMenuItem(text = { Text("导出 PNG") }, leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) }, onClick = { exporting = false; model.prepareCardExport(entity.id, png = true, saver::launch) })
                        DropdownMenuItem(text = { Text("导出 JSON") }, leadingIcon = { Icon(Icons.Outlined.DataObject, contentDescription = null) }, onClick = { exporting = false; model.prepareCardExport(entity.id, png = false, saver::launch) })
                        HorizontalDivider()
                    }
                    DropdownMenuItem(
                        text = { Text("删除角色卡", color = scheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = scheme.error) },
                        onClick = { exporting = false; confirming = true },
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
                    .animateContentSize(tween(240, easing = EaseInOutStrong))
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
    // 点小卡片打开的全屏预览：显示全文，不触发任何开局副作用；「用这张开局」才复用既有 onNew。
    if (previewing in openings.indices && card != null) {
        val context = LocalContext.current
        // 预览里的 {{user}} / {{char}} 和真实开局一样展开，免得看到字面量；lambda 稳定，避免每次重组重算。
        val previewMacros: (String) -> String = remember(card) {
            { raw ->
                dev.gorp.app.chat.Macros(
                    (context.applicationContext as dev.gorp.app.GoRPApp).settings.userName.value,
                    card.name,
                ).render(raw)
            }
        }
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
            renderMacros = previewMacros,
        )
    }
    if (configuring && card != null) CardSetupSheet(entity.id, Mvu.enabled(card), onDismiss = { configuring = false })
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("删除「${entity.name}」？", style = MaterialTheme.typography.titleMedium) },
            text = { Text("连同所有对话一并删除") },
            confirmButton = { TextButton(onClick = onDelete) { Text("删除", color = scheme.error) } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
        )
    }
}

/** 对话列表的单行预览：和正文同一套（解实体、宏、去标签，见 [OpeningPreview.line]）；整段只有前端标签时退回显示标签名。 */
private fun preview(text: String, render: (String) -> String = { it }): String =
    OpeningPreview.line(text, render).ifEmpty {
        // 只有一个触发标签（前端界面）时，显示标签名。
        Regex("</?([\\w-]+)").find(OpeningPreview.unescape(text))?.let { "<${it.groupValues[1]}>" } ?: "…"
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
    render: (String) -> String = { it },
) {
    var deleting by remember { mutableStateOf<ChatSummary?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(16.dp, 14.dp, 16.dp, 28.dp).fillMaxWidth().clip(Radius.lg).background(tones.raised)) {
        chats.forEachIndexed { index, chat ->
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
                            chat.preview?.let { preview(it, render) }?.takeIf { it != "…" }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 10.dp)) {
                            Text(whenText(LocalContext.current, chat.updatedAt), style = MaterialTheme.typography.labelSmall, color = tones.faint)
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
        AddRow("导入聊天记录", Icons.Outlined.FileDownload, enabled = enabled, first = chats.isEmpty(), onClick = onImport)
    }
    deleting?.let { chat ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除「${chat.title}」？", style = MaterialTheme.typography.titleMedium) },
            confirmButton = { TextButton(onClick = { onDelete(chat.id); deleting = null }) { Text("删除", color = scheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}
