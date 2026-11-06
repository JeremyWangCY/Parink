# EJS 适配情况（2026-11-05）

## 一、EJS 在 GoRP 里是什么

EJS（Embedded JavaScript templates，Apache-2.0）是酒馆生态里给角色卡做**动态提示词**的机制：世界书条目、开场白、卡字段里可以写 `<% … %>`，运行时执行后把结果替换回去。

卡作者用它做四件事：
1. 输出动态文本（按变量决定哪几句出现）；
2. 读写变量（`getvar` / `setvar`，作用域 global / local / message / initial）；
3. 激活世界书条目（`activewi(编号)`，把本没触发的条目拉进上下文）；
4. 按变量包条件（整段包在 `<% if (…) { %>` 里）。

GoRP 的实现：`assets/template/ejs.js`（引擎，未改动）+ `assets/template/runtime.js`（GoRP 自写的运行时，含变量作用域、世界书、YAML、JSONPatch、`GoRPTemplate.run`），在 `androidx.javascriptengine` 的 V8 隔离沙箱里跑（`template/SandboxTemplateEngine.kt`），**不联网、不加载远程代码**。

## 二、本次修复前的问题

EJS 只在三处被渲染：正文组装（`PromptBuilder.compose`）、楼层显示（`MessageRenderer`）、`generate` 工具（`FrameCalls`）。

其余路径**把 `<% … %>` 源码原样发给模型**：

| 路径 | 修复前 |
|---|---|
| 构思 / 评审 / 填表 / 总结 / 变量结算（`Stages.context`） | 只做 `{{宏}}` 展开，EJS 源码直接进提示词 |
| 查书工具 `read_entries` / `list_book` / `search_book`（`StoryTools.textOf`） | 同上 |
| 初始化提示词 | 只有零散两句，没有系统性说明 |

后果：EJS 卡在辅助阶段会看到一堆 `<% if (getvar(…)) { %>`，既费 token，又可能被模型当成正文内容或当成「变量没设置」的依据。

## 三、修复内容

### 3.1 渲染层：`chat/EjsAuxiliary.kt`（新增）

- 复用 `PromptBuilder.job` + `TemplateRenderer`，和正文走同一套运行时；
- **只取 `outputs`**：`result.variables` 和 `result.activated` 一律丢弃。沙箱里的 `setvar` / `activewi` 只活在该次任务副本里，不写楼层变量、不写全局变量、不改本轮条目激活；
- `runType = "preparation"`（runtime 自己也在用的合法值，见 `runtime.js:764`），既不跑 generate 钩子也不跑 render 钩子；
- 没有任何 `<%` 时不创建任务、不碰沙箱（无 EJS 的卡零成本）；
- 失败降级：沙箱异常、条目自己报错、输出里仍带 EJS 时，用 `plain()` 去掉 EJS 片段（未闭合的从 `<%` 起截断），整条只剩模板时给固定占位「（模板渲染失败，这段内容暂时无法读取）」；**绝不把源码交给模型**。

### 3.2 接入点

- `Stages.context` 新增 `entryTexts` / `cardText`；调用方没提供时按宏展开后 `plain` 兜底；
- `ChatEngine` 的私有 `context()` 改成 suspend，统一批量渲染「常驻 + 条件 + 本轮触发」条目和人物卡字段；构思、评审、填表、总结、重算纪要全部接入；变量快照取历史最后一楼或正文刚结算出的 `built.variables`，**绝不回写**；
- `StoryTools`：`textOf` / `read` / `grep` 改 suspend（`Agent.Tool.run` 本身就是 suspend，没有 `runBlocking`），只把渲染后文本给模型；EJS 条目按条目缓存；`search_book` 只在渲染文本里匹配。

### 3.3 初始化提示词（Workbench.kt）

1. `analyzeTask`：新增第 7 节「EJS 模板盘点」——出现在哪些条目/开场白/正则、各自做什么、依赖哪些变量和条目、哪些必须保留；
2. `guideTask`：阶段要求一律写纯文字，**不要放 EJS**，条件用一句话写清变量路径；
3. `sheetsTask`：表 note 纯文字，不要放 EJS 脚本；
4. `bookTask`：有信息价值的动态文本和条件包原样保留；纯为酒馆运行时服务的包裹（只 setvar 记账、只 activewi 拉条目）在 GoRP 已有对应机制时可以剥掉，但**剥掉时要把内容改成条件条目或常驻，不能丢内容**；改一条的 EJS 要同步检查其它条目/开场白/正则；
5. `inventory`：「EJS 模板 N 处」细化为「世界书 X 条、开场白 Y 个」，并注明「正文和显示会执行；后台阶段只取渲染文本，不回写变量」。

## 四、测试

- `EjsAuxiliaryTest`：成功渲染且只持有变量快照、丢弃 variables/activated；沙箱异常降级；条目回显源码时降级；无 EJS 不调用沙箱；无沙箱时整条只剩模板给占位；Stages 兜底不泄漏；未闭合 EJS 截断。
- `StoryToolsEjsTest`：`read_entries` 返回渲染文本；无渲染器不漏源码（控制流条目给占位）；`search_book` 只匹配渲染文本；同一条目只渲染一次；N 条 EJS 条目只调用一次渲染器（`search_book` 之后 `read_entries` 复用缓存）；模板本来就渲染成空的不给占位。
- 2026-11-06 复审补的：`EjsAuxiliaryTest` 的 `plainDropsWholeEntryWithControlFlow` / `plainKeepsStaticTextAroundOutputTagsOnly` / `stageContextSkipsControlFlowEntryInFallback` / `constantEntriesWithEjsGoAfterHistoryToKeepTheCachePrefixStable` / `activatedEntriesAreAppendedReadOnly`；`AgentTest.storyStagesOnlyHaveARunawaySafetyValve`。
- `WorkbenchTest.initializationTellsTheModelHowToTreatEjs`：四段初始化提示词都带 EJS 边界说明。

## 五、已知限制（如实记录）

1. ~~**activewi 不生效**~~ **已改为只读可见（2026-11-06）**：辅助阶段（构思/评审/填表/总结）拿到 `result.activated` 时，把被激活、且不在本阶段条目里的条目再渲染一次，追加进「本轮世界书」段；不改正文的激活状态、不回写变量。仍有的限制：**只追一层**（被拉进来的条目自己再 `activewi` 的不再拉）；查书工具不看 `activewi`。没有激活时不多跑沙箱。
2. **setvar 不跨阶段累积**：每个辅助阶段都从同一份楼层快照起算，依赖上一阶段 `setvar` 的模板看到的是旧值。
3. **`initial_variables` 每次渲染都会在沙箱里跑一遍**（不落盘），有额外耗时。
4. **降级可能丢内容**（2026-11-06 收紧）：渲染失败时，只有输出标签（`<%= %>` / `<%- %>`）和注释的条目去掉标签保留静态文字；**带控制流**（脚本标签里有花括号、`if`/`for` 等）或有未闭合标签的条目**整条不注入**（辅助阶段跳过，查书工具返回占位「（模板渲染失败，这段内容暂时无法读取）」）。以前 `<% if (a) { %>甲<% } else { %>乙<% } %>` 会降级成「甲乙」，前后矛盾，已修。条目如果故意展示 EJS 源码，仍会被误判为失败——为「绝不泄漏源码」接受的取舍。
5. **成本**：有 EJS 的卡每轮最多多 4 次沙箱调用（构思/评审/填表/总结），有 `activewi` 时该阶段再多 1 次；~~查书按条目渲染~~ **查书改为批量（2026-11-06）**：一个工具实例第一次需要时把所有含 EJS 的条目放进一个沙箱任务，之后 `search_book` / `read_entries` 都命中缓存。填表与总结并发时由沙箱 Mutex 串行。
6. **插图上下文**（`ImagePlugin`）仍只做 plain 兜底，不渲染 EJS——不泄漏但可能丢内容，未纳入本次范围。
7. **缓存前缀（2026-11-06 已修）**：含 EJS 的常驻条目渲染结果随变量变，以前放在 `Stages.Context.stable` 里会打破阶段提示词的缓存前缀；现在不含 EJS 的常驻条目留在稳定前缀，含 EJS 的挪到历史之后（`Context.dynamic`，标题「常驻世界书（随状态变化）」，和本轮触发条目、任务放在最后一条消息里，不打断点）。条件条目的位置没动（仍在稳定部分与历史之间）。
8. **工具次数（2026-11-06 已改，对应审计 P04）**：构思 10 次 / 正文 6 次的硬上限去掉，改成防死循环的安全阀 `Agent.SAFETY_CALLS = 64`；查书工具的安全阀 `Agent.BOOK_CALLS` 从 40 提到 64。模型自己不再调工具就停。工作台（`Workbench`）的上限不在本次范围。
   **2026-11-06 再改（用户：「构思和正文查资料(查本地的）都限制到20次吧」）**：构思、正文各自每轮查本地资料（list_book / read_entries / search_book / read_variables / recall_history，`Agent.Tool.local`）合计最多 `Agent.LOCAL_CALLS = 20` 次；联网搜索和插件工具不计入，仍只受 64 的安全阀管。用完不算失败：同一批里多出来的调用不执行，结果和提示都告诉模型「本地查询次数已用完，直接用已有资料继续。」，之后只给联网和插件工具，模型照常写完。
