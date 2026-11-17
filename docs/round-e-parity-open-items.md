# 第二轮对齐遗留项复核纪要（填表调度 / recap / 已填表清单）

- 仓库：`C:\Users\Laptop\GoRP-optimize`；Kotlin 只读基线：`C:\Users\Laptop\GoRP\app\...`。
- 验收基线：`cargo test --workspace` 全绿（core 110 / desktop 30 / doc-tests 0）；`cargo check --workspace --tests` 零 warning。
- 审计时间：2026-11-17（UTC+8）。

## 一、本轮落地的四项（对齐 Kotlin）

### 1. 卡级逐表频率覆盖 map

- Kotlin：`CardSetups.kt:77` `frequencies: Map<String, Int>`；`TableSchedule.kt:19` `overrides[sheet.name] ?: sheet.frequency …`。
- 桌面：
  - `core/src/cardsetup.rs:69` `CardSettings.frequencies: BTreeMap<String, u32>`（serde 字段名 `frequencies`，缺省空 map）；`:116` `frequency_override(name) -> Option<u32>`。
  - `core/src/sheets.rs:172` `resolved_frequency(sheet, override_frequency, periodic_default, floor)`，优先级：卡级覆盖 > 表级 `frequency` > 周期默认（`summary_every`，默认 5）> 非周期 1；再与全局下限、1 取最大。
  - 接线：`desktop/src-tauri/src/commands.rs:881` `due_sheet` 把 `settings.frequency_override(&sheet.name)` 传入；`extras.rs:125` `recap_sheets` 同一解析。
- 单测：
  - `core::sheets::tests::card_override_beats_sheet_frequency_and_falls_back`（覆盖 2 压过表级 8；未列出回退表级；覆盖 1 每层填）。
  - `core::cardsetup::tests::frequencies_round_trip_and_override_lookup`（JSON 往返 + 取值）。

### 2. 全局最小填表间隔 `fill_every`

- Kotlin：`CardSetups.kt:79` `fillEvery: Int = 1`；`TableSchedule.kt:20` `maxOf(own, every, 1)`。
- 桌面：后端设置键 **`fill_every`**，`commands.rs:843` `fill_every(store)`：`store.setting("fill_every")` 解析 `u32`，缺失/解析失败回落 1，`.max(1)`；`run_due_fill` 读出后传入到期判定（`commands.rs:892`）。
- 口径差异：Kotlin 的 `fillEvery` 是卡级 Setup 字段；本轮按任务范围落到全局后端设置项，未新增前端字段（前端可选补一行）。
- 单测：`commands::tests::fill_every_floor_raises_non_periodic_sheet`（下限 2：第 1 层不填，第 2 层填）；`core::sheets::tests::fill_every_floor_raises_non_periodic_sheet`（纯函数同口径）。

### 3. 填表提示词 recap 段与剧情跨度 span

- Kotlin 文案来源（照抄，未自创话术）：
  - `Stages.kt:126`：`【定期更新的表】{表名、表名}：这一轮攒够了层数，要按它们各自的规则把【这一段剧情】写进去（纪要类的表追加一行，概括起因经过结果、关系和状态变化、未决的伏笔）；其余表照常只依据新正文。`
  - `Stages.kt:137`：`【这一段剧情（定期更新的表依据它写）】\n{span 正文}`
  - 跨度公式：`ChatEngine.kt:1203` `from = (recapFrom ?: index+1-window*2).coerceIn(maxOf(0, index+1-RECAP_FLOORS), index)`；`RECAP_FLOORS = 60`（`ChatEngine.kt:1890`）。
- 桌面：
  - `extras.rs:26` `RECAP_FLOORS = 60`；`:115` `recap_sheets`（解析频率 > 1 的定期表）；`:132` `recap_span`（窗口起点到本楼转写，最多 60 层）；`:150` `fill_prompt` 按 Kotlin 结构组装，recap 非空才挂段、span 非空才挂跨度；`:516-522` 仅当存在定期表时才计算跨度；`:552` 落盘记录已填表名。
- 单测：
  - `extras::round_d_tests::recap_prompt_adds_note_and_span_for_periodic_sheet`（周期表提示词含【定期更新的表】段与 span 标签，跨度正文含玩家上一轮）。
  - `extras::round_d_tests::non_periodic_prompt_has_no_recap_note_or_span`（仅非周期表时两段都不出现）。

### 4. `Tables.filled` 已填表清单

- Kotlin：`MemoryStore.kt:19-24` `Tables(at, data, filled)`；`ChatEngine.kt:1207` 落盘 `sheets.map { it.name }`；`TableSchedule.kt:27-35` 清单非空优先认清单，旧快照退回内容是否变化。
- 桌面：
  - `core/src/memory.rs:34` `TableSnapshot.filled: Vec<String>`（serde 默认空，兼容旧数据）；`:161` `put_tables_with_filled(at, data, filled)`，旧 `put_tables` 委托之、清单为空。
  - `commands.rs:855` `last_filled_floor`：清单非空按表名命中；空清单退回现有 `data` 键兜底。
  - `extras.rs:552` 自动填表落盘时记录本轮表名清单；`features.rs`/手动改表路径沿用旧 `put_tables`（清单空，走兜底）。
- 单测：
  - `memory::tests::tables_snapshot_records_filled_sheet_names`（清单落快照；旧形态清单空）。
  - `memory::tests::filled_survives_serde_round_trip`（清单序列化往返不丢）。
  - `commands::tests::last_filled_floor_prefers_filled_list_then_data_fallback`（清单命中取该快照楼层；清单空回扫旧快照清单；兜底按 data 键）。

## 二、显式未复刻项（UNVERIFIED / 未复刻）

### 5. 填表与插件/插图的双协程并行 —— 顺序保留，并发未复刻

- Kotlin：`ChatEngine.kt:1074-1094` `coroutineScope` 内 `tables = async { 填表 }` 与 `others = async { 插件 afterReply }` 并行，最后 `tables.await()` / `others.await()`。
- 桌面：`commands.rs:1347` 填表 `run_due_fill` → `:1349` 插件 after_reply → `:1353` 插图，**串行**执行；阶段顺序与 Kotlin 一致（plan → write → review → update → image），但两条链路不并发。

**取舍理由与风险评估（评估后不硬改并行）：**

1. **共享可变状态单点写**：填表协程写 `ChatMemory` 表快照（`put_tables_with_filled` + `features::save_memory`），插件 afterReply 也会读改写同一对话的消息/插件存储与记忆；Rust 侧 `AppState.store` 的访问边界没有按协程切分，强行并发需要给记忆、消息、插件存储分别加锁或引入消息串行通道。
2. **状态读一致性**：Kotlin 插件协程在变量结算后重新 `messages.all(chatId)` 重读历史（`ChatEngine.kt:1087-1090`）；桌面串行链路天然看到结算后的最新状态，并发后填表与插件读到的历史快照可能不一致，重放/重 roll 时快照楼层（`filled`/`at`）顺序敏感。
3. **事件与用量顺序**：并行时两边的 `phase`/usage 各自记账（`ChatEngine.kt:1075` 注释）；桌面事件流与 usage 记录按串行阶段落库，并发后需重排事件序号与用量归属，回归面大于收益。
4. **结论**：当前串行实现保持了与 Kotlin 相同的阶段先后与结果可见性，未引入数据竞争；并行仅为性能优化，本轮不改。若后续要复刻，前置条件：记忆/插件存储改为带锁或 actor 串行写入、事件序号独立于阶段、并补并发下重 roll 的回归测试。

## 三、已知口径偏差（不影响本轮硬验收，留档）

- `lastFilled` 旧快照兜底：Kotlin 比较相邻两份快照里同表内容是否变化（`TableSchedule.kt:31`）；桌面兜底只判断 `data` 是否含该表键。清单非空时走 Kotlin 对齐路径；仅缺清单的旧快照走保守兜底。
- Kotlin `fillEvery` 为卡级字段；桌面本轮落到全局后端设置键 `fill_every`（无前端字段）。
