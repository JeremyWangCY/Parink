# Parink 0.4 前端 P1 可验收清单

> 基线：`13e6b20`（v0.3.5 之后，main）。核对时间 2026-12-02 17:10，当时工作区有 Parink 的未提交修复（`ime.ts` 新增、6 个组件与 4 个样式表改动），所以下面**「现在」一列都是基线值**，验收以修复后实测为准。
> 来源：`docs/ui-walkthrough-2026-12-02.md`（走查报告）
> 截图目录：`private/walk-2026-12-02/`（已 gitignore）

## 0. 先答一个问题：「?preview=1 下点工作台无响应」不存在

| 入口 | 实测 | 结论 |
|---|---|---|
| 桌面 1440×900：侧栏「工作台」 | 切到「可改造角色卡 3」列表，正常 | 有效 |
| 桌面：点卡片行 | 开出 `.workbench-dialog`，标题「工作台」 | 有效 |
| 移动 390×844：底栏第 3 项「工作台」 | 切到 bench 列表，3 行，每行 360.8×59.6 | 有效 |
| 移动：点行内 pill「工作台」（51.6×24.8） | **开出 `.workbench-dialog`** | 有效 |

- 移动端 pill 是 `<button class="mobile-chat-row">` 内部的 `<span class="pill">`（`MobileLibrary.tsx:353-359`），点击冒泡到行按钮。
- 四次操作控制台均 0 条报错；截图 `private/walk-bench-check/bench-desktop-open.png`、`bench-mobile-after-pill.png`。
- **判定**：入口没有失效，pill 也不是死标签；上轮「点工作台无响应」是我脚本点击落点的问题。**此项从 0.4 修复清单剔除**，不计 P1、不计 P2。

---

## 1. P1-1 移动端触控热区（4 处，不是 3 处）

| # | 位置 | 选择器 / 文件:行 | 现在 | 标准 |
|---|---|---|---|---|
| 1 | 移动端角色卡行「编辑 / 删除」 | `.mobile-card-tile-actions .icon-button`，`mobile.css:466` | 28×28 | ≥44×44 |
| 2 | 对话页 ⋮ 菜单项 | `.mobile-chat-menu button`，`mobile.css:954`（`padding:10px 14px`） | 162×38 | 高 ≥44 |
| 3 | 导出小说面板页脚「取消 / 导出」 | `.confirm-actions button`，`base.css:540`、`base.css:621` | 58×34 / 79×34 | 高 ≥44 |
| 4 | 左上抽屉菜单项（含「导出 EPUB」） | `.mobile-drawer-item`，`mobile.css:285`（`padding:11px 12px`） | 155×40 | 高 ≥44 |

**复现**：390×844 → ①「角色卡」分区看每张卡右上两个图标；②「对话」→ 进对话 → 右上 ⋮；③ ⋮ →「导出小说」；④ 左上「打开菜单与设置」抽屉。

**判定方法（可脚本化）**：
1. 390 视口下遍历 `button, [role=button], a, input, [onclick]` 的 `getBoundingClientRect()`，`min(width, height) >= 44`。
2. 例外白名单：纯文字链接、正文内锚点；被 ≥44 的父级按钮**完整包裹**的装饰标签（如工作台 pill，实际热区是整行 360.8×59.6）。
3. 视觉图标允许保持 16–20px，热区用透明外扩（`padding:8px; margin:-8px`）或 `min-height:44`，不许只放大图标导致排版跳动。
4. 相邻热区间距 ≥8px（`mobile-card-tile-actions` 现在是 `gap:4px`，改 44 后要复核不重叠）。

**通过标准**：390 视口四个页面状态下，上表 4 处全部 ≥44，且无相邻热区重叠（rect 不相交或间距 ≥8）。

---

## 2. P1-2 字号层级：96 处硬编码，实测 13 级

**基线数据**（`desktop/src/styles/*.css`，`font-size:\s*\d+(\.\d+)?px`）：

| 文件 | 处数 |
|---|---|
| `panels.css` | 72 |
| `base.css` | 14 |
| `chat.css` | 8 |
| `mobile.css` | 2 |
| **合计** | **96** |

token 定义在 `tokens.css:44-47`：`--fs-display:24 / --fs-title:16 / --fs-body:14 / --fs-help:12`。实测多出 10 / 11 / 11.5 / 12.5 / 13 / 13.5 / 15 / 20 / 22 共 9 个额外级别。

**判定方法**：
1. 静态：`styles/*.css` 里 `font-size:<数字>px` 计数 = 0。白名单只放 `tokens.css`（token 定义本身）。
2. 渲染：1440 与 390 两档，遍历所有可见文本节点取 `getComputedStyle().fontSize`，去重后 ≤4 个值，且集合 ⊆ {12,14,16,24}。

**通过标准**：静态计数 0 + 渲染去重 ≤4。建议同时加进 `npm run check`（`scripts/check-font-scale.mjs`），否则下次会回潮。

**注意**：`15px` 折 `--fs-title`(16) 会改变个别行高，需在 1440/390 各截图对比，不允许出现换行溢出或截断。

---

## 3. P1-3 中文输入法回车误提交（6 处）

基线调用点（`git grep` 于 `13e6b20`）：

| 文件:行 | 场景 |
|---|---|
| `DicePanel.tsx:344` | 骰盘公式输入 |
| `MobileLibrary.tsx:371` | 移动端新建世界书 |
| `Sidebar.tsx:274` | 桌面端新建世界书 |
| `Sidebar.tsx:322` | 会话重命名 |
| `VariableEditor.tsx:212` | 变量标签 |
| `WorldbookLibrary.tsx:272` | 世界书新建 |

`ChatComposer.tsx:218` 是 Ctrl+Enter，不受影响。

**判定方法**：
1. 有 `desktop/src/lib/ime.ts` 的 `isImeEnter()`（`isComposing || keyCode === 229`），6 处改用它；`ime.test.ts` 覆盖 isComposing、229、普通 Enter 三种输入。
2. 行为验证：聚焦每个输入框 → 派发 `compositionstart` → 派发 `keydown{key:'Enter', isComposing:true}` → **断言没有产生副作用**（无新骰点、无新建、无重命名、无新标签）。

**通过标准**：6 处全部走统一 guard，且行为验证 6/6 无副作用。

---

## 4. 390px 逐点验收表（每项都要数值 + 截图）

| # | 检查点 | 通过标准 | 证据 |
|---|---|---|---|
| 1 | 底栏 4 个 Tab | 每项 ≥44×44（现在 93.6×54.2 ✓），选中态唯一、切换不跳版 | 4 张分区截图 |
| 2 | 左上抽屉 | 触发器 ≥44；打开后焦点进抽屉、底部菜单不被底栏遮挡；点任一条目后抽屉关闭且动作生效 | 开/关 2 张 |
| 3 | 弹窗 | 导出小说、卡级设置、工作台：打开后页面不横向溢出，页脚按钮可见不被安全区盖住 | 每个 1 张 |
| 4 | 子页 | 卡级设置、世界书库、设置中心：顶部有返回、底部无重复返回；popstate 后状态正确 | 每个 1 张 |
| 5 | history.back 逐层 | 打开 n 层就 back n 次，逐层回退不跳过、不白屏、不退出应用；第 n 次回到主界面且底栏可用 | 逐层截图 + `history.length` |
| 6 | 横向溢出 | 每个状态 `documentElement.scrollWidth == clientWidth == 390` | 控制台数值 |
| 7 | 纵向滚动 | 非内容页（库/列表/设置/抽屉/菜单）`scrollHeight == innerHeight`；对话页允许滚 | 控制台数值 |
| 8 | 控制台 | 全动线 `error` + `unhandledrejection` + `console.error` = 0 | 采集数组 |
| 9 | 安全区 | 底栏与页脚按钮不被 home indicator 覆盖（`env(safe-area-inset-bottom)` 生效） | 截图 |

---

## 5. 退回规则

任一条不满足 → 退给 Parink 并带上：页面、选择器、实测数值、期望数值、复现步骤。**我不改实现**。

P2 不阻塞 0.4：工作台 pill 外观、对话空态缺下一步、`::-webkit-scrollbar`、`toSorted/structuredClone`、一次性 TypeError。
