# 组件笔记

每个组件一节：做什么、关键文件、怎么验证过、已知缺口。做三国演义参考卡时按这里逐项对照。

## 初始化工作台（agent）

把一张 ST 卡改造成 GoRP 的分阶段结构，原卡不动，结果存 `profiles/<卡 id>.json`（`CardProfiles.Profile`）。

- 步骤：盘点 → 精读 → 结构分析 → 契约 → 阶段要求 → 记录表（一个 agent 一次出规划和全部表，`Workbench.design`）→ 世界书 → 正则 → 验收 → 回修 → 开场白 → 保存。每步落盘（`files/workbench/<卡 id>.json`），中断后续跑。
- 不让一步挂掉整个初始化：记录表、世界书、正则、评审的产出校验错先交回 agent 改，几次还不过就记进 `Run.errors`、按原样（模板 / 原书 / 原正则）往下走，验收列成「X产出可用」未过项，回修补上就去掉；回修产出过不了校验就这轮作废、停止回修，接着开场白和保存。
- 成本：精读后各步的目录前写明「笔记已覆盖全文，不要重读整卡」；每步一次 agent 调用有输入 token 预算（`STEP_BUDGET`），到了就不再给工具（`Agent.run` 的 `stop`），日志的用量行带 budget。用量在跑的时候就刷新（`Meter.onChange`），步骤行显示「输入/输出 · 耗时 · 正在做的事」。
- 世界书预算：卡没写 token_budget 时不限（原来默认 8192，常驻一多关键词条目全进 overflow、永远触发不了）；test_book 列出「超预算未注入」。
- 统一标签运行时兜底：`Tags.display/prompt/content/options` 也认旧写法（聊天预设不改），所以统一标签检查只查工作台自己写的（阶段要求、改过内容或新增的条目），说明性提及（`Tags.leftovers`）不算；契约和评审写明聊天预设不在产出范围。
- 精读（目录 + 按需读，替换旧的 3 万字固定切块）：全部材料估算（中日韩字 1 token、其余 0.3）放得进所选模型上下文的 60%（扣回复、系统提示和 8k 余量；没填上下文按 64k）就一次全给、不带工具；放不下时给 `Workbench.catalog`（世界书每条序号/标题/关键词或常驻/关闭/重复#j/字数/所属书，正则名和查找式，预设启用条目和字数，开场白数和字数）+ 必读全文（基本信息、第一个开场白、启用的常驻条目），agent 用 `read_entries`（序号区间或关键词批量读）/ read_part / search_card 按需读。都只出一份笔记（`total = 1`），后面各步照旧。`Run.readMode`（full / index）、`Run.readEntries` 记已读条目（各步的 read_entries、read_part 都算），验收多一项「改动的世界书条目都读过」；旧版切块的记录不查。`toc()` 封顶 400 行，大卡后面每步的目录不再随条目数涨。
- 盘点不用模型（`Workbench.inventory`）：类型（纯文本 / MVU / 前端）、开场白数、世界书常驻/触发/关闭、MVU 规则、正则分工、酒馆助手脚本、EJS、正则认的输出标记。
- 契约（借鉴 TavernWeave A0）：goal（做什么、不做什么）、keep 红线、accept 验收项；只针对工作台能产出的东西（阶段要求、记录表、世界书条目、正则）。后续每步的任务都附带契约。
- 精读之后每步都是 agent（`chat/Agent.kt`）：原生 tool calling（OpenAI 兼容 / Claude / Gemini，`data/llm/Tools.kt`），答复不调工具时交给该步的解析校验，不过就把原因交回去改；工具次数上限 24，用完后不再给工具。
- 工具（`chat/WorkbenchTools.kt`）：`search_card`、`read_part`、`web_search` / `fetch_url`（可关，`data/web/Web.kt`，DuckDuckGo HTML，不行换 Bing；拒绝本机和内网地址）、`test_regex`、`check_sheet`、`render_opening`、`test_book`（用改后的世界书扫样例文本，看常驻和触发）。
- 验收：程序检查（阶段要求齐全、表有规则、索引列存在、开场白显示后无漏渲染标记）+ 独立评审 agent 逐条对照 accept 和 keep，能试就试。不过的项照样保存，界面显示“n 项未过”，失败项排在前面。
- 原则写在 SYSTEM：四类存储各管各的（世界书知识 / 变量和表状态 / 纪要回忆），字段要有读者，阶段要求只写本卡增量，原卡最小改动。
- 验证：2026-11-02 艾拉卡用 deepseek-v4.1-flash 跑通，约 6 分钟；正则步骤调了 12 次工具（反复 test_regex + render_opening），评审用工具复测，判 1 项未过（契约要求改世界书，工作台改不了）。
- 世界书（`chat/BookEdits.kt`）：agent 只列要改的条目，edit（只给改的字段）/ drop / add。存成改动清单而不是整本书：按条目序号对应，带原名字和内容指纹，书后来被用户改过、对不上的条目就不套；drop 只是关掉，序号不变；add 追加在最后。`[mvu_update]` / `[initvar]` 条目不能关、不能去掉前缀；非常驻条目必须有关键词。运行时 `ChatEngine.card()` 把改动套在合并后的世界书上，卡设置关掉「用改造结果」就回原样。验收多一项程序检查“变量规则条目都在”。
- 验证（世界书）：2026-11-02 艾拉卡重跑，世界书步骤改写了 [mvu_update] 规则（按行动结算 + 阈值后果）并新增「艾拉」设定条目，验收里 [mvu_update] 两项通过；新增条目做成了关键词触发，违背契约里的“常驻”，被评审判不过（需要回修循环）。评审看的是改动清单里的改后内容（search_card 只搜原文），test_book 会单列变量规则条目。
- 回修（借鉴 TavernWeave 的止损）：验收有未过项时，把未过项、契约和当前产出交给回修 agent，工具和验收时一样。它只输出补丁：`guidance`（按字段覆盖）、`sheets`（整张表，按名字替换或新增）、`book`（世界书决定，在已有改动上合并，见 `BookEdits.merge`）、`regex`（在当前正则上逐条决定）。打补丁之后重新验收（程序检查 + 评审）。规则：
  - 未过项变少才保留这轮改动；没变少就撤回，并停止回修（`fixStopped`）。
  - 没给出任何改动（未过项改不了）也停止。
  - 最多 `FIX_ROUNDS = 2` 轮。
  - 每轮记一条 `Fix(before, after, changes, kept)`。
  - `BookEdits.merge` 里的序号按改后的书算，原书条数之后依次是新增的条目。对同一条目，edit 和 edit 合并字段；drop 一个新增条目就是去掉它。合并完再用 `parse` 整体校验。
  - 已保存但还能回修的进度（`Run.fixable`），工作台按钮显示「回修」，否则显示「重新改造」。
- 缺口：不能改开场白（需要时写进阶段要求）。
- 崩溃教训（2026-11-02）：`{{…}}` 这类花括号正则在 Android 的 ICU 上不能直接写，未转义的 `{` `}` 会让 `Workbench` 的静态初始化抛 PatternSyntaxException，整个 App 起不来。JVM 上能过、真机上崩。`RegexCompileTest` 按 ICU 规矩检查项目里手写的正则（花括号必须转义、字符类里不能直接写 `[` 和 `&`），回归测试拦这一类问题。
- 2026-11-03 工作台合成一页（`WorkbenchSheet`）：没初始化时显示「初始化 / 继续」和步骤；初始化过后主按钮变「改造」，步骤收进可展开的「初始化 · 模型」那一行，重新初始化和清除都要先确认。要求框两种状态都能写：初始化时作为 `Run.request` 每步都带上，改造时就是改造要求。
- 工作台预设是自己的纯文本（`files/workbench/presets/<名>.md`），可以新建、编辑、删除，内容接在 SYSTEM 后面（【工作台预设】），用来告诉 AI 改完要符合的格式。不再借用聊天预设。
- 改造是两个 agent：改造 agent 交结果，评审 agent（`JUDGE`，只读卡、用 test_book 试触发）打 0~10 分并列出问题；低于 `JUDGE_PASS`(7) 时带着意见重做一次，再评一次。分数和剩下的问题记在 `Custom.score/issues`，历史里显示「n 分」。
- 显示侧的变量宏：`Mvu.macroValues(stat)` 把 stat_data 的顶层键转成宏名（带说明的 `[值,"说明"]` 只给值，嵌套对象展开成 `角色.艾拉.好感度`）。显示一楼时按这一楼的变量快照展开宏，再套显示侧正则，所以正则替换串里直接写 `{{体力}}` 就能拿到值。`ChatViewModel.renderDisplay`、`Workbench.checks`、`WorkbenchTools.render_opening/check_display`、`PromptBuilder.macros` 都走这一套。
- 新增工具 `check_display`：按实际显示顺序检查一段文本，报告还留着的未渲染标记和没展开的宏；`test_regex` 多了 `display` 参数，可以分别按显示侧和发送侧试。验收多一项程序检查「显示文本里没有没展开的宏」。
- 回修改成留最好的一版：每轮改完重新验收，未过项比之前少才采用；不变或变多就退回最好的那版并停止（`fixStopped`）。已保存的进度只要还有未过项，工作台按钮显示「回修」，手动点一次会重置止损再给 `FIX_ROUNDS` 轮。2026-11-02 艾拉卡实测 3 项未过 → 1 项未过。
- 2026-11-03 统一输出标签（`chat/Tags.kt`）：content 正文 / think 思维链 / plan 剧情推进 / options 行动选项 / status 状态栏 / recap 小总结（不用 summary，和 `<details><summary>` 撞名）/ disclaimer 防截断，各带常见旧写法（game、choice、thinking、think_nya~、konatan_planning~、act_options…）。吐槽、弹幕、小剧场（tucao、danmu…）各家功能不同，不进表、不改名，照卡自己的正则走（用户拍板）。依据是 Reborn、Cosmo、Izumi 三份预设的标签统计（选项三份都用 `<options>`，正文 `<game>` / `<content>` 各有，思维链各家自起名）。变量协议和出图块保持原名。
  - 工作台：SYSTEM 和 JUDGE 末尾接 `Tags.guide()`；精读、分析、阶段要求、世界书、正则、改造的任务里都要求改成统一标签；卡原文和开场白改不了，所以正则要新旧都认。盘点多一条「要统一的旧标签」，验收多三项程序检查「阶段要求和世界书用统一标签」「正文要求写明 <content> 和 <options>」「正则认 <新>（原 <旧>）」——对每处改名逐条查：原卡里认 `<旧>样例</旧>` 的正则改完后必须也认 `<新>样例</新>`（`Tags.regexMisses`），整条删掉也算不过。正则阶段的任务里把这写成必做步骤：列出本卡改名，每条认旧标签的正则 edit 成新旧都认、不许 drop，改完用 test_regex 各试一次。契约固定带一条验收项 `Tags.ACCEPT`（模型漏写就由 `Workbench.contract` 补上），初始化完就能对着它验格式，改造的评审也按这张表查。
  - 用户拍板（2026-11-03）：正文统一 `<content>`，选项统一 `<options>`（不并进正文）。解析函数 `Tags.content(reply)`、`Tags.options(reply)` 已备好，接进 `ChatEngine.afterReply` / `OptionsPlugin` 交给插件化会话（那块它在改）。
  - 引擎：显示时卡正则之后跑 `Tags.display`（content/status 去标签留内容，think/plan/options/recap/disclaimer 隐藏（options 由插件化会话接成候选按钮：OptionsPlugin 先看 Tags.options，ImagePlugin 用 Tags.content），没收尾的块吃到结尾），发给模型的助手楼层跑 `Tags.prompt`（去掉 think/plan/options/disclaimer）；接在 `ChatViewModel` 显示管线、`PromptBuilder.history`、`Workbench.checks`、`render_opening/check_display`；流式中的正文（`ChatScreen` 生成行，`Mvu.strip` + `Tags.display`，只剩隐藏块时仍显示等待）也过这张表。后台阶段只读 `<content>`：`Stages.transcript` 的助手楼层、`updateSheets` 填表的正文、`settle` 变量结算的正文都包一层 `Tags.content`；写作阶段的历史（`ChatEngine.turn`/`PromptBuilder`）不动，保留格式让模型照着写。
  - 开场白（用户拍板，不做按钮）：初始化在回修之后、保存之前多一步「开场白」，改造在评审之后也顺带做。先 `Tags.rewrite` 把旧标签换成统一标签当底稿，还没有 `<content>` 块的再交给 agent 按正文要求整理（正文进 `<content>`、选项进 `<options>`，变量块/状态栏/非通用块原样）；agent 结果逐个用 `Tags.sameStory`（去标签去空白逐字比对）+ 无旧标签 + 有 `<content>` 验，不合格退回底稿。结果存 `Profile.openings`（开场白 id → 全文），`ChatEngine.card()` 开着改造结果时套用（`CharacterCard.withOpenings`），新对话首楼就是改写版；`ChatEngine.syncOpenings` 把这张卡已有对话的首楼同步成改写版（只换首楼内容，变量快照不动），旧首楼记进 `Profile.beforeFloors`（初始化）或 `Custom.beforeFloors`（改造），改造还记 `beforeOpenings`。撤销改造恢复开场白和首楼，重置用 `Workbench.originalFloors`（最早原文）恢复首楼。程序检查「改写后的开场白 没有旧标签 / 剧情没改」。关掉「用改造结果」时已同步的首楼不会自动换回（新写法正则照样能显示）。
  - 聊天预设：初始化和改造把这张卡选的聊天预设（`ChatEngine.preset`，启用的非 marker 条目 + 预设正则）拼进 `material`，精读、search_card、旧标签盘点和逐条正则检查都覆盖；盘点多一条「聊天预设「名」：启用条目 N 条、正则 M 条」或「没选聊天预设」；阶段要求任务写明要和预设对得上、预设的旧标签以统一标签为准。预设文件本身不改。工作台面板有「聊天预设」选择（写进卡设置的正文预设），没选时红字提示。
  - 用量：`start`/`customize` 的 `scope.launch` 挂 `Meter`，`step()` 按 Step 名切 stage，改造里分 CUSTOM / JUDGE（评审）/ OPENING。初始化的用量按步骤累加进 `Run.spent`（`save` 时把本次计量加到开跑前的底数上，中断续跑不重算），改造的存进 `Custom.spent`；面板每步那行和改造记录行后面显示「输入/输出 · 耗时」。结束时每个 stage 打一行 `Log.i("GoRP", "工作台 用量 step=… in=… out=… ms=…")`。
    - 2026-11-04 修「继续后 spent 没了」：`runs` 缓存里工具回调推的是不带本次计量的 `run`（spent 是开跑前的值），「继续」时 `load()` 先读缓存，底数成了空，第一次 `save` 就把文件里的累计覆盖掉。现在推缓存一律带计量（`show()`）；`finally` 里把上次落盘后跑掉的用量（没跑完的那步）用 `keepSpent` 只写回文件的 spent；新的 `start` 先 `join` 上一次的收尾，`reset` 用 `cancelAndJoin`。
  - 回修也信任笔记（2026-11-04，怪谈社卡实测：一轮回修 24 次工具用满、其中 15 次在读卡，回修合计 232k 输入）：`fixTask` 带上结构分析，写明不重读整卡、只按未过项点名的地方 `read_entries`/`search_card`；回修一轮最多 `FIX_CALLS` = 12 次工具，预算 8 万。
  - 成本与缓存（2026-11-04，怪谈社 × Izumi 实测，材料约 6.5 万字）：精读走了目录模式（模型没填上下文长度按 64k 算，还扣满 maxTokens 16k），常驻 20 条已占世界书 86% 却照样当「必读」先给，再 6 次请求、27 次工具把对话重发，输入 165k；旧版切 3 块各发一次只要 34k（旧版没漏读，3 块就是全部材料）。改：没填上下文时 `ContextWindow.guess` 按模型名猜（deepseek/gpt-4o/qwen… 128k，claude、gpt-5 200k，gemini 1M），全给只扣笔记余量 8k、比例 0.7；目录模式的任务要求一次批量读完。缓存：`Spent` 加 `cached`，面板每步显示「命中 N%」，日志多 `req`/`cached`/`hit`；精读之后各步共用同一前缀（同一套只读工具 + 系统提示里带材料目录），任务放最后，OpenAI/DeepSeek 自动前缀缓存跨步骤也能命中；Claude 接口（`ToolWire`）在系统提示和最后一条消息上打 `cache_control`。DeepSeek 的 `prompt_cache_hit_tokens`、OpenAI 的 `cached_tokens`、Claude 的 `cache_read_input_tokens` 早已在 `UsageReader` 解析，只是之前没存下来。
  - 被杀后续跑（2026-11-04）：前台服务 `KeepAlive` 早就有（后台、锁屏不被杀，通知显示「正在改造角色卡 · 步骤」），但覆盖安装会直接杀进程，任何服务都挡不住。所以加 `files/workbench/active.json` 标记在跑的活（初始化/改造、模型、联网、要求、fresh），正常结束/出错/用户停下在 `finally` 删；进程起来 `GoRPApp.onCreate` 调 `Workbench.resume()` 按标记续跑：初始化从最后落盘的步骤接着，改造（最后才写档案）整个重来。`Resume` 收 `MY_PACKAGE_REPLACED`，覆盖安装后系统就把进程拉起来续上（这个广播可以开前台服务）。连续 3 次自动续跑都没落盘新进度就不再自动续，留给用户点「继续」。没用 WorkManager：活本来就在应用作用域里跑、界面直接看 `status`/`progress` 流，挪进 Worker 要再造一套状态通道和取消语义，还要加依赖；长任务在 Worker 里也得 `setForeground`，等于还是前台服务；它唯一多给的「进程没了重排」用一个标记文件 + 步骤断点就够了。

## Agent 循环（通用）

`Agent.run(config, base: Prompt, tools, onCall, onText, maxCalls, parse)`；旧的 `run(config, system, task, …)` 包一层。打底可以是一条任务（工作台），也可以是预设组好的整段对话（构思、正文）：`ToolWire.request` 去掉末尾的助手预填，合并相邻同角色消息，再接上工具轮。工具用 `Agent.tool(...)` 拼，`describe` 是界面进度的那一行。助手轮把接口返回的消息原样发回去（DeepSeek 的 reasoning_content、Claude 的 thinking 签名、Gemini 的 thoughtSignature 都在里面）。

临时错误重试（2026-11-04，怪谈社实测世界书一步吃了上游 504、没重试，约 145k 输入白花）：`LlmClient.complete` / `stream` 包一层 `Retry.run`，408、429、5xx（`LlmException.code`）、超时、连接断开 / 重置算临时，指数退避（约 1s、2s、4s，带抖动）最多重试 3 次，429/503 的 `Retry-After`（秒）照它等、最多 60s。只重发失败的那一次请求，agent 已有的轮次、聊天上下文不动，所以聊天、构思、工作台一起受益。流式已经吐出正文就不重发（界面会重复）。重试完还不行：`Agent` 把 `IOException` 原样抛出，不占「产出不合格」的 3 次修正；工作台的 `attempt` / 回修 / 开场白遇到 `IOException` 也不再降级成「这步失败、用原样往下跑」，而是整个任务停在出错状态、这步不标完成，「继续」从这步重跑（这步之前的用量照旧记在 spent 里；各步产出本来就只在最后一次性写入，没有半截）。没有正文但正常结束（deepseek-v4.1-flash 精读一次全给时把 1.3k 输出全写进了思考）不算临时错误、原样重发多半一样：`LlmException.empty` 标出来，精读的 `ask()` 在任务末尾补一句「把结果直接写在正文里」再要，最多 3 次，重要时开了思考档的降到「低」，结束原因是 length（思考用完了输出额度）再把 max_tokens 翻倍到 32k~64k（实测那次 out=1301、finish=stop，不是额度用完；没设思考档的不硬塞 reasoning_effort）；agent 步骤本来就有「没有输出」的提示重要。没拿到用量的失败请求（504 时中转站不回 usage）记不进 spent，有 usage 的（包括空回复）都记。「停止」后覆盖安装又自动续跑（P8）：`start` 的 `finally` 里 `withContext(NonCancellable + Dispatchers.IO)` 切了调度器，被取消的协程切回来时按 prompt cancellation 抛 CancellationException，后面删 `active.json` 标记的那行没执行；现在整段收尾包在 `withContext(NonCancellable)` 里。工作台的 agent 请求（各步、改造、评审、开场白）改成流式（传不显示的 `KEEP_STREAMING` 回调）：世界书那次 504 是非流式请求一次生成太久、网关一直等不到数据掐断的，流式边收边拼更治本；usage 照旧从流的最后一块读（`stream_options.include_usage`）。推理内容不算正文，思考阶段断开照样重发，正文开始流出后断开不重发，这步出错停下、「继续」重跑。

流式：`LlmClient.complete(..., onText)` 走 SSE，由 `ToolStream` 累积。OpenAI 的 tool_calls 按 index 拼参数片段；Claude 按 content block 拼（text / tool_use input_json_delta / thinking+signature）；Gemini 收集 parts。`onText` 拿到的是这一轮的全文，转去调工具时会收到空串，所以中途停止只保存最后一轮的正文。

## 前台构思和正文（agent）

参考 dsh-tavern 的混合供给：常驻条目、触发到的条目、最近几轮原文、纪要和表格索引照旧推送，长尾资料由 agent 自己拉。工具在 `StoryTools` 里，全部只读：
- `worldbook_list` / `worldbook_grep` / `worldbook_read`：不含 mvu_update 和特殊条目；已经在本轮提示词里的会标出来；读的时候渲染宏。
- `read_variables(path)`：上一楼结算后的 stat_data（去掉 $meta），用点路径逐层展开。
- `read_table(name, query)`：记录表整行，用中文列名。
- `recall_history(query | floor)`：搜索或读取最新玩家输入之前的所有楼层原文。
- 卡设置里打开「联网」后，再加 `web_search` / `fetch_url`。

卡设置的「工具」行：查资料（`Setup.tools`，默认开）和联网（`Setup.web`，默认关）。构思最多调 10 次工具（进度显示「构思 · …」），输出 `<plan>`。正文最多调 6 次（进度显示「查资料 · …」），提示词末尾的 notes 里加一段工具说明，用 `onText` 边写边显示。

2026-11-02 在模拟器上跑了一轮艾拉卡（deepseek-v4.1-flash-1017 + Izumi 预设）：构思翻了世界书目录、搜了剧情；正文查了表、读了「艾拉」条目，然后流式写正文，变量结算正常。状态栏显示 `{{体力}}` 是工作台正则的老问题，和这次改动无关。


## 插图工具（st-chatu8 风格）

每轮正文落楼、结算完之后，按需配一张插图。三个文件：`data/image/ImageSettings.kt`（配置，Key 用 Keystore 加密）、`data/image/ImageClient.kt`（HTTP）、`chat/Illustrator.kt`（提示词）+`data/image/Illustrations.kt`（存储）。

- 2026-11-03 改成独立的插图 agent（`ChatEngine.illustrate`），不再让正文模型写标记，也不再是一次性读 Brief：正文落楼后单独跑，模型用卡设置里的「分镜」（`Setup.imageModel`，空则同正文）。它读编号好的段落，挑 1~`MAX_PER_FLOOR`(2) 个精彩瞬间，每个调一次 `draw_image(after, scene, characters, negative, title)`。characters 用多行文字「名字|提示词|负面词|x,y」，因为有的接口不收没写 items 的数组。
- 按生图模型适配写法（`Illustrator.guide` / `compose`）：NovelAI 用 danbooru 标签，人物走分角色栏（char_captions）；SD/ComfyUI 把标签和人物拼成一串，再套画风模板；OpenAI/Gemini 用一段英文自然语言，不套 quality 词。外貌库里有的人物换成库里的外貌词，新人物自动入库。
- 图文拼装：`Record.anchor` 记的是那一段末尾 24 个字。显示时 `Illustrator.weave` 在锚点所在的那一行后面切开插图；卡的正则改过字就退到锚点后半段再找，还找不到就放在楼尾。图只存在插图库里，不写进楼层原文，所以不会发给任何文字模型，也不占上下文。
- 正文自带的 `image###…###` 出图块照旧按块画，不经过 agent。旧的 `<image>` 标记仍会从正文里去掉，但不再要求模型去写。
- 接口：OpenAI 兼容走 `/images/generations`（`response_format=b64_json`）；SD WebUI 走 `/sdapi/v1/txt2img`。只在 `ready`（地址填了，需要 Key 的也填了）时才会调。
- 存储：`files/illustrations/<对话 id>/<图 id>.png` + `index.json`（`Record`：提示词、模型名、楼层、序号）。删对话整目录删掉。
- 开关：卡设置「工具」行加了「每轮插图」；全局设置新增「插图」页，可以存多个服务、选默认。
- 界面：楼层里在正文下面显示插图（Coil，圆角、限高 420dp）。`ChatViewModel.illustrations` 在每轮结束后重读索引。
- 楼层菜单「配图」按需画；长按插图：重画 / 改提示词重画 / 存到相册（MediaStore Pictures/GoRP）/ 删除；点开全屏看。没配好插图服务时每轮插图静默跳过。
- 后端（`ImageApi`）：OpenAI 兼容、SD WebUI、ComfyUI（API 格式工作流，%prompt% %negative% %width% %height% %seed% %model% 占位，留空用内置文生图）、NovelAI、Gemini。本地服务不用 Key。
- 画风模板：内置 默认 / 厚涂 / 水彩 / 写实 / 像素，设置「插图」页可以加自定义的，同名覆盖内置。

## 酒馆助手脚本层

每个对话一个透明全屏 WebView 盖在聊天界面上，卡里的脚本只跑一份；触摸按脚本界面的矩形分流，按钮画在输入框上方，生成事件转发过去。细节和龙族卡实测见 NOTES-helper-scripts.md。

## 2026-11-02 补齐的应用层

- 带要求重写：最后一楼菜单「按要求重写」，要求拼进规划提示和备注（`ChatEngine.regenerate(chatId, feedback)`）。
- 前台保活 `KeepAlive`：生成或工作台改造在跑时挂 dataSync 前台服务，通知显示当前阶段；首次发送时请求通知权限（API 33+）。
- 对话导出/导入 `chat/Transcript.kt`：ST 的 jsonl，每楼 MVU 变量放 `variables[swipe_id]`。对话页顶栏「导出对话」，卡详情「导入聊天记录」导成新对话。
- 整库备份 `data/Backup.kt`：files/ + gorp.db + shared_prefs 打 zip，apiKey 密文清空；恢复整体替换后重启，本机 model.xml / image.xml 保留。入口在设置「通用」。
- 外观 `ui/theme/Appearance.kt`：跟随系统 / 浅色 / 深色 + 壁纸取色（API 31+）。固定深浅色时覆盖 `LocalConfiguration.uiMode`，底部弹窗的状态栏图标也跟着走；`LocalContentColor` 统一设成 onSurface（透明 Scaffold 下默认是黑色）。
- 脚本层：进设置时隐藏（不再盖住设置页）；toastr 变 Android Toast；创意工坊只读接口（getCharacter / getTavernRegexes / getScriptTrees / loadWorldInfo），写接口一律拒绝。

## 2026-11-02 第二批

- 卡导出 `data/card/CardExport.kt`：JSON 是 V3；PNG 和酒馆一样同时写 chara（V2）和 ccv3 两个 tEXt 块。卡库长按菜单「导出 JSON / PNG」。
- 多版本回复 `chat/Swipes.kt`：最后一楼左右切版本；切换前把当前 content / variables 写回列表，编辑过的正文和结算过的变量不丢。候选选项按卡设置的 options 阶段生成，存在 `MemoryStore.Options`，点了直接发送。
- 调试 agent `chat/Debugger.kt`：玩家说哪一楼哪里不对，agent 读楼层原文、显示结果、变量、上一次请求和正则，先判断是卡、App、模型服务还是用法的问题；卡的正则问题给出修改，确认后写进改造结果，原卡不动。只读，不重新生成。
- 剧本模式 `data/story/StoryScripts.kt`：导入 TXT / Markdown / EPUB（按 spine 顺序，编码先试 UTF-8 再退 GB18030），按段落切块；卡设置「剧本」行选剧本和每轮推进字数，构思阶段拿到当前位置前后两步的原文。
- 写作 Skills：设置「写作」页，名称 + 适用场景 + 写法，可以贴样文让模型提炼。卡设置里勾选；构思阶段只看名称和场景，正文阶段拿完整写法。
- 平板布局（MainActivity）：宽度 ≥ 840dp 左栏卡库（320dp）+ 中栏对话；≥ 1200dp 再加右栏 `StatePanel`（最后一楼的 MVU 变量 + 记录表，分组可折叠，MVU 的 [值, 说明] 只显示值）。脚本层只盖中栏。

## 显示管线的性能和分段

- 卡正则在 Android 的 ICU 上比 V8 慢得多：`.*?</think>`、`([\s\S]*)</tag>` 这种写法每个起点都要扫到文末，龙族卡 2.8 万字的一楼原来要 27 秒，期间界面只能显示原文。
- `CardRegex.requiredLiterals`：按顶层 | 拆分支，每个分支取一段必须出现的字面量（≥ 3 字）；全局替换时剩下的文本里一个字面量都没有就停，非全局时直接跳过。挑不出字面量的分支就不预判。编译结果按源串缓存。
- `ChatViewModel.regexed`：每楼的正则 + 分段结果按（原文、角色、深度、规则、变量快照、玩家名）缓存，流式生成和重组时其他楼不重跑。现在龙族卡重开 1 秒内出美化结果。
- 分段：`<!-- -->` 注释整段藏掉；非行内的自定义标签（`<danmu>` `<tucao>` 这类）只留内容；`<script>` 按 `</script>` 收尾，不按标签配平，脚本字符串里的 `<div>` 不影响；整篇是 HTML 文档时直接整段进 WebView。

## 插件（2026-11-03）

dsh 的插件是 Node/cordis 模块，搬不过来，GoRP 自己定了一套：

- 一个 `.js` 文件，开头 `/*@gorp {json} */` 清单：id、name、version、description、permissions、hooks（prompt / reply）、hosts、tools。
- 权限：chat（最近 10 楼 + 变量）、prompt、tools、ui、storage（256KB）、send、net（只能访问 hosts，https，本机可 http）、model（调默认模型，每次最多 5 次）。新装默认关闭，安装前弹窗列权限。
- 跑在 `androidx.javascriptengine` 隔离环境（和模板共用一条沙箱连接，`JsSandbox`）。隔离环境没有回调，所以 `assets/plugin/runtime.js` 用“让出—恢复”：`await gorp.fetch/ask` 先排队，`__gorpStart/__gorpResume` 返回请求，宿主办完再恢复。上限：60 秒、40 轮、20 次联网、1MB 响应、64MB 堆。
- API：`gorp.on(event, fn)`、`gorp.tool(name, fn)`、`gorp.storage`、`gorp.fetch`、`gorp.ask`、`gorp.toast/input/send`、`console.log`。
- 事件：`prompt`（返回字符串或 {notes}，进构思指引和正文注记）、`reply`（一轮结束后）、`tool:<name>`（构思和正文 agent 都能调）、`panel`（ctx + action + values，返回声明式节点：text/button/input/toggle/select/row/column/divider）。
- 界面：设置「插件」页（开关、删除、文件或网址安装）；对话顶栏拼图图标打开面板。
- 插件出错只弹提示，不打断这一轮。

### 内置功能即插件

- `plugin/Builtin.kt`：`BuiltinPlugin`（Kotlin，直接拿 App 服务）和外部 JS 插件共用 `PluginManifest`（`builtin = true`）、`PluginStore` 开关和 `PluginHost` 钩子。
- 钩子：`prompt(turn)` → 构思指引和正文注记；`tools(turn)` → 构思和正文 agent 的工具；`afterReply(turn)` → 落楼后；`panel(action, values)` → 和外部插件同一套声明式面板。`Turn` 带 chatId、卡、卡设置、楼层、插件 ctx、轮初记忆、replyId、切阶段名。
- 顺序：先内置（按 `Builtins.ALL`：剧本、候选选项、插图），后外部；工具重名前面的优先。落楼后只有一个入口 `PluginHost.afterReply`，在填表、变量结算、总结之后跑，拿到的楼层和变量是结算后的。
- 开关两层：插件页总开关（内置默认开，关掉记 `disabled.json`），每张卡的细项仍在卡设置里，两边都开才生效。内置插件不能删，外部插件不能用内置的 id。
- 注册：清单是常量（`Builtins.ALL`，插件页一打开就有），实现由 `GoRPApp` 启动时 `PluginHost.bind`；候选选项要 ChatEngine，建好引擎后再 bind。
- 已插件化：剧本（`ScriptPlugin`，注记 + 推进整段搬出 ChatEngine；进度面板 `scriptState/seekScript` 还在引擎里）、候选选项（`OptionsPlugin`：回复自带 `<options>` 块就直接记下、不调模型；否则卡开了自动选项才跑选项阶段，生成还是 `ChatEngine.suggest`，手动「要选项」也走它）。
- 插图（`plugin/ImagePlugin.kt`）：落楼后有出图块就照块画，否则跑插图 agent（卡设置的分镜模型，没选用正文模型）调 `draw_image`，按锚点插在段落后；图只存在 `Illustrations`，不进楼层原文、不发给文字模型；交给插图 agent 的正文先过 `Tags.content`。玩家手动「配图」「重画」经 `ChatEngine.illustrateFloor/redraw` 调同一个插件，插件页关掉总开关只停自动配图。
- 范围：只有附加功能做成插件（剧本、候选选项、插图 / 生图、TTS）；构思、正文、联网搜索、填表、MVU 变量结算、总结、正文评审、写作 Skill 是 agent 的基础功能，留在引擎里（联网仍由 `storyTools` 按卡设置的 web 开关给工具）。
- 还没插件化：TTS（不接进聊天）。
- 内置插件暂时都没有设置面板（`panel` 返回空），细项在卡设置里。

## ElecKoi 借鉴（2026-11-03）

ElecKoi 是 AGPL-3.0，只看思路，不搬代码。已采纳：

- MVU replace 类型守卫 `chat/Mvu.kt` `typed()`：数字串转数字、"true"/"false" 转布尔；拒绝把基本值包成 {value,min,max,...} 对象、拒绝把变量组整个换成标量、拒绝数字位写文字。失败原因走 `ChatEngine.settle` 的反馈回给模型。
- `read_variables` / `read_table` 加 `offset` 分页，结尾提示下一页 offset。
- Agent 同参去重：只读工具（`tool()` 构建的，`cached = true`）同一轮同名同参数第二次调用直接返回“前面查过”，插件工具不去重。
- 用量统计 `data/llm/Meter.kt`：协程上下文里挂 Meter，按阶段（构思 / 插件 / 正文）记请求数、工具次数、输入 / 命中 / 输出 token、首字和耗时。OpenAI 流式请求带 `stream_options.include_usage`；`UsageReader` 读 OpenAI / DeepSeek / Claude / Gemini 三种格式。
- 聊天里最新一楼下面的 `RoundPill`（`ui/chat/RoundStats.kt`），点开 `RoundSheet` 看各阶段占比和明细。
- 右侧楼层导航 `ui/chat/TurnRail.kt`：玩家输入 ≥ 4 次才出现，一条横线一轮，点击跳转，拖动预览这一轮玩家说了什么，松手跳转，用户消息落在屏幕顶部。列表倒排、以最底下一项为锚，卡片框（WebView）进屏幕后才长高会把目标顶走，所以跳转后每 150ms 重量一次再校正，至少 1.2 秒、连续三次不动才停，玩家一拖就停手。

- 世界书按 ElecKoi 设定库的思路选读（`StoryTools.catalog()`）：开了工具时，常驻和关键词命中的条目照旧注入；没进提示词的条目在正文和构思的提示里列成目录（序号、名字、关键词、字数），由 agent 用 `worldbook_read` 按需读。关键词命中但超出 token 预算的条目（`WorldBook.Activation.overflow`）排在目录前面，标成“写之前先读”。读取已在提示词里的条目只返回回执。ElecKoi 没有向量召回，GoRP 也不做。
- 还没跟的：ElecKoi 的文件夹路径、条目级读取提示（agentSelectionHint）、必读 / 选读 / 关键词三档开关、对话内设定改动（只存对话差异）、EJS 控制器 + getwi 引用。

候选（还没做）：

- 工作台结果命名版本 + 回滚。
- 渐进式工具披露（先列工具组，按需展开），省 token。
- 工作台编辑先预览、再校验、再由用户保存。
- 预设引用插件工具，插件缺失时提示。
- `required_variables`：卡声明必需变量，缺了提示。
- 压缩摘要模板：保留目标、关键 id、已保存的改动和待办。
