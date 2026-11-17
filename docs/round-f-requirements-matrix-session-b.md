# 会话 B 需求核对矩阵（round-f）

- 审计对象：`C:\Users\Laptop\GoRP-optimize`（桌面 Rust/Tauri 移植仓，只读审计）。
- 需求来源：`.verify/sessionB/user-messages.md`（133 条 user/message，132 条非系统消息）；清洗脚本 `.verify/sessionB/clean_messages.py`，清洗后文本 `.verify/sessionB/cleaned.md`。
- Kotlin 只读基线：`C:\Users\Laptop\GoRP\app\src\main\java\dev\gorp\app\...`。
- 审计时间：2026-11-17（UTC+8）。
- 判定口径：FULL = 端到端可被代码/命令/测试证明；PARTIAL = 有入口或有后端但未接通，或仅部分落地；MISSING = 文案/占位/TODO/未找到；UNVERIFIED = 需真实外部服务、真机 GUI 或安装包才能证明，已写明缺什么证据。
- 本次只读取证命令结果：
  - `npx tsc --noEmit`（desktop/）：退出 0。
  - `npx vitest run`（desktop/）：7 文件 48 例全部通过。
  - `cargo test -p gorp-core`：133 passed / 0 failed。
  - `cargo test --workspace`：本机未能跑通——`gorp-desktop` 构建脚本 `tauri-winres` 报 `NotAttempted("windres")`（GNU 目标缺 windres，环境工具链问题，非代码测试失败）；桌面 crate 的 Rust 单测本轮未在本机执行，CI `windows-latest` 结果未核对。
  - 未跑 release/tauri 打包，未做 git 操作，未动 `%APPDATA%` 与 `.verify/adopted/*`。

## 一、计数汇总

| 判定 | 条数 | 编号 |
|---|---:|---|
| FULL | 9 | B2, B8, B10, B12, B13, B16, B19, B22, B23 |
| PARTIAL | 13 | B1, B5, B6, B9, B11, B14, B15, B17, B18, B20, B21, B24, B25 |
| MISSING | 0 | — |
| UNVERIFIED | 3 | B3, B4, B7 |
| 合计 | 25 | — |

> 说明：B8/B10/B12/B13/B23 的编排与样式在代码和单测层面可证，判 FULL；其“真实模型/真实窗口下跑通”的运行时证据列入第三节 UNVERIFIED 清单，不重复占判定条数。

## 二、完整矩阵

| ID | 轮次 | 要求原文摘要（保留关键约束词） | 判定 | 桌面端证据（文件:行号 / 命令+输出 / 未找到） | Kotlin 参照 |
|---|---|---|---|---|---|
| B1 | U15 | 编译/测试主要在 GitHub CI 上跑，少在本地编译 | PARTIAL | CI 流水线存在：`.github/workflows/desktop.yml:40-59`（tsc `:42`、vitest `:46`、build `:50`、fmt `:53`、`cargo test --workspace` `:56`、clippy `-D warnings` `:59`）、NSIS `:61-77`。但仓库内无分支保护/必过检查配置文件；“少本地编译”是工作习惯，代码不可证；CI 在 `windows-latest` 上是否真绿未核对 Actions 历史。 | — |
| B2 | U72 | 版本号合成 0.2.0（安装包名 `GoRP_0.2.0_x64-setup.exe`） | FULL | `desktop/package.json:4` `version 0.2.0`；`core/Cargo.toml:3` `0.2.0`；`desktop/src-tauri/Cargo.toml:3` `0.2.0`；`desktop/src-tauri/tauri.conf.json` `version 0.2.0`、`productName GoRP`。 | — |
| B3 | U70 | 目标做成可发布版本（1.0 方向，全量验收清单逐项过） | UNVERIFIED | 仓库内未找到 `docs/release-1.0.md` 或发布验收清单；`docs/desktop-parity-plan.md:110-117` 的 P6 全量检查（数据计数比对、UI 走查、安装包实测）尚无完成记录。缺：安装包端到端实测报告 + 发布清单逐项勾选证据。 | — |
| B4 | U108 | 备份后卸载、换测试签名再装（模拟器/安装包签名方案） | UNVERIFIED | 桌面仓无签名/卸载重装脚本或记录；`desktop/src-tauri/tauri.conf.json` 仅 `identifier dev.gorp.desktop`。缺：NSIS 安装包签名配置、卸载重装与签名验证的真机/安装包证据。 | — |
| B5 | U6, U34, U50, U65, U82 | 合并前重测/复查；等修复一起合，不要带未修问题合入 | PARTIAL | CI 含测试/lint/打包步骤（见 B1），可作合并门禁的执行面；但仓库内无分支保护、必需检查、PR 模板等门禁配置；“合并后复测”的实际执行记录未找到。 | — |
| B6 | U9 | 构思阶段和正文阶段查本地资料都限制到 20 次（本地查资料各 20） | PARTIAL | 预算三层计数齐备：`core/src/toolbudget.rs:13` MAX_CALLS 24、`:15` BOOK_CALLS 64、`:17` SAFETY_CALLS 64、`:19` LOCAL_CALLS 20、`:21` STAGE_LOCAL_CALLS 8；`:91` `write()` 本地 20、`:97` `plan()` 本地 20、`:102` `stage()` 本地 8。正文已接：`desktop/src-tauri/src/commands.rs:1296` 构造 `ToolBudget::write()`，`:1297` 传入 `agent::run`。构思未接：`commands.rs:1123` 走 `extras::plan_turn_inner`（定义 `extras.rs:370`）单轮流式，不传预算；评审 `commands.rs:1580 auto_review`、结算填表 `commands.rs:993 run_due_fill`（调用点 `:1472`）同为单轮辅助调用。另：原生工具表（`agent.rs:34-39` ToolKind）只有 WebSearch/FetchUrl/RollDice/Plugin，无本地/查书工具变体，本地 20 额度在正文循环里暂无对应工具可消耗。 | Kotlin `Agent.kt:165` BOOK_CALLS=64、`:167` SAFETY_CALLS=64、`:169` LOCAL_CALLS=20；`ChatEngine.kt:910` 正文 `WRITE_LOCAL_CALLS`、`:1017` 构思 `PLAN_LOCAL_CALLS`、`:1879-1880` 均 20、`:1882` 辅助阶段 8。 |
| B7 | U10 | 联网搜索作为内置插件，默认关；在设置里插件开启后，才在对话框附近显示 | UNVERIFIED | 结构链路已通：播种默认关 `plugin.rs:224` `enabled: false`（`seed_web_search` `:207-224`）；启用判定 `plugin.rs:249 builtin_plugin_enabled`；工具门控 `commands.rs:663`；运行时配置读取 `webtools.rs:34-73 WebSearchRuntime::load`（`:61`）；设置页配置 `SettingsCenter.tsx:737-803`（endpoint/Key/maxResults/region/timeoutSecs/测试连接），插件行开关 `:716-725`；对话区条件入口 `ChatView.tsx:192/:213` 拉配置、`:329` `web-search-chip` 仅启用时渲染；前端测试 `webSearch.test.ts` 4 例通过。缺：配置真实 endpoint/Key 后 `web_search` 实际返回结果、`fetch_url` 读回正文的外部服务实测证据。 | Kotlin `WebPlugin.kt`（内置联网插件，hosts 白名单）。 |
| B8 | U11 | 验收和回修合并；开场白放在验收前面 | FULL | 步骤序 `workbench.rs:34-43`：inventory → read_analyze → sheets_guide → book → regex_opening（开场白在第 5 步）→ review_fix（验收+回修合并，第 6 步）→ save；`review_fix` 单步内验收不过再回修。前端步骤条 `Workbench.tsx` 同序。单测 `desktop/src/workbench.test.ts` 8 例通过。运行时真卡跑通见第三节。 | Kotlin `Workbench.kt:255-265` Step：REGEX（正则与开场白）→ VERIFY（验收含回修）；`:53` 步骤注释同序。 |
| B9 | U12 | 检查初始化步骤可优化点；之前几乎每次报错，要提高一次成功率 | PARTIAL | 可靠性措施在：`workbench.rs:20` `STEP_MAX_ATTEMPTS=2`；`:1198-1245` 单步最多尝试 2 次（`:1216 for attempt`）、失败降级保留旧值并记录原因（`:1309` 降级文案），不崩整轮；前置校验 `evaluate_fixed` `:531`。缺：真实卡片上各步骤一次过/回修/降级的成功率统计与截图证据。 | Kotlin `Workbench.kt:609` FIX_ROUNDS=2；`:189` fixStopped 止损。 |
| B10 | U13 | 移除模型自加的“给开场白补剧情”这条超范围要求；减少步数、保证成功率 | FULL | 超范围拒绝表 `workbench.rs:666` `OUT_OF_SCOPE_OPENING_STORY = ["初遇剧情","新增剧情","改写剧情","开场白剧情"]`，拒绝判定 `:698`；另拒预设/变量/出图类 `:665/:667/:668`。固定 6 条验收 `:489-527`，模型追加上限 8 条 `:22 MAX_APPENDED_ACCEPT`、超限拒绝 `:748-751`。步骤压到 7 步（见 B8）。运行时模型是否真不再自加该条，需真卡生成验证（第三节）。 | Kotlin `Workbench.kt` 验收项越界丢弃语义（`:169` 注释）。 |
| B11 | U27, U28, U81 | 插图区分 novelai / comfy(SD) / ChatGPT(自然语言) 等不同后端；参照 st-chatu8；后端选择器置顶；按工具调整下面设置；去掉生视频；其余尽量都要有 | PARTIAL | 三族后端：`core/src/imagegen.rs:18` `enum ImageFamily`、`:49 family_of`；三族请求体（NAI `:370 nai_body`、SD WebUI `:133 sd_body`、自然语言 `:158 natural_body`）；前端族与预设 `desktop/src/lib/imageFamily.ts:165 BUILTIN_IMAGE_PRESETS`，错配过滤与回退。选择器置顶：`SettingsCenter.tsx:461-540`，后端选择器 `:536` 在插图分区最上，族判定 `:464 imageFamilyOf`，参数按族切换 `:465 paramSetForFamily`。无生视频代码：全仓 `video/视频` 在 `.rs` 与前端 0 命中。缺口：参考图/image2img、LoRA、ADetailer、hires、标签库等未移植；仓库内无 st-chatu8 对照文档（`docs/desktop-parity-plan.md:62` 列 Illustrator/ImageClient/NovelAi/ImageOptions/ImageReferences/ImagePad 为缺口）；真实出图受端点/Key 阻塞。 | Kotlin `ImageClient.kt`、`NovelAi.kt`、`ImageOptions.kt`、`ImageReferences.kt`、`ImagePad.kt`。 |
| B12 | U29 | 初始化（及各面板）界面浮在半空，要贴边 | FULL | 遮罩贴边：`styles.css:166` `.drawer-backdrop` `justify-content: flex-end`、`right:0`；`:456` `.card-studio-backdrop` 右侧贴边；`:680` `.workbench-dialog` 右侧全高抽屉、圆角 `14px 0 0 14px`；`:457` `.card-studio` 右抽屉；`:731` story/dice 底部抽屉；`:782` review 右抽屉。改造记录 `docs/panel-dock-control-inventory.md:14-27`。真实窗口外观未截图（第三节）。 | — |
| B13 | U36 | 面板高度不用严格遵循 2/3，怎么顺眼怎么改（高度自适应） | FULL | 无 2/3 硬限：`styles.css` 无 `66vh/67vh/2/3` 字面量（inventory `:38` 已核）；各面板 `height:100%; max-height:calc(100vh - var(--topbar-height))`（`:457/:680/:782`），内容区内部滚动（`:167` 插图抽屉、`:700` 工作台主区）；story/dice 高度按内容自适应 `:731`。视觉顺眼度需真机窗口复核（第三节）。 | — |
| B14 | U53 | 逐页截图走查前端，确保所有控件选型最合适 | PARTIAL | 已有 36 张旧版 GUI 截图 `.verify/gui-test/shots/01-27*.png`；控件选型清单 `docs/panel-dock-control-inventory.md:66-85`（10 项，#1/#2/#4 已落地，#3 暂缓，#5-#10 待办）。缺：最新设计（族选择器、联网 chip、贴边抽屉、自绘图标）之后的逐页重截图；清单 P2/P3 项尚未逐项走查签认。 | — |
| B15 | U81 | 研究 st-chatu8；去掉生视频；其余功能最好都要有；当前版本前端逻辑要大修 | PARTIAL | 前端已重写：`desktop/src/components/` 14 个 tsx + 自绘 `icons.tsx`，`lib/` 新增 `imageFamily.ts`/`webSearch.ts`。视频功能无代码（同 B11）。缺口：st-chatu8 在仓库内无对照产物；参考图/LoRA/标签库/ADetailer/hires 等插图周边未移植；与 Kotlin 的完整功能对齐仍见 `docs/desktop-parity-plan.md:58-68` 缺口清单。 | Kotlin 全模块清单见 `desktop-parity-plan.md:62-68`。 |
| B16 | U116 | 让 agent 出 4 个贴合主题的 app 风格网页稿，用户挑一个再改造现版本；稿子要覆盖各种控件、选择器、抽屉 | FULL | 4 份风格稿在 Kotlin 参照仓：`C:\Users\Laptop\GoRP\docs\design-explore\A-moju.html`、`B-mujian.html`、`C-zhongduan.html`、`D-shouzha.html`（本仓未复制副本）。现版本按选中方向改造（见 B17）。 | — |
| B17 | U122 | 选手札（D 稿）风格改造现版本 | PARTIAL | 深色为暖褐台灯夜读：`styles.css:1-4` 背景 `#221d18`、正文宋体栈；强调陶土 `:15 --accent #c8764f`。缺口：浅色主题仍是中性白灰 `:609-617`（`--page #ffffff/--raised #f3f4f6`），未做纸张色；无纸纹、胶带、手写批注等手札元素（`desktop-parity-plan.md:30` 自述）；整体纸感未达 D 稿。 | — |
| B18 | U127-1 | 全站只 1 个强调色，只用于主操作按钮；其余文字/背景/边框偏暖色，不多高饱和色并存 | PARTIAL | 强调色单一定义 `styles.css:15 --accent #c8764f`；主操作 `.primary` `:93`、发送 `.send-button` `:221`、其余 primary 按钮 `:478/:749/:805`。残留非按钮用色：`:50` `.brand-mark` 用 `color: var(--accent)`；状态色 `:18-20` danger `#c47a72`/warn `#b89a63`/ok `#7fae93` 仍为独立高饱和点缀。逐页清点未完成（第三节）。 | — |
| B19 | U127-2 | 字号 4 层级：大数字 / 标题 / 正文 / 辅助，层级差明显 | FULL | 四级 token：`styles.css:25 --fs-display 26px`、`:26 --fs-title 17px`、`:27 --fs-body 14px`、`:28 --fs-help 10px`；全文件仅一处游离 `:50` `font-size:18px`（品牌标）。 | — |
| B20 | U127-3 | 等宽只留给数字信息；小标题/标签不靠全大写、斜体、等宽叠加强调 | PARTIAL | 等宽已收窄到数字位：`:238` metric 大数字、`:764` 骰面、`:771` 对抗结果、`:787` 评审分、`:795` diff 序号；代码块已改无衬线 `:241/:433/:445/:510/:531/:600`。残留：全大写 CSS `.section-label :102` `text-transform:uppercase`、`.prompt-messages summary span :530`；JSX 英文 eyebrow 字面全大写与 `toUpperCase()`：`CardStudio.tsx:245/:256`、`SettingsCenter.tsx:223`、`ChatView.tsx:162`、`DicePanel.tsx:44`、`Inspector.tsx:172`、`ReviewDialog.tsx:42`、`StoryPanel.tsx:26`、`Workbench.tsx:82`；斜体 `.data-table .null :440`。 | — |
| B21 | U127-4 | 去掉发光和毛玻璃；拆嵌套卡片；普通卡片阴影调轻；重阴影只留最上层浮层 | PARTIAL | 毛玻璃：全文件 `backdrop-filter` 0 命中；发光：状态点 `:123` 纯圆点无 ring，无 `0 0` 外发光。轻阴影：普通卡片 `.composer :215` `0 2px 10px #00000030`；重阴影仅浮层 `.topbar-menu :62`/`.model-popover :136`/`.reading-popover :155`/`.settings-dialog :272`/抽屉 `:167/:457/:680/:731/:782`。缺口：嵌套灰底卡仍存——`.settings-form :353`、`.world-list button :480`、`.preset-editor :408` 灰底 `#34353a` 嵌在面板内；`.sampling-card :422` 已为透明无边框。 | — |
| B22 | U129 | 壁纸取色功能删除 | FULL | 前端与 Rust 全仓 grep `wallpaper/壁纸/取色/colorPick/pickColor/extractColor/themeFromImage/backgroundColor` 0 命中；本仓从未移植该入口，按缺席证明已删。 | — |
| B23 | U130 | 派 agent 后不需要独立分镜指令；插图是根据正文生成的 | FULL | 插图场景默认取本楼正文：`illustrations.rs:319` 无手动提示词时 `novel::story_text` 取正文前 1200 字；分镜块从正文解析 `:325 parse_shots`；前端无独立分镜指令输入框，楼层操作仅“配图/重画” `ChatView.tsx:291/:294`。真实出图链路见第三节。 | Kotlin `Illustrator.kt` 同：从楼层正文挑镜头。 |
| B24 | U132 | 分镜指令应放在写作 skill 那边；去掉多余总结（概要用填表内容） | PARTIAL | 挑镜头归入写作 skill：`core/src/writing.rs:107-115` 内置 skill“挑镜头”，`stage="image"`。工作台流程无独立总结步（见 B8）。残留：独立模型纪要命令仍在 `commands.rs:1801 summarize_memory`（手动触发，`Inspector.tsx:106 summarize` 按钮），未完全并入填表/变量阶段。 | Kotlin `Stages.kt` 填表阶段出纪要，不另开总结阶段。 |
| B25 | U2 | 评估并继续移植会话 A 加的 EJS 适配（受控子集审查） | PARTIAL | 自研受控子集 `core/src/ejs.rs:21-25`：if/else、`<%= %>`/`<%- %>`、注释、setvar 只改内存副本、activewi 只读；辅助阶段已接 `extras.rs:91-129`；书页注入已接 `core/src/prompt.rs:80-133`。未接：工具派发段——`agent.rs:34-39` ToolKind 无查书/本地工具变体，插件工具走沙箱；子集外脚本按静态降级 `ejs.rs:23-25`。 | Kotlin `EjsAuxiliary.kt:13-15`（setvar 不落盘、activewi 只读）、`:108-110` 只追一层。 |

## 三、仍 UNVERIFIED 的项与缺的证据

| ID | 缺什么证据 | 证明方式（需要的动作） |
|---|---|---|
| B3 | 发布就绪度：无发布验收清单、无安装包端到端实测记录 | 补一份发布 checklist（数据计数比对、设置重启生效、Key 保存、图标/入口/库插入）；打出 NSIS 安装包后真机安装走一遍 P6 流程并截图留证。 |
| B4 | 安装包签名/卸载重装链路 | 在可打包环境（CI `windows-latest` 或带 windres 的 MSVC 工具链）出包；记录卸载旧包、更换测试签名、重装后数据库/凭据仍在的证据。本机当前 `gorp-desktop` 构建脚本缺 windres，未出包。 |
| B7 | 联网检索真实往返：`web_search` 拿到结果、`fetch_url` 读回正文、配置项（endpoint/Key/条数/区域/超时）实际生效 | 在设置里填真实可访问的检索 endpoint 与 Key，启用插件，发一条需要核对外部资料的消息；核对模型确实调用 `web_search`/`fetch_url`，工具结果回灌，超时/条数/区域按配置生效；抓一次工具调用日志。 |
| B8（运行时） | 工作台 7 步在真实卡片上完整跑通：开场白先于验收、验收+回修闭环 | 选一张真实结构卡跑工作台全流程，截图各步产出、验收结论（fixed/added/rejected）与回修记录；核对开场白步骤排在验收之前。 |
| B10（运行时） | 模型不再自加“开场白补剧情”类超范围验收项；步数与成功率达标 | 多卡跑工作台，统计模型追加项中被 `OUT_OF_SCOPE_OPENING_STORY` 拒绝的条数；对比改造前后一次过率。 |
| B11（运行时） | 三族后端真实出图：NAI / SD(WebUI/ComfyUI) / 自然语言各出一张；族错配过滤与回退在真实预设上生效 | 配三个可用服务的 endpoint/Key，分别生成；核对请求体字段按族切换、错配预设被过滤、回退到默认族；保存图片可打开。 |
| B12/B13（运行时） | 贴边抽屉与自适应高度在真实窗口（1280/1440/1920，最大化与缩窗）下不遮顶栏、不溢出、不留半空卡片 | 逐面板截图：工作台、卡片工坊、审阅、剧情工具、骰盘、插图库；核对顶部让出让顶栏、内容区内部滚动、短内容面板收缩。 |
| B17（运行时） | 浅色主题纸感与 D 稿一致；手札元素落地 | 切浅色主题截图，比对 D-shouzha.html 的纸张底色/质感；补纸纹/胶带/批注元素后复核。 |
| B18/B20/B21（运行时） | 逐页清点强调色、全大写/斜体/等宽、嵌套卡与阴影 | 按 `panel-dock-control-inventory.md` 清单逐页过一遍设置中心、卡片工坊、工作台、对话、Inspector、骰盘、剧情、图库，记录残留项并截图。 |
| B23（运行时） | 无分镜指令时插图确实从正文挑瞬间生成，角色/服装/光线连续 | 真实出图后核对提示词来源为本楼正文、`imgthink`/`image###` 块被正确解析；跨楼角色标识一致。 |
| A 组遗留真实链路 | NAI/TokenRhythm 出图、TTS 朗读、带 prompt/reply 钩子的真实生成轮次、Key 跨设备恢复 | 见第五节 A 组复评中保留 UNVERIFIED 的条目；均需可用服务端点 + Key 或真机 GUI。 |

## 四、与会话 A（53 条）重叠标注

| B 条目 | 对应 A 条目 | 标注 |
|---|---|---|
| B6 工具预算 20/64/64 | A 功能矩阵未单列 | 本轮新增 |
| B7 联网搜索内置插件 | A #50 插件宿主（PARTIAL→FULL 静态） | A 组已覆盖宿主骨架；本轮新增：web-search 内置插件默认关、配置分区、对话区条件入口、测试连接 |
| B8/B9/B10 工作台编排、验收合并、超范围拒绝、重试降级 | A 未矩阵工作台步骤 | 本轮新增 |
| B11 插图三族后端 + 选择器置顶 + 错配过滤 | A #11–14（z插图）、#51（四操作）、#52（同槽历史） | A 组已覆盖四操作与历史切换；本轮新增：后端族划分、族选择器置顶、参数按族适配、预设错配过滤回退 |
| B12/B13 面板贴边 + 去 2/3 硬限 | A 视觉 #10/#15/#16（三栏/Inspector/右栏宽度） | 部分重叠；A 组记的是宽度配比 PARTIAL；本轮新增：浮层改贴边抽屉、全高与内容自适应 |
| B14 逐页走查 | A #20 自测顺手点 | 本轮新增走查清单维度（控件选型 P1/P2/P3） |
| B17 手札纸感 | A 视觉 #7 / 功能 #37 浅色纸感 | A 组已覆盖；本轮复核仍 PARTIAL |
| B18 单强调色 | A 视觉 #4/#23、功能 #35 | A 组已覆盖；本轮复核仍 PARTIAL |
| B19 字号 4 层级 | A 视觉 #5、功能 #21 | A 组已覆盖；本轮落地为 FULL（一处游离 18px） |
| B20 等宽/大写/斜体 | A 视觉 #6/#32/#33、功能 #22/#23/#24 | A 组已覆盖；本轮复核：等宽收窄到数字，大写/斜体仍残留 |
| B21 去发光毛玻璃/拆嵌套卡/阴影分级 | A 视觉 #1/#2/#3 | A 组已覆盖；本轮复核：毛玻璃/发光已清，嵌套卡仍存 |
| B22 删除壁纸取色 | A 未列 | 本轮新增 |
| B23/B24 分镜归 skill、去多余总结 | A #16/#17（多余纪要阶段）、#11–14 插图阶段 | A 组已覆盖总结阶段问题；本轮新增：挑镜头 skill 归位 image 阶段；手动纪要命令仍残留 |
| B25 EJS 受控子集 | A 未矩阵 | 本轮新增 |
| B2 版本 0.2.0 | A 未列 | 本轮新增 |
| B1/B5 CI 优先、合并门禁 | A 未列 | 本轮新增 |
| B16 四稿选型 | A 视觉 #1（四套风格稿后选手札） | A 组已记录方向；本轮补证据：4 份稿在参照仓，选中 D |
| B15 st-chatu8 参照/前端大修 | A #24 桌面与 Kotlin 完整对齐 | 部分重叠；对齐缺口仍在 |

## 五、A 组复评（按当前代码重核 PARTIAL / MISSING / UNVERIFIED 条目）

> 基准：`docs/round-e-requirements-matrix-functional.md`（F1–F53）与 `docs/round-e-requirements-matrix-visual.md`（V1–V34）。仅复评原判定非 FULL 的条目；原 FULL 条目未逐条重跑，状态沿用 A 组结论。
> 变化标记：⬆ 升级（PARTIAL/MISSING → FULL 或改善）；➡ 维持；⬇ 降级（PARTIAL → MISSING，含有意改向）。

### 5.1 功能矩阵复评

| A 编号 | 原判定 | 现判定 | 变化 | 复核证据 |
|---|---|---|---|---|
| F1 模型选择器按服务分组 + 可搜索 | PARTIAL | FULL | ⬆ | `TopBar.tsx:69-82` 自定义可搜索 popover；后端 `profiles` 带 `serviceId/serviceName`（`desktop-parity-plan.md:140`）；条目打勾、可跳模型设置。真实模型调用仍属外部服务，见第三节。 |
| F2 卡级 setup 全字段（目标/红线/四阶段 guidance/frame） | PARTIAL | PARTIAL | ➡ | `CardStudio.tsx:299-312` 仅有 window/summaryEvery/wordsMin/wordsMax/person/checks/autoIllustrate 与分阶段模型选择（`:35-38` stageModels）；后端 `core/src/cardsetup.rs:26-34` 的 plan/write/update/review 是 `StageModels` 各阶段 profileId（模型选择），**不是** guidance 文本；core 内未建目标/红线/四阶段 guidance 文本字段，Kotlin `CardFrames.kt` 对应的 frame 结构也未移植。 |
| F3 世界书扫描深度 / token 预算 / 递归 | PARTIAL | FULL | ⬆ | `CardStudio.tsx:325` 扫描深度、Token 预算、递归扫描开关；`:125` 一并提交 `updateCardBook`。 |
| F4 正则结构化编辑（逐条增删改） | PARTIAL | PARTIAL | ➡ | `CardStudio.tsx:338-345` 仍为整份 `regex_scripts` JSON 文本框，无逐条卡片化编辑。 |
| F6 MVU/TavernDB 表格 DDL/SQL/keyed/periodic | FULL | FULL | ➡ | Inspector 表格页 + `run_table_sql`；`core/src/sheets.rs`、`mvu.rs`；core 测试 133 含 sheets 用例。 |
| F7 阅读字号/行高持久化 | PARTIAL | FULL | ⬆ | `App.tsx:52-59` 读写 `reading_font_size/reading_line_height`；`ChatView.tsx:267` 注入 CSS 变量；`styles.css:196` 正文使用；`SettingsCenter.tsx:841` 字段回显。 |
| F8 阅读排版弹层（滑块/预览/恢复默认） | PARTIAL | FULL | ⬆ | `TopBar.tsx:35` reading popover；`desktop-parity-plan.md:181` 记录 A+/A- 与实时预览实测。 |
| F9 阅读模式（隐藏侧栏/Inspector，Esc 退出） | PARTIAL | FULL | ⬆ | `App.tsx:47/126/306` immersed 状态 + Esc；`styles.css:151-152` 隐藏左右栏。 |
| F10 每楼（按 N 层）自动触发纪要 | PARTIAL | PARTIAL | ➡ | 卡级 `summaryEvery` 只被 `sheets.rs:208-232 due/due_sheets` 周期判定与 `extras.rs:180 recap_sheets` 用来圈定到期填表的表；但纪要（叙事总结）生成本身是手动命令：`commands.rs:1801 summarize_memory`、`Inspector.tsx:106 summarize` 按钮；无落楼后按 N 层自动触发链路。全局 `memory_every` 仍只在 `features.rs:51` 白名单，无消费者。 |
| F11–14 z插图.json 内置为 NAI V5 提示词插件 | MISSING | FULL（静态内置）；真实合规产出 UNVERIFIED | ⬆ | 资源包 `desktop/src-tauri/assets/z-illustration.json`；播种 `plugin.rs:165-204 seed_z_illustration`（`:182` 默认 enabled）；导演词解析 `:88 director_prompt`；正文前注入 `commands.rs:1237 prompt_notes`；单测 `plugin.rs:1280-1354`。缺：真实 NAI 轮次里导演词约束产出的三件套合规性验证（端点/Key 阻塞）。 |
| F15 填表并入变量阶段（不另开总结阶段） | PARTIAL | FULL | ⬆ | `commands.rs:993 run_due_fill` 落楼后串行填表（调用点 `:1472`）；`extras.rs:180 recap_sheets`、`:220 fill_prompt`；`core/src/memory.rs:34 TableSnapshot.filled` 已填表清单；core 测试含 filled 清单用例。 |
| F16 无独立总结阶段 | PARTIAL | PARTIAL | ➡ | 工作台无总结步；但 `summarize_memory` 独立命令与手动纪要按钮仍在（见 F10）。 |
| F17 多余纪要阶段删除 | PARTIAL | PARTIAL | ➡ | 同 F16；概要看填表内容的目标未完全达成，独立纪要入口残留。 |
| F18 重新设计所有图标 | PARTIAL | FULL | ⬆ | `desktop/src/components/icons.tsx` 自绘手札线稿集（609 行）；14 个 tsx 组件改从 `./icons` 引用，无组件 `import lucide-react`（源码内仅 `icons.tsx:11` 注释提及 lucide）；`package.json:15` 仍残留 lucide-react 依赖声明（未使用，建议清理）。 |
| F19 三栏 250 / 310 / 680 | PARTIAL | PARTIAL | ➡ | `styles.css:47` `.app-body` 为 `282px minmax(420px,1fr) 324px`，与目标 250/310/680 不一致。 |
| F20 输入框 720px 居中 | PARTIAL | PARTIAL | ➡ | `styles.css:214` composer-wrap 居中上限 800px，非 720。 |
| F21 字号 4 层级 | PARTIAL | FULL | ⬆ | 见 B19；仅 `:50` 一处 18px 游离。 |
| F22 等宽只用于数字 | PARTIAL | PARTIAL | ➡ | 数字位已用 mono；代码块已去 mono（与 F38 改向相关）；大写/斜体残留见 F23/F24。 |
| F23 标题/标签不全大写 | PARTIAL | PARTIAL | ➡ | 见 B20 残留清单。 |
| F24 标签/斜体收敛 | PARTIAL | PARTIAL | ➡ | `styles.css:440` `.data-table .null` 仍 `font-style: italic`。 |
| F25 世界书条目卡片化 | PARTIAL | FULL | ⬆ | `styles.css:480-484` `.world-list button` 卡片化；`CardStudio.tsx:326` 列表项带状态点/备注/关键词。 |
| F26 楼层（对话）卡片化 | PARTIAL | PARTIAL | ➡ | `styles.css:117-119` `.chat-row` 行式 hover/选中，非独立卡片容器。 |
| F27 设定条目卡片化 | PARTIAL | FULL | ⬆ | `styles.css:249-252` `.entry-list > div` 卡片容器 + 内边距 + 圆角。 |
| F28 卡列表行高 72px | PARTIAL | PARTIAL | ➡ | `styles.css:108` `.card-main` 内边距 `9px 7px`，头像 `34×40`，行高约 58px，非 72。 |
| F29 选中圆角 10px | PARTIAL | PARTIAL | ➡ | `styles.css:105` `.card-row` 圆角 8px。 |
| F30 空状态内嵌行动按钮 | PARTIAL | PARTIAL | ➡ | `Sidebar.tsx:98` 空状态仅提示文字；导入按钮在顶部 `:83`，空状态体内无按钮。 |
| F31 Inspector 宽 628 | PARTIAL | PARTIAL | ➡ | 右栏宽 324px（`:47`）。 |
| F32 右栏 380 | PARTIAL | PARTIAL | ➡ | 同上 324px。 |
| F33 输入框 min-height 80 | PARTIAL | PARTIAL | ➡ | `styles.css:217` textarea `min-height:74px`。 |
| F34 主操作按钮用强调色 | PARTIAL | FULL | ⬆ | `styles.css:93 .primary` 陶土底 + 强调墨色；各 primary 按钮同色。 |
| F35 强调色只用于主操作 | PARTIAL | PARTIAL | ➡ | 见 B18 残留：brand-mark 用 accent，状态色独立。 |
| F36 等宽只留给数字 | PARTIAL | FULL | ⬆ | 见 B20：mono 仅 metric/dice/opposed/review 数字位。 |
| F37 浅色纸张色 | PARTIAL | PARTIAL | ➡ | `styles.css:609-617` 浅色仍 `--page #ffffff/--raised #f3f4f6/--faint #6b6e75` 中性灰白。 |
| F38 代码块等宽字体 | PARTIAL | MISSING | ⬇ | 代码块已按 B20 新约束改为无衬线：`styles.css:241 .code-editor`、`:433 .ddl-block`、`:445 .code-input`、`:510 .sql-box textarea`、`:531 .prompt-messages pre`、`:600 .code-editor.raw` 均为 `Segoe UI/YaHei UI`。与 A 原要求冲突，属有意改向；若 Kotlin 原版代码块为等宽，需产品侧确认以哪边为准。 |
| F39 状态点无发光 ring | PARTIAL | FULL | ⬆ | `styles.css:123` `.status-dot` 纯 6px 圆点，无 box-shadow ring。 |
| F40 模型选择器 / 卡片选择器入口 | PARTIAL | FULL | ⬆ | 模型选择 `TopBar.tsx:72` model-popover；卡片选择 `Sidebar.tsx:91 card-main`。 |
| F41 首卡无选择时给提示 | PARTIAL | PARTIAL | ➡ | `ChatView.tsx:218` 有空态文案“选择一个对话”，但无内嵌行动按钮；未选模型时输入框禁用并有占位提示 `:328`。 |
| F42 插图抽屉 z-index 层级 | PARTIAL | FULL | ⬆ | `styles.css:166` `.drawer-backdrop` `z-index:70`，高于普通浮层。 |
| F43 界面图标集 | PARTIAL | FULL | ⬆ | 见 F18。 |
| F44 标签头 34px | PARTIAL | PARTIAL | ➡ | `.inspector-tabs` 最终高度被后置规则覆盖为 `styles.css:848` 64px（初值 `:231` 52px）。 |
| F45 预设弹窗 380 | PARTIAL | PARTIAL | ➡ | `styles.css:400` `.preset-layout` 侧栏 260px。 |
| F46 侧栏卡片 176 | PARTIAL | PARTIAL | ➡ | 侧栏宽 282px（`:47`）。 |
| F47 分类勾选导出（设置/文本/插图/API/卡） | MISSING | FULL | ⬆ | 前端 `ExportPanel.tsx:7-13` 五类勾选 + 原生保存对话框 `:29-33`；接入 `:36 exportSelectedBundle`；命令面 `extras.rs:708-715 export_selected_bundle`；核心过滤 `core/src/backup.rs:105 ExportSelection`、`:195 filter_snapshot`、`:295 export_selected`；单测 `backup.rs:1543/:1597/:1695`；面板挂载 `SettingsCenter.tsx:247`。 |
| F48 世界书触发条件（常驻/选择性/位置/深度/角色） | MISSING | FULL | ⬆ | `CardStudio.tsx:332-333` 位置/深度/角色/常驻/选择性/忽略预算；后端激活 `core/src/worldbook.rs:47 activate`，单测 `:428`。 |
| F49 条目触发名单（主/次关键词） | MISSING | FULL | ⬆ | `CardStudio.tsx:330-331` 主/次关键词输入；后端匹配 `worldbook.rs:253-286 matches_entry`（selectiveLogic 0/1/3）。 |
| F50 外部 JS 插件宿主（prompt/reply 钩子、hosts 白名单、storage、次数上限） | PARTIAL | FULL（静态 + 一轮 prompt 钩子实测记录） | ⬆ | 解析 `plugin.rs:405 parse`；prompt 钩子 `:1105 prompt_notes`，正文前注入 `commands.rs:1237`；reply 钩子 `commands.rs:1482 after_reply`；hosts/权限/预算见 plugin.rs 沙箱；`desktop-parity-plan.md:172/:175/:178` 记录 smoke-test 运行一次与真实生成轮次 storage 递增。reply 钩子在真实生成轮次的效果未单独截图，留观察项。 |
| F51 插图四操作（重生成/下载/参数/删除二次确认） | PARTIAL | FULL（静态链路） | ⬆ | `ChatView.tsx:127-131` 四按钮；下载 `:104-110` anchor；参数 `:133-138`；删除确认 `:112`；后端 `illustrations.rs:207 delete_illustration`。真实图片产出受端点阻塞。 |
| F52 同槽左右翻历史并选当前 | PARTIAL | FULL（静态链路） | ⬆ | `ChatView.tsx:118-122` 左右翻页 + 序号/当前标记 `:125`；后端 `illustrations.rs:255 select_illustration` 写回 selected。 |
| F53 插图显示边界（不裁切/完整显示） | UNVERIFIED | UNVERIFIED | ➡ | 容器 `styles.css:172/:173` 抽屉预览 `max-height:46vh`、`:175` 空态 `min-height:260px`、消息图 `:807 max-height:420px`；无真实图可验边界，需出图后截图。 |

### 5.2 视觉矩阵复评

| A 编号 | 原判定 | 现判定 | 变化 | 复核证据 |
|---|---|---|---|---|
| V1 去毛玻璃 | PARTIAL | FULL | ⬆ | 全 `styles.css`/组件 `backdrop-filter` 0 命中。 |
| V2 去发光 | PARTIAL | FULL | ⬆ | 无 `0 0` 外发光/状态点 ring；阴影均为偏移型投影。 |
| V3 拆嵌套卡片 | PARTIAL | PARTIAL | ➡ | 嵌套灰底卡仍存：`:353 .settings-form`、`:480 .world-list button`、`:408 .preset-editor`（灰底 `#34353a`）；`:422 .sampling-card` 已透明无边框。 |
| V4 强调色收敛 | PARTIAL | PARTIAL | ➡ | 同 B18/F35。 |
| V5 字号 4 档 | PARTIAL | FULL | ⬆ | 同 B19/F21。 |
| V6 等宽收敛 | PARTIAL | PARTIAL | ➡ | 同 F22。 |
| V7 浅色纸感 | PARTIAL | PARTIAL | ➡ | 同 F37。 |
| V8 图标按钮 hover 反馈 | PARTIAL | FULL | ⬆ | `styles.css:98 .icon-button:hover` 变色/背景/边框。 |
| V9 顶栏 48→52 | PARTIAL | FULL | ⬆ | `styles.css:48 .app-topbar height:52px`，变量 `:32 --topbar-height:52px`。 |
| V10 三栏宽度 | PARTIAL | PARTIAL | ➡ | 同 F19。 |
| V11 composer 720 | PARTIAL | PARTIAL | ➡ | 同 F20。 |
| V12 卡列表 72px | PARTIAL | PARTIAL | ➡ | 同 F28。 |
| V13 选中 10px 圆角 | PARTIAL | PARTIAL | ➡ | 同 F29。 |
| V14 空状态按钮 | PARTIAL | PARTIAL | ➡ | 同 F30。 |
| V15 Inspector 628 | PARTIAL | PARTIAL | ➡ | 同 F31。 |
| V16 右栏 380 | PARTIAL | PARTIAL | ➡ | 同 F32。 |
| V17 输入框 80 | PARTIAL | PARTIAL | ➡ | 同 F33。 |
| V18 图标替换 | PARTIAL | FULL | ⬆ | 同 F18/F43。 |
| V19 世界书卡片 | PARTIAL | FULL | ⬆ | 同 F25。 |
| V20 楼层卡片 | PARTIAL | PARTIAL | ➡ | 同 F26。 |
| V21 设定卡片 | PARTIAL | FULL | ⬆ | 同 F27。 |
| V22 主按钮色 | PARTIAL | FULL | ⬆ | 同 F34。 |
| V23 强调色仅按钮 | PARTIAL | PARTIAL | ➡ | 同 F35。 |
| V24 等宽数字 | PARTIAL | FULL | ⬆ | 同 F36。 |
| V25 浅色纸感 | PARTIAL | PARTIAL | ➡ | 同 F37。 |
| V26 代码块等宽 | PARTIAL | MISSING | ⬇ | 同 F38（有意改向，待产品确认）。 |
| V27 状态点无发光 | PARTIAL | FULL | ⬆ | 同 F39。 |
| V28 抽屉 z-index | PARTIAL | FULL | ⬆ | 同 F42。 |
| V29 标签头 34px | PARTIAL | PARTIAL | ➡ | 同 F44（实际 64px，`:848`）。 |
| V30 预设弹窗 380 | PARTIAL | PARTIAL | ➡ | 同 F45。 |
| V31 侧栏卡 176 | PARTIAL | PARTIAL | ➡ | 同 F46。 |
| V32 全大写收敛 | PARTIAL | PARTIAL | ➡ | 同 F23。 |
| V33 斜体收敛 | PARTIAL | PARTIAL | ➡ | 同 F24。 |
| V34 图标集 | PARTIAL | FULL | ⬆ | 同 F18/F43。 |

### 5.3 A 组复评小结

- 升级为 FULL：F1、F3、F7、F8、F9、F11–14（静态内置）、F15、F18、F21、F25、F27、F34、F36、F39、F40、F42、F43、F47、F48、F49、F50、F51、F52；V1、V2、V5、V8、V9、V18、V19、V21、V22、V24、V27、V28、V34。
- 维持 PARTIAL：F2、F4、F10、F16、F17、F19、F20、F22、F23、F24、F26、F28、F29、F30、F31、F32、F33、F35、F37、F41、F44、F45、F46；V3、V4、V6、V7、V10–V17、V20、V23、V25、V29–V33。
- 降级为 MISSING：F38 / V26（代码块等宽，按 B20 新约束有意改为无衬线，需确认取舍）。
- 维持 UNVERIFIED：F53（插图边界）；F11–14/F51/F52/F50 的真实链路运行时证据仍缺（见第三节）。
