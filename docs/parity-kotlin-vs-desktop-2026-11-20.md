# Kotlin ↔ GoRP 桌面端 功能差异核对（2026-11-20）

基线：`archive/kotlin-android` 标签下的 132 个主源文件（chat 44 / ui/chat 16 / ui/settings 14 / data/llm 10 / data/card 7 / plugin 6 / 其它）。
方法：先按模块做行为级探针（不是按类名比对），再对差异点逐个读两侧源码确认。凡本文写「一致」的都有 file:line。

## 一、确认一致（且比旧审计记录更完整）

| 能力 | Kotlin | GoRP | 结论 |
|---|---|---|---|
| 工具调用 | `chat/Agent.kt` 提供通用 registry，由 `ChatEngine` 注入具体工具 | `agent.rs:34` `ToolKind` 已有 12 类：WebSearch / FetchUrl / RollDice / Plugin / ListBook / ReadEntries / SearchBook / ReadVariables / ReadTable / RecallHistory / ThreadOpen / ThreadClose | 一致。**旧审计「无查书/本地工具」已过期** |
| 骰子 | `Dice*.kt`（检定/对抗/必成/必败/无、COC+DND、难度、平局规则、检定建议表、选项表+交互列） | `core/src/acu_dice.rs`（`CHECK_TABLE`、`parse_check_cmd`、`table_chips`、`merge_options`）+ `dice.rs` | 一致 |
| 记录表调度 | `TableSchedule.kt`：卡级覆盖 > 表级频率 > 周期默认 > 下限 | `sheets.rs:172` `resolved_frequency` 同优先级 | 一致 |
| 剧本层 / 帧调用 | `ScriptLayer.kt`、`CardFrames.kt`、`FrameCalls.kt`、`JsSandbox.kt` | `ScriptOverlay.tsx` + `CardFrame.tsx` + `frames.rs` + `sandbox.rs`（WebView 隐藏窗口跑同一份 runtime.js/plugin-runtime.js） | 一致（实现路径不同） |
| 插图后端 | 五家服务 | `imagegen.rs` `ImageFamily` 3 族 + `ImageBackend` 5 家（openai / sd_webui / comfyui / novelai / gemini） | 一致；参考图 / image2img / LoRA 两侧都没有 |
| 预设模型字段 | `Preset.kt:26-47`：prompts/sampling/wiFormat/scenarioFormat/personalityFormat/newChatPrompt/newExampleChatPrompt/squash | `preset.rs:157-168` 字段一一对应（GoRP 还多解析 `injection_depth/order`） | 一致 |
| 思考强度 / 上下文窗口 | `Thinking.kt`：`apply`、`gemini`、`claudeBudget = maxTokens×share (≥1024)`、`fit(contextSize-maxTokens)`、`guess(model)` | `llm.rs:24-95`：`parse_reasoning` 五档、`claude_thinking_budget`（share 0.1/0.25/0.5/0.95）、`gemini_budget 1024`、`fit_context_window`、`guess_context_size` | 一致 |

## 二、口径差异（会改变行为，不是命名差异）

### 1. 记忆快照的「楼层键」口径不同（设计差异，不是错位 bug）

- Kotlin：`MemoryStore.kt:15` 注释写明「完整变量快照（**at 楼序**）」，`TableSnapshot(at, data)`，`tablesAt(at) = lastOrNull { it.at <= at }`（第 95 行）。
- GoRP：写快照时传的是**消息 id**——`extras.rs:855`、`extras.rs:1217`、`extras.rs:1252`、`commands.rs:3127` 全是 `message.id`。
- **复核结论（2026-11-20 二次核对）**：GoRP 内部整套都是 id 口径，自洽——写入用 id、`memory.rs:66` 用 id 判存活、`commands.rs:1509 last_filled_floor` 按 `message.id == snapshot.at` 命中、`commands.rs:3107 tables_before(message.id)`、`state_bundle.rs:40 remap_memory(id_map)` 导入时按 id 重映射。所以**不是 bug，是两端不同的键约定**。
- 实际风险只有一处：真要从「楼序键」的数据源（Android 备份里的记忆）迁进来，`at` 会被当成消息 id，从而在加载时被 `memory.rs:66` 当孤儿丢掉。当前 Android 备份走的是 `gorp-desktop-docs.json`（桌面自己写、id 口径），所以暂时没有实际故障；后接 Android 端时要补一层 seq→id 换算。
- 附带现象：库里有历史遗留快照 `at=18`（该对话只有 7 楼），它在下次 `load_memory` + 保存时会被自动清掉。

### 2. 落楼后的并行度

- Kotlin `ChatEngine.kt:475-497`：`coroutineScope { summarize ‖ runPlugins ‖ illustrate }`，三路并行（纪要 / 插件 afterReply / 插图）。
- GoRP `commands.rs`：`plan → 正文 → auto_review → run_due_fill → 自动配图` **全程串行**。
- 影响：一轮里多一个插图/插件就多等一倍；不是正确性问题（旧文档已记这个取舍）。

### 3. 纪要阶段归属（按你的 #18 要求故意不同）

- Kotlin 有独立 `summarize`（`ChatEngine.kt:486`，仅当 `memory.entries` 非空时跑）。
- GoRP 按 #18 把纪要并进填表阶段，不再单开总结调用。**这条不算缺陷，是需求。**

### 4. 填表频率的归属

- Kotlin：卡级 `CardSetups.fillEvery`。
- GoRP：全局设置键 `fill_every`（后端）。功能可用，但卡级粒度缺失。

### 5. Turn 缓存（已补，2026-11-20）

- Kotlin `TurnCache.kt`：按「消息 id + 内容哈希」缓存每楼 Turn，注释写明「一楼几万字时 `Mvu.forPrompt` 要跑整段正则……叠加起来就是平方级开销」。
- GoRP 原状：全仓无等价缓存，`mvu::for_prompt` 在 `preset.rs:385`（提示词装配，逐楼）+ `booktools.rs:367/404/419`（查书扫历史）被反复调用。
- 现状：已在 `core/src/mvu.rs` 增加 `PromptTextCache`（id + 内容哈希 + 容量上限 4096，LRU 淘汰）与进程内共享实例 `shared_prompt_cache()`，三处热点路径全部改走缓存；`message_id <= 0`（未落盘）不缓存。新增两条单测（命中/失效、容量上限与跳过未落盘）。

## 三、GoRP 侧的自家缺陷（与 Kotlin 无关，本轮实测发现）

1. 带脚本层的卡：脚本层 iframe 整块白底压住深色界面（已定位为 WebView2 沙箱 iframe 的底板，未修）。
2. 打开对话不落到底部，看到空白（**已修**：`ChatView.tsx` 强制 pin + ResizeObserver）。
3. 正文候选行动不落盘，切楼/重启后只剩表驱动那几条（**已修**：`save_memory_options` + `memory.options`）。
4. 记忆文档在库里存在两份（`<chatId>` 与 `记忆 <chatId>`），后者 `options=null`，读哪份全靠 id 匹配。

## 四、待验证

- TurnCache 缺失的真实影响（需要 200+ 楼的真对话压测）。
- 楼层键口径统一后，从 Android 迁来的旧快照能否正确回放。
- 真实生成仍然失败（`usage_log` 零记录），需要读 debug 版控制台 stderr。
## 五、UI 控件选型对照（2026-11-21 补）

Kotlin `ui/` 的控件使用统计（主源）：

| 控件 | 次数 | 主要用途 |
|---|---:|---|
| ModalBottomSheet | 25 | 所有抽屉/面板（GoRP 对应贴边抽屉） |
| AlertDialog | 28 | 删除/覆盖类确认（GoRP 对应 `useConfirm` + `ConfirmDialog`） |
| OutlinedTextField / TextField | 17 / 22 | 表单输入 |
| FilterChip | 14 | **有限枚举的单选/多选**（服务类型、候选模型、上下文档位、尺寸、行距、过滤 tab） |
| DropdownMenu / ExposedDropdownMenu | 11 / 1 | 长列表（协议、服务、预设） |
| Switch | 8 | 布尔开关 |
| Tab / SegmentedButton | 6 / 3 | 页内分区 |
| Slider | 1 | **仅温度** |
| Checkbox / RadioButton | 2 / 2 | 极少数场景 |

GoRP 侧本次核对结论：生产代码中**没有原生 checkbox / `<select>`**（仅测试里断言不存在），原生 `type=range` 只用于温度、字号、插图强度三处；自绘 `Switch` 30 处、`Select` 42 处、`MultiSelect` 7 处、`StatusLight` 8 处、`useConfirm` 22 处 —— 控件纪律本身是好的。

**真正的差异是「哪类输入用哪种控件」**：Kotlin 对有限枚举用 chips，GoRP 之前用下拉或滑块。本次已对齐：

| 位置 | 之前 | 现在（对齐 Kotlin） |
|---|---|---|
| 设置 → 模型 → 思考强度 | `<Select>` 下拉 | chips：自动 / 最低 / 低 / 中 / 高 / 最高 |
| 设置 → 模型 → 上下文长度 | 纯数字输入 | chips 档位（不限/8K/16K/32K/64K/128K/200K）+ 保留数字输入自定义 |
| 设置 → 生图服务 → 尺寸 | `<Select>` 下拉 | chips：832x1216 / 1216x832 / 1024x1024 / 1024x1536 / 1536x1024 |
| 顶栏 → 阅读排版 → 行高 | 滑块（1.2–2.4 连续） | chips：紧凑 1.5 / 标准 1.7 / 宽松 1.95（对齐 `Reading.Leading`） |

新增组件 `desktop/src/components/Chips.tsx`（`role=radiogroup` + `role=radio`，可键盘/读屏访问），样式 `.choice-chips` / `.choice-chip`。

**有意保留的差异**（不是漏改）：

- 温度仍是滑块：Kotlin 也是 `Slider`（ServiceList 唯一一处），一致。
- 服务/模型/协议仍是 `Select`：Kotlin 用 `DropdownMenu`，长列表用下拉合理。
- 写作页「样文提炼」仍是 `Switch`：Kotlin 用 chip 做这个布尔开关，GoRP 保留 Switch（布尔语义更明确）。如需严格一致可再改。
- 正文字号仍是滑块：Kotlin `ReadingSheet` 未找到字号的 chips 用法，保留滑块。
