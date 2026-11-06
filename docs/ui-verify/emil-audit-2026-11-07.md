# 动效与界面细节审计（emilkowalski/skills）

> 时间：2026-11-07 00:55–01:10
> 依据：https://github.com/emilkowalski/skills 的 `emil-design-eng`（决策框架 + 审查标准）、`improve-animations`（八类审计 + 优先级）、`break-ui`（最坏数据）。
> 范围：`app/src/main/java/dev/gorp/app/` 全部动效与按压反馈；不含业务流程改动。

## 0. 勘察（动效面）

- **栈**：Kotlin + Jetpack Compose（M3 基础件，无第三方动画库）。
- **动画住哪**：`ui/theme/Motion.kt` 是唯一的曲线 / token 文件（`EaseOutStrong` `EaseInOutStrong` `PopIn` `PopOut` `pressScale`）。曲线本来就是 token，时长散落在调用点（120/140/160/180/200/220/240）。
- **性格**：纸墨、书页、克制的深色——**不该弹**。所以全篇不接受 bounce，`spring` 只出现在「尺寸跟着内容变」的地方，且已换成 tween。
- **频次图**：底栏 / 顶栏 / 发送键 / 分段（一天几十到上百次）→ 只给按压反馈，不给进出场；面板、弹层、空态、抽屉（偶发）→ 正常时长；首次加载占位（罕见）→ 允许各自节奏。

## 1. 判定结果（按杠杆排序）

| # | 严重度 | 类别 | 位置 | 现状 | 改法 |
| --- | --- | --- | --- | --- | --- |
| 1 | HIGH | 物理性 | `ui/chat/ChatScreen.kt:574`、`:600` | 两个浮动钮用无参 `fadeIn() + scaleIn()`；`scaleIn` 默认 `initialScale = 0f`，等于「从无到有」地长出来 | 换成 `PopIn` / `PopOut`：从 0.95 加淡入 |
| 2 | HIGH | 缓动 | `ui/chat/ChatScreen.kt:585` | 「退出阅读」用无参 `fadeIn()/fadeOut()`，无参规格是弹簧，浮钮在阅读模式里有拖尾感 | 定长 180 / 120，强 ease-out |
| 3 | HIGH | 物理性 | `ui/chat/ChatScreen.kt:856` | 发送键（全 App 按得最多的钮）按下只有涟漪，没有形变 | `pressScale(0.94)`，跟着手指 |
| 4 | MEDIUM | 打断性 | `ui/settings/Kit.kt:230` | 行内分段的选中块直接换位，两个值之间来回点时像闪断 | 选中块 `animateColorAsState`，180ms |
| 5 | MEDIUM | 突兀变化 | `ui/settings/Kit.kt:972` | `Collapsible` 用 `if (open)` 直接插进布局，看草稿时正文被顶下去一截 | `FoldIn` / `FoldOut`：从顶部展开 + 淡入 |
| 6 | MEDIUM | 一致性 | 5 处 `AnimatedVisibility` | 展开/收起规格是手写的四段 `expand + shrink + fade`，其中一处 `fadeOut(tween(140))` 漏了 easing，与别处不同 | 全部收成 `FoldIn` / `FoldOut` 两个 token |
| 7 | MEDIUM | 反馈缺失 | `ui/chat/ChatScreen.kt:888` | 工具箱格子是纯涟漪，抬手才知道点没点上 | `pressScale` |
| 8 | LOW | 缓动 | `ui/chat/ChatScreen.kt:934` | 候选行动展开用 `animateContentSize()` 默认弹簧，尺寸变化带一点回弹 | tween 220 + 强 ease-in-out |
| 9 | LOW | 时长 | `ui/settings/SettingsScreen.kt:130` | 设置分页 220ms、横移 1/8 屏，切页时半屏都在动 | 180ms、1/10 屏 |
| 10 | LOW | 内聚 | `ui/theme/Motion.kt` | 时长是散落的字面量，改一处要改十处 | 收成 `Motion.Press/Small/Panel/Exit` 四档 |
| 11 | — | break-ui | `ui/settings/ServiceList.kt` | 默认模型收起时写「服务商 · 模型」，200dp 里被截成 `tokenrhythm · deepseek…`，恰好截掉唯一能认出是哪一版的模型名 | `Pick` 加 `compact`，收起只写模型名，菜单仍是全称 |
| 12 | — | break-ui | `data/card/CardProfiles.kt` | 用量到 99 万时格式化成 `1000.0k` | 加 `M` 档 |

## 2. Before / After

| Before | After | Why |
| --- | --- | --- |
| `fadeIn() + scaleIn()`（initialScale 默认 0） | `PopIn`（0.95 + 淡入，180ms，强 ease-out） | 现实里没有东西从「零」长出来；0.95 起步才像被推开 |
| `fadeIn()` / `fadeOut()` 无参 | `fadeIn(fade(Motion.Small))` / `fadeOut(fade(Motion.Exit))` | 无参规格是弹簧，浮钮这种小面积元素会拖出尾迹 |
| 发送键仅涟漪 | `.pressScale(sendPress, depth = 0.94f)` + 160ms 强 ease-out | 最常按的一颗钮必须立刻承认「听到了」；面积小，缩得比整行多一点 |
| 选中块 `background(if (on) surface else Transparent)` 直切 | `animateColorAsState(..., 180ms)` | 两个状态叠在同一处直切会闪；淡过去读成「墨迹挪了一格」 |
| `if (available && open) { Column(...) }` | `AnimatedVisibility(..., enter = FoldIn, exit = FoldOut)` | 内容突然插进来会把正文顶一下，用户会以为是新消息 |
| 五处手写 `expandVertically(tween(220)) + fadeIn(tween(220))` / `shrinkVertically(tween(160)) + fadeOut(tween(120))` | `FoldIn` / `FoldOut` | 手写五遍必然漂移（已有一处漏 easing）；token 之后改一次全改 |
| `animateContentSize()`（默认弹簧） | `animateContentSize(tween(220, EaseInOutStrong))` | 尺寸动画带回弹像在弹床上放开；屏上形变要 ease-in-out |
| 分页 220ms + `it / 8` 横移 | 180ms + `it / 10` | 设置是几十次/天的动作，半屏位移会让每次切换都觉得慢 |
| `220` `180` `140` `120` 散落各处 | `Motion.Panel/Small/Exit` | 同一个产品里出现五个「差不多」的时长，调一次动画要改十个文件 |
| `tokenrhythm · deepseek-v4.1-flash-1017`（截断成 `tokenrhythm · deepseek…`） | 收起显示 `deepseek-v4.1-flash-1017`，菜单仍是全称 | 服务商是这一行里最不缺的信息，被截掉的却是唯一能区分版本的那半截 |
| `n >= 1000 → "%.1fk"` | 增加 `n >= 1_000_000 → "%.1fM"` | 到 99 万会写成 `1000.0k`，多一位还读不出量级 |

## 3. 看过但不改的

- **列表行的涟漪没换成缩放**：`GroupRow` / 抽屉 / 底栏保留 Material 涟漪。整行缩放在发丝线分隔的列表里会带着线一起抖，而且在 Android 上「行 = 涟漪、图 = 缩放」是用户已有的习惯。只把「整块内容（卡片、图、浮钮、发送键）」换成缩放。
- **底栏与横向 tab 的选中态不动**：一个是几十次/天的动作，一个靠位移表达前后关系；加动画只会让切换变慢。
- **不加列表整批 stagger**：`LazyVerticalGrid` 会回收，进入动画会在滚动时重放，属于「加了对用户更差」。
- **不引入全局弹簧参数**：App 里没有可拖拽、可中途打断的手势动画，弹簧没有用武之地；加了只是多一套参数要维护。
- **`ModalBottomSheet` / `DropdownMenu` 用 M3 自带时长**：系统件，改它等于和平台习惯打架。
- **上一轮遗留的 C9（封面宽高比占位）、C11（冷启动 3 秒）**仍在，属性能项，这一轮不动。

## 4. 无动画（辅助功能）核对

`adb shell settings put global animator_duration_scale 0`（连同两个 window/transition 开关）后：
- 全部 `AnimatedVisibility` 立刻到位，没有半透明残留；
- 分段选中块直接落到目标色，控件没有消失；
- 页面无缺行、无空白块。截图 `motion/m8-nomotion.png`、`motion/m9-nomotion-dark.png`，核对完已把三个开关恢复成 1（`m10-restored.png`）。

Compose 的动画由 `MotionDurationScale`（读系统「动画时长」缩放）驱动，把系统动画关掉时 `tween` 的时长会被压到 0——本 App 的所有动效都走 `tween`，所以这一项不用自己写 `reduce motion` 分支。

## 5. 验证

- `:app:compileDebugKotlin`、`:app:testDebugUnitTest`、`:app:assembleDebug` 全绿（EXIT=0）。
- 实机：`motion/m2-general.png`（浅色通用页）、`m4-general.png`（默认对话显示完整模型名）、`m6-chat.png`（对话页）、`m7-toolbox.png`（工具箱单屏）、`m8`–`m10`（无动画 / 恢复）。
- 动效本身无法用截图判断，录了一段 6s 的操作片段：`motion/segments-switch.mp4`（外观三段来回切换）。
  观感项留给肉眼：慢放看选中块是不是「淡过去」而不是「跳过去」，按压发送键时手指下的形变是不是跟手。
