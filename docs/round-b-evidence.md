# Round B · 验收条件取证矩阵（独立监督验收官）

- 被测树：`C:\Users\Laptop\GoRP-optimize`
- 对齐基线（只读）：`C:\Users\Laptop\GoRP`（Android Kotlin）
- 基线提交：`a3213c4`；本矩阵“基线状态”列取自该提交的树（`git show HEAD:<path>` 取证），**不含**工作树中进行中的 Round B WIP。
- 本轮契约：`docs/round-b-contract.md`；评分标准：`docs/round-b-judge-rubric.md`；历史审计：`GoRP-桌面版功能对照审计.md`（101 项：FULL 37 / PARTIAL 48 / MISSING 13 / UNVERIFIED 3；上一轮总分 0.80）。
- 复用脚本：`.verify/check.ps1`（只读，不跑构建、不碰 appdata、不改源码）。每轮交付后执行：
  ```powershell
  pwsh -NoProfile -File .verify\check.ps1
  pwsh -NoProfile -File .verify\check.ps1 -Json
  ```
- 判定从严口径：没有真实代码链路 / 真实 UI 入口 / 真实日志证据的一律 FAIL；不接受“文档写了”“TODO 占位”“写死状态”“api.ts 包装了但后端命令未注册且前端无人调用”。
- 硬约束：不改 `core/src`、`desktop/src`、`desktop/src-tauri/src` 下任何源码；不跑 release 打包；不碰 `%APPDATA%\dev.gorp.desktop`；不做 git 提交/回滚。

> 工作树提示：取证期间磁盘上存在 worker 并发写入的 Round B 在制文件（`agent.rs`、`webtools.rs`、`tags.ts`、`usage.rs`、`cardsetup.rs` 及若干已改源码）。本矩阵基线列以 `a3213c4` HEAD 为准；在制内容不计入基线 PASS，第二轮交付后由 `check.ps1` 对当前磁盘重新判定。

## 基线状态总表

| # | 验收条件 | 基线状态 | 一句话结论 |
| --- | --- | --- | --- |
| 1 | 请求体带 tools、解析 tool_calls，插件/联网/骰子工具进循环 | **FAIL** | 三协议请求体均无 tools；无 tool_calls 解析；无 agent 循环与 webtools |
| 2 | content/options/status/recap/think 标签解析，options 可点填输入框 | **FAIL** | 无 tags 解析模块；正文仅 HTML 消毒；options 无渲染、无点击回填 |
| 3 | 上下文窗口 + 字符预算裁剪 | **FAIL** | 无 trim_history/fit_budget；整段历史直塞 build_prompt |
| 4 | 阶段顺序对齐 Kotlin；plan_turn/update_tables 可达；无独立总结阶段 | **FAIL** | 单轮流式；独立 `maybe_auto_summary` 仍在；plan/update/settle/recall 未进自动链 |
| 5 | 卡级设置齐全；export_card/set_card_cover/delete_chat/delete_after 有真实 UI 入口 | **FAIL** | 后端无卡级设置读写；四个命令已注册但前端无调用入口 |
| 6 | 插件 manifest 保留并派发 tools；开关真实生效或移除；启用/禁用可操作 | **FAIL** | Manifest 丢弃 tools；无启用/禁用命令与开关；骰子/联网/记录表开关 Rust 不读 |
| 7 | 备份恢复事务安全（cards 目录与 DB 同事务/可回滚） | **FAIL** | 先删 cards 目录再开事务；文件复制在提交之后；无回滚快照 |
| 8 | 用量统计、对话重命名/删除、自动配图/图库聚合可用 | **FAIL** | 无 usage_log 落库与面板；重命名/删除无 UI；仅手动配图；图库只聚独立图 |
| 9 | 测试与构建证据晚于最后一次源码修改 | **FAIL** | 最新日志 21:23 早于基线提交 22:15 与在制源码 23:5x 之后；无本轮重跑证据 |
| 10 | NAI4.5 与 TTS 受外部端点限制须标 UNVERIFIED 且有真实错误证据 | **PARTIAL** | NAI 有连接拒绝记录；TTS 无真实端点错误捕获；无结构化 UNVERIFIED 标注 |

按规则：1–8 中任一条 FAIL → `verdict = reject`。基线 1–8 全部 FAIL，结论 **reject**。

---

## 1) 生成请求体带 tools 且解析 tool_calls；插件 tools 与联网/读网页工具进入循环

### 判定口径

- **算通过**：
  - core 层存在带工具表的流式入口（对齐 Kotlin `Agent.run`），OpenAI / Claude / Gemini 三种协议的请求体在工具表非空时携带 `tools`（含 `name/description/parameters`）；
  - 三种协议的回复都能解析出 `tool_calls`（名称 + 序列化参数 + 调用 id），结果以 tool 消息回灌并继续下一轮；有轮次上限、同参去重、单工具失败文本回灌不中断循环；
  - 内置 `web_search`、`fetch_url`、本地骰子与插件 manifest 声明的 tools 都能进入本轮工具表；
  - 后端有 agent 循环模块并被生成链路调用，模块在 `main.rs` 注册。
- **算不通过**：只有 `PromptMessage` 文本字段；请求体只有 `messages/content`；只解析正文；工具表为空写死；循环模块不存在或未被生成链调用；插件 tools 被丢弃。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
# 基线（HEAD）取证
git show HEAD:core/src/llm.rs | Select-String -Pattern 'tools|tool_calls|stream_with_tools'
git show HEAD:core/src/model.rs | Select-String -Pattern 'ToolSpec|ToolCall|tool_calls|tool_result'
git show HEAD:desktop/src-tauri/src/main.rs | Select-String -Pattern 'mod agent|mod webtools'
Get-ChildItem desktop\src-tauri\src -Filter *.rs | Select-String -Pattern 'web_search|fetch_url|ToolKind|tool:'
# 当前树复跑（第二轮用）
pwsh -NoProfile -File .verify\check.ps1
```

### 基线状态（a3213c4）：**FAIL**

- `core/src/llm.rs`：OpenAI 请求体 `:47-49` 只带 `messages`；Claude `:109-112` 只带 `messages`；Gemini `:165-167` 只带 `contents/parts/text`；全文无 `tools`、无 `tool_calls`、无 `stream_with_tools`。
- `core/src/model.rs:172-175`：`PromptMessage` 仅 `role/content`；无 `ToolSpec`、`ToolCall`、`tool_result`/`assistant_calls` 构造器。
- `desktop/src-tauri/src/`：HEAD 无 `agent.rs`、无 `webtools.rs`；`main.rs:3-12` 模块清单无 agent/webtools；无 web_search/fetch_url/骰子工具派发。
- `desktop/src-tauri/src/plugin.rs:22-26`：HEAD `Manifest { id, name, permissions, hooks, hosts }`，无 `tools` 字段。
- Kotlin 对齐点：`chat/Agent.kt:39`（tools 入参）、`:54`（工具往返循环）；`chat/Tools.kt:262/273/365/429`（三协议 tool_calls 解析/回灌）；`chat/ChatEngine.kt:864`（pluginTools）、`:905-911`（writeTools + pluginTools 进 agent）；`data/web/WebTools.kt:12/17`。

### 修好标准（must_fix）

1. `core/src/model.rs`：新增 `ToolSpec { name, description, parameters }`、`ToolCall { id, name, arguments }`；`PromptMessage` 增加 `assistant_calls(content, calls)`、`tool_result(call_id, name, result)` 构造器与 `tool_call_id/name` 字段。
2. `core/src/llm.rs`：新增 `stream_with_tools(config, messages, tools, cancel, on_delta)`；工具表非空时三协议请求体附 `tools`；分别解析 OpenAI `message.tool_calls[].function`、Claude `content[].type=="tool_use"`、Gemini `parts[].functionCall`；返回 `{ text, calls, usage }`。旧 `stream_model` 保留为空工具表退化路径。
3. `desktop/src-tauri/src/agent.rs`（新模块）：循环上限 6 轮（对齐契约 §4），`(name, arguments)` 去重，单条结果截 8000 字，工具失败把错误文本回灌模型；`ToolKind = WebSearch | FetchUrl | RollDice | Plugin{plugin_id, tool_name}`。
4. `desktop/src-tauri/src/webtools.rs`（新模块）：`web_search`（DuckDuckGo HTML/lite 双端）、`fetch_url`（公网正文提取），20s 超时，拒绝内网/回环/非 http(s)，失败原文回给模型。
5. `main.rs` 注册 `mod agent; mod webtools;`；`commands.rs` 生成链以 `agent.run` 替代单轮 `stream_model`；插件 manifest tools 与内置工具合并进工具表。
6. 验证：`Select-String -Path core/src/llm.rs,core/src/model.rs -Pattern 'stream_with_tools|ToolSpec|ToolCall|tool_calls'`；`cargo test -p gorp-core`；补一个桩工具的循环往返单测（模型连续两轮发 tool_call → 回灌 → 出正文）。

---

## 2) content/options/status/recap/think 标签解析，options 可点填入输入框

### 判定口径

- **算通过**：存在独立标签解析模块，统一识别 `content/options/status/recap/think/plan` 及 Kotlin 旧写法别名；未闭合标签按纯文本留在正文；`content` 存在时正文只取块内；options 逐行/逐 `<option>` 抽取。渲染层把 status/recap/think/plan 分段展示；options 变成可点候选 chip，点击把文本填入 composer 草稿框（不是只显示文本）。
- **算不通过**：无解析模块；正文只做 HTML 消毒/正则；options 仅在数据结构里留字段、UI 不渲染；chip 点击不回填输入框。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
git show HEAD:desktop/src/lib/api.ts | Select-String -Pattern 'parseReplyTags'
git show HEAD:desktop/src/components/MessageContent.tsx | Select-String -Pattern 'options|status|recap|think|parseReply'
git show HEAD:desktop/src/components/ChatView.tsx | Select-String -Pattern 'option|chip|fillDraft'
Test-Path desktop\src\lib\tags.ts
```

### 基线状态（a3213c4）：**FAIL**

- HEAD 无 `desktop/src/lib/tags.ts`；`types.ts:89` 虽有 `options` 字段但无消费方。
- `MessageContent.tsx:32` 仅 `displayText(...)`，`:43` `sanitizeHtml` 后 `dangerouslySetInnerHTML`；无 status/recap/think/plan 分段，无 options 抽取。
- `ChatView.tsx` HEAD 无 option chip、无 `fillDraft`；候选行动只存在于 `StoryPanel.tsx:34-35` 手动 textarea。
- Kotlin 对齐点：`chat/Tags.kt:112`（options 抽取）；`chat/ChatEngine.kt:1488`（options 并入下一轮历史）；`ui/MessageList` 行动候选 chips。

### 修好标准（must_fix）

1. 新建 `desktop/src/lib/tags.ts`：导出 `ReplyTags { content, options, status, recap, think, plan }` 与 `parseReplyTags(raw)`；别名表对齐 Kotlin `Tags.kt` ALL/HIDE；未闭合标签留纯文本；补 `tags.test.ts` 覆盖 content 块内优先、options 多行、未闭合、别名四种情形。
2. `MessageContent.tsx`：消费 `parseReplyTags`，status 状态栏、recap/plan/think 折叠块；正文走 `BodyBlock` 既有 HTML/面板逻辑。
3. `ChatView.tsx`：assistant 末楼非忙碌时渲染 options chips，`onClick={() => fillDraft(option)}` 回填 composer；与记忆选项合并去重（沿用既有 `memoryOptions` 通路）。
4. 验证：`Select-String -Path desktop/src/components/*.tsx -Pattern 'parseReplyTags|fillDraft'`；`npx tsc --noEmit`；手工回复含 `<options>` 两行 → chips 出现 → 点击填入草稿。

---

## 3) 上下文窗口 + 字符预算裁剪

### 判定口径

- **算通过**：core 层有按“最近 N 轮窗口 + 字符预算”的整层裁剪（不截半条消息）；卡级窗口/预算进入生成链；长对话不会把整段历史直塞模型。
- **算不通过**：历史全量传入；只有前端字数显示；裁剪函数不存在或未被生成链调用。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
git show HEAD:core/src/prompt.rs | Select-String -Pattern 'trim_history|fit_budget|DEFAULT_CHAR_BUDGET|window'
git show HEAD:core/src/preset.rs | Select-String -Pattern 'pub fn build_prompt|window|budget'
git show HEAD:desktop/src-tauri/src/commands.rs | Select-String -Pattern 'all_messages|build_prompt|trim_history'
```

### 基线状态（a3213c4）：**FAIL**

- `core/src/prompt.rs` HEAD：无 `trim_history`、无 `fit_budget`、无 `DEFAULT_CHAR_BUDGET`、无窗口参数。
- `core/src/preset.rs:246`：`build_prompt(...)` 签名无窗口/预算入参。
- `commands.rs:623` `store.all_messages(chat_id)` 取全量；`:684` `build_prompt(&card, &history, ...)` 整段传入；生成链无任何裁剪。
- Kotlin 对齐点：`chat/ChatEngine.kt:837`（`windowStart`）、`:841`（`fitBudget`）；`data/Stages.kt:227-237`（默认字符预算 48000）。

### 修好标准（must_fix）

1. `core/src/prompt.rs`：新增 `trim_history(history, window: u32, char_budget: usize)`，从最旧消息整条丢弃直到窗口与预算同时满足；`DEFAULT_CHAR_BUDGET = 48_000`；不允许从中间截断单条消息。
2. `commands.rs` 生成链：读取卡级窗口/预算，在 `build_prompt` 前对 `history_full` 调 `trim_history`；预留阶段级预算差异（write/review/plan 可各取预算档位）。
3. 补单测：超长历史裁剪后条数与字符数达标、最新一轮不被裁掉。
4. 验证：`Select-String -Path core/src/prompt.rs,desktop/src-tauri/src/commands.rs -Pattern 'trim_history|fit_budget|DEFAULT_CHAR_BUDGET'`；`cargo test -p gorp-core`。

---

## 4) 阶段顺序对齐 Kotlin；plan_turn/update_tables 可达；禁止独立总结阶段

### 判定口径

- **算通过**：自动生成链顺序为 构思(plan) → 回忆(recall) → 正文(write, agent 工具循环) → 评审(review) → 落楼(append) → 变量结算(settle) → 填表(update_tables，含按 `summaryEvery` 写纪要) → afterReply 钩子；`plan_turn`、`update_tables` 要么在自动链内被调用，要么前端按钮真实可达；`maybe_auto_summary` 式独立总结阶段移除，纪要职责并入填表阶段。
- **算不通过**：单轮流式后直接落楼；独立总结阶段仍在生成链末尾；plan/update/settle 只是孤立命令或 api 包装；无 recall 步骤。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
git show HEAD:desktop/src-tauri/src/commands.rs | Select-String -Pattern 'maybe_auto_summary|generate\(|auto_review|finish_turn|after_reply|settle_variables|plan_turn|update_tables|recall'
git show HEAD:desktop/src-tauri/src/extras.rs | Select-String -Pattern 'fn plan_turn|fn update_tables'
git show HEAD:desktop/src/lib/api.ts | Select-String -Pattern 'planTurn|updateTables'
```

### 基线状态（a3213c4）：**FAIL**

- `commands.rs` HEAD 生成链：`:623` 全量历史 → `:642-648` 拼 note → `:684 build_prompt` → `:700 stream_model` 单轮 → `:731 auto_review` → `:755 finish_turn` → `:799 maybe_auto_summary`（独立总结）→ `:800 after_reply`。
- 独立总结：`commands.rs:553 maybe_auto_summary`（`:570 all_messages` 取楼数，默认 `memory_every=12` 触发），`:799` 在生成链内调用；`summarize_range` 为独立记忆阶段。
- `extras.rs:151 plan_turn`、`:318 update_tables`：命令已在 `main.rs:180/184` 注册，但 HEAD 生成链不调用，前端也无 `api.planTurn/api.updateTables` 包装（HEAD `api.ts` 无此两项）。
- `settle_variables`：`commands.rs:1016` 为独立命令，仅 `Inspector.tsx:71` 手动调用；自动链不结算。无 recall 步骤。
- Kotlin 对齐点：`ChatEngine.kt:867 plan` → `:870 Recall` → `:905-911 agent.run(writeTools+pluginTools)` → `:919 review` → `:925 append` → `:926-931 PlanLog/Review` → `:932 afterReply`（结算 + 填表 + 回复）→ `:934 autoAudit`。

### 修好标准（must_fix）

1. 重排 `commands.rs::generate` 链：`plan_turn_inner` → recall（记忆/人物/设定注入）→ `agent.run` 正文 → `auto_review` → `finish_turn` 落楼 → `settle_variables` → `update_tables`（表数据 + 按 `summaryEvery` 写纪要）→ `after_reply` 钩子。
2. 删除生成链末尾的 `maybe_auto_summary` 调用；纪要写入并入 `update_tables`（对齐 Kotlin afterReply 语义）；`summarize_range` 仅保留为手动记忆整理入口。
3. `plan_turn`/`update_tables` 必须可达：优先进自动链；若保留手动按钮，`api.ts` 包装须在 tsx 有真实点击调用。
4. 验证：通读 `generate` 函数顺序无回跳；`Select-String -Path desktop/src-tauri/src/commands.rs -Pattern 'plan_turn|update_tables|settle_variables|maybe_auto_summary|recall'`；生成一轮长对话核对 PlanLog/Review/变量/表格/纪要落库顺序。

---

## 5) 卡级设置（窗口/篇幅/人称/检定/阶段模型）齐全；四个死命令有真实 UI 入口

### 判定口径

- **算通过**：卡级设置含 窗口轮数、篇幅(wordsMin/wordsMax)、人称、检定开关、各阶段模型选择；后端有读写命令并注册，前端卡片设置面板有表单控件可存可改，且设置真实进入请求（裁剪窗口/篇幅约束/人称提示/检定行为/阶段模型选择）。`export_card`、`set_card_cover`、`delete_chat`、`delete_after` 四个命令在 tsx 有真实控件入口（按钮/菜单），点击调用对应 api 包装。
- **算不通过**：设置只在 core 结构里定义、无后端读写；后端命令未注册；前端只有 api.ts 包装无调用；控件写死或不绑状态；四个命令无人调用。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
git show HEAD:desktop/src-tauri/src/main.rs | Select-String -Pattern 'card_settings|export_card|set_card_cover|delete_chat|delete_after'
git show HEAD:core/src/store.rs | Select-String -Pattern 'card_settings|save_card_settings'
git show HEAD:desktop/src/lib/api.ts | Select-String -Pattern 'cardSettings|exportCard|setCardCover|deleteChat|deleteAfter'
git show HEAD:desktop/src/components/CardStudio.tsx | Select-String -Pattern 'window|words|person|checks|stageModel'
git show HEAD:desktop/src/App.tsx,desktop/src/components/Sidebar.tsx | Select-String -Pattern 'exportCard|setCardCover|deleteChat|deleteAfter'
```

### 基线状态（a3213c4）：**FAIL**

- 卡级设置：HEAD 无 `cardsetup.rs`；`store.rs` 无 `card_settings`/`save_card_settings`；`main.rs:99-213` 无 `card_settings_get/save`；`api.ts` HEAD 无 `cardSettingsGet/Save`；`CardStudio.tsx:124` 仅性格/场景，`:137` 世界书扫描深度/Token 预算，无窗口/篇幅/人称/检定/阶段模型控件。
- 四个命令后端已实现并注册，但前端无入口：
  - `extras.rs:391 export_card`（注册 `main.rs:186`，`api.ts:76 exportCard`）——HEAD tsx 无调用；
  - `extras.rs:615 set_card_cover`（注册 `main.rs:194`，HEAD `api.ts` 无包装）——无入口；
  - `commands.rs:513 delete_chat`（注册 `main.rs:121`，`api.ts:44 deleteChat`）——HEAD tsx 无调用；
  - `extras.rs:408 delete_after`（注册 `main.rs:188`，`api.ts:74 deleteAfter`）——HEAD tsx 无调用。
- Kotlin 对齐点：`ui/CardSetupSheet.kt:131-159`（窗口/篇幅/人称/检定/阶段模型表单）；`data/CardSetups.kt Setup`。

### 修好标准（must_fix）

1. `core/src/store.rs`：`card_settings(card_id)` / `save_card_settings(card_id, settings)` 持久化 `CardSettings { window, words_min, words_max, person, checks, stage_models, auto_illustrate }`；设置随卡导出/备份回灌。
2. `features.rs`（或 `commands.rs`）：`card_settings_get` / `card_settings_save` 命令并在 `main.rs` 注册；生成链读取设置：窗口进裁剪、篇幅进提示词约束、人称进系统提示、检定控制骰子/检定段、阶段模型覆盖对应阶段 profile。
3. `CardStudio.tsx`：新增设置分区表单（数字输入/下拉/开关），绑定 `cardSettingsGet/cardSettingsSave`；阶段模型下拉列出可用 profile。
4. UI 入口补齐：对话行菜单加 重命名(`renameChat`)、删除(`deleteChat`)；卡片菜单加 导出(`exportCard`)、设封面(`setCardCover/importCardCover`)；剧情裁剪入口加 `deleteAfter`。每个入口必须有 tsx `api.<wrapper>` 调用与对应注册命令。
5. 验证：`Select-String -Path desktop/src-tauri/src/main.rs,desktop/src/components/*.tsx -Pattern 'card_settings_get|card_settings_save|exportCard|setCardCover|deleteChat|deleteAfter'`；逐一手动点击四个入口确认命令到达后端。

---

## 6) 插件 manifest 保留并派发 tools；骰子/记录表/联网开关真实生效或移除；启用/禁用可操作

### 判定口径

- **算通过**：manifest 解析保留 `tools`（name/description/parameters，保留内置名占用校验与 tools 权限声明）；插件工具经 `tool:<name>` 事件回跑沙箱并把结果交回模型循环；存在 `plugin_set_enabled` 命令并注册，前端插件行有启用/禁用开关真实调用；骰子/记录表/联网/配图开关要么被 Rust 分支真实读取生效，要么从设置与 UI 移除（不留写死开关）。
- **算不通过**：Manifest 丢弃 tools；工具不派发；无启用/禁用命令或 UI；开关只写进设置白名单、Rust 从不读取；插件保存时 enabled 写死 true。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
git show HEAD:desktop/src-tauri/src/plugin.rs | Select-String -Pattern 'tools|tool:|enabled|set_enabled'
git show HEAD:desktop/src-tauri/src/features.rs | Select-String -Pattern 'plugin_dice|plugin_tables|plugin_search|illustration_enabled|fn save_plugin|enabled'
git show HEAD:desktop/src/components/SettingsCenter.tsx | Select-String -Pattern 'pluginSetEnabled|savePlugin|deletePlugin|enabled'
Get-ChildItem desktop\src-tauri\src -Filter *.rs | Select-String -Pattern 'setting\("plugin_|setting\("illustration_enabled"'
```

### 基线状态（a3213c4）：**FAIL**

- `plugin.rs:22-26` HEAD Manifest 无 `tools`；解析段丢弃 tools/version/description；无 `tool:` 派发事件；`main.rs` 无 `plugin_set_enabled`。
- `features.rs:599 save_plugin`，`:604` `"enabled": data.get("enabled")...unwrap_or(true)` 写死默认启用；`SettingsCenter.tsx:217-218` 仅保存/删除插件，无启用禁用开关（`:157` 的 toggle 属于预设条目，不是插件）。
- 开关白名单：`features.rs:54 illustration_enabled`、`:74 plugin_dice`、`:75 plugin_tables`、`:76 plugin_search`；Rust 读取仅 `memory_enabled`、`table_enabled`、`plugin_script`（`commands.rs` 脚本分支），骰子/记录表/联网/配图开关在后端无消费分支。
- Kotlin 对齐点：`data/Plugin.kt:82/100`（tools 解析）；`chat/PluginHost.kt:129`（工具进 host）；`chat/Builtin.kt`（WEB/DICE/SCRIPT 内置工具）。

### 修好标准（must_fix）

1. `plugin.rs`：Manifest 增加 `tools: Vec<ToolSpec>`、`version`、`description`；`parse_tools` 校验每项为对象、名称不占用内置工具名、声明 `tools` 权限；工具表经 agent 循环 `ToolKind::Plugin` 派发，结果走 `tool:<name>` 事件回跑沙箱。
2. 新增 `plugin_set_enabled(name, enabled)` 命令（持久化 enabled，禁用插件不进提示钩子与工具表），`main.rs` 注册；`SettingsCenter` 插件行加开关调用 `api.pluginSetEnabled`。
3. 开关三选一落定：`plugin_dice`（骰子工具入循环）、`plugin_tables`（记录表分支）、`plugin_search`（联网工具准入）要么在 Rust 分支真实读取生效，要么从白名单与设置 UI 移除；`illustration_enabled` 必须被生成后配图分支读取。
4. 验证：`Select-String -Path desktop/src-tauri/src/plugin.rs,desktop/src-tauri/src/main.rs,desktop/src/components/SettingsCenter.tsx -Pattern 'tools|plugin_set_enabled|pluginSetEnabled'`；装一个声明 tools 的测试插件，模型轮次里出现该工具调用并回灌结果。

---

## 7) 备份恢复事务安全（cards 目录与 DB 同事务/可回滚）

### 判定口径

- **算通过**：恢复前把线上 `cards/` 目录与库文件（含 `-wal/-shm/-journal`）整体挪到可回滚快照目录；DB 快照恢复在事务内；文件复制失败或任一步报错都把快照原样挪回，不出现“目录已删、库没换上”的空窗；成功后保留回滚目录路径供留存；有失败回滚单测。
- **算不通过**：先删 cards 目录再开事务；文件复制在事务提交之后；失败只删临时目录、不回滚原数据；无快照/无单测证明。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
git show HEAD:core/src/store.rs | Select-String -Pattern 'restore_json|remove_dir_all|transaction|copy_files'
git show HEAD:core/src/backup.rs | Select-String -Pattern 'restore_json|copy_files|rollback|transaction|remove_dir_all'
```

### 基线状态（a3213c4）：**FAIL**

- `store.rs` HEAD `restore_json`：`:466-470` 先 `fs::remove_dir_all(root/cards)` 并重建目录，`:472` 才 `conn.transaction()`；`:491-497` 卡片文件在事务循环内写入，文件系统失败不触发 DB 回滚。
- `backup.rs:131 store.restore_json(&snapshot)` → `:132 copy_files(&work, store.root())` 在 DB 事务提交之后；`:134` 清理临时目录；全程无 rollback/快照目录，冲突策略缺失。
- Kotlin 对齐点：`data/Backup.kt:145-152`（恢复前把现有数据挪到 `cache/rollback`，失败移回）。

### 修好标准（must_fix）

1. `backup.rs`：恢复阶段二建立 `store.root()/rollback/<timestamp>/`，把线上 cards/ 与 `gorp.db`（含 `-wal/-shm/-journal`）整体移入；DB 快照在事务内恢复；`copy_files` 纳入同一失败保护；任一步失败把 rollback 目录原样挪回并返回错误；成功保留 rollback 目录并回传路径。
2. `store.rs::restore_json`：cards 目录删除/重建必须在有快照兜底的流程内；补单测：恢复中途失败（如模拟文件写入报错）后原库与原卡片目录完好。
3. 验证：`Select-String -Path core/src/backup.rs,core/src/store.rs -Pattern 'rollback|transaction|remove_dir_all'`；`cargo test` 覆盖失败回滚用例；手工导入一个损坏包，确认原数据未丢。

---

## 8) 用量统计、对话重命名/删除、自动配图/图库聚合可用

### 判定口径

- **算通过**：用量按阶段/模型落库（输入/缓存/输出 token、耗时、首 token 耗时、工具调用次数），有汇总命令与前端用量面板展示；对话重命名、删除在 UI 可达；按卡级设置在回复后自动配图；图库聚合当前对话插图与独立生成图（跨对话可浏览）。
- **算不通过**：无 usage_log 表/落库/汇总命令/面板；重命名删除仅后端命令无 UI；配图只有手动按钮；图库只列独立图，不聚对话插图。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
git show HEAD:core/src/store.rs | Select-String -Pattern 'usage_log|record_usage|usage_summary'
git show HEAD:desktop/src-tauri/src/main.rs | Select-String -Pattern 'usage_stats|list_all_illustrations'
git show HEAD:desktop/src/lib/api.ts | Select-String -Pattern 'usageStats|renameChat|deleteChat|listAllIllustrations'
git show HEAD:desktop/src/App.tsx | Select-String -Pattern 'generateIllustration|renameChat|deleteChat|usageStats'
git show HEAD:desktop/src-tauri/src/illustrations.rs | Select-String -Pattern 'fn list_'
```

### 基线状态（a3213c4）：**FAIL**

- 用量：HEAD `store.rs` 无 `usage_log` 表、无 `record_usage`/`usage_summary`；`main.rs` 无 `usage_stats`；`Inspector.tsx:157` 只有预览 tokens 数，无 token 总量/调用次数/耗时/首 token 面板；`api.ts` HEAD 无 `usageStats` 包装。
- 对话管理：`rename_chat` 注册 `main.rs:120`、包装 `api.ts:43`；`delete_chat` 注册 `main.rs:121`、包装 `api.ts:44`；HEAD `App.tsx`/`Sidebar.tsx` 无调用（`Sidebar.tsx:40` 仅删角色卡，`:46-47` 对话行只选中）。
- 配图：`App.tsx:218` 仅手动 `generateIllustration`；无回复后自动触发；`illustration_enabled`/自动配图设置 Rust 不读；`illustrations.rs:94 list_illustrations` 按对话取图；HEAD 无 `list_all_illustrations`；图库面板只聚合独立生成图。
- Kotlin 对齐点：`data/Meter.kt:18-45`（用量落库）；`data/UsageReader.kt`（汇总读取）；`data/Illustrator.kt`（afterReply 自动配图）。

### 修好标准（must_fix）

1. `store.rs`：幂等迁移建 `usage_log` 表（at/chatId/stage/model/inputTokens/cachedTokens/outputTokens/millis/firstTokenMillis/toolCalls）；`record_usage` 在生成/工具循环落库；`usage_summary(chat_id?, limit)` 汇总。
2. 新增 `usage_stats` 命令并注册；前端用量面板（Inspector 或侧栏）调 `api.usageStats`，按阶段/模型展示 token、次数、耗时、首 token。
3. 对话行菜单接入 `renameChat`、`deleteChat`（删除前确认，联动清理插图/表格/记忆）。
4. 回复后按卡级自动配图设置触发插图；新增 `list_all_illustrations` 聚合对话插图与独立文档图进图库；`api.listAllIllustrations` 包装接 tsx 图库面板。
5. 验证：`Select-String -Path core/src/store.rs,desktop/src-tauri/src/main.rs,desktop/src/components/*.tsx -Pattern 'usage_log|usage_stats|usageStats|renameChat|deleteChat|list_all_illustrations'`；跑一轮对话核对用量落库、自动配图生成、图库可见跨对话插图。

---

## 9) 测试与构建证据晚于最后一次源码修改（cargo test / tsc / NSIS 打包日志）

### 判定口径

- **算通过**：Round B 改动完成后重跑 `cargo test --workspace`（或 `-p gorp-core`）、`cargo check`、前端 `npx tsc --noEmit`（含 vite build）、NSIS 打包；日志留存仓库内且**最新日志时间晚于最新源码修改时间**；日志可复现（含环境/命令）。
- **算不通过**：日志早于最后源码修改；只有历史绿测；声称构建通过但无日志；release 打包在本轮禁止执行，证据以 check/test/tsc 日志为准。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
Get-ChildItem core\src,desktop\src,desktop\src-tauri\src -Recurse -File -Include *.rs,*.ts,*.tsx |
  Sort-Object LastWriteTime -Descending | Select-Object -First 5
Get-ChildItem -File -Filter *.log | Sort-Object LastWriteTime -Descending | Select-Object -First 10
pwsh -NoProfile -File .verify\check.ps1   # C9 自动比对新鲜度与标记
```

### 基线状态（a3213c4）：**FAIL**

- 最新源码修改时间晚于全部日志：在制源码最晚 23:5x–00:0x；仓库根最新日志 `.build-installer-plugin.log` 21:23:38；`desktop/dist` 产物 22:13:51；基线提交 `a3213c4` 22:15。
- 历史日志仅作参考（不能作为本轮证据）：`.test-core-next.log` 18:37 记录 43 passed；`.check-next.log` 18:43 Finished；`.build-ui-final.log` 17:41 tsc+vite；`.build-installer-plugin.log` 21:23 NSIS bundle。
- 本轮冻结/在制文件（`usage.rs`、`cardsetup.rs`、`lib.rs`、`api.ts`、`types.ts` 及各在制源码）之后无任何重跑记录。

### 修好标准（must_fix）

1. 全部代码改动落定后依次执行并把输出存为仓库根日志（带时间戳文件名）：
   - `cargo test --workspace`（core 单测：裁剪/标签/插件/备份回滚/用量汇总）；
   - `cargo check`（tauri 侧无告警残留）；
   - `cd desktop; npx tsc --noEmit` 与 `npm run build`（vite 产物）；
   - NSIS 打包日志（如本轮契约允许；本轮默认不跑 release，留存 check/tsc 证据即可）。
2. 确认最新日志 mtime > 最新源码 mtime；日志内可见 test result / tsc 无错 / 打包产物路径。
3. 验证：`.verify/check.ps1` C9 两项 PASS；证据文档记录日志路径与时间。

---

## 10) NAI4.5 与 TTS 若受外部端点限制必须标 UNVERIFIED 且有真实错误证据

### 判定口径

- **算通过**：受外部端点/Key 限制未能实测的项（NAI 4.5 出图、TTS 语音）在证据文档与 UI 状态里明确标 `UNVERIFIED`；每项附真实捕获的错误证据（连接拒绝/超时退出码、HTTP 状态码 + 响应体片段、空服务/空 Key 的实际报错）；不做假成功、不吹未实测项。
- **算不通过**：未标注不可验证；只有“需要配置 Key”的静态说明、无真实端点尝试记录；声称成功但无成功或失败证据。

### 取证命令

```powershell
cd C:\Users\Laptop\GoRP-optimize
Get-ChildItem docs -Recurse -File | Select-String -Pattern 'UNVERIFIED|未实测|未验证|不可验证|exit 7|MODEL_NOT_AVAILABLE|401|402|429|语音服务返回|超时'
Select-String -Path core\src\imagegen.rs,desktop\src-tauri\src\commands.rs -Pattern 'api_key|endpoint|401|Err|语音服务返回'
```

### 基线状态（a3213c4）：**PARTIAL**

- 已有阻塞记录：`docs/desktop-parity-plan.md:147` NAI TCP 超时阻塞；`:154` `image.novelai.net:443` 连接拒绝（curl exit 7，无可用代理）；`:162` TokenRhythm `MODEL_NOT_AVAILABLE`（gpt-image-1）；`:155/:171` TTS `tts_services` 为空、未存 Key。审计报告将 C1（NAI）/C5（TTS）标 UNVERIFIED。
- 代码错误路径存在：`imagegen.rs:93-94` 空 Key、`:121` 通用错误、`:139` 401；`commands.rs:330-335` TTS 空端点/空模型/空 Key 报错，`:362/:386/:415` 非 2xx 回传状态与响应片段。
- 缺口：无结构化 `UNVERIFIED` 状态（UI/证据 schema 未区分“通过/不可验证/失败”）；TTS 没有一次真实端点尝试的错误捕获（仅静态“先登记服务/Key”）；日志中无 NAI/TTS 实际请求记录。

### 修好标准（must_fix）

1. 在证据矩阵/设置状态里把 NAI 4.5、TTS 明确标 `UNVERIFIED`，注明阻塞原因（网络/代理/Key/服务目录）。
2. 补真实错误证据：对每个被阻塞端点保留一次实际尝试记录（curl 退出码或 HTTP 状态 + 响应体前 300 字）；TTS 至少要有一次带空/错配置的实际调用报错，而不是静态文案。
3. 未取得成功证据前，UI 不得显示“已连通/可用”；成功路径也需留存返回样本。
4. 验证：`docs` 内两条 UNVERIFIED 标注各自挂一条真实错误证据；`.verify/check.ps1` C10 两项 PASS。

---

## 附录 A：第二轮交付后复核流程

1. 只读核对磁盘：`git status --short`、源码/日志 mtime。
2. 跑 `pwsh -NoProfile -File .verify\check.ps1 -Json`，逐条比对机器判定与人工证据。
3. 人工补充机器无法判定项：UI 点击是否回填、命令是否真到达后端、错误事件是否落库、外部端点证据真伪。
4. 输出严格 JSON 到 `.verify/supervisor-round.json`：
   ```json
   {"round":"B","criteria":[{"id":1,"status":"PASS|FAIL|PARTIAL","evidence":["file:line …"],"must_fix":"…"}],"blocking_issues":["…"],"verdict":"ship|reject","notes":"…"}
   ```
5. `blocking_issues` 每条写成 worker 可直接执行的动作：改哪个文件、加什么、怎么验证；1–8 任一 FAIL → `verdict=reject`。

## 附录 B：基线取证快照（HEAD a3213c4 关键行号）

| 项 | 文件:行号 | 事实 |
| --- | --- | --- |
| 请求体无 tools | `core/src/llm.rs:47-49,109-112,165-167` | 三协议仅 messages/contents |
| 消息模型无工具字段 | `core/src/model.rs:172-175` | 仅 role/content |
| 历史全量直塞 | `desktop/src-tauri/src/commands.rs:623,684,700` | all_messages → build_prompt → stream_model |
| 独立总结阶段 | `commands.rs:553,799` | maybe_auto_summary 在生成链末尾 |
| 孤立计划/填表命令 | `extras.rs:151,318` | 已注册，自动链/前端均不调用 |
| 孤立结算命令 | `commands.rs:1016` | 仅 Inspector 手动 |
| 死命令后端实现 | `extras.rs:391,408,615`；`commands.rs:513` | export_card/delete_after/set_card_cover/delete_chat |
| 插件 Manifest 无 tools | `plugin.rs:22-26` | id/name/permissions/hooks/hosts |
| 插件 enabled 写死 | `features.rs:599,604` | unwrap_or(true) |
| 开关白名单未被 Rust 读 | `features.rs:54,74,75,76` | illustration_enabled/plugin_dice/tables/search |
| 恢复先删目录 | `core/src/store.rs:466-470,472` | remove_dir_all 在 transaction 之前 |
| 文件复制在提交后 | `core/src/backup.rs:131,132` | restore_json → copy_files，无 rollback |
| 无用量落库 | `core/src/store.rs`（无 usage_log） | 无 record_usage/usage_summary |
| 无重命名/删除 UI | `Sidebar.tsx:40,46-47` | 仅删卡、对话行选中 |
| 仅手动配图 | `App.tsx:218` | generateIllustration 手动按钮 |
| 标签未解析 | `MessageContent.tsx:32,43` | displayText + sanitizeHtml |
| 图库仅独立图 | `illustrations.rs:94` | list_illustrations 按对话，无跨对话聚合 |

---

## Round B 修复后状态（第二段复核，2026-11-17 00:26 取证）

复核方式：重跑 `.verify/check.ps1 -Json`（pwsh 7.6.4，只读，不跑构建、不碰 appdata），再对当前磁盘文件逐条人工读码核验；证据以 `file:line` 为准，不采信交付转述。基线对照 `a3213c4`。

### 修复后状态总表

| # | 验收条件 | 复核状态 | 一句话结论 |
| --- | --- | --- | --- |
| 1 | tools/tool_calls 循环 + 插件/联网/骰子工具 | **PASS** | 三协议 tools 体与 tool_calls/usage 解析齐备；agent 6 轮循环装配内置+插件工具并接进生成链 |
| 2 | 标签解析 + 选项回填 | **PASS** | `tags.ts` 8 例单测；status/recap/plan/think 分块渲染；chips 点击回填草稿并聚焦 |
| 3 | 窗口 + 字符预算裁剪 | **PASS** | `trim_history` 48000 字符整层裁剪；`fit_budget` 保留 system 与最后两轮；生成链接入 |
| 4 | 阶段顺序；plan/update 可达；无独立总结阶段 | **PASS** | plan→trim→write(agent)→review→落楼(内嵌 MVU 结算)→填表(纪要)→reply→自动配图；`maybe_auto_summary` 零引用；plan/update 经 inner 函数可达 |
| 5 | 卡级设置 + 四个死命令 UI 入口 | **PASS** | 窗口/篇幅/人称/纪要周期/自动配图/阶段模型有真实控件与读写回读；导出/封面/改名/删除/删楼入口齐。**注：检定开关 Round B 仅可存可改、有 UI，生成链尚未消费（不注入检定规则、不解析 `<check>` 结果），Round D 修复中** |
| 6 | 插件 manifest tools + 开关 + 启停 | **PASS** | manifest 保留 tools 并按 `tool:<name>` 派发；三开关真实读键生效；启用/禁用 checkbox 落库；`plugin_mcp` 零残留 |
| 7 | 备份恢复事务安全 | **PASS** | 只读暂存→rollback 快照→挪库/恢复/拷贝→失败补偿挪回；落库前不再先删 cards 目录；3 个回滚/损坏包单测 |
| 8 | 用量统计 / 改名删除 / 自动配图 / 图库聚合 | **PASS** | `usage_log` 分阶段落库+面板；跨对话图库分组；自动配图阶段受卡级与全局开关门控 |
| 9 | 测试/构建证据晚于末次源码 | **PASS** | 末次源码 00:22:20；测试 00:23:12（69+8 全绿）、check 00:23:13、UI 00:23:30、tsc 00:26:18、NSIS 00:26:02，安装包 3,999,150 字节 |
| 10 | NAI4.5 / TTS 外部限制标 UNVERIFIED + 真实错误证据 | **PARTIAL（UNVERIFIED）** | 文档留有 NAI 连接拒绝(exit 7)/MODEL_NOT_AVAILABLE/TTS 无 Key 真实阻塞记录；缺结构化 UNVERIFIED 状态与 TTS 一次真实端点错误捕获；非阻断 |

结论：1–8 无 FAIL → **ship**；C10 为外部端点 UNVERIFIED 项，不阻断本轮。

### 逐条证据与观察

#### C1 PASS · 工具循环

- `core/src/llm.rs:13` `stream_with_tools`；三协议 tools 体 `:89 / :187 / :286`；`tools.is_empty()` 不写 tools；tool_calls 解析 `:537 / :636 / :680`；usage 解析尾包；tool 消息映射 `:374-375 / :411 / :416 / :450 / :455`；单测 `:989-1082`。
- `core/src/model.rs:175 / :207 / :233 / :241`：`tool_calls` / `assistant_calls` / `ToolSpec` / `ToolCall`（含 `raw` 保留非法参数原文）。
- `desktop/src-tauri/src/main.rs:4` `mod agent`、`:13` `mod webtools`；`commands.rs:1054` 生成链调 `agent::run`。
- `commands.rs:584` `build_write_tools`：`web_search` 受 `plugin_search` 门控 `:587`、`fetch_url` `:612`、`roll_dice` 受 `plugin_dice` 门控 `:593`、插件工具 `:638-643`；派发器 `plugin_tool :658-673`（`plugin.rs::run_tool`）、`roll_dice :687`。
- `agent.rs:23` `MAX_TOOL_ROUNDS=6`、`:25` `RESULT_LIMIT=8_000`、`:121` usage 累计；同 (name,args) 去重、单工具失败文本回灌不中断循环（模块头注释 `:4-5`）。
- `webtools.rs:12` 20s 超时；`:57 / :63-64` 拒绝私网/回环/非 http(s)；单测 `:336` `rejects_private_and_loopback`。
- `plugin.rs:31 / :166 / :250 / :474 / :530`：Manifest 保留 tools；`enabled_plugin_tools` 过滤；`run_tool` 按 `tool:<name>` 事件进沙箱。

#### C2 PASS · 标签解析与选项回填

- `desktop/src/lib/tags.ts:109` `parseReplyTags`；别名映射 `:22-25`；块嵌套/首个闭合规则 `:31 / :127-137`；`tags.test.ts` 共 8 例。
- `MessageContent.tsx:32` 消费解析结果；`:40` status、`:41` content、`:42` recap、`:43` plan、`:44` think 折叠块。
- `ChatView.tsx:220` 解析 options、`:222` `fillDraft`（写入草稿并 `composerRef.focus()`）、`:349-352` chips 渲染与点击回填。

#### C3 PASS · 上下文窗口与字符预算

- `core/src/prompt.rs:4` `DEFAULT_CHAR_BUDGET=48_000`；`:77` `trim_history`（整层裁剪、不截半、跳过空层）；单测 `:246-311`。
- `core/src/preset.rs:334` `fit_budget`；`:349` system 与最后两轮永不裁；单测 `:1014-1039`。
- `commands.rs:965` 生成链 `trim_history(&history_full, settings.window(), DEFAULT_CHAR_BUDGET)`。

#### C4 PASS · 阶段编排

- `commands.rs` 自动链：`plan_turn_inner :927`（失败仅记 error 事件、不阻断正文 `:949-960`）→ `trim_history :965` → `agent::run :1054` → `auto_review :1123` → `finish_turn :1177`（内嵌 MVU 变量结算 `:1863-1897`，落楼时提交变量）→ `run_due_fill :1229`（`update_tables_inner :812` + 按 `summaryEvery` 门控的 `summarize_range :849` 纪要）→ `plugin::after_reply :1231` → 自动配图 `:1233 / :1242`。
- 独立 `maybe_auto_summary` 全树零引用；`plan_turn`/`update_tables` 经 `extras.rs:189` 等 inner 函数可达，前端包装 `api.ts:140 / :142` 在位。
- 分阶段用量落库：plan `:940`、write `:1085`、review `:1110/:1138/:1154/:1168`、update `:825/:853`、image `:1246`。
- 观察（非阻断）：未单独复刻 Kotlin `Recall.of` 从构思文本抽取被引表格行并合并绿灯的细分步骤；召回事实由世界书激活（`preset.rs:281` `worldbook::activate`）+ 长期记忆 `summary_context`（`commands.rs:1012`）+ 表格上下文 `:1013` 注入正文。独立 `settle_variables :1469` 与手动 `summarize_range :1372/:1532` 命令保留，但自动链已内嵌结算与到期纪要，不构成独立总结阶段。

#### C5 PASS · 卡级设置与命令入口

- 后端：`store.rs:1000 / :1005` `card_settings/save_card_settings`；`features.rs:321 / :329`；`main.rs:212 / :213` 注册。
- `CardStudio.tsx` 状态 `:24-31`；控件：窗口 `:299`、纪要周期 `:300`、篇幅下限/上限 `:301-302`、人称 `:304-309`、检定开关 `:310`、自动配图 `:311`、阶段模型 `:314`；读取 `:109`、保存 `:172`、回读校验 `:173`。
- **检定开关 Round B 未被生成链消费（如实记录，不得视为已生效）**：`checks` 字段落库于 `core/src/cardsetup.rs:62`（访问器 `:83-84`），前端 checkbox 在 `CardStudio.tsx:310`；但生成链（`commands.rs` / `preset.rs` / `prompt.rs`）未读取 `settings.checks()` 注入检定规则，前端也无 `<check>` 结果解析；独立骰盘 `DicePanel.tsx` 的手动掷骰与该开关无关。该子项留待 Round D：检定规则真实注入提示词、`<check>` 结果落对话数据、关闭时完全不解析。
- 命令入口：`exportCard :201`、`importCardCover :215`、`setCardCover :233`；`Sidebar.tsx:60` `renameChat`、`:71` `deleteChat`；`App.tsx:217` `deleteAfter`；`main.rs:211` `import_card_cover` 注册。

#### C6 PASS · 插件系统

- `plugin.rs:441` `plugin_set_enabled`，`:452` 写文档内 `enabled` 字段（不恒 true）；`main.rs:210` 注册；`SettingsCenter.tsx:569-576` 开关落库并回刷，`:599` checkbox 绑定 `enabledMap`。
- 开关读键：`commands.rs:587` `plugin_search`、`:593` `plugin_dice`、`:1223` `plugin_sheets`；前端开关行 `SettingsCenter.tsx:588` 骰子、`:589` 记录表、`:590` 联网，均经 `saveSetting` 持久化。
- Manifest 保留 version/description/tools 并校验 `tools` 权限（`plugin.rs:162-166`）；`plugin_mcp` 全树零残留。

#### C7 PASS · 备份恢复事务安全

- `backup.rs:107` `restore_backup`：阶段一只读校验+解压临时目录 `:121-149`；阶段二建 `rollback/<ts>/` `:156`，`move_live_to_rollback :160` → `reopen :161` → `restore_json :162` → `copy_files :163`；失败 `restore_from_rollback :170` 补偿挪回并清理；成功保留 rollback `:177`。
- `store.rs:431` `restore_json`；`:449-451` 落库前不再先删 cards 目录（仅 `create_dir_all`）；事务 `:453`；`:1121` `move_live_to_rollback`、`:1141` `restore_from_rollback`。
- 单测：`backup.rs:705` Android 包恢复、`:767` 损坏包原数据可读、`:794` 失败后 rollback 还原 cards 与库。
- 观察（非阻断）：卡片文件在事务循环内写出（`store.rs:472-478`），文件系统写入不由 SQL 事务回滚，由 rollback 快照 + 失败补偿兜底；如需更强一致性，可改为先落暂存目录、提交成功后原子替换。

#### C8 PASS · 用量、对话管理、配图与图库

- `store.rs:1362` `usage_log` 表、`:1375` 索引、`:1058` `record_usage`、`:1080` `usage_summary`；`features.rs:341` `usage_stats` → `:348`；`main.rs:214` 注册。
- 面板：`Inspector.tsx:66 / :180-195`（调用/输入/缓存/输出/工具调用/总耗时 + 最近 8 轮）；`SettingsCenter.tsx:804` 全量用量。
- 图库聚合：`illustrations.rs:111` `list_all_illustrations`；`GalleryGroup :95-98` 按 chatId 分组带标题/卡名；`main.rs:216` 注册；`SettingsCenter.tsx:717` 刷新。
- 自动配图：`commands.rs:1233` 卡级 `auto_illustrate()` 门控、`:1235` 全局 `illustration_enabled`、`:1242` `illustrate_message`。
- 对话重命名/删除：`Sidebar.tsx:60 / :71`。

#### C9 PASS · 测试与构建证据新鲜度

- 末次源码 mtime：`App.tsx 00:22:20`（`core/src`、`desktop/src`、`desktop/src-tauri/src`、`desktop/public` 递归最大）。
- 证据日志：`.test-round-b.log 00:23:12`（core 69 passed / desktop 8 passed / 0 failed）；`.check-round-b.log 00:23:13`（`Finished dev` 0.62s）；`.build-ui-round-b.log 00:23:30`（vite 1600 modules，built 2.85s）；`.tsc-round-b.log 00:26:18`（`TSC_EXIT=0`，0 行输出）；`.build-installer-round-b.log 00:26:02`（release 1m56s → makensis → `GoRP_0.1.0_x64-setup.exe` 3.81 MiB）。
- 安装包 `target/release/bundle/nsis/GoRP_0.1.0_x64-setup.exe`：3,999,150 字节，LastWriteTime 2026-11-17 00:26:02，由当前树重打。全部证据晚于末次源码修改。

#### C10 PARTIAL（UNVERIFIED）· NAI4.5 / TTS 外部端点

- 真实阻塞记录（`docs/desktop-parity-plan.md`）：`:147` NAI `image.novelai.net` TCP 超时、无测试图；`:154` `image.novelai.net:443` 连接拒绝（curl exit 7）、本机无代理；`:162` TokenRhythm `MODEL_NOT_AVAILABLE: gpt-image-1`；`:171` TTS 无服务 Key。
- 代码错误路径在位：`commands.rs:328` `speak_text`；静态前置校验 `:331 / :335 / :338`；三提供商请求与状态错误捕获 `:362-375`（Gemini）、`:386-402`（MiniMax）、`:415-421`（OpenAI 兼容）；`imagegen.rs:94` NAI Key 前置校验、`:42-45` 非成功状态分类。
- 缺口（非阻断，列入后续）：
  1. 未在数据面/设置界面给出结构化 `UNVERIFIED` 标注，现仅以文档“未实测/未验证/阻塞”表述；
  2. TTS 缺一次真实端点尝试的错误捕获记录（本机无语音服务 Key，`tts_services` 为空，未发起真实请求）；
  3. NAI 真实出图未验证（网络/代理阻塞）。
- 判定说明：未出现“假成功”声明；外部端点不可达属环境限制，按 R5 标 UNVERIFIED，不计入本轮阻断。
---

## Round D 复核（2026-11-17 01:14 取证）

本轮范围：检定（`checks`）真实注入 + 解析 + 掷骰落库；`<recall>` 构思召回。复核方式同前：重跑 `.verify/check.ps1 -Json`（pwsh 7，只读）+ 人工读码，证据以 `file:line` 为准。Round B 记录的“检定开关未被生成链消费”缺口，本轮已闭环，见下。

### D 增量总表

| # | 项 | D 状态 | 结论 |
| --- | --- | --- | --- |
| 4 | 召回（表行切片） | **PASS**（含已声明边界） | `<recall>` 解析 → 按 row_id/单元格核对 → 命中行注入 write note；未识别仅后端日志；纪要索引召回未做（能力边界） |
| 5 | 检定 `checks` 端到端 | **PASS** | 开启时规则段注入提示词；落楼前解析 `<check>` 真实掷骰并落 dice 文档；关闭时注入与解析双跳过 |
| 9 | D 轮证据新鲜度 | **PASS** | 末次源码 01:11:07；test/check/tsc/ui/unittest/installer 日志均晚于源码 |

### 三点结论

#### 1. `settings.checks()` 真假分支：发出的 prompt 真有差别；关闭时完全不走 `<check>` 解析

- **开启注入**：`commands.rs:1102-1105` `if settings.checks() { note.push_str(&check_note(&feature.sheets)) }`；规则段 `check_note :648-658`，属性清单来自 `check_attributes(sheets) :649` → `extras.rs:854-874`（记录表列名提取，取不到回退 `DEFAULT_CHECK_ATTRS`）。
- **note 入 prompt 链路**：`:1121` `note: Some(note).filter(...)` → `:1134 build_prompt` → `preset.rs:649-654` system 注入、`:766-767` tail 追加。
- **关闭跳过解析**：`:1288-1292` `if settings.checks() { process_checks(...) } else { text }`；`parse_check_tags` 全树唯一调用点在 `process_checks :701`。关闭时：不拼规则段、不解析标签、不掷骰、不写 dice 文档。
- **默认值**：`core/src/cardsetup.rs:83-84` `checks().unwrap_or(true)`；显式 `Some(false)` 关闭（测试 `:192`）。
- **边界观察（非阻断）**：关闭时模型若仍写出 `<check>`，原文留在落楼文本里，不解析也不剥离；取消时部分文本落楼路径 `commands.rs:1372` 不经过 `process_checks`。

#### 2. 掷骰结果真实落进对话数据，前端骰志可见；不存在“只在日志、没落库”

- **落库**：`roll_check_tag :661-691`；`:687-689` `store.doc_put("dice", &id, &result.expression, &data.to_string())`。JSON 形状 `:672-686`：`chatId / kind="check" / attribute / expression / total / rolls / kept / modifier / dc / success / margin / mode / at`。
- **读取路径**：`dice_log :1554-1568`，按 `chatId` 过滤 `:1560`、按 `at` 倒序、截 50 条；注册 `main.rs:128`；前端 `api.diceLog api.ts:107`；`DicePanel.tsx:22` 打开即刷新，`:58` 骰志 tab 渲染 kind/expression/total/at。
- **正文可见**：可读替换文本 `:708-714`（`检定：属性 DC{n} → 点数 成功/失败`）原位替换 `:727`，随 `finish_turn :1293` 落楼提交。
- **失败路径**：解析/掷骰失败 `:716-723` 发 error 事件，不写 dice 文档（无可落结果），正文保留“掷骰失败”说明。
- **观察（非阻断）**：dice 记录按 `chatId` 归集，无 `messageId` 关联；无法从文档反查某条骰属于哪条消息，但消息正文已带可读结果。

#### 3. `<recall>` 未识别项：**是**，只在 `eprintln` 里，前端看不到

- 未识别 `recall_unknown` 仅经 `eprintln! commands.rs:1056-1065`（`:1063` “；认不出：…”）；该块无 `emit`、无 doc 写入、无前端事件。
- 命中行 `recall_lines` 注入 write note `:1086-1088`，同样不向前端发事件；构思回前端前由 `recall_strip` 剥离 `<recall>`（`extras.rs:188`、`:898-912`）。
- **已声明能力边界**：`resolve_recall extras.rs:986-1026` 只按表行 `row_id`（`:997-1000`）或单元格精确匹配（`:1001`）；纪要摘要无编码索引 id，纪要索引召回未实现；本轮不等同完整复刻 Kotlin `Recall.of`。
- **测试**：`extras.rs:1033-1088` `round_d_tests` 5 例——check 标签带模式/DC 解析 `:1034`、缺 DC 记 error 不 panic `:1046`、recall 括号不拆分 `:1054`、strip 剥标签 `:1065`、按 id/单元格命中并报 unknown `:1074`。

### D 轮证据新鲜度

- 末次源码：`extras.rs 01:11:07`（`commands.rs 01:08:38`）。
- `.test-round-d.log 01:12:32`：core 69 passed / desktop 13 passed / 0 failed；`.check-round-d.log 01:12:33` `Finished dev` 0.64s，0 warning / 0 error；`.tsc-round-d.log 01:12:44` `TSC_EXIT=0`；`.build-ui-round-d.log 01:12:52` `tsc --noEmit && vite build`，1600 modules，built 2.82s；`.unittest-round-d.log 01:12:54` vitest 2 files / 12 passed；`.build-installer-round-d.log 01:14:47` release 1m32s → makensis → bundle 3.83 MiB；安装包 `GoRP_0.1.0_x64-setup.exe` 4,010,965 字节，01:14:47。全部证据晚于末次源码修改。

### D 轮结论

1–8 无 FAIL；C10 维持 PARTIAL / UNVERIFIED（NAI/TTS 外部端点未实测，非阻断）。**verdict = ship**。
---

## Round E 复核（2026-11-17 07:58 取证）

本轮范围（用户点名的三件事）：纪要索引召回（C8）、检定语义对齐 Kotlin COC（C5/C8）、真实 GUI 点测。复核口径同前：`file:line` + 重跑日志 + 真实点测截图。

### E 增量总表

| # | 项 | E 状态 | 结论 |
| --- | --- | --- | --- |
| 1 | 纪要稳定编码 + `<recall>` 纪要索引命中 | **PASS（新增超集能力）** | `Summary` 加 `code`（`S{from:04}`），旧文档加载即补码；`<recall>` 先按纪要编码宽容命中（`S0012`/`s12`/`12`/`纪要S0012`），未命中不编造 |
| 2 | 检定语义对齐 Kotlin COC | **PASS** | 1d100；`roll<=5` 大成功 / `roll>=96` 大失败 / 否则 `roll+mod<=门槛`；门槛按难度（普通=target、困难=target/2、极难=target/5）；难度用 `<check 难度=…>` 标签门槛；结果文本与 Kotlin `CheckRoller` 同构 |
| 3 | 关闭检定开关：注入+解析双跳过，残留 `<check>` 剥离 | **PASS** | `process_checks(..., enabled=false)` 直接 `strip_check_tags` 不掷骰；开标签/闭标签/未闭合一律剥净，不留裸标签 |
| 4 | 旧 Kotlin 卡级设置回流 | **PASS（新增）** | `cardsetup::load` 在 `extensions.gorpSettings` 缺失时用 `setups/<cardId>.json`（Kotlin 形态）seeding；已有 gorpSettings 时以新设置为准 |
| 5 | 真实 GUI 点测 | **PASS（7 项通过 / 1 项部分 / 1 项未点测）** | 详见 `.verify/round-e-gui-record.md` 与 `.verify/gui-test/shots/*.png` |
| 6 | E 轮证据新鲜度 | **PASS** | 末次源码 `core/src/dice.rs 08:27:06`；test/check/tsc/unittest/installer 日志 08:28:21–08:31:00，全部晚于源码 |
| 7 | 手动骰盘 UI 与 COC 后端同步（第 2 轮修改） | **PASS** | 骰盘检定页改为 目标值 + 难度（普通/困难/极难），固定 1d100，结果卡消费 `tier/grade/text`；旧 `1d20/优势/劣势` 与快捷骰式钮移除；真实点测掷 47 vs 困难门槛 25 → 失败，骰志与 dice 文档一致 |

### 1. 纪要编码与 `<recall>` 命中的实现落点

- `core/src/memory.rs:10` `Summary { from, to, text, code }`（`code` 带 `#[serde(default)]`，旧 JSON 缺字段不报错）；`:21` `code_for(from)` → `format!("S{:04}", from)`；`:100` `put_summary` 新写入置码、同楼重写不重编；`:120` `ensure_codes` 旧纪要补码；`:129` `summary_by_code` 宽容匹配（忽略大小写与非字母数字，`S0012/s12/12/纪要S0012` 均命中，空串与未知编号不命中）；`:136/:143` `from_value / from_json_str` 入口。
- 加载接线：`desktop/src-tauri/src/features.rs:486-489` `load_memory` 走 `ChatMemory::from_json_str`，旧 memory 文档打开即补码并随下次保存持久化。
- 召回匹配：`extras.rs:1040 eq_ci / :1044 contains_ci / :1048 render_row / :1058 find_row`（三级：整条 id `表格/<表名>/<行号>` → 标题/别名整名忽略大小写 → 子串模糊且**唯一**命中）；`:1106 resolve_recall(plan, tables, memory)` 先 `memory.summary_by_code(key)` 命纪要，命中即跳过表格匹配；纪要段渲染 `【第 from–to 楼纪要】`；未命中进 unknown，不编造。
- 注入：`commands.rs:1067-1082` 解析并记日志；`:1103-1105` 纪要段 `【相关记忆·纪要】`；`:1107-1109` 表行段沿用 Kotlin `Recall.note` 文案。
- 离线单测：core `memory.rs` 3 例（`put_summary_assigns_stable_code`、`legacy_summary_without_code_is_backfilled_on_load`、`summary_by_code_matches_tolerant_forms_and_misses_unknown`）；desktop `extras.rs:1146` 起 9 例（检定 4 + 召回 5，含 `resolve_recall_matches_summary_by_code`、`resolve_recall_unknown_not_fabricated`）。

### 2/3. 检定 COC 口径与关闭双跳过

- `core/src/dice.rs:217 Tier / :237 Grade / :287 difficulty_threshold / :292 grade_of / :305 tier_of / :320 CheckOutcome / :343 check_outcome`：`roll<=5` 大成功、`roll>=96` 大失败、否则 `roll+modifier<=threshold` 成功；门槛 普通=target、困难=target/2、极难=target/5（整除下限 1）；成功等级按**原始目标值**：`total<=target/5` 极难、`<=target/2` 困难、否则普通；文本 `（检定：属性 d100=roll±mod 难度 ≤门槛 → 等级）`。既有 `roll/check/opposed` 未改。
- 解析：`extras.rs:785 CheckTag(attribute/target/difficulty/mode/error)`、`:802 normalize_difficulty`（困难/hard、极难/极限/extreme，其余按普通）、`:811 parse_check_tags`（认 `DC`/`target`/`目标值`、`难度`/`difficulty`）、`:870 strip_check_tags`（先删 `</check>` 再删开标签含未闭合）。
- 落库与替换：`commands.rs:661 roll_check_tag`（`dice::roll("1d100")` + `check_outcome`，落 `attribute/roll/modifier/target/threshold/difficulty/tier/grade/success/margin`）；`:709 process_checks(..., enabled)` 关闭时只剥离不掷骰；`:648 check_note` 改 COC 口径；调用点 `:1308-1314` 传 `settings.checks()`。
- 前端手动骰子命令同步：`extras.rs:520 dice_check` 改 1d100 + COC 档位，返回字段向后兼容并新增 `target/threshold/difficulty/tier/grade/text`。
- 离线单测：core `dice.rs` 6 例（大成功、大失败、按原目标值分档、门槛整除、文本清洗+修正值、修正值影响判定）；desktop 4 例（标签解析、剥离开/闭/未闭合、脏标签不 panic、COC 档位文本）。

### 4. 旧 Kotlin 卡设置回流

- `core/src/cardsetup.rs:153 load`：`extensions.gorpSettings` 键存在即以新设置为准（`:159-165`）；缺键时 `:166 legacy_setups(..).unwrap_or_default()`；`:171 legacy_setups` 读 `root/setups/<cardId>.json`：`checks → checks`、`image(true) → auto_illustrate`、`person FIRST/SECOND/THIRD → first/second/third`；`imageStyle` 与未知键忽略；坏 JSON/缺失静默回落默认。`save` 行为不变（只写 gorpSettings，legacy 文件只读）。
- 单测 4 例：`legacy_only_card_seeds_from_kotlin_setups`、`existing_gorp_settings_take_precedence_over_legacy`、`missing_or_corrupt_legacy_falls_back_to_default_without_panic`、`save_persists_gorp_settings_and_leaves_legacy_bytes_untouched`。

### 5. 真实 GUI 点测（详见 `.verify/round-e-gui-record.md`）

- 方式：Tauri WebDriver 不可用（release 无 devtools、msedgedriver 附着到无关 Edge 实例），改用 WebView2 CDP 直连真实 app webview（`http://127.0.0.1:9222/json/list` → `tauri.localhost`），页面内 JS 点击 + `Page.captureScreenshot` 取真实渲染帧；测试用构建临时开了 `additionalBrowserArgs` 调试端口，**该行已回滚**，交付包用干净源码重打。
- 通过 7 项：选项回填（4 个 chip，点击后 `textarea.value` 逐字相等且未发送）、卡级设置保存后回读（`checks` 布尔 + `window=12` 数字，关重开后一致，且 `card.json` 的 `extensions.gorpSettings` 落盘 `"window": 12`）、对话重命名（侧栏 + `chats.title` 同步）、对话删除（新建会话后删除，回到 1 会话，原 7 条消息未受影响）、插件启停（`plugin_search` 写 `settings`、`smoke-test` 的 `enabled` 反转并回读）、用量面板（空态渲染与实际无 usage 记录一致）、插图库抽屉（`0 张` + 空态文案 + 关闭后元素消失）。
- 部分 1 项：换封面（图库路径）——内联选择器展开并正确显示「图库还没有独立生成图」，真实换封面因图库无独立生成图未点测。
- 未点测 1 项：导出单卡 JSON / 从本地图片更换封面——走 Tauri 原生文件对话框（`CardStudio.tsx:193 saveDialog` / `:210 pickFile`），CDP 无法驱动系统对话框，本机 `computer_use_tool` 的 `cu` 平面返回 `40003 method not supported for plane cu`、`mac_computer_use_tool` 回「Subagent 暂不支持操作电脑相关操作」。仅有「入口渲染正常、点击无报错、后端命令存在」（`extras.rs:495 export_card`、`:744 import_card_cover`）。按口径标 **PARTIAL(UNVERIFIED)**，不写成通过。
- 数据安全：点测前整目录备份 `%APPDATA%\dev.gorp.desktop.round-e-backup-20261117-071721`（35 文件，`gorp.db` SHA256 `12E7CB…3E4440`）；测试后关闭 app、按备份逐文件还原，校验 `MISMATCH 0 / EXTRA 0 / MISSING 0`、`gorp.db` SHA256 回到基线；用户原有备份目录未删除。

### 6. E 轮证据新鲜度与产物

- 末次源码 `core/src/cardsetup.rs 07:53:23`（`tauri.conf.json 07:53:21` 为回滚动作）。
- `.test-round-e.log 08:28:21`：core **83 passed** / desktop **19 passed** / 0 failed；`.check-round-e.log 08:28:25` `Finished dev` 3.16s，0 warning；`.tsc-round-e.log 08:28:30` `TSC_EXIT=0`；`.unittest-round-e.log 08:28:32` vitest **3 files / 20 passed**（新增 `lib/dice.ts` 纯函数 8 例）；`.build-installer-round-e.log 08:31:00` release 2m12s → makensis → `GoRP_0.1.0_x64-setup.exe` **4,017,342 字节 @ 08:31:00**。
- 静默安装（`/S` 退出码 0）→ `%LOCALAPPDATA%\GoRP\gorp-desktop.exe` 11,892,224 字节 @ 08:30:54；启动冒烟：进程存活 10s+、窗口标题 `GoRP`、内存 32.8MB，随后关闭并再次还原用户数据（`MISMATCH 0 / EXTRA 0 / MISSING 0`，`gorp.db` SHA256 回到 `12E7CB…3E4440`）。

### 7. 第 2 轮修改（手动骰盘 COC 对齐 + 文本空格修正）

- 前端：`desktop/src/lib/dice.ts`（新）纯函数 `COC_DIFFICULTIES/normalizeDifficulty/difficultyLabel/checkHeadline/checkDetail`；`DicePanel.tsx` 检定页改「目标值 + 难度（普通/困难/极难）」、`api.diceCheck(chatId, '1d100', target, difficulty)`，结果卡优先渲染后端 `text`；`types.ts:99-105` `DiceCheck` 补 `target/threshold/difficulty/tier/grade/text/attribute` 可选字段；`dice.test.ts` 8 例。
- 后端文案：`core/src/dice.rs:368-377` 属性名为空时不再拼分隔空格（实测文本曾为 `（检定： d100=47 …`，修后为 `（检定：d100=47 …`）；单测 `empty_attribute_text_has_no_stray_space`。
- 真实点测（`.verify/round-e-gui-record.md` 第 10 项）：目标值 50 / 难度 困难 → 掷骰 47，界面显示 `困难 / 47 / （检定： d100=47 / 困难 ≤25 → 失败）`，骰志 `1d100：1 次 · 平均 47.0`，DB `documents(kind=dice)` 落 `dc=50 / target=50 / threshold=25 / difficulty=困难 / tier=失败 / margin=-22`；截图 `27-30`。

### E 轮仍未闭环 / 继续标 UNVERIFIED

1. 导出单卡 JSON、从本地图片更换封面：原生对话框不可自动化，端到端未点测（PARTIAL）。
2. 用量面板非空渲染（各阶段 token/耗时/首字延迟）未点测：本机无可用模型凭据，不做真实计费调用。
3. NAI 4.5 真实出图、TTS 三厂商真实朗读：仍只有连接层 401/404/405 证据（`.verify/endpoint-probe.log`），标 UNVERIFIED。
4. `<recall>` 纪要召回在真实用户数据上无法点测：本机两个 memory 文档 `summaries` 均为 0 条，只有离线单测覆盖。
5. 召回未识别 key 仍只进后端日志，前端不可见（既有观察，未变）。