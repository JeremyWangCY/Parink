package dev.gorp.app.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import dev.gorp.app.ui.theme.GoRPIcons
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.GoRPApp
import dev.gorp.app.ui.settings.FloatingPill
import dev.gorp.app.ui.theme.Blank
import dev.gorp.app.ui.theme.Motion
import dev.gorp.app.ui.theme.PopIn
import dev.gorp.app.ui.theme.PopOut
import dev.gorp.app.ui.theme.fade
import dev.gorp.app.ui.theme.page
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 对话页。路由约定 `chat/{id}?mid=`（[ChatRoute]）：[chatId] 是对话，[targetMessageId] 是要定位的那一楼。
 *
 * 页面拆成几块：顶栏 [ChatTopBar]、正文 [MessageList]、输入区 [Composer]、弹层 [ChatOverlays]；
 * 位置换算在 [ChatLayout]，弹层状态是一个可保存的 [ChatOverlay]。这里只管把它们接起来和跳楼。
 */
@Composable
fun ChatScreen(chatId: String, onBack: () -> Unit, onSettings: () -> Unit, covered: Boolean = false, onOpenChat: (String) -> Unit = {}, targetMessageId: Long? = null) {
    ChatOwner(chatId, targetMessageId) {
        val model: ChatViewModel = viewModel(factory = ChatViewModel.Factory)
        ChatContent(model, onBack, onSettings, covered, onOpenChat, targetMessageId)
    }
}

@Composable
private fun ChatContent(
    model: ChatViewModel,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    covered: Boolean,
    onOpenChat: (String) -> Unit,
    targetMessageId: Long?,
) {
    val chatId = model.chatId
    val app = LocalContext.current.applicationContext as GoRPApp
    val messages by model.messages.collectAsStateWithLifecycle()
    val atLatest by model.atLatest.collectAsStateWithLifecycle()
    val generation by model.generation.collectAsStateWithLifecycle()
    val round by model.round.collectAsStateWithLifecycle()
    val recalled by model.recalled.collectAsStateWithLifecycle()
    val gallery by model.gallery.collectAsStateWithLifecycle()
    val detailSlotId by model.detailSlotId.collectAsStateWithLifecycle()
    val detailRecordId by model.detailRecordId.collectAsStateWithLifecycle()
    val viewerSlotId by model.viewerSlotId.collectAsStateWithLifecycle()
    val rail by model.rail.collectAsStateWithLifecycle()
    val scripted by model.scripted.collectAsStateWithLifecycle()
    val webOn by model.webOn.collectAsStateWithLifecycle()
    val diceOn by model.diceOn.collectAsStateWithLifecycle()
    val panels by model.panels.collectAsStateWithLifecycle()
    val modelReady by model.modelReady.collectAsStateWithLifecycle()
    val running = generation?.running == true

    // 同一时刻只开一个弹层；旋转重建后还在（审计 A6）。
    var overlay by rememberSaveable(stateSaver = ChatOverlay.saver) { mutableStateOf<ChatOverlay?>(null) }
    val open = { next: ChatOverlay -> overlay = next }
    val close = { overlay = null }
    /** 阅读模式：收起顶栏和输入区，只留正文。 */
    var immersed by rememberSaveable { mutableStateOf(false) }

    // 看得见才收全局的插件效果（审计 A2）：前台、没被设置页盖住。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, covered, model) {
        val update = { model.visible = !covered && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        val observer = LifecycleEventObserver { _, _ -> update() }
        lifecycle.addObserver(observer)
        update()
        onDispose {
            lifecycle.removeObserver(observer)
            model.visible = false
        }
    }

    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // 列表头部几行：显示、跳楼、楼层导轨都只认这一份（审计 A3）。
    val head by remember {
        derivedStateOf {
            ChatLayout.head(
                immersed = immersed,
                generating = generation != null,
                running = generation?.running == true,
                hasOptions = model.options.isNotEmpty(),
                hasScriptButtons = model.scriptButtons.isNotEmpty(),
                inputBlank = model.input.isBlank(),
                atLatest = atLatest,
                hasRound = round != null,
                lastRole = messages.lastOrNull()?.role,
            )
        }
    }

    // 新的一楼、开始生成时滚到底（反向列表的 0 号）。
    val newest = messages.lastOrNull()?.id
    // 带锚点进来时先别自动滚底，交给下面的定位；定位只做一次，之后继续对话不再拉回。
    var jumped by rememberSaveable(targetMessageId) { mutableStateOf(false) }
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
    val jumpTo: (Long) -> Unit = { id -> scope.launch { scrollToMessage(model, list, id) { head.rows } } }
    // 从图库「回到那一层」：路由带进来的楼 id，命中即滚到那一楼。只定位一次。
    LaunchedEffect(targetMessageId, messages.size) {
        if (!jumped && targetMessageId != null && messages.isNotEmpty()) {
            jumped = true
            scrollToMessage(model, list, targetMessageId) { head.rows }
        }
    }

    // 最后一楼是回复时可以重新生成；是玩家消息（失败后关掉了错误）时可以重试。
    // 跳到旧楼层时最后一楼不是最新楼，不给重试/重新生成，免得对着半截历史续写。
    val replayable = if (atLatest) messages.lastOrNull()?.takeIf { generation == null && it.role != "opening" } else null

    // 第一次发消息时要通知权限：生成在后台跑时通知栏要能显示。只问一次。
    val context = LocalContext.current
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val askNotifications = {
        val prefs = context.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notifications", false) &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/jsonl")) { uri -> uri?.let(model::writeExport) }
    val novel = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip")) { uri -> uri?.let(model::writeExport) }

    // 工具箱只放「对上一楼能做的事」：现在只剩配图（插件只在顶栏、剧本只在菜单，审计 B14）。
    // 包一层 remember，输入框才能跳过重组（B24）。
    val canIllustrate = atLatest && generation == null && messages.any { it.role != "user" }
    val tools = remember(canIllustrate, model) {
        listOfNotNull(Tool(ILLUSTRATE, GoRPIcons.Picture) { model.messages.value.lastOrNull { it.role != "user" }?.let(model::illustrate) }.takeIf { canIllustrate })
    }
    val menu = remember(model) {
        ChatMenu(
            onOverlay = open,
            onInspector = model::openInspector,
            onToggleImmersed = { immersed = !immersed },
            onExport = { model.prepareExport(exporter::launch) },
            onNovel = { model.prepareNovel(novel::launch) },
        )
    }
    val fileFor = remember(chatId) { { id: String -> app.illustrationFile(chatId, id) } }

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
            if (!immersed) ChatTopBar(
                title = model.title,
                onBack = onBack,
                hasPanels = panels.isNotEmpty(),
                scripted = scripted,
                immersed = immersed,
                hasRound = round != null,
                last = (if (atLatest) messages.lastOrNull { it.role != "user" } else null)?.id,
                modelReady = modelReady,
                onSettings = onSettings,
                menu = menu,
            )
        },
        bottomBar = {
            // 底栏只放输入区：候选行动、脚本按钮、快捷条都在正文末尾（MessageList 的 tail）。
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
                    onTools = { open(ChatOverlay.Toolbox) },
                    onDice = if (diceOn) ({ open(ChatOverlay.Dice) }) else null,
                    web = webOn,
                    onWeb = { app.webSearch.set(chatId, it) },
                    pending = model.pendingCheck,
                    onInserted = { model.pendingCheck = null },
                )
            }
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding)
                // 没有顶栏时正文要自己让开状态栏，不然第一行会压在时间和图标下面。
                .then(if (immersed) Modifier.statusBarsPadding() else Modifier),
        ) {
            if (messages.isEmpty() && generation == null) Blank("无对话", Modifier.align(Alignment.Center), compact = true)
            MessageList(
                model = model,
                chatId = chatId,
                list = list,
                messages = messages,
                generation = generation,
                round = round,
                head = head,
                replayable = replayable,
                onOverlay = open,
                onJumpTo = jumpTo,
                onOpenChat = onOpenChat,
                fileFor = fileFor,
            )
            // 右边的楼层导航：玩家每说一次一枚标记。用整局的轻量索引（只有楼号和开头几个字），
            // 不跟着列表分页走，几千楼也能一眼看到全局；点一下再按需把那一楼读进来。
            if (rail.size >= RAIL_MIN) {
                val current by remember(rail, messages) {
                    derivedStateOf {
                        val top = list.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index } ?: 0
                        val seq = messages.getOrNull(ChatLayout.position(head.rows, messages.size, top))?.seq ?: 0
                        rail.indexOfLast { it.seq <= seq }.coerceAtLeast(0)
                    }
                }
                TurnRail(
                    count = rail.size,
                    // 只有悬停的那一枚才需要文字，别为了导航条把几千楼的正文各复制一遍。
                    textAt = { turn -> rail[turn].preview.replace('\n', ' ') },
                    current = current,
                    onJump = { turn -> jumpTo(rail[turn].id) },
                    modifier = Modifier.align(Alignment.CenterEnd).padding(vertical = 72.dp),
                )
            }
            ChatPills(
                list = list,
                newest = newest,
                atLatest = atLatest,
                immersed = immersed,
                onLatest = {
                    model.jumpToLatest()
                    scope.launch { list.animateScrollToItem(0) }
                },
                onBottom = { scope.launch { list.animateScrollToItem(0) } },
                onExitReading = { immersed = false },
            )
        }
    }

    model.inspector?.let { PromptInspector(it, onDismiss = model::closeInspector, onSave = model::saveEntry) }
    // 点开正文插图：全屏查看页（同一楼的多张、重新生成 / 下载 / 查看参数 / 删除）。长按菜单的「看详情/切版本」才走下面的详情。
    viewerSlotId?.let { sid ->
        val opened = gallery.firstOrNull { it.slotId.ifEmpty { it.id } == sid }
        if (opened != null) {
            IllustrationViewer(
                pages = IllustrationPages.of(gallery, opened),
                initialSlotId = sid,
                fileFor = { fileFor(it.id) },
                busy = generation?.takeIf { it.running }?.phase == "重新抽卡",
                failure = generation?.takeIf { it.side }?.error,
                onReroll = model::reroll,
                onDelete = model::deleteIllustrationSlot,
                onDismissFailure = model::dismissError,
                onDismiss = model::closeViewer,
            )
        }
    }
    // 点开正文插图：共用全屏详情（版本切换 / 重新抽卡 / 删除二次确认 / 回到那一层）。
    detailSlotId?.let { sid ->
        val versions = gallery.filter { it.slotId == sid }.sortedBy { it.createdAt }
        IllustrationDetail(
            chatId = chatId,
            versions = versions,
            fileFor = { fileFor(it.id) },
            onSelect = model::selectIllustration,
            onReroll = model::reroll,
            onDelete = model::deleteIllustration,
            onDeleteSlot = model::deleteSlot,
            onNavigate = { record ->
                model.closeDetail()
                ChatLayout.messageFor(record.messageId, record.floor) { seq -> messages.firstOrNull { it.seq == seq }?.id }?.let(jumpTo)
            },
            onDismiss = model::closeDetail,
            initialId = detailRecordId,
            onInpaint = { record, mask, prompt, strength -> model.inpaint(record, mask, prompt, strength) },
        )
    }
    ChatOverlays(
        overlay = overlay,
        onClose = close,
        onOpen = open,
        model = model,
        app = app,
        messages = messages,
        atLatest = atLatest,
        round = round,
        recalled = recalled,
        gallery = gallery,
        panels = panels,
        tools = tools,
        onJumpTo = jumpTo,
        onOpenChat = onOpenChat,
        onSettings = onSettings,
        fileFor = fileFor,
    )
}

/**
 * 浮在正文上的三颗出口：跳到旧楼层时「回到最新」，阅读模式里「退出阅读」，往上翻了「回到底部」（离开期间落了几楼就挂个数）。
 * 都用第 0 包的 [FloatingPill]，配色和阴影只写一处。
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ChatPills(
    list: LazyListState,
    newest: Long?,
    atLatest: Boolean,
    immersed: Boolean,
    onLatest: () -> Unit,
    onBottom: () -> Unit,
    onExitReading: () -> Unit,
) {
    val away by remember { derivedStateOf { list.firstVisibleItemIndex > 1 } }
    var unseen by remember { mutableIntStateOf(0) }
    var seenNewest by remember { mutableStateOf(newest) }
    LaunchedEffect(newest) {
        val last = seenNewest
        if (last != null && newest != null && newest != last && list.firstVisibleItemIndex > 1) unseen++
        seenNewest = newest
    }
    LaunchedEffect(away) { if (!away) unseen = 0 }
    AnimatedVisibility(!atLatest, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), enter = PopIn, exit = PopOut) {
        FloatingPill(GoRPIcons.ArrowDown, onLatest, text = "回到最新")
    }
    // 阅读模式里唯一的入口。放右下角——右上角会压住正文第一段，底下有 72dp 的内容留白兜着。
    AnimatedVisibility(immersed, Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(12.dp), enter = fadeIn(fade(Motion.Small)), exit = fadeOut(fade(Motion.Exit))) {
        FloatingPill(GoRPIcons.Close, onExitReading, text = "退出阅读")
    }
    AnimatedVisibility(away && atLatest, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), enter = PopIn, exit = PopOut) {
        FloatingPill(
            GoRPIcons.ArrowDown, onBottom,
            contentDescription = if (unseen > 0) "回到底部，新 $unseen 楼" else "回到底部",
            badge = unseen,
        )
    }
}

/**
 * 按楼 id 把倒排列表滚到那一楼：先换窗口（目标不在内存里时），再逐帧校正（WebView 卡片进屏后高度会变）。
 * 每一轮都按当前的窗口和头部行数重算下标：换了窗口、头部的用量行或操作区出现 / 消失都会让下标挪一位（审计 A3）。
 */
private suspend fun scrollToMessage(model: ChatViewModel, list: LazyListState, targetId: Long, headRows: () -> Int) {
    if (model.messages.value.none { it.id == targetId }) model.reveal(targetId) ?: return
    val started = System.currentTimeMillis()
    var steady = 0
    var target = -1
    repeat(24) { round ->
        // 第一轮刚滚完，isScrollInProgress 可能还是 true，只有后续轮次才因用户滚动放弃。
        if (round > 0 && list.isScrollInProgress) return
        val window = model.messages.value
        val index = window.indexOfFirst { it.id == targetId }.takeIf { it >= 0 } ?: return
        val item = ChatLayout.itemIndex(headRows(), window.size, index)
        if (item != target) {
            target = item
            steady = 0
            list.scrollToItem(item)
        } else {
            val info = list.layoutInfo
            val visible = info.visibleItemsInfo.firstOrNull { it.index == item }
            if (visible == null) { list.scrollToItem(item); steady = 0 } else {
                val room = info.viewportEndOffset - info.afterContentPadding - (visible.offset + visible.size)
                if (abs(room) > 4) { steady = 0; list.scrollBy(-room.toFloat()) }
                else if (++steady >= 3 && System.currentTimeMillis() - started > 1200) return
            }
        }
        delay(150)
    }
}

private const val RAIL_MIN = 4
