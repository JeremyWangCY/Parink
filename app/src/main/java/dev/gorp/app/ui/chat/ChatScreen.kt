package dev.gorp.app.ui.chat

import dev.gorp.app.ui.settings.BottomSheet
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.abs
import android.app.Application
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import dev.gorp.app.chat.Swipes
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.em
import dev.gorp.app.chat.CheckRoller
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.CardFrames
import dev.gorp.app.chat.CardRegex
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.chat.Mvu
import dev.gorp.app.chat.Tags
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.image.Record
import dev.gorp.app.ui.settings.CardSetupSheet
import dev.gorp.app.ui.settings.Collapsible
import dev.gorp.app.ui.settings.FailedBlock
import dev.gorp.app.ui.settings.PendingBlock
import dev.gorp.app.ui.settings.ReadingSheet
import dev.gorp.app.ui.theme.ContentPage
import dev.gorp.app.ui.theme.CountBadge
import dev.gorp.app.ui.theme.EaseInOutStrong
import dev.gorp.app.ui.theme.Motion
import dev.gorp.app.ui.theme.PopIn
import dev.gorp.app.ui.theme.PopOut
import dev.gorp.app.ui.theme.fade
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.Hairline
import dev.gorp.app.ui.theme.LocalReading
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.MinTouchTarget
import dev.gorp.app.ui.theme.isDark
import dev.gorp.app.ui.theme.Notice
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.page
import dev.gorp.app.ui.theme.serif
import dev.gorp.app.ui.theme.tabular
import dev.gorp.app.ui.theme.tracked
import androidx.compose.foundation.layout.width

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(chatId: String, onBack: () -> Unit, onSettings: () -> Unit, covered: Boolean = false, onOpenChat: (String) -> Unit = {}, targetMessageId: Long? = null) {
    val application = LocalContext.current.applicationContext as Application
    val model: ChatViewModel = viewModel(key = "chat:$chatId") { ChatViewModel(application, chatId) }
    val messages by model.messages.collectAsStateWithLifecycle()
    val atLatest by model.atLatest.collectAsStateWithLifecycle()
    val generation by model.generation.collectAsStateWithLifecycle()
    val running = generation?.running == true
    var editing by remember { mutableStateOf<MessageEntity?>(null) }
    var tree by remember { mutableStateOf<List<dev.gorp.app.chat.Branches.Node>?>(null) }
    val treeScope = rememberCoroutineScope()
    var rewinding by remember { mutableStateOf<MessageEntity?>(null) }
    var configuring by remember { mutableStateOf(false) }
    var rewriting by remember { mutableStateOf(false) }
    /** 正在重填记录表的楼 id；非 null 时弹出「哪里填错了」输入框。 */
    var refilling by remember { mutableStateOf<Long?>(null) }
    var prompting by remember { mutableStateOf<Record?>(null) }
    /** 长按插图菜单里要删除（需二次确认）的记录。 */
    var deleting by remember { mutableStateOf<Record?>(null) }
    /** 本对话插图库（全版本网格）是否打开。 */
    var chatGallery by remember { mutableStateOf(false) }
    var debugging by remember { mutableStateOf<MessageEntity?>(null) }
    /** 独立打开的评审对照（不再藏在「日志」里）。 */
    var reviewing by remember { mutableStateOf<MessageEntity?>(null) }
    /** 验收：核对这一楼的正文、变量、记录表和插图，只报告。 */
    var auditing by remember { mutableStateOf<MessageEntity?>(null) }
    var planning by remember { mutableStateOf<MessageEntity?>(null) }
    var reading by remember { mutableStateOf(false) }
    /** 阅读模式：收起顶栏和输入区，只留正文。 */
    var immersed by remember { mutableStateOf(false) }
    /** 阅读排版面板（字号 / 行距 / 字体）。 */
    var readingLayout by remember { mutableStateOf(false) }
    /** 整局正文检索面板。 */
    var finding by remember { mutableStateOf(false) }
    /** 长按菜单里的「选择文字」：整楼放进可选中容器，能挑一句复制。 */
    var selecting by remember { mutableStateOf<MessageEntity?>(null) }
    var plugging by remember { mutableStateOf(false) }
    val round by model.round.collectAsStateWithLifecycle()
    val recalled by model.recalled.collectAsStateWithLifecycle()
    val galleryAll by model.gallery.collectAsStateWithLifecycle()
    val detailSlotId by model.detailSlotId.collectAsStateWithLifecycle()
    val detailRecordId by model.detailRecordId.collectAsStateWithLifecycle()
    var stats by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var toolbox by remember { mutableStateOf(false) }
    var rolling by remember { mutableStateOf(false) }
    /** ⋮ 里打开的状态面板：摘要、变量、记录表都在同一页里切页签。内容型面板走整页，不塞底部弹层。 */
    var peeking by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val listScope = rememberCoroutineScope()
    // 新的一楼、开始生成时滚到底（反向列表的 0 号）。
    val newest = messages.lastOrNull()?.id
    // 带锚点进来时先别自动滚底，交给下面的定位；定位只做一次，之后继续对话不再拉回。
    var jumped by remember(targetMessageId) { mutableStateOf(false) }
    LaunchedEffect(newest, generation != null) {
        if (targetMessageId != null && !jumped) return@LaunchedEffect
        // 从图库跳到旧楼层时不在最新处，别把人拽回底部。
        if (!atLatest) return@LaunchedEffect
        if (list.firstVisibleItemIndex <= 3) list.animateScrollToItem(0) else if (generation != null) list.animateScrollToItem(0)
    }
    // 上滑到顶再往前取一页：更早的楼只在需要时读，进内存的永远只有这一屏加几页。
    LaunchedEffect(list) {
        snapshotFlow {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= info.totalItemsCount - 2 && info.totalItemsCount > 0
        }.distinctUntilChanged().collect { if (it) model.loadOlder() }
    }
    // 按 messageId 把倒排列表滚到那一楼：正序下标 → 倒排 item index，再逐帧校正（WebView 卡片进屏后高度会变）。
    // TurnRail.onJump 与图库导航共用这一段换算，避免两套滚动校正逻辑。
    suspend fun scrollToMessage(targetId: Long) {
        // 目标不在内存窗口里（图库点到很早的一楼）就先换窗口，拿回来的就是新窗口。
        val window = if (messages.any { it.id == targetId }) messages else model.reveal(targetId) ?: return
        val index = window.indexOfFirst { it.id == targetId }.takeIf { it >= 0 } ?: return
        val header = (if (generation != null) 1 else 0) + (if (generation == null && round != null && window.lastOrNull()?.role != "user") 1 else 0)
        val item = header + (window.size - 1 - index)
        list.scrollToItem(item)
        val started = System.currentTimeMillis()
        var steady = 0
        repeat(24) { round ->
            // 第一轮刚 scrollToItem 完，isScrollInProgress 可能还是 true，只有后续轮次才因用户滚动放弃。
            if (round > 0 && list.isScrollInProgress) return
            val info = list.layoutInfo
            val vi = info.visibleItemsInfo.firstOrNull { it.index == item }
            if (vi == null) { list.scrollToItem(item); steady = 0 } else {
                val room = info.viewportEndOffset - info.afterContentPadding - (vi.offset + vi.size)
                if (abs(room) > 4) { steady = 0; list.scrollBy(-room.toFloat()) }
                else if (++steady >= 3 && System.currentTimeMillis() - started > 1200) return
            }
            delay(150)
        }
    }
    // 从图库「回到那一层」：route 带进来的 targetMessageId（chat:<id>#<mid>），命中即滚到那一楼。
    // 只定位一次：之后对话继续落楼（messages.size 变）不再把人拉回那一层。
    LaunchedEffect(targetMessageId, messages.size) {
        if (!jumped && targetMessageId != null && messages.isNotEmpty()) {
            jumped = true
            scrollToMessage(targetMessageId)
        }
    }
    val gorp = LocalContext.current.applicationContext as GoRPApp
    val setupRevision by gorp.setups.revision.collectAsStateWithLifecycle()
    // 模型一个都没配好时，右上角的「更多」里藏着入口太深，先在顶栏下面挂一条常驻提示。
    val profiles by gorp.settings.profiles.collectAsStateWithLifecycle()
    val modelReady = remember(profiles) { gorp.settings.config.ready }
    val scripted = remember(model.setup, setupRevision) { model.setup?.first?.let { gorp.setups.get(it).script } != null }
    // 最后一楼是回复时可以重新生成；是玩家消息（失败后关掉了错误）时可以重试。
    // 跳到旧楼层时最后一楼不是最新楼，不给重试/重新生成，免得对着半截历史续写。
    val replayable = if (atLatest) messages.lastOrNull()?.takeIf { generation == null && it.role != "opening" } else null

    // 第一次发消息时要通知权限：生成在后台跑时通知栏要能显示。只问一次。
    val context = LocalContext.current
    val notify = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    val askNotifications = {
        val prefs = context.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notifications", false) &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    debugging?.let { DebugSheet(chatId, it.id) { debugging = null } }
    reviewing?.let { ReviewSheet(chatId, it.id) { reviewing = null } }
    auditing?.let { audit -> AuditSheet(chatId, audit.id, last = audit.id == messages.lastOrNull()?.id) { auditing = null } }
    planning?.let { PlanSheet(chatId, it.id) { planning = null } }
    if (peeking) {
        // 要看很多行的主内容用统一整页壳：没有小横条、不会下滑误退，表格有整屏宽度。
        ContentPage(title = "变量与表格", onClose = { peeking = false }) {
            StatePanel(chatId, Modifier.fillMaxWidth().weight(1f), embedded = true)
        }
    }
    if (reading) ScriptSheet(chatId) { reading = false }
    val installed by gorp.plugins.store.all.collectAsStateWithLifecycle()
    // 联网开关：插件开着、卡开了查资料才显示；没拨过的局沿用卡设置的「联网」。
    val webChats by gorp.webSearch.chats.collectAsStateWithLifecycle()
    val webOn = remember(model.setup, setupRevision, installed, webChats) {
        model.setup?.first?.takeIf { installed.any { it.manifest.id == dev.gorp.app.plugin.Builtins.WEB.id && it.enabled } }
            ?.let { gorp.setups.get(it) }?.takeIf { it.tools }?.let { gorp.webSearch.on(chatId, it) }
    }
    val panels = remember(installed) { installed.filter { it.enabled && it.manifest.allows(dev.gorp.app.plugin.Permission.UI) }.map { it.manifest } }
    if (plugging && panels.isNotEmpty()) PluginSheet(gorp, chatId, panels) { plugging = false }
    model.inspector?.let { PromptInspector(it, onDismiss = model::closeInspector, onSave = model::saveEntry) }
    model.setup?.takeIf { configuring }?.let { (cardId, mvu) ->
        CardSetupSheet(cardId, mvu, onDismiss = { configuring = false }, onAllSettings = { configuring = false; onSettings() })
    }

    val exporter = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/jsonl")) { uri ->
        uri?.let(model::writeExport)
    }
    val novel = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/epub+zip")) { uri ->
        uri?.let(model::writeExport)
    }

    // 工具箱只放「对上一楼能做的事」：配图、插件面板、剧本进度。页面级的动作（搜索、提示词、阅读排版、
    // 卡设置、导出）全在顶栏 ⋮ 里——原来两边各七项、六项重复，用户得记住「配图在右下、摘要在右上」。
    val tools = listOfNotNull(
        Tool("配一张图", Icons.Outlined.Image) { messages.lastOrNull { it.role != "user" }?.let(model::illustrate) }.takeIf { atLatest && generation == null && messages.any { it.role != "user" } },
        Tool("插件", Icons.Outlined.Extension) { plugging = true }.takeIf { panels.isNotEmpty() },
        Tool("剧本", Icons.AutoMirrored.Outlined.MenuBook) { reading = true }.takeIf { scripted },
    )

    // 输入区的实际高度：脚本层要让开它。写死一个 dp 值永远差一点，改成量出来再给。
    var composerHeight by remember { mutableIntStateOf(0) }
    if (model.scripts.isNotEmpty()) model.scriptData()?.let { initial ->
        ScriptOverlay(model, initial, visible = !covered, composerHeight = composerHeight)
    }

    Scaffold(
        containerColor = Color.Transparent,
        modifier = Modifier.page(),
        topBar = {
            // 阅读模式：顶栏、候选行动、输入区全部收起，屏幕上只剩正文。
            if (!immersed) Column {
                PageHeader(
                title = model.title,
                onBack = onBack,
                actions = {
                    if (panels.isNotEmpty()) IconButton(onClick = { plugging = true }) { Icon(Icons.Outlined.Extension, contentDescription = "插件") }
                    // 搜索是高频操作，从 ⋮ 提到顶栏，菜单也短一项。
                    IconButton(onClick = { finding = true }) { Icon(Icons.Outlined.Search, contentDescription = "搜索正文") }
                    Box {
                        IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "更多") }
                        // 十三项一列排下来，靠图标分不出类。按「看内容 / 读法 / 排查 / 带走 / 结构」分五段，
                        // 段间压一条发丝线——眼睛先落到段，再落到项，不用逐条念。
                        DropdownMenu(expanded = more, onDismissRequest = { more = false }, shape = Radius.md) {
                            DropdownMenuItem(text = { Text("变量与表格") }, leadingIcon = { Icon(Icons.Outlined.TableChart, null) }, onClick = { more = false; peeking = true })
                            DropdownMenuItem(text = { Text("提示词") }, leadingIcon = { Icon(Icons.Outlined.Insights, null) }, onClick = { more = false; model.openInspector() })
                            DropdownMenuItem(text = { Text("插图库") }, leadingIcon = { Icon(Icons.Outlined.Image, null) }, onClick = { more = false; chatGallery = true })
                            MenuRule()
                            DropdownMenuItem(text = { Text("阅读排版") }, leadingIcon = { Icon(Icons.Outlined.FormatSize, null) }, onClick = { more = false; readingLayout = true })
                            DropdownMenuItem(
                                text = { Text(if (immersed) "退出阅读模式" else "阅读模式") },
                                leadingIcon = { Icon(if (immersed) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen, null) },
                                onClick = { more = false; immersed = !immersed },
                            )
                            if (scripted) DropdownMenuItem(text = { Text("剧本进度") }, leadingIcon = { Icon(Icons.Outlined.Timeline, null) }, onClick = { more = false; reading = true })
                            MenuRule()
                            (if (atLatest) messages.lastOrNull { it.role != "user" } else null)?.let { last ->
                                DropdownMenuItem(text = { Text("评审对照") }, leadingIcon = { Icon(Icons.Outlined.EditNote, null) }, onClick = { more = false; reviewing = last })
                                // 楼层长按在 WebView 卡片上会被吃掉，最新一楼的验收在这里也留一个入口。
                                DropdownMenuItem(text = { Text("验收") }, leadingIcon = { Icon(Icons.Outlined.Rule, null) }, onClick = { more = false; auditing = last })
                                DropdownMenuItem(text = { Text("诊断") }, leadingIcon = { Icon(Icons.Outlined.BugReport, null) }, onClick = { more = false; debugging = last })
                            }
                            // 用量原来只能点最新一楼下面那行灰字进；这里给个固定入口（同一个面板）。
                            if (round != null) DropdownMenuItem(text = { Text("用量") }, leadingIcon = { Icon(Icons.Outlined.Speed, null) }, onClick = { more = false; stats = true })
                            DropdownMenuItem(text = { Text("卡设置") }, leadingIcon = { Icon(Icons.Outlined.Tune, null) }, onClick = { more = false; configuring = true })
                            MenuRule()
                            DropdownMenuItem(text = { Text("导出对话") }, leadingIcon = { Icon(Icons.Outlined.FileDownload, null) }, onClick = { more = false; model.prepareExport(exporter::launch) })
                            DropdownMenuItem(text = { Text("导出 EPUB") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.MenuBook, null) }, onClick = { more = false; model.prepareNovel(novel::launch) })
                            MenuRule()
                            DropdownMenuItem(text = { Text("分支") }, leadingIcon = { Icon(Icons.Outlined.AccountTree, null) }, onClick = { more = false; treeScope.launch { tree = model.branchTree() } })
                        }
                    }
                },
                )
                if (!modelReady) Notice("模型未配置", action = "去设置", onAction = onSettings, warn = true)
            }
        },
        bottomBar = {
            // 底栏只放输入区：候选行动、脚本按钮、快捷条都挪进正文末尾（见 LazyColumn 的 tail），
            // 否则一屏里三层操作叠在底部，正文只剩半屏。
            if (!immersed) Column(
                Modifier
                    .background(MaterialTheme.colorScheme.background)
                    .navigationBarsPadding()
                    .imePadding()
                    .onGloballyPositioned { composerHeight = it.size.height },
            ) {
                Composer(
                    text = model.input,
                    onText = { model.input = it },
                    running = running,
                    onSend = { askNotifications(); model.send() },
                    onStop = model::stop,
                    tools = tools,
                    onTools = { toolbox = true },
                    onDice = { rolling = true },
                    web = webOn,
                    onWeb = { gorp.webSearch.set(chatId, it) },
                    pending = model.pendingCheck,
                    onInserted = { model.pendingCheck = null },
                )
                if (rolling) CheckPanel(model::checkBook, onDismiss = { rolling = false }) { model.pendingCheck = it; rolling = false }
            }
        },
    ) { padding ->
        val illustrations by model.illustrations.collectAsStateWithLifecycle()
        // 楼层号查一次表就够：原来每渲染一楼都要 messages.indexOf(message)，几千楼时是平方级扫描。
        val indexById = remember(messages) { messages.withIndex().associate { it.value.id to it.index } }
        Box(
            Modifier.fillMaxSize().padding(padding)
                // 没有顶栏时正文要自己让开状态栏，不然第一行会压在时间和图标下面。
                .then(if (immersed) Modifier.statusBarsPadding() else Modifier),
        ) {
        if (messages.isEmpty() && generation == null) {
            Text(
                "无对话",
                style = MaterialTheme.typography.bodySmall,
                color = LocalTones.current.faint,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 40.dp),
            )
        }
        LazyColumn(
            state = list,
            reverseLayout = true,
            // 右侧多留 12dp：楼层导轨贴在屏幕右缘，不然它会压住用户气泡的圆角。
            // 底部（reverseLayout 下就是 bottom）留够「回到底部」浮钮的高度，末尾一行不被它压住。
            contentPadding = PaddingValues(16.dp, 12.dp, 28.dp, 72.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            // 回合操作区：紧贴正文末尾，跟着正文滚。它们作用的对象是「上一楼」，所以必须和上一楼挨着，
            // 而不是钉在屏幕底部——那儿是输入框的地盘。从上到下依次是选项、脚本按钮、快捷操作。
            val tailLast = messages.lastOrNull()
            val tailQuick = generation == null && !running && model.input.isBlank() && tailLast != null && tailLast.role != "user"
            // 阅读模式下这一整块也收掉：这个模式承诺的是「屏幕上只剩正文」，留着四选一和快捷条等于只做到七成。
            if (!immersed && generation == null && (model.options.isNotEmpty() || model.scriptButtons.isNotEmpty() || tailQuick)) {
                item(key = "tail") {
                    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        if (model.options.isNotEmpty()) Chips(model.options, model.checked, onPick = model::pickOption, onDismiss = model::dismissOptions)
                        // 「配图」在输入区和楼层长按菜单里都有，这里不再重复；「继续」写明是让 AI 接着往下写。
                        val commands = if (tailQuick) listOf(
                            "让 AI 接着写" to { model.input = "继续"; model.send() },
                        ) else emptyList()
                        if (model.scriptButtons.isNotEmpty() || commands.isNotEmpty()) {
                            ScriptButtons(model.scriptButtons, model::clickScriptButton, commands)
                        }
                    }
                }
            }
            generation?.let { current ->
                item(key = "generation") {
                    Box(Modifier.padding(top = 20.dp)) {
                        when {
                            current.error != null -> ErrorRow(current.error, onRetry = model::retry, onDismiss = model::dismissError)
                            else -> {
                                // 流式正文按 ~14fps 取样再渲染：每个 token 都整段重跑 Markdown 解析和排版，
                                // 几千字的长楼层会一路抖；取样只影响显示，落库的仍是完整正文。
                                val latest = androidx.compose.runtime.rememberUpdatedState(current)
                                val streamed by androidx.compose.runtime.produceState(current.text to current.draft) {
                                    while (true) {
                                        delay(70)
                                        val next = latest.value.text to latest.value.draft
                                        if (next != value) value = next
                                    }
                                }
                                // 流式中的正文也过统一标签表；只剩思维链、选项这类隐藏块时仍显示等待。
                                val shown = remember(streamed.first) { dev.gorp.app.chat.Tags.display(Mvu.strip(streamed.first)) }
                                if (shown.isEmpty()) {
                                    // 评审开着时正文不推到这里，只有进度；草稿默认收起，想看再点开（只读，评审后会换成改过的）。
                                    Collapsible("看草稿", available = current.draft.isNotBlank(), header = { Breathing(current.phase) }) {
                                        val draft = remember(streamed.second) { dev.gorp.app.chat.Tags.display(Mvu.strip(streamed.second)) }
                                        RichText(draft)
                                    }
                                } else RichText(shown)
                            }
                        }
                    }
                }
            }
            val showRound = generation == null && atLatest && round != null && messages.lastOrNull()?.role != "user"
            if (showRound) item(key = "round") {
                Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.CenterStart) { RoundPill(round!!, onClick = { stats = true }) }
            }
            val frameData = model.frameData
            val images = illustrations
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
                                CardFrame(
                                    html,
                                    CardFrames.forMessage(it, indexById[message.id] ?: 0),
                                    model::frameAction,
                                )
                            }
                        }
                    },
                    canRegenerate = message == replayable,
                    onRegenerate = if (message.role == "user") model::retry else { { model.regenerate() } },
                    onRewrite = { rewriting = true },
                    onRefillTables = { refilling = message.id },
                    onRefillPeriodic = { model.refillPeriodic() },
                    onSwipe = { step -> model.swipe(message, step) },
                    onIllustrate = if (message.role == "user" || generation != null) null else { { model.illustrate(message) } },
                    onDebug = { debugging = message },
                    onReview = { reviewing = message },
                    onAudit = { auditing = message },
                    onPlan = { planning = message },
                    images = images[message.id].orEmpty().map { (application as GoRPApp).illustrationFile(chatId, it.id) to it },
                    onImage = { image -> model.openDetail(image.second) },
                    onImageAction = { record, action ->
                        when (action) {
                            ImageAction.Reroll -> model.reroll(record)
                            ImageAction.Prompt -> prompting = record
                            ImageAction.Detail -> model.openDetail(record)
                            ImageAction.Navigate -> {
                                // floor 是楼号（seq）；界面只装了最近几十楼时不能当下标用。
                                val id = record.messageId ?: record.floor?.let { f -> messages.firstOrNull { it.seq == f }?.id }
                                id?.let { listScope.launch { scrollToMessage(it) } }
                            }
                            ImageAction.Save -> model.saveToGallery(record)
                            ImageAction.Delete -> deleting = record
                            ImageAction.Retry -> model.retryIllustration(record)
                        }
                    },
                    onEdit = { editing = message },
                    onSelectText = { selecting = message },
                    onRewind = { rewinding = message },
                    onFork = { model.fork(message, onOpenChat) },
                    modifier = Modifier.padding(bottom = gap),
                )
            }
        }
        // 右边的楼层导航：玩家每说一次一枚标记。用整局的轻量索引（只有楼号和开头几个字），
        // 不跟着列表分页走，几千楼也能一眼看到全局；点一下再按需把那一楼读进来。
        val rail by model.rail.collectAsStateWithLifecycle()
        if (rail.size >= RAIL_MIN) {
            val header = (if (generation != null) 1 else 0) + (if (generation == null && atLatest && round != null && messages.lastOrNull()?.role != "user") 1 else 0)
            val current by remember(rail, messages, header) {
                derivedStateOf {
                    val top = list.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index } ?: 0
                    val position = messages.size - 1 - (top - header)
                    val seq = messages.getOrNull(position)?.seq ?: 0
                    rail.indexOfLast { it.seq <= seq }.coerceAtLeast(0)
                }
            }
            TurnRail(
                count = rail.size,
                // 只有悬停的那一枚才需要文字，别为了导航条把几千楼的正文各复制一遍。
                textAt = { turn -> rail[turn].preview.replace('\n', ' ') },
                current = current,
                onJump = { turn ->
                    listScope.launch { scrollToMessage(rail[turn].id) }
                },
                modifier = Modifier.align(Alignment.CenterEnd).padding(vertical = 72.dp),
            )
        }
        // 往上翻了就出现回到底部的小圆钮；跳到旧楼层时换成「回到最新」（不然会一直在旧楼这一段里）。
        val away by remember { derivedStateOf { list.firstVisibleItemIndex > 1 } }
        // 离开底部期间又落了几楼：回到底部的钮上挂个条数，不然看不出值不值得回去。
        var unseen by remember { mutableIntStateOf(0) }
        var seenNewest by remember { mutableStateOf(newest) }
        LaunchedEffect(newest) {
            val last = seenNewest
            if (last != null && newest != null && newest != last && list.firstVisibleItemIndex > 1) unseen++
            seenNewest = newest
        }
        LaunchedEffect(away) { if (!away) unseen = 0 }
        androidx.compose.animation.AnimatedVisibility(!atLatest, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), enter = PopIn, exit = PopOut) {
            ExtendedFloatingActionButton(
                onClick = {
                    model.jumpToLatest()
                    listScope.launch { list.animateScrollToItem(0) }
                },
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                elevation = FloatingActionButtonDefaults.elevation(2.dp, 2.dp, 2.dp, 2.dp),
            ) {
                Icon(Icons.Filled.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("回到最新", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp))
            }
        }
        // 阅读模式里唯一的入口：一颗「退出阅读」。放右下角——右上角会压住正文第一段，
        // 底下有 72dp 的内容留白兜着，滚动时也只擦到末尾一行的边。
        androidx.compose.animation.AnimatedVisibility(immersed, Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(12.dp), enter = fadeIn(fade(Motion.Small)), exit = fadeOut(fade(Motion.Exit))) {
            ExtendedFloatingActionButton(
                onClick = { immersed = false },
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                elevation = FloatingActionButtonDefaults.elevation(2.dp, 2.dp, 2.dp, 2.dp),
            ) {
                Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("退出阅读", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp))
            }
        }
        androidx.compose.animation.AnimatedVisibility(away && atLatest, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), enter = PopIn, exit = PopOut) {
            Box {
                SmallFloatingActionButton(
                    onClick = { listScope.launch { list.animateScrollToItem(0) } },
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    elevation = FloatingActionButtonDefaults.elevation(2.dp, 2.dp, 2.dp, 2.dp),
                ) { Icon(Icons.Filled.ArrowDownward, contentDescription = if (unseen > 0) "回到底部，新 $unseen 楼" else "回到底部", modifier = Modifier.size(18.dp)) }
                CountBadge(unseen, Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp))
            }
        }
        }
    }

    if (readingLayout) ReadingSheet(gorp.appearance) { readingLayout = false }
    if (finding) ChatSearchSheet(
        model,
        onJump = { id -> finding = false; listScope.launch { scrollToMessage(id) } },
        onDismiss = { finding = false },
    )
    selecting?.let { message ->
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { selecting = null },
            title = { Text("选择文字") },
            text = {
                // 楼层短则整段显示，长则限高滚动；选中一段就能复制，不用整楼搬走。
                SelectionContainer {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        RichText(Tags.display(Mvu.strip(message.content)))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(Tags.display(Mvu.strip(message.content))))
                    android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show()
                    selecting = null
                }) { Text("复制全部") }
            },
            dismissButton = { TextButton(onClick = { selecting = null }) { Text("关闭") } },
        )
    }
    if (stats) round?.let { RoundSheet(it, recalled, title = "最新一楼用量", onDismiss = { stats = false }) } ?: run { stats = false }
    if (toolbox && tools.size > 1) Toolbox(onDismiss = { toolbox = false }, tools = tools)

    editing?.let { message ->
        var text by remember(message.id) { mutableStateOf(message.content) }
        // 重算状态只允许最后一楼；中间楼把该项禁掉并明确提示。
        val isLast = atLatest && messages.lastOrNull()?.id == message.id
        var recompute by remember(message.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("编辑这一楼") },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, shape = Radius.md, modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp))
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).clickable { recompute = false },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = !recompute, onClick = { recompute = false })
                        Text("仅改文字")
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = isLast) { recompute = true },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = recompute, onClick = { recompute = true }, enabled = isLast)
                        Text("重算状态")
                    }
                    Text(
                        if (recompute && isLast) "重算变量 / 记录表 / 纪要" else "仅改正文",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalTones.current.faint,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { model.edit(message, text, recompute && isLast); editing = null }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }
    if (rewriting) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { rewriting = false },
            text = { OutlinedTextField(text, { text = it }, placeholder = { Text("重写要求") }, shape = Radius.md, modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)) },
            confirmButton = { TextButton(onClick = { model.regenerate(text); rewriting = false }) { Text("重写") } },
            dismissButton = { TextButton(onClick = { rewriting = false }) { Text("取消") } },
        )
    }
    refilling?.let { replyId ->
        var text by remember(replyId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { refilling = null },
            title = { Text("重填这一楼的记录表") },
            text = { OutlinedTextField(text, { text = it }, placeholder = { Text("填错处") }, shape = Radius.md, modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)) },
            confirmButton = { TextButton(onClick = { model.refillTables(replyId, text.trim().ifBlank { null }); refilling = null }) { Text("重填") } },
            dismissButton = { TextButton(onClick = { refilling = null }) { Text("取消") } },
        )
    }
    prompting?.let { record ->
        var text by remember(record.id) { mutableStateOf(record.prompt) }
        AlertDialog(
            onDismissRequest = { prompting = null },
            text = { OutlinedTextField(text, { text = it }, shape = Radius.md, modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) },
            confirmButton = { TextButton(onClick = { model.redraw(record, text); prompting = null }) { Text("重画") } },
            dismissButton = { TextButton(onClick = { prompting = null }) { Text("取消") } },
        )
    }
    // 点开正文插图：共用全屏详情（版本切换 / 重新抽卡 / 删除二次确认 / 回到那一层）。
    detailSlotId?.let { sid ->
        val versions = galleryAll.filter { it.slotId == sid }.sortedBy { it.createdAt }
        IllustrationDetail(
            chatId = chatId,
            versions = versions,
            fileFor = { (application as GoRPApp).illustrationFile(chatId, it.id) },
            onSelect = model::selectIllustration,
            onReroll = model::reroll,
            onDelete = model::deleteIllustration,
            onDeleteSlot = model::deleteSlot,
            onNavigate = { record ->
                model.closeDetail()
                // floor 是楼号（seq）；界面只装了最近几十楼时不能当下标用。
                                val id = record.messageId ?: record.floor?.let { f -> messages.firstOrNull { it.seq == f }?.id }
                id?.let { listScope.launch { scrollToMessage(it) } }
            },
            onDismiss = model::closeDetail,
            initialId = detailRecordId,
            onInpaint = { record, mask, prompt, strength -> model.inpaint(record, mask, prompt, strength) },
        )
    }
    // 长按菜单「删除」的二次确认（标题按版本数写「删除这一版 / 删除这张插图」，确认按钮 error 色）。
    deleting?.let { record ->
        val n = galleryAll.count { it.slotId == record.slotId }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(if (n > 1) "删除这一版？" else "删除这张插图？") },
            text = { Text("删除后不可恢复") },
            confirmButton = { TextButton(onClick = { model.deleteIllustration(record); deleting = null }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
    // 本对话插图库：全版本网格，点图开共用详情，导航只在本对话内滚动。
    if (chatGallery) {
        ChatGallerySheet(
            chatId = chatId,
            model = model,
            onNavigateToFloor = { record ->
                chatGallery = false
                // floor 是楼号（seq）；界面只装了最近几十楼时不能当下标用。
                                val id = record.messageId ?: record.floor?.let { f -> messages.firstOrNull { it.seq == f }?.id }
                id?.let { listScope.launch { scrollToMessage(it) } }
            },
            onDismiss = { chatGallery = false; model.reload() },
            onIllustrate = tools.firstOrNull { it.label == "配一张图" }?.let { tool -> { chatGallery = false; tool.onClick() } },
        )
    }
    tree?.let { nodes -> BranchTree(nodes, onOpen = { tree = null; onOpenChat(it) }) { tree = null } }

    rewinding?.let { message ->
        val after = messages.count { it.seq > message.seq }
        AlertDialog(
            onDismissRequest = { rewinding = null },
            title = { Text(if (after > 0) "删除这一楼和之后的 $after 楼？" else "删除这一楼？", style = MaterialTheme.typography.titleMedium) },
            confirmButton = { TextButton(onClick = { model.rewind(message); rewinding = null }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { rewinding = null }) { Text("取消") } },
        )
    }
}

/** 输入框下面的胶囊开关：开着是浅蓝底蓝字。 */

/** 工具箱里的一格。 */
class Tool(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/**
 * DeepSeek 式输入框：浅灰大圆角盒子，上面是文字，右下是工具箱和圆形发送键（生成中变停止键）。
 * 构思、配图这些开关都在卡片设置里；联网插件开着时左下多一个联网开关，按这一局记。
 */
@Composable
private fun Composer(
    text: String,
    onText: (String) -> Unit,
    running: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    tools: List<Tool>,
    onTools: () -> Unit,
    onDice: () -> Unit,
    web: Boolean?,
    onWeb: (Boolean) -> Unit,
    pending: CheckRoller.Result?,
    onInserted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tones = LocalTones.current
    val colors = MaterialTheme.colorScheme
    // 光标位置要自己记：主动检定的结果插在光标处。外面改了文字（点候选行动、发送清空）就把光标放到末尾。
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    LaunchedEffect(pending) {
        val result = pending ?: return@LaunchedEffect
        val (next, cursor) = CheckRoller.insert(field.text, field.selection.end, result)
        field = TextFieldValue(next, TextRange(cursor))
        onText(next)
        onInserted()
    }
    val checkStyle = SpanStyle(fontSize = 0.85.em, color = tones.faint)
    Column(
        modifier
            .padding(16.dp, 6.dp, 16.dp, 10.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(tones.page)
            .border(1.dp, tones.rule, RoundedCornerShape(10.dp))
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
    ) {
        Box(Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 8.dp)) {
            if (text.isEmpty()) Text("说点什么，或者描述你的行动", style = MaterialTheme.typography.bodyLarge, color = tones.faint)
            BasicTextField(
                value = field,
                onValueChange = { field = it; if (it.text != text) onText(it.text) },
                visualTransformation = { CheckMarks.transform(it, checkStyle) },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (web != null) IconToggleButton(checked = web, onCheckedChange = onWeb, modifier = Modifier.size(MinTouchTarget)) {
                Icon(Icons.Outlined.Language, contentDescription = if (web) "联网：开" else "联网：关", tint = if (web) colors.primary else tones.faint)
            }
            Spacer(Modifier.weight(1f))
            // 底栏这三颗钮挨得最近，一律 48dp 热区、彼此留 8dp：挤在一起时手指会连带按到隔壁。
            IconButton(onClick = onDice, modifier = Modifier.size(MinTouchTarget)) {
                Icon(Icons.Outlined.Casino, contentDescription = "检定", tint = colors.onSurfaceVariant)
            }
            // 只有一个工具就直接放它的图标，省一次弹层；两个以上才收进工具箱（图标用「更多」格子，不用 ⊕——那读作「添加」）。
            when (tools.size) {
                0 -> {}
                1 -> IconButton(onClick = tools[0].onClick, modifier = Modifier.padding(start = 8.dp).size(MinTouchTarget)) {
                    Icon(tools[0].icon, contentDescription = tools[0].label, tint = colors.onSurfaceVariant)
                }
                else -> IconButton(onClick = onTools, modifier = Modifier.padding(start = 8.dp).size(MinTouchTarget)) {
                    Icon(Icons.Outlined.GridView, contentDescription = "工具箱", tint = colors.onSurfaceVariant)
                }
            }
            val enabled = running || text.isNotBlank()
            // 发送键是全 App 按得最多的一颗钮：热区 48，视觉仍是 40，按下要立刻缩一下，不然会怀疑是不是点空了。
            val sendPress = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            Box(
                Modifier
                    .padding(start = 8.dp)
                    .size(MinTouchTarget)
                    .pressScale(sendPress, depth = 0.94f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(interactionSource = sendPress, indication = LocalIndication.current, enabled = enabled, onClick = if (running) onStop else onSend),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        // 禁用态：不填底色、只留一圈描边和箭头轮廓，读作「还不能发」，而不是一块空白。
                        .background(if (enabled) colors.primary else Color.Transparent)
                        .then(if (enabled) Modifier else Modifier.border(1.dp, tones.rule, RoundedCornerShape(10.dp))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (running) Icons.Filled.Stop else Icons.Filled.ArrowUpward,
                        contentDescription = if (running) "停止" else "发送",
                        tint = if (enabled) colors.onPrimary else tones.faint.copy(alpha = 0.6f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** 工具箱：底部弹出的四列图标格。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Toolbox(tools: List<Tool>, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    BottomSheet(onDismiss = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(4),
            contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(tools.size) { index ->
                val tool = tools[index]
                val toolPress = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Column(
                    Modifier.clip(Radius.md).pressScale(toolPress).clickable(interactionSource = toolPress, indication = null) { onDismiss(); tool.onClick() }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(52.dp).clip(Radius.md).background(tones.raised), contentAlignment = Alignment.Center) {
                        Icon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
                    }
                    Text(tool.label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

/** 酒馆助手脚本的按钮，一行横排在输入框上方。 */
/** 候选行动：竖排的描边圆角条，点一下填进输入框；默认露 4 条，其余可展开；「×」只对这一楼关掉。 */
/** 分支树：缩进表示从哪一楼分出来，当前对话加粗，点别的切过去。 */
@Composable
private fun BranchTree(nodes: List<dev.gorp.app.chat.Branches.Node>, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                if (nodes.size <= 1) Text("无分支", style = MaterialTheme.typography.bodyMedium, color = tones.faint)
                nodes.forEach { node ->
                    Row(
                        Modifier.fillMaxWidth().clip(Radius.md).clickable(enabled = !node.current) { onOpen(node.chatId) }.padding(start = (node.depth * 16).dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            node.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            fontWeight = if (node.current) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
                        )
                        node.floor?.let { Text("第 ${it + 1} 楼", style = MaterialTheme.typography.labelSmall, color = tones.faint) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun Chips(items: List<String>, checked: Set<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    var all by remember(items) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).animateContentSize(tween(Motion.Panel, easing = EaseInOutStrong))) {
        // 右上角「×」：只对这一楼关掉候选选项，下一轮新楼自然重新出现。
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("候选行动", style = MaterialTheme.typography.labelSmall.tracked(0.12f), color = tones.faint, modifier = Modifier.weight(1f))
            // 关闭用图标按钮，和别处的关闭一致（原来是文本「×」）。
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

@Composable
private fun ScriptButtons(
    buttons: Map<String, List<String>>,
    onClick: (String, String) -> Unit,
    /** 回合操作（继续 / 配图）：和脚本按钮一样是「对当前这一楼的命令」，所以排同一行，不再另起一排。 */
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
    LaunchedEffect(stage) { while (true) { kotlinx.coroutines.delay(1000); seconds++ } }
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
    images: List<Pair<java.io.File, Record>>,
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
    /** 独立打开的评审对照。 */
    onReview: () -> Unit,
    /** 验收：核对正文、变量、记录表、插图对不对得上，只报告。 */
    onAudit: () -> Unit,
    /** 这一楼构思回了什么、召回写了什么。 */
    onPlan: () -> Unit,
    onImage: (Pair<java.io.File, Record>) -> Unit,
    onImageAction: (Record, ImageAction) -> Unit,
    onEdit: () -> Unit,
    /** 打开可选中容器，只挑一句复制。 */
    onSelectText: () -> Unit,
    onRewind: () -> Unit,
    onFork: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val user = message.role == "user"
    val context = LocalContext.current
    val copy = {
        // 复制的就是看到的正文：隐藏块（构思、吐槽、备忘）不带出去。
        clipboard.setText(AnnotatedString(Tags.display(Mvu.strip(message.content))))
        android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show()
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        Box {
            val press = Modifier.combinedClickable(onClick = {}, onLongClick = { menu = true })
            if (user) {
                // 用户气泡：墨蓝淡底，右上角切平——一个小直角标出「谁在说话」，不需要头像和箭头。
                val bubble = RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomEnd = 16.dp, bottomStart = 16.dp)
                Surface(
                    color = LocalTones.current.tint,
                    shape = bubble,
                    modifier = Modifier.padding(start = 40.dp).widthIn(max = 360.dp).clip(bubble).then(press),
                ) {
                    Column(Modifier.padding(16.dp, 10.dp)) { Segments(shown, frame) }
                }
            } else {
                // 阅读宽度上限：平板和折叠屏上正文不拉到整屏宽，一行别超过 40 来个汉字。
                Column(
                    Modifier.widthIn(max = 680.dp).fillMaxWidth().then(press),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val show: @Composable (Pair<java.io.File, Record>) -> Unit = { image -> Illustration(image.first, image.second, onClick = { onImage(image) }, onAction = { onImageAction(image.second, it) }) }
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
            // 删除会连带删掉后面所有楼，单独一组、标红，点了还有确认框（rewinding）。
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
private fun MenuRule() {
    HorizontalDivider(
        color = LocalTones.current.rule,
        modifier = Modifier.padding(vertical = 4.dp, horizontal = 8.dp),
    )
}

enum class ImageAction { Reroll, Prompt, Detail, Navigate, Save, Delete, Retry }

/** 一张楼层插图：圆角、限高；点开看大图，长按重新抽卡、改提示词、看详情/切版本、回到那一层、存相册、删除。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Illustration(file: java.io.File, record: Record, onClick: () -> Unit, onAction: (ImageAction) -> Unit) {
    // 先占位再画：还在画的转圈，没画成的给错误原文和重试；画好一张换一张。
    when (record.status) {
        Record.PENDING -> { PendingBlock("画图中"); return }
        Record.FAILED -> { FailedBlock("这张没画成", record.error, onRetry = { onAction(ImageAction.Retry) }, onDelete = { onAction(ImageAction.Delete) }); return }
    }
    if (!file.exists()) return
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

private const val RAIL_MIN = 4
