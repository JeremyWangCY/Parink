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
- `StoryToolsEjsTest`：`read_entries` 返回渲染文本；无渲染器不漏源码；`search_book` 只匹配渲染文本；同一条目只渲染一次。
- `WorkbenchTest.initializationTellsTheModelHowToTreatEjs`：四段初始化提示词都带 EJS 边界说明。

## 五、已知限制（如实记录）

1. **activewi 不生效**：辅助阶段丢弃激活结果，靠 `activewi` 把新条目拉进上下文的 EJS 在这些阶段会缺内容（正文不受影响）。
2. **setvar 不跨阶段累积**：每个辅助阶段都从同一份楼层快照起算，依赖上一阶段 `setvar` 的模板看到的是旧值。
3. **`initial_variables` 每次渲染都会在沙箱里跑一遍**（不落盘），有额外耗时。
4. **降级可能丢内容**：渲染失败只保留静态文字；条目如果故意展示 EJS 源码，会被误判为失败并降级——为「绝不泄漏源码」接受的取舍。
5. **成本**：有 EJS 的卡每轮最多多 4 次沙箱调用（构思/评审/填表/总结），查书按条目渲染；填表与总结并发时由沙箱 Mutex 串行。
6. **插图上下文**（`ImagePlugin`）仍只做 plain 兜底，不渲染 EJS——不泄漏但可能丢内容，未纳入本次范围。
