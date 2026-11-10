# GoRP 前端逻辑审计

范围：`app/src/main/java/dev/gorp/app/ui/` 全部屏幕与 ViewModel，加上 `MainActivity.kt` 和界面直接调用的两个存储类。只读代码，没有运行。

- 初版：基于 `4eb6426`。
- 本次重核：基于 `origin/integrate/20261105` 的 `19b2ec8`（含 engine-recheck），比初版多 49 个提交。插图设置（`settings/ImageList.kt`、`chat/MaskCanvas.kt`）已经重做，这次纳入审计。

分级：**A** 必须修（会丢数据、出错或泄漏）；**B** 应修（逻辑别扭、体验不一致、明显浪费）；**C** 可选。

状态：**已修（提交号）**；**部分**（描述已按新代码更新）；**未修**；**新增**（初版没有，本次在新代码里发现）。

下文「文件:行」都按 `19b2ec8` 写。

## 总评

重核结果：初版 41 条里，1 条已修，6 条部分修好，34 条未修；另外新增 6 条。

这 49 个提交主要在做走查修复：触控热区补到 48dp、全屏页让开系统栏、世界书只留一个入口、删卡连带清档案、错误文案统一。底层的三个问题都没有动：

1. **没有真正的导航层。** `MainActivity` 仍用字符串栈手搓路由，对话的 ViewModel 仍挂在 Activity 上，离开对话不会清理（A1、A2）。
2. **超大单文件继续变大。** `ChatScreen.kt` 从 1272 行涨到 1309 行，又多了一个弹窗状态（验收）和一个菜单项。
3. **主线程读写文件。** 新的插图设置在主线程逐个改写所有卡的设置文件。存储里只有新加的 `renameImageStyle` 加了 `@Synchronized`，`get`/`put` 没加，这把锁起不到保护作用（A4）。

组件层有进步：`Kit.kt`、`theme/` 新增了 `MinTouchTarget`、`IconAction`、全屏页的系统栏内边距，`Blank` 支持第二个动作按钮。不过「放弃未保存的改动」这类新交互，又在两处各写了一套（N2）。

## A：必须修

| # | 状态 | 文件:行 | 问题 | 后果 | 改法 |
|---|---|---|---|---|---|
| A1 | 未修 | `chat/ChatScreen.kt:179` | `viewModel(key = "chat:$chatId")` 没有导航层，ViewModelStoreOwner 是 Activity。打开过的每个对话，ViewModel 都活到 Activity 销毁，`onCleared` 不执行。 | 内存随打开的对话数增长；每个 VM 在 `init` 里启动的 6 个收集协程（`ChatViewModel.kt:242-306`）一直在跑，Room/Flow 订阅永不停止。 | 引入 navigation-compose，ChatScreen 成为目的地，`viewModel()` 绑定返回栈条目。临时办法：外包一层自建 `ViewModelStoreOwner`，退出时 `clear()`。 |
| A2 | 未修 | `chat/ChatViewModel.kt:290` | 插件效果流按 `notice.chatId == null`（全局）放行，所有活着的对话 VM 都在收（因为 A1）。 | 一条全局的 `Input`/`Send` 效果会写进多个对话的输入框、在多个对话各发一次；`Toast` 弹多次。 | 修 A1 后自然只剩一个 VM。在此之前，全局效果只交给可见的对话处理。 |
| A3 | 未修 | `chat/ChatScreen.kt:250` 对比 `:567` | 「头部占几行」算了两遍：250 行（`scrollToMessage`）判断回合用量行时没带 `atLatest`，567 行和实际显示条件（`:497`）都带。 | 跳到旧楼层后，如果有用量记录，搜索、图库、导轨跳转都落到相邻楼。 | 提成一个 `derivedStateOf`，三处共用，条件以 `:497` 为准。 |
| A4 | 部分（变重） | `data/card/CardProfiles.kt`、`data/card/CardSetups.kt`；调用方 `settings/ImageList.kt:142-143,182-183`、`cards/CardLibraryScreen.kt:506`、`settings/CardSetupSheet.kt:110-111`、`settings/WorkbenchSheet.kt:79,564`、`settings/PresetList.kt:83,101` | 缓存仍是普通 `mutableMapOf`，`get` 首次在调用线程读文件，`put` 同步写文件。新增的 `CardSetups.renameImageStyle` 加了 `@Synchronized`，但 `get`/`put` 没加，锁不住任何东西。插图预设改名、删除时，在主线程把每张卡的设置文件各读一遍，命中的再写一遍。 | 卡多时改一次预设名就卡顿；工作台在 IO 线程同时读写，可能 ConcurrentModificationException 或丢写。 | 存储改用 `ConcurrentHashMap` 加 `StateFlow<Map>`，写入改成挂起函数并放到 `Dispatchers.IO`；批量改名放进 VM 的协程里。界面里 `remember(revision) { store.get() }` 全部换成订阅。 |
| A5 | 未修 | `chat/StatePanel.kt:125` | 仍然用 `observeMessages(chatId)` 订阅整局全部楼层。摘要并进同一个面板后，⋮ 里打开「变量与表格」也走这条路。 | 几千楼的对话，宽屏右栏和 ⋮ 面板都把整局读进内存，每落一楼整表重算派生值。 | 引擎提供「最新变量快照」和轻量楼号索引，面板改订阅它们。 |
| A6 | 未修 | `chat/ChatScreen.kt:184-223` | 约 30 个弹窗和面板开关、编辑草稿全用 `remember`，新增的 `auditing` 也一样。Manifest 没有 `configChanges`。 | 旋转、改字号、切深色后，弹窗关闭，正在写的编辑内容丢失。 | 弹窗状态收进 `ChatOverlay` 密封类，用 `rememberSaveable` 加 Saver（存 id）；编辑草稿放进 VM。 |
| A7 | 未修 | `settings/ServiceList.kt:213-230` | 模型编辑弹窗有 18 个 `remember` 状态，绘图参数挪到插图设置后少了一个。没有未保存确认（见 N2）。 | 旋转、回收、点到弹窗外面，填了一半的连接配置全部丢失。 | 编辑草稿收成数据类，用 `rememberSaveable` 保存，并接入统一的未保存确认。 |

## B：应修

### 状态与协程

| # | 状态 | 文件:行 | 问题 | 改法 |
|---|---|---|---|---|
| B1 | 未修 | `chat/ChatScreen.kt:476` | 流式正文用 `produceState` 每 70ms 轮询，`generation` 不为空就一直转，出错停住也不停。 | `snapshotFlow { … }.sample(70)`。 |
| B2 | 未修 | `chat/ChatScreen.kt:827` | `Composer` 在组合期给 `field` 赋值。 | `LaunchedEffect(text)` 同步，或者把输入框状态整个放进 VM。 |
| B3 | 未修 | `chat/ChatScreen.kt:669` | `?: run { stats = false }` 在组合期写状态。 | 打开前判空。 |
| B4 | 部分 | `chat/ChatScreen.kt:280-281`、`:312-315` | 设置总表在一个模型都没配时已改显示「未配置」（35ce26f），但对话页的 `modelReady`、`scripted`、`webOn` 仍靠手动列 key 读非 State 的存储。 | 存储暴露 `StateFlow`，派生值放进 VM。 |
| B5 | 已修（8d23b4d） | `cards/CardLibraryScreen.kt` | 用户名改为订阅（卡片详情和最近对话两处）。 | — |
| B6 | 未修 | `cards/CardLibraryScreen.kt:200` | 工作台面板开关 `bench` 用 `remember`，同屏其他状态用的是 `rememberSaveable`。 | 改成 `rememberSaveable`。 |
| B7 | 未修 | `cards/CardLibraryScreen.kt:487`、`chat/ChatScreen.kt:1229` | 组合期调用 `File.exists()`：最近对话的每一行判断封面，正文的每张插图判断文件。 | 是否存在的标记在 VM 里算好，或交给 Coil 的 fallback。 |
| B8 | 未修 | `chat/ChatScreen.kt:186,225,388` | 同一屏两个 `rememberCoroutineScope`；分支树从界面协程直接调挂起函数。 | 分支树做成 VM 状态。 |
| B9 | 未修 | `chat/CardFrame.kt:85` | 楼层 WebView 滚出屏幕就 `destroy()`，滚回来重新加载。 | 按楼 id 做小的 LRU 复用池。 |

### 导航

| # | 状态 | 文件:行 | 问题 | 改法 |
|---|---|---|---|---|
| B10 | 未修 | `MainActivity.kt:60-119` | 手写字符串路由栈；设置页用吞事件的 Box 盖在对话上；宽窄两套布局各写一遍 ChatScreen 调用。 | navigation-compose；宽屏用 `ListDetailPaneScaffold`。 |
| B11 | 未修 | `settings/SettingsScreen.kt:95,143-144`、`cards/CardLibraryScreen.kt:354,356` | 设置分页仍按下标 0-8 硬编码，抽屉另存一份常量，7 号靠 `else` 落到「通用」。 | `enum class SettingsPage`。 |
| B12 | 未修 | `settings/SettingsScreen.kt:143,162` | 图库仍是设置的第 9 个分页。 | 改成独立目的地。 |
| B13 | 部分 | `cards/CardLibraryScreen.kt` | 世界书页去掉了重复的「导入世界书」行，「角色卡世界书」并进对话选择，现在只剩一个入口（afd4783 前后）。首页四个分栏仍是内部状态；抽屉和设置总表仍是两套入口；宽屏下整个卡库仍塞在 320dp 侧栏里。 | 首页分栏做成顶层目的地，宽屏用 NavigationRail；去掉抽屉。 |
| B14 | 未修 | `chat/ChatScreen.kt:335-336,355,373` | 「插件」在顶栏和工具箱各有一个入口，「剧本」在工具箱和 ⋮ 菜单各有一个入口。 | 插件只留顶栏，剧本只留菜单。 |
| B15 | 部分 | `chat/ChatScreen.kt:362-389` | 「摘要」并进了「变量与表格」（2ca7691），但又加了「验收」，菜单仍是 15 项。 | 收成「看」「读」两段，其余放进「更多…」弹层。 |
| B16 | 未修 | `chat/ChatScreen.kt:863` | 检定按钮仍不看骰子插件开没开。 | 按插件开关决定是否显示。 |

### 交互写法不一致

| # | 状态 | 位置 | 问题 | 改法 |
|---|---|---|---|---|
| B17 | 部分 | 手写确认框：`ChatScreen.kt:762,789`，`CardLibraryScreen.kt:651,913,1006`，`IllustrationDetail.kt:215,224`，`PromptInspector.kt:330`，`CardSetupSheet.kt:411` | 摘要改为不可删除后，`StatePanel` 的删除确认去掉了（2ca7691）；但 `CardSetupSheet` 新增了一个手写的「放弃修改？」。`Kit.Confirm` 仍只在设置类文件里用。 | 全部改用 `Confirm`。 |
| B18 | 未修（变多） | 用 `Toast` 的文件从 11 个增加到 13 个，新增 `MaskCanvas.kt` 和 `ImageList.kt`；`ChatViewModel.kt` 里还多了一处（选项检定查不到属性时）。`Snackbar` 仍只在卡库用。 | 同一类提示两种表现。 | `LocalSnackbar`，VM 通过 `SharedFlow<UiMessage>` 发提示。 |
| B19 | 部分 | `ChatScreen.kt:435`、`StatePanel.kt`（「还没有记录表」）、`theme/Chrome.kt` 的 `Blank`、`theme/ContentPage.kt` 的 `EmptyState` | `Blank` 增加了第二动作，卡库的空状态都已经用上；对话页和状态面板仍是手写的文字。 | 都用 `Blank`，删掉 `EmptyState`。 |
| B20 | 未修 | 弹层选型 | 长文本编辑（编辑这一楼、重写要求、改提示词重画）仍放在 `AlertDialog` 里。 | 定选型规则；长文本改用 `ContentPage`。 |
| B21 | 未修 | `chat/ChatScreen.kt:547,751,778` | 「按记录找楼 id」的代码复制了三遍。 | 提成一个函数。 |

### 性能

| # | 状态 | 文件:行 | 问题 | 改法 |
|---|---|---|---|---|
| B22 | 未修 | `CardLibraryScreen.kt:277,795`、`ChatScreen.kt:920`、`PromptInspector.kt:199`、`StorySheets.kt:446`、`theme/Chrome.kt:203` | 列表没有 key。 | 补上稳定 key。 |
| B23 | 未修 | `chat/ChatScreen.kt:177-796` | 600 多行的单个组合函数读 20 多个 State，敲一个字就整层重组。 | 拆成 `ChatTopBar`、`MessageList`、`Composer`、`ChatOverlays`。 |
| B24 | 未修 | `chat/ChatScreen.kt:333-337` | `tools` 每次重组新建，`Composer` 没法跳过重组。 | 用 `remember` 包住，或者改成发事件。 |

### 风格

| # | 状态 | 位置 | 问题 | 改法 |
|---|---|---|---|---|
| B25 | 未修 | `cards/CardLibraryScreen.kt:383` | 抽屉有分组小标题「内容」「系统」。 | 去掉抽屉，或者去掉小标题。 |
| B26 | 未修 | `settings/SettingsScreen.kt:162` | 「图库」的右侧值写的是说明文字「全部对话的插图」。 | 图库移出设置；保留的话显示张数。 |
| B27 | 未修 | `chat/ChatScreen.kt:694-700` | 编辑弹窗的单选下面再加一行解释性灰字。 | 删掉这行，把意思写进单选标签。 |

## 新增

| # | 级别 | 文件:行 | 问题 | 后果 | 改法 |
|---|---|---|---|---|---|
| N1 | B | `settings/ImageList.kt:255-261` | 绘画预设同时有两种保存方式：`LaunchedEffect(style, draft)` 只要草稿一变就 `saveStyle` 写盘；另外还有一颗「保存」按钮，按下后弹「已保存」。 | 输入框每敲一个字就在主线程写一次文件；用户看到「保存」按钮会以为不点就不生效，其实早已经存了，取消也撤不回。 | 二选一：要么自动保存（去掉按钮，加防抖，写盘挪到 IO 线程），要么显式保存（草稿留在内存里，关闭前接入未保存确认）。建议自动保存，和其他设置页「改动立即生效」保持一致。 |
| N2 | B | `settings/CardSetupSheet.kt:391-414`、`cards/ChatBookSheet.kt:473-588` | 「表单丢稿先问」只做了两处，两处的实现和文案还不一样：一处是手写的 `AlertDialog`「放弃修改？」，另一处是 `Confirm`「放弃未保存的改动？」。模型编辑、技能编辑、绘画预设命名和种子、对话页的编辑这一楼、重写要求、重填记录表、改提示词重画，点到弹窗外面都直接丢稿。 | 同一种保护有的地方有、有的地方没有，用户没法形成预期。 | 在 `Kit.kt` 提供一个带 `dirty` 参数的编辑壳（BottomSheet 版和 ContentPage 版各一个），统一拦截返回键、下滑和点外面，统一文案；所有可编辑表单都改用它。 |
| N3 | B | `chat/MaskCanvas.kt:69-73` | 局部重绘的笔画、笔刷、强度都用 `remember`。 | 涂到一半旋转屏幕，蒙版全部丢失。 | 笔画存成可序列化的点列表，用 `rememberSaveable` 保存；或者进入涂抹时锁定屏幕方向。 |
| N4 | B | `settings/SheetList.kt:76` | `remember(name) { store.get(name) }` 没带版本号。 | 编辑表格模板后返回列表，副标题里的子表名仍是旧的。 | 订阅存储的版本号，或者改成订阅 Flow（并入 A4 一起改）。 |
| N5 | C | `theme/ContentPage.kt:150-180` | `hostBars()` 在组合期命令式读取宿主窗口的 insets，又用了不推荐的 `composed {}`。 | insets 变化（旋转、折叠屏展开）时不会触发重组，可能用到旧值。 | 在 Activity 层把 insets 放进 CompositionLocal，或者改写成 `Modifier.Node`。 |
| N6 | C | `settings/ImageList.kt:106,118` | 导入、导出失败的提示直接拼接 `it.message`，没有像其他地方那样改用 `Failures.of`。 | 错误文案又回到了英文异常原文。 | 改用 `Failures.of`。 |

## C：可选

| # | 状态 | 位置 | 问题 |
|---|---|---|---|
| C1 | 未修 | `cards/CardLibraryScreen.kt:197` | `expanded` 算了没用。 |
| C2 | 未修 | `cards/CardLibraryScreen.kt:339` | `SearchPill` 只是转调 `SearchBox`。 |
| C3 | 未修 | `cards/CardLibraryScreen.kt:343` | 过时的注释挂在分栏常量上面。 |
| C4 | 未修 | `chat/ChatScreen.kt:798` | 孤立注释「输入框下面的胶囊开关」，下面没有对应代码。 |
| C5 | 未修 | `MainActivity.kt:45-49` | `DisposableEffect` 里的 `onDispose` 是空的，应改用 `SideEffect`。 |
| C6 | 未修 | 全局 | 全限定名和 import 混用。 |
| C7 | 未修 | `chat/ChatScreen.kt` 的三个浮动按钮 | 配色和阴影参数重复写了三遍。 |

## 大修方案

### 判断

- **重写**：`MainActivity` 的路由（A1、B10-B13）；`ChatScreen.kt`（A3、A6、B1-B3、B14-B16、B20-B24，按职责拆文件）；`CardLibraryScreen.kt`（按分栏拆文件，导航上移）。
- **局部修**：`ChatViewModel`（A2、B8）、`StatePanel`（A5）、各设置面板（A7、N1、N2、N4）、存储层（A4）、`CardFrame`（B9）、`MaskCanvas`（N3）。
- **不动**：`theme/Motion.kt`、`RichText.kt`、`TurnRail.kt`、`ChatPaging.kt`；以及新加的 `MinTouchTarget`、`IconAction`、全屏页的系统栏内边距，只按 N5 调整实现。

### 分包

先做第 0 包；之后 1 到 5 包可以同时进行，彼此不改同一个文件。存储层的新签名（`StateFlow` 版 `get`、挂起版 `put`）在第 0 包落地时先约定好。

**第 0 包：共享组件与反馈（先做）**
- `ui/settings/Kit.kt`：`Confirm` 增加副标题参数；带 `dirty` 参数的编辑壳 `EditSheet`（N2）；`FloatingPill`（C7）；在文件顶部写明弹层选型规则（B20）。
- `ui/theme/Chrome.kt`：`Blank` 作为唯一空状态；补 key（B19、B22）。
- `ui/theme/ContentPage.kt`：删除 `EmptyState`；提供 `EditPage`（带 `dirty` 参数）；`hostBars` 改成 CompositionLocal 或 `Modifier.Node`（N5）。
- `ui/theme/Theme.kt`：`LocalSnackbar` 和 `UiMessage`（B18）。
- `ui/settings/BottomSheet.kt`、`ui/settings/SheetCap.kt`：只核对高度规则。

**第 1 包：导航骨架**
- `MainActivity.kt`：navigation-compose，宽屏三栏（A1、B10、B13）。
- `ui/settings/SettingsScreen.kt`：`SettingsPage` 枚举，去掉图库分页（B11、B12、B26）。
- 新增 `ui/nav/Routes.kt`、`ui/nav/GoRPNavHost.kt`。
- `ui/gallery/GalleryScreen.kt`、`ui/gallery/GalleryViewModel.kt`、`ui/gallery/GalleryUi.kt`：改成独立目的地。
- `app/build.gradle.kts`：新增 navigation-compose 和 material3-adaptive 依赖。

**第 2 包：对话页重写**
- `ui/chat/ChatScreen.kt` 拆成 `ChatScreen.kt`、`ChatTopBar.kt`、`MessageList.kt`、`Composer.kt`、`ChatOverlays.kt`（A3、A6、B1-B3、B7 中插图那半、B14-B16、B20、B21、B23、B24、B27、C4）。
- `ui/chat/ChatViewModel.kt`：去掉手动 key；插件效果只在对话可见时处理；分支树、编辑草稿、头部行数改成 VM 状态（A2、B4、B8）。
- `ui/chat/CheckPanel.kt`、`ui/chat/PluginSheet.kt`、`ui/chat/ChatGallerySheet.kt`。
- `ui/chat/CardFrame.kt`、`ui/chat/ScriptOverlay.kt`：WebView 复用池（B9）。

**第 3 包：状态与排查类面板**
- `ui/chat/StatePanel.kt`：改订阅轻量流（A5、B19）。
- `ui/chat/StorySheets.kt`、`ui/chat/PromptInspector.kt`、`ui/chat/ChatSearchSheet.kt`、`ui/chat/RoundStats.kt`、`ui/chat/PlanSections.kt`：补 key，确认框和提示统一（B17、B18、B22）。
- `chat/ChatEngine.kt`：只新增「最新变量快照」等方法，不动已有方法。

**第 4 包：卡库与世界书**
- `ui/cards/CardLibraryScreen.kt` 拆成 `CardGrid.kt`、`RecentList.kt`、`BenchList.kt`、`BookList.kt`、`CardDetail.kt`；删除抽屉（B6、B7 中封面那半、B13 页面部分、B17、B22、B25、C1-C3）。
- `ui/cards/CardLibraryViewModel.kt`：封面存在标记。
- `ui/cards/ChatBookSheet.kt`：未保存确认改用第 0 包的编辑壳（N2）。
- `ui/cards/OpeningPreview.kt`、`ui/cards/OpeningPreviewSheet.kt`。

**第 5 包：设置面板、插图设置与存储线程**
- `data/card/CardProfiles.kt`、`data/card/CardSetups.kt`：线程安全缓存、`StateFlow`、挂起写入；`renameImageStyle` 挪到 IO 线程并去掉无效的 `@Synchronized`（A4）。
- `ui/settings/ImageList.kt`：二选一保存方式；改名、删除放进协程；失败文案统一（A4 调用方、N1、N6）。
- `ui/chat/MaskCanvas.kt`、`ui/chat/IllustrationDetail.kt`：蒙版状态可保存；确认框统一（N3、B17）。
- `ui/settings/ServiceList.kt`：编辑草稿可保存，接入编辑壳（A7、N2）。
- `ui/settings/CardSetupSheet.kt`、`ui/settings/WorkbenchSheet.kt`、`ui/settings/StepChanges.kt`：改订阅 Flow；手写的「放弃修改？」改用编辑壳（A4、B17、N2）。
- `ui/settings/SheetList.kt`、`ui/settings/PresetList.kt`：订阅版本号（N4、A4）。
- `ui/settings/WritingPanel.kt`、`ui/settings/PluginPanel.kt`、`ui/settings/GeneralPanel.kt`、`ui/settings/UserPanel.kt`、`ui/settings/SkillEditor.kt`、`ui/settings/ReadingSheet.kt`：提示统一用 `LocalSnackbar`；技能编辑接入编辑壳（B18、N2）。

### 顺序与验收

1. 第 0 包合入后，1 到 5 包同时开工。第 2 包按约定的路由 `chat/{id}?mid=` 先写，合并时再与第 1 包对接。
2. 每包合入前在模拟器上走一遍：
   - 旋转屏幕：弹窗、草稿、重绘蒙版都还在；
   - 宽屏：三栏显示正常；
   - 从图库跳回某一楼：落点准确；
   - 连续打开 5 个对话后回到卡库：ViewModel 数量不增长；
   - 任一表单写了一半点到外面：先弹出确认。
3. 全部合入后统一检查：
   - `grep -rn "AlertDialog(" ui/` 只剩 `Kit.kt`；
   - `grep -rn "Toast.makeText" ui/ chat/` 为零；
   - `grep -rnE "items\((.*\.size|[a-z]+)\) \{" ui/` 都带 key。
