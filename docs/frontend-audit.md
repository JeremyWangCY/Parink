# GoRP 前端逻辑审计

基线：`4eb6426`（merge-all-3）。范围：`app/src/main/java/dev/gorp/app/ui/` 全部屏幕与 ViewModel，加上 `MainActivity.kt`；插图设置页（`settings/ImageList.kt`）不在范围内。只读代码，没有运行。

分级：**A** 必须修（会丢数据、出错或泄漏）；**B** 应修（逻辑别扭、体验不一致、明显浪费）；**C** 可选。

## 总评

问题主要集中在三处：

1. **没有真正的导航层。** `MainActivity` 用一个字符串栈手搓路由，设置页靠一层吞掉触摸事件的 Box 盖在对话上面。ViewModel 因此全部挂在 Activity 上，离开对话不会被清理。
2. **超大单文件。** `ChatScreen.kt` 1272 行、约 30 个界面状态和 10 个弹窗写在同一个函数里；`CardLibraryScreen.kt` 1043 行，四个首页分栏加卡片详情挤在一起。同一件事重复写多遍，写法还不一致。
3. **主线程读写文件。** 卡设置、卡档案这些存储的 `get`/`put` 直接在组合期和点击回调里读写 JSON 文件，缓存还不是线程安全的。

组件层（`Kit.kt`、`theme/`）已经有不错的基础件，比如 `Confirm`、`Blank`、`SearchBox`、`BottomSheet`、`ContentPage`，但各页面只用了一部分，剩下的仍是手写。

下面「文件:行」均指 `4eb6426` 中的位置。

## A：必须修

| # | 文件:行 | 问题 | 后果 | 改法 |
|---|---|---|---|---|
| A1 | `chat/ChatScreen.kt:176` | `viewModel(key = "chat:$chatId")` 没有导航层，ViewModelStoreOwner 是 Activity。打开过的每个对话，ViewModel 都活到 Activity 销毁，`onCleared` 不执行。 | 内存随打开的对话数增长。每个 VM 在 `init` 里启动的 6 个收集协程（`ChatViewModel.kt:242-306`）一直在跑，消息、预设、插图、表格的 Room/Flow 订阅永不停止。 | 引入 navigation-compose，让 ChatScreen 成为一个目的地，`viewModel()` 自动绑定到返回栈条目，离开即清理。在此之前的临时办法：在 ChatScreen 外包一层自建的 `ViewModelStoreOwner`，`DisposableEffect` 退出时 `clear()`。 |
| A2 | `chat/ChatViewModel.kt:289-297` | 插件效果流按 `notice.chatId == null`（全局）放行。由于 A1，所有打开过的对话 VM 都在收这个流。 | 一条全局的 `Input`/`Send` 效果会同时写进多个对话的输入框，甚至在多个对话各发一次；`Toast` 弹多次。 | 修 A1 之后自然只剩一个活 VM。在此之前，全局效果只交给当前可见的对话：由界面层把 `covered`/可见状态传给 VM，或者改成在 Screen 里用 `LaunchedEffect` 收集。 |
| A3 | `chat/ChatScreen.kt:245` 对比 `:565` | 「头部占几行」算了两遍，条件不同：245 行（`scrollToMessage`）判断回合用量行时没带 `atLatest`，565 行（导轨定位）带了，而实际显示条件（`:495`）带 `atLatest`。 | 跳到旧楼层（`atLatest=false`）且有用量记录时，`scrollToMessage` 算出的 item 下标多 1，搜索、图库、导轨跳转落到相邻楼。 | 把「头部行数」提成一个 `derivedStateOf`，三处共用；条件以 `:495` 为准。 |
| A4 | `data/card/CardProfiles.kt:127-141`，`data/card/CardSetups.kt:85-104` | 缓存是普通 `mutableMapOf`，`get` 首次在调用线程读文件并解析，`put` 同步写文件。界面在主线程调用（`WorkbenchSheet.kt:86`、`CardSetupSheet.kt:110-121,166,216`、`CardLibraryScreen.kt:502`），工作台和引擎在 IO 线程调用。 | 主线程卡顿：`BenchList` 每次重组会对所有卡逐一 `profiles.get`。并发读写同一个 HashMap 可能 ConcurrentModificationException 或丢写。 | 存储改成 `ConcurrentHashMap` 加 `StateFlow<Map>`，界面订阅 Flow，写入走 `suspend` + `Dispatchers.IO`。界面里的 `remember(revision) { store.get() }` 全部换成 `collectAsStateWithLifecycle`。 |
| A5 | `chat/StatePanel.kt:124` | 用 `observeMessages(chatId)` 订阅整局全部楼层，而对话页本身已经分页（`ChatViewModel.kt:44`）。宽屏下 StatePanel 常驻右栏（`MainActivity.kt:100`）。 | 几千楼的对话，右栏把整局读进内存，每落一楼都整表重建 `remember(messages)` 派生值（`:138,167,169,174,196`），抵消了分页的收益。 | StatePanel 只需要「最新变量快照 + 楼号映射」。引擎提供 `observeLatestVariables(chatId)` 和轻量楼号索引（导轨已有 `observeUserFloors`），面板改订阅它们。 |
| A6 | `chat/ChatScreen.kt:181-218` | 约 30 个弹窗和面板开关、编辑草稿全用 `remember`。Manifest 没有 `configChanges`，旋转、改字号、切深色都会重建 Activity。 | 正在编辑一楼（`:670` 的 `text`）、写重写要求、填「哪里填错了」时一旋转，弹窗关闭，输入丢失。 | 对话框和面板状态收进一个 `@Immutable` 的 `ChatOverlay` 密封类，用 `rememberSaveable` 加 Saver（存 id，不存实体）；编辑草稿放进 VM。 |
| A7 | `settings/ServiceList.kt:214-232` | 模型编辑弹窗有 19 个 `remember` 状态（连接、模型名、上下文、各项参数）。 | 旋转或系统回收后，填了一半的配置全部丢失。用户要重新查 key 和地址。 | 编辑草稿收成一个数据类，放进 `rememberSaveable`（kotlinx-serialization Saver）或页面 VM。 |

## B：应修

### 状态与协程

| # | 文件:行 | 问题 | 后果 | 改法 |
|---|---|---|---|---|
| B1 | `chat/ChatScreen.kt:474-480` | 流式正文用 `produceState` 每 70ms 轮询一次 `latest.value`，只要 `generation` 不为空就一直转，包括评审、出错停住的时候。 | 生成全程每秒 14 次唤醒，出错卡住时也不停。 | 改成 `snapshotFlow { current.text to current.draft }.sample(70)`，没有变化就不唤醒。 |
| B2 | `chat/ChatScreen.kt:823` | `Composer` 在组合期判断 `field.text != text` 后直接给状态赋值。 | 组合期写状态会触发额外重组。外部回写同一段文字时光标会跳到末尾，输入法组字中可能被打断。 | 用 `LaunchedEffect(text)` 同步，或者把 `TextFieldValue` 整个提升到 VM（`TextFieldState`）。 |
| B3 | `chat/ChatScreen.kt:666` | `if (stats) round?.let { … } ?: run { stats = false }` 在组合期写状态。 | 多一次重组；容易被后人照抄。 | 打开前判空，或者用 `LaunchedEffect(round)` 复位。 |
| B4 | `chat/ChatScreen.kt:275-276,312-315` | `remember(profiles) { settings.config.ready }`、`remember(setup, setupRevision) { setups.get(…) }` 在组合期读非 State 的存储，靠手动列 key 刷新。 | key 漏一个就显示旧值：`modelReady` 只跟 `profiles`，不跟默认模型切换。同时在主线程读文件（A4）。 | 存储暴露 `StateFlow`，界面直接订阅；派生值放进 VM。 |
| B5 | `cards/CardLibraryScreen.kt:308` | `settings.userName.value` 在组合里直接取值，不订阅。 | 改了用户名，卡片详情里的宏预览不更新，要关掉重开。 | 改用 `collectAsStateWithLifecycle()`。 |
| B6 | `cards/CardLibraryScreen.kt:198` | 工作台面板开关 `bench` 用 `remember`，同一屏的 `home`、`query` 用的却是 `rememberSaveable`。 | 旋转后工作台面板自己关掉，首页分栏还在：同一屏两种行为。 | 改成 `rememberSaveable`。 |
| B7 | `cards/CardLibraryScreen.kt:483`，`:745,776` | 组合期调用 `coverFile(id).exists()`，最近对话列表每一行都调。 | 列表滚动时在主线程做文件系统调用。 | 封面是否存在的标记随 `RecentChat`/`CardEntity` 一起在 VM 里算好；或者直接交给 Coil 的 `error`/`fallback`。 |
| B8 | `chat/ChatScreen.kt:183,220` | 同一屏有两个 `rememberCoroutineScope`（`treeScope`、`listScope`），`branchTree()` 从界面协程直接调用挂起函数。 | 职责分散。读分支树时离开页面，结果会写进已经不在的状态。 | 分支树做成 VM 里的 `StateFlow`，界面只发意图。 |
| B9 | `chat/CardFrame.kt:85` | 楼层里的 WebView 在 `LazyColumn` 中滚出屏幕就 `destroy()`，滚回来重新建并重新加载 HTML。 | 带 HTML 面板的长对话，来回翻看时反复白屏重载，状态（展开、滚动）丢失。 | 给 WebView 做一个小的 LRU 复用池（按楼 id），出屏只 detach 不 destroy，超出上限再销毁。 |

### 导航

| # | 文件:行 | 问题 | 后果 | 改法 |
|---|---|---|---|---|
| B10 | `MainActivity.kt:60-119` | 手写字符串路由栈（`library`/`settings<n>`/`chat:<id>#<mid>`），设置页用 `pointerInput` 吞事件的 Box 盖在对话上（`:103,:113`）。没有进出转场，没有深链，返回逻辑分散在多处。 | 新加页面就要改 `when`；设置页盖在对话上时，无障碍树要手动 `clearAndSetSemantics`；宽窄两套布局各写一遍 ChatScreen 调用（`:96`、`:110`），`onOpenChat` 语义不同。 | 引入 navigation-compose：`library`、`chat/{id}?mid=`、`settings/{page}`、`gallery`。宽屏用 `ListDetailPaneScaffold`（material3-adaptive），不再手写两套。 |
| B11 | `settings/SettingsScreen.kt:21-26`，`cards/CardLibraryScreen.kt:349-352` | 设置分页按下标 0-8 硬编码，抽屉里又写了一份常量（`SETTINGS_GENERAL = 7`、`SETTINGS_GALLERY = 8`），`when` 里 7 号靠 `else` 落到「通用」。 | 增删一页，两个文件的下标都要同步改；改漏了就跳错页，而且没有编译期提示。 | 用 `enum class SettingsPage(label, icon)`，路由参数传枚举名。 |
| B12 | `settings/SettingsScreen.kt:65` | 「图库」是设置页的第 9 个分页。图库是内容页（全部对话的插图网格），却挂在设置下面，标题栏写的是「设置」的返回逻辑。 | 入口藏得深：要先进设置再找图库。从图库「回到那一层」要先拆掉设置栈（`MainActivity.kt:68-72`）。 | 图库做成独立目的地，放进首页底栏或抽屉第一组；设置里不再出现。 |
| B13 | `cards/CardLibraryScreen.kt:221-299` | 首页四个分栏（对话、角色卡、工作台、世界书）是 CardLibraryScreen 内部的 `home` 状态，抽屉里又放着设置的 9 个分页。宽屏下整个 CardLibraryScreen 被塞进 320dp 侧栏（`MainActivity.kt:93`），底栏、工作台面板、世界书列表全挤在侧栏里。 | 宽屏下「工作台」「世界书」只有 320dp 宽；抽屉和设置总表是两套入口，分组也不一样（抽屉「内容/系统」，设置页 0..4 / 5..8）。 | 首页分栏成为顶层目的地，宽屏下用 NavigationRail；抽屉去掉，设置入口只留一个（底栏或头像）。设置总表和抽屉合成同一份 `SettingsPage` 列表。 |
| B14 | `chat/ChatScreen.kt:354` 对比 `:334`；`:335` 对比 `:373` | 「插件」同时出现在顶栏图标和工具箱里；「剧本」同时出现在工具箱和 ⋮ 菜单（「剧本进度」）里。代码注释说工具箱只放「对上一楼能做的事」，但这两项都是页面级。 | 违反自己定的规则，用户在两个地方看到同一功能。 | 插件只留顶栏，剧本只留 ⋮ 菜单；工具箱只剩「配一张图」时直接显示成一个图标（现有逻辑已支持）。 |
| B15 | `chat/ChatScreen.kt:361-387` | ⋮ 菜单 15 项分 5 段。 | 菜单比一屏还长，找东西靠记忆。 | 收成 3 段：「看」（摘要、变量与表格、插图库、用量）、「读」（阅读排版、阅读模式）、「更多…」（评审对照、诊断、提示词、导出、分支、卡设置）放进底部弹层。高频的「变量与表格」可以考虑做成顶栏图标。 |
| B16 | `chat/ChatScreen.kt:859` | 检定（骰子）按钮始终显示，没有看骰子插件开没开；而卡片脚本侧已经按插件开关拦截（`GoRPApp.kt:85-88`）。 | 关掉骰子插件后，输入框里还有骰子按钮，点了照样能掷。 | 和 `webOn` 一样，按 `plugins.store.isEnabled(DICE)` 决定是否显示。 |

### 交互写法不一致

| # | 位置 | 问题 | 改法 |
|---|---|---|---|
| B17 | 删除确认：`ChatScreen.kt:756,783`、`CardLibraryScreen.kt:679,941,1036`、`StatePanel.kt:401`、`IllustrationDetail.kt:197`、`PromptInspector.kt:332` 手写 `AlertDialog`；`Kit.kt:377` 已有 `Confirm`，只有 9 个设置类文件在用。 | 文案不统一（「删除后不可恢复」/「删除后不能恢复。」），确认按钮有的标红、有的不标。 | 全部改用 `Confirm`；`Confirm` 增加可选的副标题参数，统一用错误色。 |
| B18 | 操作反馈：11 个文件用 `Toast`，只有卡库用 `Snackbar`（`CardLibraryScreen.kt:176`）。 | 同一类「已复制」「已保存」「导出失败」，有的在底部弹系统 Toast，有的是应用内条。 | 在 `GoRPTheme` 提供一个 `LocalSnackbar`（宿主在最外层 Scaffold），全局统一用它；VM 通过 `SharedFlow<UiMessage>` 发消息。 |
| B19 | 空状态：`ChatScreen.kt:431` 手写 `Text("无对话")`；`theme/Chrome.kt:207` 的 `Blank`；`theme/ContentPage.kt:131` 的 `EmptyState`。 | 三种样式。 | 合并成 `Blank`（可选动作按钮），删掉 `EmptyState`。 |
| B20 | 弹层：`BottomSheet`（16 个文件）、`ContentPage`（6 个文件）、`AlertDialog`（10 个文件）、`Dialog`（13 个文件）选用没有规则。例如「编辑这一楼」是 `AlertDialog` 里塞一个最高 360dp 的多行输入框（`ChatScreen.kt:674`），世界书条目编辑却是整页（`ChatBookSheet.kt:458`）。 | 长文本编辑在 AlertDialog 里，输入法弹出后可视区域只剩几行。 | 定规则：确认用 `Confirm`；短选项和表单用 `BottomSheet`；长文本编辑和多行内容用 `ContentPage`。写进 `Kit.kt` 顶部注释。「编辑这一楼」「重写要求」「改提示词重画」改成 `ContentPage`。 |
| B21 | `chat/ChatScreen.kt:545`、`:748`、`:774` | 「按记录找楼 id 再滚过去」同一段代码复制了三遍，后两处缩进还是乱的。 | 改一处漏两处。 | 提成 `fun idOf(record): Long?` 加 `jumpTo(record)`。 |

### 性能

| # | 文件:行 | 问题 | 改法 |
|---|---|---|---|
| B22 | 列表没有 key：`CardLibraryScreen.kt:275`（标签）、`:823`（开场白）、`ChatScreen.kt:909`（工具箱）、`PromptInspector.kt:199`（提示词块）、`StorySheets.kt:333`、`theme/Chrome.kt:176` | 条目增删时动画错位，状态（展开、按压）跟错条目。提示词块可能有上百块。 | 都补上稳定 key（文本、id 或下标加内容哈希）。 |
| B23 | `chat/ChatScreen.kt:174-792` | 一个 600 行的组合函数读了 20 多个 State，任何一个变化（比如 `model.input` 每敲一个字）都让整个 ChatScreen 的这一层重新执行，包括菜单、工具列表、Scaffold 参数的重新构造。 | 拆成 `ChatTopBar`、`MessageList`、`Composer`、`ChatOverlays` 四个可跳过的子函数，参数用稳定类型；`input` 只在 Composer 里读。 |
| B24 | `chat/ChatScreen.kt:332-336` | `tools` 列表每次重组都新建，里面的 lambda 每次也是新的，导致 `Composer` 永远不能跳过重组。 | 用 `remember(atLatest, generation == null, panels, scripted)` 包住，或者把动作交给 VM 处理，界面只传事件。 |

### 风格（对照紧凑、无说明文字的要求）

| # | 位置 | 问题 | 改法 |
|---|---|---|---|
| B25 | `cards/CardLibraryScreen.kt:360-391` | 抽屉有分组小标题「内容」「系统」，和设置总表分组不一致。 | 去掉抽屉（见 B13）。保留的话去掉小标题，用分隔线区分。 |
| B26 | `settings/SettingsScreen.kt:89` | 设置总表里「图库」的右侧值写的是「全部对话的插图」，这是说明文字，不是当前值。 | 图库移出设置（B12）；保留的话显示张数。 |
| B27 | `chat/ChatScreen.kt:694-699` | 编辑弹窗的单选下面再加一行灰字解释（「重算变量 / 记录表 / 纪要」/「仅改正文」），和单选标签意思重复。 | 删掉这行，把单选标签直接写成「仅改正文」「改正文并重算状态」。 |

## C：可选

| # | 位置 | 问题 | 改法 |
|---|---|---|---|
| C1 | `cards/CardLibraryScreen.kt:195` | `expanded` 算了没用。 | 删掉。 |
| C2 | `cards/CardLibraryScreen.kt:333-337` | `SearchPill` 只是转调 `SearchBox`，还占着一个名字。 | 直接调 `SearchBox`。 |
| C3 | `cards/CardLibraryScreen.kt:339` | 注释「抽屉：所有卡的对话按今天、昨天…」挂在分栏常量上面，内容已过时。 | 删掉或改正。 |
| C4 | `chat/ChatScreen.kt:794` | 孤立的注释「输入框下面的胶囊开关」，下面没有对应代码。 | 删掉。 |
| C5 | `MainActivity.kt:45-49` | `DisposableEffect` 里调 `enableEdgeToEdge`，`onDispose` 是空的。 | 改成 `SideEffect`。 |
| C6 | 全局 | 大量直接写全限定名（`androidx.compose.runtime.produceState`、`dev.gorp.app.chat.Tags.display`），同一文件里一部分 import、一部分写全名。 | 统一 import，交给 ktlint 或 Spotless 自动整理。 |
| C7 | `chat/ChatScreen.kt:599-608`、`:612-620`、`:624-631` | 三个浮动按钮各自写了一遍相同的配色和阴影参数。 | 在 `Kit.kt` 提一个 `FloatingPill`。 |

## 大修方案

### 判断

- **重写**：`MainActivity` 的路由（B10-B13、A1），`ChatScreen.kt`（A3、A6、B1-B3、B14-B16、B20-B24，按职责拆文件），`CardLibraryScreen.kt`（按分栏拆文件、导航上移）。
- **局部修**：`ChatViewModel`（A2、B8，跟着 A1 调整），`StatePanel`（A5），各设置面板（A7、B17、B18），存储层（A4），`CardFrame`（B9）。
- **不动**：`theme/Motion.kt`、`RichText.kt`、`TurnRail.kt`、`ChatPaging.kt`。实现没问题，只在调用侧调整。

### 分包

先做第 0 包，它只改共享组件；然后 1 到 5 包可以同时进行，彼此不改同一个文件。存储层（第 5 包）的接口变更在第 0 包落地时先约定好签名（`StateFlow` 版本的 `get`），各包按新签名写。

**第 0 包：共享组件与反馈（先做，体量小）**
- `ui/settings/Kit.kt`：`Confirm` 增加副标题参数；新增 `FloatingPill`；顶部写清弹层选用规则（B20）。
- `ui/theme/Chrome.kt`：`Blank` 作为唯一空状态；`LazyRow` 补 key（B22）。
- `ui/theme/ContentPage.kt`：删除 `EmptyState`，提供长文本编辑用的 `EditPage`。
- `ui/theme/Theme.kt`：提供 `LocalSnackbar` 和 `UiMessage`（B18）。
- `ui/settings/BottomSheet.kt`、`ui/settings/SheetCap.kt`：不改接口，只核对高度规则。

**第 1 包：导航骨架**
- `MainActivity.kt`：改为 navigation-compose，宽屏用 `ListDetailPaneScaffold`（A1、B10、B13）。
- `ui/settings/SettingsScreen.kt`：`SettingsPage` 枚举，去掉图库分页（B11、B12、B26）。
- 新文件 `ui/nav/Routes.kt`、`ui/nav/GoRPNavHost.kt`。
- `ui/gallery/GalleryScreen.kt`、`ui/gallery/GalleryViewModel.kt`、`ui/gallery/GalleryUi.kt`：改为独立目的地，接收路由参数。
- 依赖 build.gradle 新增 navigation-compose 和 material3-adaptive（只在本包改 `app/build.gradle.kts`）。

**第 2 包：对话页重写**
- `ui/chat/ChatScreen.kt` 拆成 `ChatScreen.kt`（骨架）、`ChatTopBar.kt`、`MessageList.kt`、`Composer.kt`、`ChatOverlays.kt`（集中管理弹窗状态与 Saver）。
- `ui/chat/ChatViewModel.kt`：去掉手动 key（依赖第 1 包的返回栈作用域）；插件效果只在可见时处理；新增分支树、编辑草稿、头部行数的状态（A2、A3、A6、B1-B4、B8、B14-B16、B21、B23、B24、B27、C4、C7）。
- `ui/chat/MessageItem` 所在部分（原 `ChatScreen.kt:870` 之后）、`ui/chat/CheckPanel.kt`、`ui/chat/PluginSheet.kt`、`ui/chat/ChatGallerySheet.kt`、`ui/chat/IllustrationDetail.kt`（B17）。
- `ui/chat/CardFrame.kt`、`ui/chat/ScriptOverlay.kt`：WebView 复用池（B9）。

**第 3 包：状态与排查类面板**
- `ui/chat/StatePanel.kt`：改订阅轻量流，删除确认改 `Confirm`（A5、B17）。
- `ui/chat/StorySheets.kt`、`ui/chat/PromptInspector.kt`、`ui/chat/ChatSearchSheet.kt`、`ui/chat/RoundStats.kt`、`ui/chat/PlanSections.kt`：补 key，删除确认和反馈统一（B17、B18、B22）。
- 引擎侧新增 `observeLatestVariables`：放在本包，只改 `chat/ChatEngine.kt` 里对应的新方法，不动已有方法。

**第 4 包：卡库与世界书**
- `ui/cards/CardLibraryScreen.kt` 拆成 `CardGrid.kt`、`RecentList.kt`、`BenchList.kt`、`BookList.kt`、`CardDetail.kt`；抽屉删除，首页分栏交给第 1 包的导航（B5-B7、B13 的页面部分、B17、B22、B25、C1-C3）。
- `ui/cards/CardLibraryViewModel.kt`：封面存在标记、用户名订阅。
- `ui/cards/ChatBookSheet.kt`、`ui/cards/OpeningPreview.kt`、`ui/cards/OpeningPreviewSheet.kt`。

**第 5 包：设置面板与存储线程**
- `data/card/CardProfiles.kt`、`data/card/CardSetups.kt`：线程安全缓存、`StateFlow`、写入挂起化（A4）。
- `ui/settings/ServiceList.kt`：编辑草稿可保存（A7）。
- `ui/settings/CardSetupSheet.kt`、`ui/settings/WorkbenchSheet.kt`、`ui/settings/StepChanges.kt`：改订阅 Flow，去掉组合期读文件（A4、B4）。
- `ui/settings/PresetList.kt`、`ui/settings/SheetList.kt`、`ui/settings/WritingPanel.kt`、`ui/settings/PluginPanel.kt`、`ui/settings/GeneralPanel.kt`、`ui/settings/UserPanel.kt`、`ui/settings/SkillEditor.kt`、`ui/settings/ReadingSheet.kt`：反馈统一用 `LocalSnackbar`（B18）。

### 顺序与验收

1. 第 0 包合入后，1 到 5 包同时开工。第 2 包依赖第 1 包的路由签名，可以先按约定的 `chat/{id}?mid=` 写，合并时再对接。
2. 每包合入前在模拟器上走一遍：旋转屏幕（弹窗和草稿都还在）、宽屏（三栏）、从图库跳回某一楼（落点准确）、连续打开 5 个对话后回到卡库（内存不增长，可用 Android Studio Profiler 看 ViewModel 数量）。
3. 全部合入后统一检查：`grep -rn "AlertDialog(" ui/` 只剩 `Kit.kt`；`grep -rn "Toast.makeText" ui/` 为零；`grep -rn "items(.*size)" ui/` 都带 key。
