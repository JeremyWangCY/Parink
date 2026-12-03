# Parink 前端真机走查（2026-12-02）

> 走查人：守关 · 方式：Vite dev + `?preview=1`（previewMock，不连 Tauri 后端）+ ego-browser 真实点击
> 视口：1440×900（桌面）、390×844（移动，DPR 2）
> 截图：`private/walk-2026-12-02/`（`private/` 已在 .gitignore，不入库）

## 结论

- **P0 = 0**：没有看到白屏、崩溃、横向溢出或非内容页纵向滚动。
- **P1 = 4**：移动端触控热区、字号层级、中文输入法回车、设置中心不响应 Escape。
- **P2 = 6**：可发现性、空态文案、两处旧写法、一次未复现报错、焦点环偏淡。
- 全局：两档视口 `scrollWidth == clientWidth`，控制台（error / unhandledrejection / console.error）在完整动线里为 **0 条**。

## 一、实际动线（不是只看首屏）

| # | 页面 | 路径 | 截图 |
|---|---|---|---|
| 1 | 库 / 书架（角色卡分区） | 启动即落在这里，三张卡（林雾 / 苏砚 / 白鸦） | `01-library-desktop.png` |
| 2 | 对话列表 | 左栏分区「对话」 | `04-zone-chats.png` |
| 3 | 阅读 / 对话页 | 点卡片 → 点「梅雨夜的铜铃声」→ 消息流、候选行动、输入框 | `05-chat-page.png` |
| 4 | 角色卡工作台 | 分区「工作台」→ 点卡片行 → 工作台（角色卡 / 预设 / 世界书 / 表格 四个 tab） | `17-bench-zone-row-click.png` |
| 5 | 设置中心 | 侧栏「设置与 API Key」→ 左列 12 分区，抽查「模型」「表格」 | `13-settings-model.png`、`14-settings-tables.png` |
| 6 | 卡片工坊 | 卡片行「编辑」→ 工坊弹层 | `11-card-studio-open.png` |
| 7 | 移动端 MobileLibrary | 390×844 底栏四分区逐个点开 | `25-mobile-cards.png`、`26-mobile-bench.png`、`27-mobile-books.png`、`28-mobile-chats.png` |
| 8 | 移动端抽屉 / 对话 | 左上「打开菜单与设置」抽屉；对话页 + ⋮ 菜单 | `24-mobile-drawer.png`、`29-mobile-chat.png` |
| 9 | 移动端 CardStudioMobileView | 对话 ⋮ → 卡级设置 | `32-mobile-card-studio.png` |
| 10 | 移动端工作台 | 分区「工作台」→ 点卡片行 | `33-mobile-workbench.png` |

一处**易误判、已排除**的记录：工作台分区里每张卡右侧的「工作台」是**状态标签不是按钮**，点它没反应是正常的；要点整行才打开（`button.card-main`）。见 P2-1。

## 二、规范逐条判定

| 规范条目 | 结论 | 证据 |
|---|---|---|
| 0 横向溢出 | 通过 | 1440 与 390 两档 `scrollWidth == clientWidth` |
| 0 控制台报错 | 通过（1 条未复现，见 P2-5） | 完整动线注入 hook 采集 |
| 非内容页一屏放下（0 纵向滚动） | 通过 | 工作台弹层 1240×860 / 900 高；设置中心全屏无内滚动；移动端四分区 `scrollH == 844 == innerH` |
| 单一主强调色 | 通过 | 主按钮/开关/底栏选中态同一支绿色；数据区用暖中性面 |
| 字号 4 级 | **不通过** | tokens 是 24/16/14/12，但 CSS 有 96 处硬编码 px，实际多出 10/11/11.5/12.5/13/13.5/15/20/22 共 9 个级别（P1-2） |
| 禁发光 / 玻璃拟态 / 卡片套卡片 | 通过 | 列表卡内是分隔行，无嵌套卡片；浮层只有常规阴影 |
| 数值用输入框或可键入步进器 | 通过 | 检查器好感度/信任度是 `− 48 +` 步进器；时间、地点是文本框 |
| 枚举用下拉 | 通过 | 工作台目标选择、模型选择都是下拉（`Select` / `parinst-select-trigger`） |
| Chips 只做多选筛选 | 通过（需注意语义） | 候选行动里的「敏捷·困难」是检定标签，不是筛选器；未发现把数值做成 Chips |
| Segmented 只用于 2–4 项互斥 | 通过 | 工作台顶部 4 tab：角色卡/预设/世界书/表格 |
| 同职责配置只有一处入口 | 通过 | 模型配置归口设置中心「模型」；顶栏「生成模型」只做选用与跳转 |
| 移动端 ≥44px 热区 | **不通过** | 卡片行编辑/删除 28×28（`mobile.css:466`）、对话 ⋮ 菜单项 38 高（`mobile.css:954`）、导出面板页脚 34 高（P1-1） |
| 移动端底栏四分区 | 通过 | 对话/角色卡/工作台/世界书，各 94×54 |
| 双端步骤名 / 空态一致 | 通过 | 工作台步骤名统一来自 `desktop/src/lib/workbench.ts` 的 `WORKBENCH_STEPS`，双端共用同一组件 |
| 全局设置收进左上抽屉 | 通过 | 移动端顶栏只有菜单 + 标题，设置在抽屉里 |
| 文案零废话 / 无占位符 | 基本通过，空态待补 | 见 P2-2 |

## 三、问题清单

### P1-1 移动端触控热区不足（3 处）

- **页面**：移动端角色卡列表、对话 ⋮ 菜单、导出小说面板
- **实测**：卡片行「编辑/删除」28×28；⋮ 菜单项 162×38；导出面板「取消」58×34、「导出」79×34；抽屉「导出 EPUB」155×40
- **文件**：
  - `desktop/src/styles/mobile.css:466`（`.mobile-card-tile-actions .icon-button { width:28px; height:28px }`）
  - `desktop/src/styles/mobile.css:954`（`.mobile-chat-menu button { padding: 10px 14px }` → 高度 38）
  - 导出面板页脚按钮：`desktop/src/components/NovelExportDialog.tsx` 的 `confirm-actions`，样式在 `panels.css`（`.confirm-actions button` 无 min-height）
- **违反**：触控热区 ≥44px（也违反 WCAG 2.5.8 目标尺寸 24px 的下限之上的团队标准）
- **改法**：`.icon-button` 在移动端最小 44×44，视觉图标可保持 16px；`.mobile-chat-menu button { min-height: 44px }`；`.confirm-actions button { min-height: 44px }`。图标按钮若怕视觉过大，用「44 热区 + 28 视觉」的透明外扩（`padding:8px; margin:-8px`）。

### P1-2 字号层级实际有 13 级，不是 4 级

- **页面**：全局（容器在库、对话、工作台都可见）
- **实测**：`tokens.css:44-47` 定义 `--fs-display:24 / --fs-title:16 / --fs-body:14 / --fs-help:12`；但样式表里有 **96 处** `font-size:<数字>px` 绕过 token，实测渲染出 10 / 11 / 11.5 / 12.5 / 13 / 13.5 / 15 / 20 / 22 这 9 个额外级别。例如库页同时出现 11px、11.5px、12.5px、13.5px。
- **违反**：字号严格 4 级
- **改法**：把 96 处硬编码按语义折到 4 个 token（11/11.5/12 → `--fs-help`；12.5/13/13.5 → `--fs-body` 或 `--fs-help`；15 → `--fs-title`；20/22 → `--fs-display`），然后加一条 CI 检查：`styles/*.css` 中 `font-size:\s*\d+px` 必须为 0（放 `scripts/` 里，和版本检查一起跑）。

### P1-3 中文输入法回车会误触发提交（6 处）

- **页面**：骰盘公式输入、移动端/桌面端「新建世界书」、变量标签、世界书新建、会话重命名
- **文件**（`scripts/` 时代的 legacy-scan 命中，逐条确认过）：
  - `desktop/src/components/DicePanel.tsx:344`
  - `desktop/src/components/MobileLibrary.tsx:371`
  - `desktop/src/components/Sidebar.tsx:274`、`Sidebar.tsx:322`
  - `desktop/src/components/VariableEditor.tsx:212`
  - `desktop/src/components/WorldbookLibrary.tsx:272`
- **违反**：IME 组词时 `Enter` 只是选词，未判 `isComposing` 会把「输入拼音后按回车选字」当成提交
- **指南**：`ime-safe-enter-submit`
- **改法**：统一走一个 `isImeEnter(event)` 小工具（`event.nativeEvent.isComposing || event.keyCode === 229`），6 处替换；`ChatComposer` 是 Ctrl+Enter 提交，不受影响但也建议同用。

### P1-4 设置中心不响应 Escape（返回栈正常）

- **页面**：设置中心（全屏模态）
- **复现**：打开设置中心 → 任意位置按 `Esc` → 面板不关；同场景 `history.back()` 能正常关闭
- **实测**：`{settings:true}` → Esc → `{settings:true}`；`history.back()` → `{settings:false}`
- **文件**：`desktop/src/components/SettingsCenter.tsx:76` 注册了 `useBackHandler`，但组件内没有 Escape 监听（全仓只有 `ConfirmDialog.tsx:45`、`HistoryReader.tsx:41`、`ChatView.tsx:286`、`FloorSearchBar.tsx:46` 处理 Escape）
- **违反**：AGENTS.md「全屏/模态面板同时注册 useBackHandler 与捕获阶段拦截 Escape」
- **改法**：照 `HistoryReader.tsx:37-45` 的写法，在 `window` 捕获阶段监听 `keydown` + `stopImmediatePropagation`，同时保留 `useBackHandler`；移动端多级 `mobilePage` 已在 `useBackHandler` 里做了，Escape 也走同一分支。

### P2-1 工作台入口的「工作台」pill 看着可点，实际不可点

- **页面**：移动端工作台分区（桌面同款）
- **现象**：每张卡右侧有一个白色圆角 pill「工作台」，实测点它无反应，必须点整行
- **文件**：`desktop/src/components/MobileLibrary.tsx`（卡片行右侧标签）/ 桌面 `Sidebar.tsx` 同类
- **改法**：要么把 pill 变成真按钮（`onClick` 直接开工作台），要么去掉 pill 的按钮外观（纯文字标签、无边框底色）。

### P2-2 空态没说下一步

- **页面**：对话页空态「选择一个对话」、工作台「暂无盘点结果」
- **现象**：前者只有一个灰色图标和一句话，没有「新建对话 / 导入角色卡」入口；后者有「点击「一键初始化」」尚可
- **改法**：对话空态补一个主按钮「新建对话」+ 次按钮「导入角色卡」。

### P2-3 用 `::-webkit-scrollbar` 自定义滚动条

- **文件**：`desktop/src/styles/base.css:311`、`:312`
- **指南**：`customize-scrollbar-color-and-thickness`
- **改法**：改标准 `scrollbar-color` / `scrollbar-width: thin`，保留 webkit 两行作回退即可（目前是只有 webkit）。

### P2-4 旧数组/深拷贝写法（11 处）

- `[...arr].sort()` / `[...arr].reverse()` 9 处：`App.tsx:135`、`App.tsx:262`、`App.tsx:766`、`components/ChatView.tsx:439`、`components/Inspector.tsx:252`、`components/LogsPanel.tsx:271`、`components/Sidebar.tsx:123`、`components/chat/IllustrationPanels.tsx:28`、`:163`
  → `toSorted()` / `toReversed()` / `findLast()`
- `JSON.parse(JSON.stringify(x))` 2 处：`components/Inspector.tsx:128`、`lib/worldbook.ts:141`
  → `structuredClone(x)`
- 指南：`js/copying-array-methods`、`js/structured-clone`
- 注意：`Inspector.tsx:128` 若是 Proxy/响应式对象需保留旧写法，先确认再改。

### P2-5 出现过 1 次未复现的 TypeError

- **现象**：一次脚本化点击后控制台出现 `Uncaught TypeError: Cannot read properties of undefined (reading 'metadata')`，随后 10+ 次同路径操作均未复现，`src/` 下也没有直接 `.metadata` 读取（可能是依赖或 mock 数据）
- **建议**：在 `ErrorBoundary` 或全局 `error` 监听里把 `error.stack` 落到 `parink:log`，下次能直接定位；不阻塞。

### P2-6 焦点环偏淡

- **实测**：Tab 到「阅读排版」，`outline: 1.6px solid rgba(154,130,104,0.467)`，暗色底上对比度偏低
- **文件**：`desktop/src/styles/base.css`（全局 `:focus-visible` 规则）
- **改法**：把 outline 颜色换成实色（如 `var(--text)` 或主题 accent 的 80% 不透明），宽度 ≥2px。

## 四、返回栈与 Escape（实机按键验证）

| 场景 | 操作 | 结果 |
|---|---|---|
| 设置中心 | `Esc` | **不关闭**（缺陷，P1-4） |
| 设置中心 | `history.back()` | 正确关闭 ✅ |
| 工作台 | `Esc` | 不关闭（组件无 Escape 监听；AGENTS.md 未点名工作台，记 P2 观察） |
| 确认弹窗 | `Esc` | 关闭 ✅（`ConfirmDialog.tsx:45`） |
| 阅读器 HistoryReader | — | 未能从界面找到入口（「更多工具 → 阅读模式」打开的是沉浸模式，不是 `.history-reader`），Escape 逻辑由 `HistoryReader.test.tsx:119` 单测覆盖，未实机复验 |

说明：`Alt+ArrowLeft` 在本自动化环境不触发浏览器返回，所以返回栈用 `history.back()` 直呼验证；结论以 `history.back()` 为准。

## 五、无障碍底线

| 检查项 | 结果 |
|---|---|
| 图片 alt | 库页 DOM 里 `img` 数为 0（图标是内联 SVG，均带 `role="img"` + `aria-label`），本项无违规 |
| 按钮可读名称 | 库页 29 个可交互控件，未命名 0 个 ✅（顶栏图标按钮都有 `aria-label`，如「阅读排版」「更多工具」） |
| 键盘可达 | 底栏/侧栏分区是 `role="tablist"` + `role="tab"` + `aria-selected`，Tab 可达 ✅ |
| 焦点可见 | 有 outline，但 46.7% 透明度偏淡（P2-6） |
| 语义结构 | 设置中心 `role="dialog"` + `aria-modal="true"` + `aria-label="Parink 设置中心"` ✅ |
| 小字号 | 库页无 <12px 文本；其他页面实测最小 10px（见 P1-2 的字号清单） |

## 六、legacy-scan 原始结果（`modern-web-guidance legacy-scan desktop/src`）

- 19 处机会 / 3 组指南，已逐条对照 Keep/Drop：
  - `customize-scrollbar-color-and-thickness` 2 处 → 保留（P2-3）
  - `ime-safe-enter-submit` 6 处 → 全部保留（P1-3）
  - `js/copying-array-methods` 9 处 → 保留（P2-4）
  - `js/structured-clone` 2 处 → 保留，`Inspector.tsx:128` 需先确认是否 Proxy
- 未命中的部分（dialog / container queries / view transitions 等）说明这些能力本项目还没用到，不算缺陷。

## 七、跑不起来 / 受限的地方

1. 浏览器预览下 `export_novel`、`import_card` 这类要原生文件对话框的命令会失败（`docs/web-bridge.md` 已注明），导出面板能开、能切开关，但点「导出」不会真落盘——这轮不判缺陷。
2. 工作台、卡片工坊的「运行」类动作在预览下没有真实模型，只验证到界面与开关层。
3. 一次性偶发报错（P2-5）无 stack，未定位到文件。

## 八、截图索引

`private/walk-2026-12-02/`（仓库外，不入库）：
`01-library-desktop` `04-zone-chats` `05-chat-page` `11-card-studio-open` `13-settings-model` `14-settings-tables` `17-bench-zone-row-click` `24-mobile-drawer` `25-mobile-cards` `26-mobile-bench` `27-mobile-books` `28-mobile-chats` `29-mobile-chat` `32-mobile-card-studio` `33-mobile-workbench`
