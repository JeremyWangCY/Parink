# 面板贴边改造记录 + 控件语义选型清单（0.2.0）

范围：`desktop/src/styles.css` 面板自身规则；未改动 `TopBar.tsx` / `App.tsx` / `Sidebar.tsx` / `ChatView.tsx` 布局，未改动 `.app-topbar` / `.app-shell` / `.app-body` / `.immersed` 规则，未动 Rust、未做 git、未碰 `.verify/adopted/*`。

## 一、本轮已完成：面板贴边 + 高度自适应

### 1. 顶栏高度约定

- 顶栏高度常量来源：`.app-topbar { height: 52px }`（styles.css:48，未改动）。
- 新增面板侧引用变量：`--topbar-height: 52px`（styles.css:32，`:root` 内新增，仅作只读镜像，不改顶栏规则）。
- 所有贴边遮罩顶部让出该高度：`top: var(--topbar-height)`；面板可用高度上限：`max-height: calc(100vh - var(--topbar-height))`。
- 遮挡风险说明：`.app-shell.immersed` 仅隐藏左右栏，顶栏始终在；面板遮罩从顶栏下沿开始，不会压住顶栏。

### 2. 改动选择器与行号（均为原地修改，未追加到文件末尾）

| 行号 | 选择器 | 改动要点 |
|---|---|---|
| 32 | `:root` | 新增 `--topbar-height: 52px` |
| 166 | `.drawer-backdrop`（插图库抽屉） | `inset: 0` → `top: var(--topbar-height); right: 0; bottom: 0; left: 0`；右侧贴边不变，顶部让出顶栏 |
| 442 | `.card-studio-backdrop` | 居中浮层 → 右侧贴边遮罩：`top/right/bottom/left` 定位，`display: flex; justify-content: flex-end`，去掉 `place-items: center` 与 `padding: 30px` |
| 443 | `.card-studio`（卡片工坊） | 右侧全高抽屉；去掉 `height: min(830px, calc(100vh - 60px))`；`height: 100%; max-height: calc(100vh - var(--topbar-height))`；圆角 `13px 0 0 13px`；阴影改为向左 `-30px 0 90px #000b` |
| 658-660 | `.workbench-backdrop, .story-backdrop, .dice-backdrop, .review-backdrop`（共享遮罩） | `inset: 0; display: grid; place-items: center; padding: 24px` → `top/right/bottom/left: 定位; display: flex`，去掉居中与内边距 |
| 663 | `.workbench-backdrop, .review-backdrop` | 右侧抽屉对齐：`justify-content: flex-end` |
| 665 | `.story-backdrop, .dice-backdrop` | 底部抽屉对齐：`align-items: flex-end` |
| 666 | `.workbench-dialog`（初始化工作台） | 右侧全高抽屉；去掉 `height: min(820px, calc(100vh - 48px))`；`height: 100%; max-height: calc(100vh - var(--topbar-height))`；圆角 `14px 0 0 14px`；阴影 `-30px 0 100px #0009` |
| 717 | `.story-dialog, .dice-dialog`（剧情工具 / 骰盘） | 底部贴边抽屉；去掉 `max-height: min(800px, calc(100vh - 48px))`；高度按内容自适应（无固定 height），`max-height: calc(100vh - var(--topbar-height))`；宽度 `100%`；圆角 `14px 14px 0 0`；阴影 `0 -20px 60px #0009` |
| 767 | `.review-dialog`（正文审阅） | 右侧抽屉；去掉 `max-height: min(760px, calc(100vh - 48px))`；`height: 100%; max-height: calc(100vh - var(--topbar-height))`；圆角 `14px 0 0 14px`；阴影 `-30px 0 100px #0009` |

### 3. 被移除的高度硬限具体值

| 面板 | 移除前硬限 | 移除前宽度 |
|---|---|---|
| 卡片工坊 `.card-studio` | `height: min(830px, calc(100vh - 60px))` | `min(1180px, calc(100vw - 60px))` |
| 工作台 `.workbench-dialog` | `height: min(820px, calc(100vh - 48px))` | `min(1120px, calc(100vw - 48px))` |
| 剧情/骰盘 `.story-dialog, .dice-dialog` | `max-height: min(800px, calc(100vh - 48px))` | `min(980px, calc(100vw - 48px))` |
| 审阅 `.review-dialog` | `max-height: min(760px, calc(100vh - 48px))` | `min(860px, calc(100vw - 48px))` |

文件内不存在 `66vh` / `67vh` / `2/3` 字面写法；其余 `max-height`（日志块、预览图、表格包裹层等）属于内部内容区限高，不是面板整体硬限，保留。

### 4. 贴边方向与理由

| 面板 | 方向 | 理由 |
|---|---|---|
| 角色卡工作台 `.workbench-dialog` | 右侧全高抽屉 | 多步骤 rail + 主编辑区的类 IDE 工作台，需要稳定垂直空间，与卡片工坊同形态；常驻式编辑不打断主聊天区 |
| 卡片工坊 `.card-studio` | 右侧全高抽屉 | rail + 多 tab 编辑器的重面板，长期驻留编辑；右抽屉与既有插图库抽屉方向一致 |
| 正文审阅 `.review-dialog` | 右侧抽屉 | diff 长文本对照阅读，需要垂直滚动空间与稳定宽度；结果随消息可重开 |
| 剧情工具 `.story-dialog` | 底部贴边抽屉 | 临时表单/条目维护，双栏网格，内容中等；底部贴边减少对主聊天区遮挡，高度按内容自适应 |
| 骰盘 `.dice-dialog` | 底部贴边抽屉 | 轻量掷骰工具，结果短小；内容少时面板收缩，避免半空卡片观感 |
| 插图库 `.illustration-drawer` | 右侧抽屉（既有，仅让出顶栏） | 原本已是右抽屉，本轮只把顶部对齐到顶栏下沿 |

### 5. 保持居中、本轮不动的弹层

- `.modal-backdrop` / `.opening-dialog`：开场白选择、通用确认/灯箱，语义为小型居中选择对话框，保留居中浮层。
- `.settings-center`：全屏设置中心，不在本轮五个面板清单内，未改动。

### 6. 内部滚动衔接（未改结构，沿用既有滚动容器）

- 工作台：`.workbench-main`（flex:1, min-height:0, overflow-y:auto）
- 卡片工坊：`.card-studio-scroll` / `.world-detail`
- 剧情：`.story-grid`；骰盘：`.dice-body`；审阅：`.review-diff`

## 二、控件语义选型清单（后续分批改，本轮未动控件）

优先级：P1 语义错配明显；P2 体验优化；P3 可选。

| # | 页面 / 位置 | 控件 | 现状 | 应改成什么 | 是否需要后端配合 | 优先级 |
|---|---|---|---|---|---|---|
| 1 | ✅ 已落地 · StoryPanel.tsx:35（`.story-progress`，styles.css:743-745） | 剧本进度 0–100% | ~~`input type="number"` 数字框~~ | `input type="range"` 滑块 + 数值 `<output>`；数据流与回调不变，键盘方向键/鼠标均可改 | 否（本地 `story.script.progress`） | P1 |
| 2 | ✅ 已落地 · SettingsCenter.tsx:408-411（`.prompt-switch`，styles.css:412-418） | 预设提示词启用/停用 | ~~23px 按钮，打 ✓ / ○~~ | `input type="checkbox"` + CSS 轨道滑块（switch 观感）；保留原 `onToggle` 与禁用/置灰逻辑 | 否（本地预设切换） | P1 |
| 3 | ⏸ 暂缓 · 聊天输入框 · ChatView.tsx:311（`.web-search-chip`） | 联网入口 | 按钮，点击跳插件设置页 | 状态徽标（已启用）+ 次级入口分离；若要“本轮联网”开关则用 switch | 仅做状态展示：否；本轮/全局开关：是，需要后端开关写入接口（当前仅有 `webSearchConfig` 读取）——本轮不做 | P1 |
| 4 | ✅ 已落地 · ChatView.tsx:299-309（`.actions-menu`，styles.css:202-209） | 编辑 / 删除后续 / 创建分支 / 审阅 / 朗读 | ~~6–7 个平铺文本按钮~~ | 主操作（重新生成、配图/重画）保留；编辑/分支/审阅/朗读/删除后续收进“⋯”溢出菜单，删除项危险色置底 | 否 | P2 |
| 5 | 顶栏更多菜单 · TopBar.tsx:103 | 阅读模式（沉浸）切换 | 普通菜单项按钮，文案随状态切换 | 带勾选态的菜单项或开关行 | 否 | P2 |
| 6 | 卡片工坊 · CardStudio.tsx:325 | 世界书扫描深度 0–20 | `input type="number"` | 滑块 0–20（或滑块+数字双控件） | 否 | P2 |
| 7 | 卡片工坊 · CardStudio.tsx:332 | 条目插入深度 0–20 | `input type="number"` | 滑块（0–20） | 否 | P3 |
| 8 | 卡片工坊 · CardStudio.tsx:299-302 | 历史窗口 / 纪要周期 / 篇幅上下限 | `input type="number"` | 范围明确项可改滑块+数字双控件；保留数字输入兜底 | 否 | P3 |
| 9 | 插图操作 · ChatView.tsx:126-131 | 重生成 / 下载 / 参数 / 删除 | 平铺按钮组 | 低频项收进溢出菜单；删除保留危险色 | 否 | P3 |
| 10 | 顶栏模型选择 · TopBar.tsx:67-82 | 生成模型 | popover 列表 + 搜索框（已是组合框形态） | 保持；条目极多时再加分组/虚拟滚动 | 否 | P3（观察项） |

### 已选型正确、本轮保持不动

- 下拉选择：检定难度（DicePanel:48）、线程状态 / 线索状态（StoryPanel:29/32）、叙述人称 / 插入位置 / 角色（CardStudio:304/332/333）、协议 / 尺寸 / 厂商 / 采样器 / 主题 / 默认服务（SettingsCenter 多处）。
- 开关：卡级“检定规则注入 / 自动配图”（CardStudio:310/311）、设置中心各插件与流式/自动滚动/MVU/记忆/记录表开关、导出分类勾选（ExportPanel:51）。
- 滑块：温度（SettingsCenter:325）、字号 / 行高（TopBar:88/89）。
- 分段标签页：卡片工坊 rail、骰盘 tabs、Inspector tabs、预设阶段 tabs、设置中心 rail 导航——按钮形态的 tab 语义正确，保持。
- 列表选择：侧栏角色卡 / 对话行、开场白选择弹窗。

## 三、验收记录

- `npx tsc --noEmit`：退出 0。
- `npx vitest run`：7 个测试文件，48 例全部通过（数量未减少）。
- `npm run build`：`tsc --noEmit && vite build` 退出 0，61 模块打包成功。
- 版本号保持 `0.2.0`，未改回；未跑 release 打包；未碰 `%APPDATA%`；未做 git 操作；未动 `.verify/adopted/*`；未改 Rust 代码。

### 第二轮（控件落地）复验

- `npx tsc --noEmit`：退出 0。
- `npx vitest run`：7 个测试文件，48 例全部通过（数量未减少；本轮为纯展示层改造，未新增纯函数导出，未补测试）。
- `npm run build`：退出 0，61 模块，CSS 73.11 kB、JS 433.95 kB。
- 落地项：#1 进度滑块、#2 提示词 switch、#4 消息操作溢出菜单；#3 联网开关暂缓（待后端写入接口）。
