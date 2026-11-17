# Round E · 视觉收敛取证（CSS 三项硬性约束）

- 被测树：`C:\Users\Laptop\GoRP-optimize\desktop\src`
- 对照审计：`docs/round-e-requirements-matrix-visual.md`（#8.1 强调色、#8.2 字号层级、#8.4 去发光/毛玻璃/嵌套卡片）
- 改动范围：仅样式层。未改组件行为逻辑、未改 `desktop/src/lib/**`、未改 Rust / `src-tauri`、未动 `tauri.conf.json`、未碰 `%APPDATA%\dev.gorp.desktop` 与 `.verify\adopted\*`、未做 git 操作、未跑 release 打包。
- 取证方式：静态 grep / 正则统计 + `npx tsc --noEmit` + `npx vitest run`。基线快照取自改动前 `styles.css`（21 档字号、65 处 `var(--accent)`、7 处 `backdrop-filter`、4 处发光光圈、15 处 `box-shadow`）。

## 0. 改动文件清单

| 文件 | 改动性质 |
| --- | --- |
| `desktop/src/styles.css` | 新增 4 档字号 token、状态色 token；全量字号归并；强调色收敛到主 CTA；删除全部 `backdrop-filter` 与发光光圈；打平 10 处嵌套卡片；普通卡片阴影轻化 |
| `desktop/src/components/Sidebar.tsx` | 仅 1 处内联样式：重命名输入框 `fontSize: 12` → `fontSize: 'var(--fs-body)'`（行为逻辑未动） |

选择器集合与基线逐字比对：**删除 0 条、新增 0 条**；`!important` 数量基线 12 / 新版 12（全部为既有规则，未新增堆砌）；花括号配平 664 / 664。

---

## 1. 字号收敛为 4 个层级（#8.2）

### 1.1 新增 token（`styles.css:25-28` 暗色，浅色主题未覆盖字号 token，自动继承）

| Token | 取值 | 层级 | 用途 |
| --- | --- | --- | --- |
| `--fs-display` | `26px` | 大数字 | 骰子点数、评审大分、对决点数、空态大字、指标大数字 |
| `--fs-title` | `17px` | 标题 | 弹窗 / 侧栏 / 卡片各级标题、品牌名、头像首字 |
| `--fs-body` | `14px` | 正文 | 消息正文、输入框、列表正文、主按钮文字 |
| `--fs-help` | `10px` | 辅助文字 | 标签、元信息、说明、小按钮、表格、代码块字号 |

相邻层级差：display 26 → title 17（9px）→ body 14（3px）→ help 10（4px），标题明显大于正文、辅助明显小于正文。

### 1.2 原 21 个裸 px 值 → 4 档映射表

基线实测独立 px 值 21 个（`font-size` 与 `font:` 简写合计）：`8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 20, 21, 22, 23, 24, 25, 26, 30, 34, 35, 42`。

| 归入档位 | 原始 px 值（基线出现次数） | 说明 |
| --- | --- | --- |
| `--fs-display` 26px | `42`(1)、`35`(1)、`34`(1)、`30`(1)、`21`(1，`.metric-grid strong`) | 大数字 / 大字图标 |
| `--fs-title` 17px | `26`(1)、`25`(1)、`24`(2)、`23`(1)、`22`(3)、`20`(1)、`18`(1)、`17`(3)、`16`(1)、`15`(2)、`21`(1，`.brand-mark` 徽标字) | 各级标题与品牌字 |
| `--fs-body` 14px | `14`(1，阅读字号回退值)、`13`(8)、`12`(22) | 正文与主控件文字 |
| `--fs-help` 10px | `11`(55+1 简写)、`10`(74+2 简写)、`9`(38+2 简写)、`8`(2) | 辅助 / 标签 / 表格 / 代码 |

### 1.3 归并后各档位使用次数（含 token 定义行）

| Token | 出现次数 |
| --- | --- |
| `--fs-display` | 6 |
| `--fs-title` | 18 |
| `--fs-body` | 32 |
| `--fs-help` | 175 |

### 1.4 例外与残留核查

- 允许例外：图标尺寸。全文件仅 `.inspector-tabs button svg { width: 13px; height: 13px; }`（`styles.css:446`）保留 px，属 svg 宽高，非字号。
- `font-size: 0`（隐藏文本）：基线与新版均为 0 处。
- 残留裸 px 字号：`font-size: Npx` **0 处**；`font: Npx/...` 简写 **0 处**（代码块保留等宽字体族，字号改走 `--fs-help`，如 `.ddl-block` / `.code-input` / `.sql-box textarea` / `.prompt-messages pre` / `.code-editor.raw` / `.code-editor`）。
- 阅读字号仍由用户设置驱动：`.message-content` 使用 `var(--reading-font-size, var(--fs-body))`，回退值已挂到 body 档；`ChatView.tsx` 内联的阅读预览字号是同一用户设置的镜像，不属于静态裸 px。
- `MessageContent.tsx:26` 的消毒白名单含 `font-size`，用于模型返回的富文本，不在 CSS token 收敛范围内。

---

## 2. 全站仅 1 个强调色，且只用于主操作按钮（#8.1）

### 2.1 强调色保留规则清单（全部为主 CTA / 主按钮）

新版 `var(--accent)` 共 **11 处**，分布在以下 **10 条规则**内，逐条核对均为按钮 / 主操作：

| # | 行号 | 规则选择器 | 角色 |
| --- | --- | --- | --- |
| 1 | `styles.css:54` | `.primary` | 通用主按钮基类 |
| 2 | `styles.css:174` | `.send-button` | 发送按钮 |
| 3 | `styles.css:425` | `.world-settings button.primary` | 保存世界书主按钮（bg + border 两处 accent） |
| 4 | `styles.css:611` | `html[data-theme="light"] .primary` | 浅色主题主按钮覆盖 |
| 5 | `styles.css:628` | `.workbench-init, .workbench-head-actions > button.primary` | 工作台初始化 / 头部主按钮 |
| 6 | `styles.css:657` | `.section-actions button.primary` | 分区操作主按钮 |
| 7 | `styles.css:671` | `.workbench-dialog > footer button.primary` | 工作台弹窗底部主按钮 |
| 8 | `styles.css:690` | `.story-dialog > footer button.primary` | 剧情弹窗底部主按钮 |
| 9 | `styles.css:699` | `.dice-controls button.primary` | 骰子主掷点按钮 |
| 10 | `styles.css:746` | `.review-dialog > footer button.primary` | 评审弹窗底部主按钮 |

`var(--accent-ink)`（主按钮文字色）9 处，全部配套上述 CTA 背景使用。

**非按钮位置的强调色引用：0 处。** 基线 65 处 `var(--accent)` 中落在文字、标签、边框、选中态、评分、链接、滑块/复选框 `accent-color` 上的引用，已全部改中性暖色 token（`--text / --muted / --faint / --line / --soft-line / --hover`）或控件中性 token `--control`。

### 2.2 基线 → 新版计数

| 指标 | 基线 | 新版 |
| --- | --- | --- |
| `var(--accent)` 出现次数 | 65 | 11（全部在 10 条 CTA 规则内） |
| 硬编码品牌棕橙 `#c8764f` / `#a94f2d` | 12 | 2（仅 `--accent` token 定义行 `:15` / `:564`） |
| `--warm` 旧变量引用 | 6 | 0（更名 `--warn`，见 2.3） |
| 亮红 `#f87171` | 7 | 0 |
| 亮绿 `#4ecb8e` | 6 | 0 |
| 亮黄 `#e8b45c` | 1 | 0 |

### 2.3 状态色低饱和化（保留错误 / 成功 / 警告语义，不与强调色撞色）

新增状态 token（暗色 `:17-24`，浅色 `:566-573`）：

| 语义 | 暗色 token | 暗色值 | 浅色值 | 基线亮色 |
| --- | --- | --- | --- | --- |
| 错误 `--danger` | `--danger` / `--danger-bg` / `--danger-line` | `#c47a72` / `#432826` / `#553532` | `#b5483f` / `#f7e7e5` / `#e3b3ad` | `#f87171` / `#4a2523` / `#5a3030` |
| 成功 `--ok` | `--ok` / `--ok-bg` / `--ok-line` | `#7fae93` / `#26382f` / `#3a5a4a` | `#3f8a66` / `#e6f1eb` / `#b6d6c5` | `#4ecb8e` / `#1d3b2e` / `#2d624b` |
| 警告 `--warn`（原 `--warm`） | `--warn` | `#b89a63` | `#a87f2e` | `#e8b45c` |
| 控件中性 `--control` | `--control` | `#8a745c` | `#8a6f52` | （原复用 accent 做滑块 / 复选框 `accent-color`） |

撞色核查：强调色为橙棕（色相约 20°）；错误为灰玫瑰红、成功为灰鼠尾草绿、警告为灰赭黄，三者饱和度均低于强调色且色相分离。错误 / 成功 / 警告语义在按钮禁用态、错误条、通过 / 失败横幅、验收列表、骰子成败、对决胜方、diff 增删行、低分评分上仍可辨识。

### 2.4 主要外溢位置的去向（抽样）

| 基线位置 | 原用法 | 新版去向 |
| --- | --- | --- |
| 选中行 / 选中项文字（`.chat-row.selected`、`.model-option.selected`、各 rail nav `.active` 等 11 处） | `color: var(--accent)` | `color: var(--text)`，保留暖中性底 `#3b2b20` 与边框表示选中 |
| 标签 / 条目标题 / 代码 / 评分文字（`.pill`、`.memory-item strong`、`.diagnostic-card code`、`.usage-stage`、`.dice-log span`、`.search-results span` 等） | `color: var(--accent)` | `--muted` / `--faint` |
| 链接 / 摘要标题（`.message-content.html-inline a / summary`） | `#c8764f` / accent | `--muted` |
| 滑块 / 复选框 `accent-color`（range、switch、checkbox 共 4 处） | `var(--accent)` | `var(--control)` |
| 状态点 `.role-dot.assistant`、流式光标 `.stream-caret`、流式边框 | accent | `--muted` / `--text` / `--line` |
| 评分大数字 `.review-summary .score strong` | accent | `--text`；低分 `.low` 走 `--danger` |
| diff 新增行左边框 `.diff-row.added` | accent | `--ok`（成功语义） |

---

## 3. 去发光 / 毛玻璃 / 嵌套卡片（#8.4）

### 3.1 `backdrop-filter` 计数：基线 7 → 新版 **0**

| 行号（新版） | 规则 | 处理 |
| --- | --- | --- |
| `:97` | `.model-popover` | 删除 `backdrop-filter: blur(14px)`；半透明底 `#2b2520f2` → 不透明 `#2b2520` |
| `:116` | `.reading-popover` | 删除 `blur(14px)`；底色改不透明 `#2b2520` |
| `:127` | `.drawer-backdrop` | 删除 `blur(2px)`；保留深色压暗遮罩（scrim，非表面毛玻璃） |
| `:216` | `.floor-search` | 删除 `blur(16px)`；`#2e2720f5` → 不透明 `#2e2720` |
| `:224` | `.modal-backdrop` | 删除 `blur(5px)`；保留遮罩底色 |
| `:403` | `.card-studio-backdrop` | 删除 `blur(7px)`；保留遮罩底色 |
| `:620` | `.workbench-backdrop, .story-backdrop, .dice-backdrop, .review-backdrop` | 删除 `blur(5px)`；保留遮罩底色 |
| `:609` | 浅色 `.floor-search, .search-results` | `#ffffffee` → 不透明 `#ffffff` |

`blur(` 关键词全文件计数：**0**。

### 3.2 发光 / 光圈阴影计数：基线 4 处 `0 0 0` 光环 → 新版 **0**

| 基线位置 | 原光圈 | 处理 |
| --- | --- | --- |
| `.status-dot` | `box-shadow: 0 0 0 3px #4ecb8e15` 外圈光环 | 删除；状态点改 `--ok` 纯色 |
| `.empty-orbit` | `0 0 0 12px #c8764f06, 0 0 0 28px #c8764f03` 双层同心圈 | 两层光圈均删除；字色改 `--muted` |
| `.drawer-thumb.selected` | `box-shadow: 0 0 0 1px var(--accent)` 选中光环 | 删除；选中边框改 `--muted` |

### 3.3 阴影分级：重阴影只保留给真正浮在最上层的元素

基线 `box-shadow` 15 处 → 新版 12 处（3 处发光光环删除；普通卡片阴影轻化 1 处）。新版 12 处全部为中性黑色阴影，无彩色 / 大半径发光：

| 类别 | 规则（行号） | 阴影 |
| --- | --- | --- |
| 浮层保留重阴影 | `.model-popover` `:97`、`.reading-popover` `:116`、`.illustration-drawer` `:128`、`.floor-search` `:216`、`.settings-dialog` `:225`、`.toast` `:249`、`.card-studio` `:404`、浅色 `.search-results` `:609`、`.workbench-dialog` `:622`、`.story-dialog, .dice-dialog` `:673`、`.review-dialog` `:723` | 下拉 / 抽屉 / 弹窗 / toast 等顶层浮层 |
| 普通卡片轻阴影 | `.composer` `:168` | `0 10px 35px #00000025` → `0 2px 10px #00000030` |

### 3.4 嵌套卡片打平清单（10 处）

内层独立底色 / 边框 / 圆角去除，改为透明底 + 留白或分隔线；父级面板保留自身表面。

| # | 行号 | 规则 | 原内层表面 | 处理后 |
| --- | --- | --- | --- | --- |
| 1 | `:369` | `.sampling-card` | `#2a2420` 底 + 软边框 + 圆角 | 透明底、无边框圆角，`padding: 14px 0`（嵌在 `.preset-editor` 卡片内） |
| 2 | `:393` | `.diagnostic-card` | `#2e2720` 底 + 软边框 + 圆角 | 透明底、无边框圆角，`padding: 13px 0`（嵌在 `.settings-form` 卡片内） |
| 3 | `:397` / `:538` | `.gallery-grid article`（两条重复规则） | `#2e2720` 底 + 软边框 + 圆角 | 透明底、无边框圆角；视觉由 `.gallery-placeholder` 深色占位框承担 |
| 4 | `:511` | `.option-chip` | `--raised` 底 + 实线边框 | 透明底 + `--soft-line` 浅边框（候选行动按钮） |
| 5 | `:631` | `.inventory-card` | `#3b2b20` 底 + `#6d5340` 边框 + 圆角 | 透明底、无边框圆角，`padding: 13px 0`（嵌在工作台 rail 内） |
| 6 | `:675` | `.story-grid section` | `--raised` 底 + 软边框 + 圆角 | 透明底、无边框圆角，`padding: 14px 0`（弹窗主体内分区） |
| 7 | `:715` | `.dice-stats` | `--raised` 底 + 圆角 | 透明底、`border-radius: 0`，`padding: 11px 0` |
| 8 | `:718` | `.dice-log article` | `--raised` 底 + 圆角 | 透明底，改 `border-bottom: 1px solid var(--soft-line)` 分隔线 |
| 9 | `:726` | `.review-summary .score` | `--raised` 底 + 圆角 | 透明底、`border-radius: 0`，`padding: 12px 0`（嵌在评审摘要条内） |
| 10 | `:763` | `.illustration-params` | `--raised` 底 + 实线边框 + 圆角 | 透明底、无边框圆角，`padding: 9px 0`（嵌在 `.illustration-main` 卡片内） |

未打平的表面均为顶层面板 / 列表行 / 按钮（侧栏、弹窗、`.settings-form`、`.preset-editor`、`.sheet-card`、`.workbench-panel`、`.dice-controls`、`.opposed-result`、`.illustration-main` 等），不构成卡片套卡片。

---

## 4. 回归验证（真实输出）

### 4.1 类型检查

```
cd desktop
npx tsc --noEmit
# 退出码：0
```

### 4.2 单元测试

```
npx vitest run
```

真实输出：

```
 RUN  v3.2.7 C:/Users/Laptop/GoRP-optimize/desktop

 ✓ src/lib/generation.test.ts (4 tests) 5ms
 ✓ src/lib/sheets.test.ts (5 tests) 8ms
 ✓ src/lib/dice.test.ts (8 tests) 7ms
 ✓ src/lib/tags.test.ts (8 tests) 21ms

 Test Files  4 passed (4)
      Tests  25 passed (25)
   Duration  1.18s
```

退出码：0；测试 25 / 25 全绿，数量未减少（基线即 25 例）。

### 4.3 静态验收计数（新版 `styles.css`）

| 验收项 | 口径 | 结果 |
| --- | --- | --- |
| 裸 px 字号 | `font-size: Npx` / `font: Npx/` 残留 | 0 / 0 |
| 字号档位 | `--fs-display / --fs-title / --fs-body / --fs-help` | 4 档，取值 26 / 17 / 14 / 10 |
| 非按钮强调色 | `var(--accent)` 不在 CTA 规则内的出现 | 0 |
| 强调色总出现 | `var(--accent)` | 11 处 / 10 条 CTA 规则 |
| `backdrop-filter` | 全文件计数 | 0 |
| `blur(` | 全文件计数 | 0 |
| 发光光圈 `0 0 0` | 全文件计数 | 0 |
| 亮状态色硬编码 | `#4ecb8e / #f87171 / #e8b45c / #1d3b2e / #2d624b / #4a2523 / #5a3030 / #9de0be / #f0a6a6` | 0 |
| 新增 `!important` | 基线 12 → 新版 12 | 0 新增 |

### 4.4 生产构建（第二轮追加项）

```
npm run build
# = tsc --noEmit && vite build
```

真实尾部输出：

```
> gorp-desktop@0.1.0 build
> tsc --noEmit && vite build

vite v6.4.6 building for production...
transforming...
✓ 1603 modules transformed.
rendering chunks...
computing gzip size...
dist/index.html                   0.44 kB │ gzip:   0.28 kB
dist/assets/index-D07Ue-4r.css   67.42 kB │ gzip:  11.36 kB
dist/assets/index-CrGs19M5.js   414.13 kB │ gzip: 122.70 kB
✓ built in 2.34s
```

退出码：0。第二轮追加改动后复跑：`npx tsc --noEmit` 退出 0；`npx vitest run` 4 files / 25 tests passed（Duration 1.06s）。

---

## 5. 边界与遗留说明

- 遮罩 scrim（`.drawer-backdrop` / `.modal-backdrop` / `.card-studio-backdrop` / 各 dialog backdrop）保留半透明深色压暗，这是浮层遮罩而非表面毛玻璃；其上的弹窗 / 抽屉 / popover 表面已全部改为不透明底色。
- 浅色主题状态背景随 token 自动切换（`--danger-bg / --ok-bg` 等），未在浅色覆盖块内硬编码暗色状态底。
- 未定义变量与等宽收口见第 6、7 节（第二轮 CSS 追加项）。

---

## 6. 未定义 CSS 变量清理（第二轮追加项）

### 6.1 处理前后数量

全量比对 `styles.css` 内所有 `var(--x)` 引用与所有 `--x:` 定义：

| 类别 | 处理前 | 处理后 |
| --- | --- | --- |
| 被引用但未定义的变量 | **4 个** | **0 个** |
| 已定义但全局零引用的死 token | 0 个 | 0 个 |

### 6.2 每个未定义变量的替换方式

| 变量 | 引用位置（处理前行号） | 处理方式 | 处理后 |
| --- | --- | --- | --- |
| `--rule` | `.key-visibility`（`:326`）、`.stage-tabs`（`:329`） | 边框色改复用既有边框 token `var(--line)`，不新增变量 | `:329` / `:332` 均为 `border: 1px solid var(--line)` / `border-bottom: 1px solid var(--line)` |
| `--ink` | `.api-export-panel input[type="password"]`（`:342`） | 输入框底色无对应 token，直接改为既有输入框底色 `#26272a`（与 `:313` `.settings-form input` 一致） | `:345` `background: #26272a;` |
| `--reading-font-size` | `.message-content`（`:157`） | 有意义的运行时字号旋钮：补定义到 `:root` token 区，默认 `var(--fs-body)`；`ChatView.tsx:261` 仍在运行时内联注入覆盖 | 定义 `:30`，引用 `:160`（保留 `var(--reading-font-size, var(--fs-body))` 回退） |
| `--reading-line-height` | `.message-content`（`:157`） | 同上：补定义到 `:root`，默认 `1.95`；运行时由 `ChatView.tsx:261` 注入覆盖 | 定义 `:31`，引用 `:160`（保留 `var(--reading-line-height, 1.95)` 回退） |

### 6.3 死 token 核查

处理后重新扫描：26 个已定义变量（19 个双主题色板 + 4 个字号档 + 本轮新增 `--font-mono`、`--reading-font-size`、`--reading-line-height`）全部至少被引用 1 次，**零死 token**。

保留同名主题变量说明：`--page / --panel / --raised / --hover / --line / --soft-line / --text / --muted / --faint / --accent / --accent-ink / --control / --danger / --danger-bg / --danger-line / --ok / --ok-bg / --ok-line / --warn` 在暗色 `:root`（`:6-24`）与浅色覆盖块（`:559-577`）各定义一次，属同一变量的双主题取值，不是重复死定义；浅色块通过 `html[data-theme="light"]` 选择器覆盖暗色值。

### 6.4 运行时注入变量说明

`--reading-font-size`、`--reading-line-height` 由 `ChatView.tsx:261` 的内联 `style` 注入（读取用户阅读偏好），CSS 侧 `:root` 提供静态默认值；二者在组件未注入时也有合法回退，不再是悬空引用。

---

## 7. 等宽字体只用于纯数字（第二轮追加项）

### 7.1 处理前后概览

| 类别 | 处理前 | 处理后 |
| --- | --- | --- |
| 等宽字体位置 | 6 处，全部为代码 / SQL / DDL / 提示词文本块 | 5 处，全部为纯数字用途 |
| 代码块字体族 | `"Cascadia Code", Consolas, monospace` | `"Segoe UI", "Microsoft YaHei UI", sans-serif`（与正文无衬线一致） |

新增 token `--font-mono: "Cascadia Code", Consolas, monospace;`（`:29`），仅由下列数字规则引用。

### 7.2 等宽剩余位置清单（每处均为纯数字用途）

| 行号 | 规则 | 数字内容（组件实证） |
| --- | --- | --- |
| `:194` | `.metric-grid strong` | 楼层数、世界书条目数（`Inspector.tsx:129`：`chat.floors`、`book.entries.length`） |
| `:709` | `.dice-result strong` | 检定总点数（`DicePanel.tsx:51`：`check.total`） |
| `:716` | `.opposed-result strong` | 对抗双方总点数（`DicePanel.tsx:56`：`opposed.left.total / right.total`） |
| `:732` | `.review-summary .score strong` | 评审评分（`ReviewDialog.tsx:43`：`record.score`） |
| `:740` | `.review-diff article > span` | diff 行号（`ReviewDialog.tsx:50`：`line.line`） |

非纯数字节点（骰子表达式 `.dice-log article strong`、统计行 `.dice-stats div span`、时间戳 + 总点数混合的 `.dice-log article small`、中文标签 `.dice-log article > span`）均未使用等宽。

### 7.3 代码 / SQL / DDL 块改用的字体族

字体族统一为无衬线正文栈 `"Segoe UI", "Microsoft YaHei UI", sans-serif`；保留各自弱底色（`#211b17`）与细边框 / 分隔线保证可读，未删除功能性排版（`white-space: pre-wrap`、`overflow: auto`、行高、`tab-size: 2` 保留）。

| 行号 | 规则 | 内容 | 处理后排版 |
| --- | --- | --- | --- |
| `:197` | `.code-editor` | 变量 / 原始代码编辑 textarea | 无衬线 + `#211b17` 弱底 + 全局输入框细边框；`tab-size: 2` 保留 |
| `:383` | `.ddl-block` | DDL 语句展示块 | 无衬线 + `#211b17` 弱底 + `1px solid #453a2e` 细边框 + 圆角 |
| `:395` | `.code-input` | 代码录入输入框 | 无衬线 + `#211b17` 弱底（既有 `!important` 色值保留） |
| `:460` | `.sql-box textarea` | SQL 录入 textarea | 无衬线 + 全局输入框细边框 |
| `:481` | `.prompt-messages pre` | 提示词历史文本块 | 无衬线 + `#211b17` 弱底 + `--soft-line` 上边框 |
| `:550` | `.code-editor.raw` | 原始参数编辑 textarea | 无衬线（继承 `.code-editor` 底色边框） |
| `:495` | `.message-content.html-inline code` | 消息内联 `<code>`（新增规则） | 无衬线 + `--raised` 弱底 + `--soft-line` 细边框 + 小字号；非等宽 |

### 7.4 核查口径

- 全文件 `monospace` 字面量仅出现在 `--font-mono` 定义（`:29`）与上述 5 条数字规则内；代码 / SQL / DDL / pre / 内联 code 规则内 `Consolas` / `Cascadia Code` 出现次数为 **0**。
- 未改动任何组件行为逻辑；`MessageContent.tsx` 消毒白名单中的 `code` / `pre` 标签保留，仅调整其 CSS 字体族。
