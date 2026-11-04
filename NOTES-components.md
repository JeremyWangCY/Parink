# 组件笔记

每个组件一节：做什么、关键文件、怎么验证过、已知缺口。做三国演义参考卡时按这里逐项对照。

## 初始化工作台（agent）

把一张 ST 卡改造成 GoRP 的分阶段结构，原卡不动，结果存 `profiles/<卡 id>.json`（`CardProfiles.Profile`）。

- 步骤：盘点 → 精读 → 结构分析 → 契约 → 阶段要求 → 记录表（规划 + 逐张）→ 世界书 → 正则 → 验收 → 回修 → 保存。每步落盘（`files/workbench/<卡 id>.json`），中断后续跑。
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

## Agent 循环（通用）

`Agent.run(config, base: Prompt, tools, onCall, onText, maxCalls, parse)`；旧的 `run(config, system, task, …)` 包一层。打底可以是一条任务（工作台），也可以是预设组好的整段对话（构思、正文）：`ToolWire.request` 去掉末尾的助手预填，合并相邻同角色消息，再接上工具轮。工具用 `Agent.tool(...)` 拼，`describe` 是界面进度的那一行。助手轮把接口返回的消息原样发回去（DeepSeek 的 reasoning_content、Claude 的 thinking 签名、Gemini 的 thoughtSignature 都在里面）。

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
- 顺序：先内置（按 `Builtins.ALL`：剧本、候选选项、插图、骰子），后外部；工具重名前面的优先。落楼后只有一个入口 `PluginHost.afterReply`，在填表、变量结算、总结之后跑，拿到的楼层和变量是结算后的。
- 开关两层：插件页总开关（内置默认开，关掉记 `disabled.json`；骰子是默认关的例外，见 `Builtins.DEFAULT_OFF`），每张卡的细项仍在卡设置里，两边都开才生效。内置插件不能删，外部插件不能用内置的 id。
- 注册：清单是常量（`Builtins.ALL`，插件页一打开就有），实现由 `GoRPApp` 启动时 `PluginHost.bind`；候选选项要 ChatEngine，建好引擎后再 bind。
- 已插件化：剧本（`ScriptPlugin`，注记 + 推进整段搬出 ChatEngine；进度面板 `scriptState/seekScript` 还在引擎里）、候选选项（`OptionsPlugin`：回复自带 `<options>` 块就直接记下、不调模型；否则卡开了自动选项才跑选项阶段，生成还是 `ChatEngine.suggest`，手动「要选项」也走它）。
- 插图（`plugin/ImagePlugin.kt`）：落楼后有出图块就照块画，否则跑插图 agent（卡设置的分镜模型，没选用正文模型）调 `draw_image`，按锚点插在段落后；图只存在 `Illustrations`，不进楼层原文、不发给文字模型；交给插图 agent 的正文先过 `Tags.content`。玩家手动「配图」「重画」经 `ChatEngine.illustrateFloor/redraw` 调同一个插件，插件页关掉总开关只停自动配图。
- 范围：只有附加功能做成插件（剧本、候选选项、插图 / 生图、TTS）；构思、正文、联网搜索、填表、MVU 变量结算、总结、正文评审、写作 Skill 是 agent 的基础功能，留在引擎里（联网仍由 `storyTools` 按卡设置的 web 开关给工具）。
- 还没插件化：TTS（不接进聊天）。
- 内置插件的细项在卡设置里；骰子是例外，它有自己的面板（`DicePlugin.panel`），见下一节。其余内置插件 `panel` 仍返回空。

## 骰子（2026-11-04）

把 jerryzmtz/my-tavern-scripts 的「骰子系统（AcuDice）」搬进 GoRP。上游是 **Aladdin Free Public License（AFPL）**，
它的 JS 和 2.2MB 的 `stable.js` 产物一行都没进来；仓库里没有 stable.js，也没有它的片段。
只照它的 API 文档和 `types.ts` 对齐**行为、方法名和返回字段**，Kotlin 全部重写；运行时也不从远程加载任何可执行 JS。

### 做了什么

- `chat/Dice.kt`：纯 Kotlin 掷骰引擎。`NdM` / `dM` / `d%` / `dF`（命运骰 -1/0/+1）、修正 `+N`/`-N`、乘加组合（`2d6+1d4+3`、`3d6*5`、`(1d4+2)*3`）、保留丢弃 `kh/kl/dh/dl`（`4d6kh3`、`2d20kh` 默认 1 个）。
  递归下降解析，非法表达式一律 `DiceException` 加中文说明（不抛未捕获异常、不给负数或 NaN）；上限 200 个骰、1000 面、表达式 120 字、结果 ±10 亿，挡住 `999999d1000` 这种把内存吃光的输入。
  **随机源可注入**（`Random` 参数），同一个种子结果完全一样。
- 检定 `Dice.check`：COC（1d100 ≤ 目标；大成功 1-5、极难 ≤ 目标/5、困难 ≤ 目标/2、成功 ≤ 目标、大失败 96-100）和 DND（1d20 ≥ DC，天然 20 / 天然 1）。
  `successCriteria`（lte/gte）、`modifier`、`rule`（coc/dnd）都能指定；不给时按 1d20 或 gte 推 DND，其余按 COC。修正加在掷骰结果上，不加在目标上。
- 对抗 `Dice.contest`：左右各算一次检定，先比成功失败、再比成功等级（大成功 > 极难 > 困难 > 成功 > 失败 > 大失败）、最后比余量；完全打平时按 `initiator_win` / `initiator_lose` / `tie`。
- `chat/DiceStats.kt`、`chat/DiceService.kt`、`chat/DiceLog.kt`、`chat/DiceWire.kt`、`chat/DiceCalls.kt`：分别是 MVU 变量那一层的属性表、参数入口、每局的流水、给卡片脚本的 JSON 形状、`AcuDice.*` 的方法分发。
- `chat/DiceTables.kt`：**记录表 → 属性 / 检定建议 / 行动选项**。读的是 GoRP 自己的 `Sheet` + `TableData`，不另存一份表。
- `chat/DiceBook.kt`：把记录表和 MVU 合成一本属性书，查值先记录表后 MVU；查不到时说清楚在找哪些表名、哪些列名。
- `chat/DiceCommands.kt`：检定建议表 `骰子命令` 列的解析与执行（检定 / 对抗 / 无·必成·必败）。
- `plugin/DicePlugin.kt`：内置插件 `dice`，声明式面板（掷骰输入框、按属性检定 / 对抗、检定建议按钮、表驱动的行动选项、最近结果）、正文前注记、落楼后标记这批结果已用过。

### 怎么接

- `Builtins.DICE` 进 `Builtins.ALL`，`GoRPApp` 启动时和剧本、候选选项、插图一起 `PluginHost.bind`；`dice` 是 App 级的 `DiceService`，面板、注记和卡片脚本共用同一份流水。
  `DicePlugin` 另外收四个取数函数：`chats.sheetList(chatId)`（这局的表模板）、`chats.latestTables(chatId)`（最新 TableData）、`chats.options(chatId)`（正文自带的选项）、以及往输入框送字的回调（`PluginHost.notify` + `PluginEffect.Input`）。都没给时插件退化成纯 MVU / 纯掷骰，测试就是这么造的。
- **默认关**：`Builtins.DEFAULT_OFF = setOf("dice")`，`PluginStore` 按它决定初始开关——其余内置插件是「没写进 `disabled.json` 就算开」，骰子反过来「写进 `enabled.json` 才算开」，两个文件不会同时记同一个 id。理由写在 `Builtins.DEFAULT_OFF` 的注释里：骰子对每张卡都可用，开着就多一个面板入口、掷过还会往提示词加注记，没用它的卡不该被塞进去。
- `BuiltinPlugin.panel` 多了 `chatId` 和 `ctx` 两个参数（面板要按这一局取变量，原来的签名只有 action/values）。`PluginHost.panel` 把宿主手上已有的两样传下去；设置页里没有对话，传 null，面板自己说清楚。
- 提示词：`prompt(turn)` 读这一局「还没进过提示词」的结果，没有就返回 null。落楼后 `afterReply(turn)` 调 `consume`，所以重试不会重复注入，下一轮也不再啰嗦。一次最多列 6 条，多的只说「另有 N 条」。
- 脚本层：`assets/frame/acu-dice.js` 定义 `window.AcuDice`（version / roll / check / checkByCharacter / contest / getLatestCheck / getLatestContest / getHistory / listCharacters / getCharacterAttributes / getAttributeValue / getCheckSuggestions / getSheetOptions / runCommand / on / off / onReady）。
  后三个是记录表那一侧的出口：建议列表（展示文本 + 命令原文）、表驱动的行动选项、按命令原文执行一条。属性同样走记录表优先的那本属性书。
  它只做参数整理和转发，走 `helper.js` 已有的 `call()` 通道（为此把 `call` 暴露成 `window.__gorpCall`），宿主那边由 `FrameCalls` → `DiceCalls` 落到同一套 `Dice` 上——**JS 里没有一行掷骰逻辑**。
  `CardFrame.FrameScripts.load` 把它排在 helper.js 之后加载。
- `AcuDice.gacha` / `AcuDice.profiles` 以及 `listPresets` / `getPresetSummary` / `getActivePresetId` 都在：调用得到 `{ supported: false, reason: "GoRP 未支持：…" }` 或空列表，不抛未捕获异常，卡的脚本照常跑下去。
- `check` / `contest` 只在成功之后发事件（`on('check')`、`on('contest')`）；参数错误走 rejected Promise，不假装掷过。
- **和上游的已知差异**：上游的 `roll` 是同步的，这里的掷骰在宿主算，所以 `AcuDice.roll()` / `check()` 等一律返回 Promise。照文档写 `AcuDice.roll('2d6')` 没问题，但 `AcuDice.roll('2d6').total` 会拿到 undefined，要 `await`。桥的文件头里写了这一条。

### 属性从哪来

**记录表优先，MVU 变量补充**（2026-11-04 第二轮：用户要的是「骰子系统跟记录表息息相关」）。

记录表指这一局最新的填表结果 `MemoryStore.Memory.latestTables` `TableData`，就是正文每轮填、工具 `read_table` 读的同一份，**没有另存一份表**。
读法在 `chat/DiceTables.kt`，识别规则照上游「表格模板兼容说明」，**表名和列名都按关键词包含判断**：

| 读什么 | 认什么 |
|---|---|
| 主角表 | 表名含 `主角` / `玩家` / `角色信息` / `user` / `<user>` |
| NPC 表 | 表名含 `重要角色表` / `重要人物表` / `NPC` / `人物` / `角色` / `伙伴` / `队友` |
| 名称列 | 列名含 `姓名` / `名称`（或列名叫 `name`） |
| 属性列 | 列名含 `属性`——`基础属性`、`特有属性`、`特别属性` 都认 |
| 检定建议表 | 表名含 `检定建议`，列 `展示文本` + `骰子命令`（找不到用第 2、3 列） |
| 选项表 | 表名含 `选项`，除 `row_id` 外每个非空单元格都是一条 |
| 交互列 | 任意表里列名含 `交互`，`交谈,观察,离开` 拆成三条 |

- 表名两个都试：`Sheet.name`（导入名）和 `Sheet.schema.label`（DDL 里 `CREATE TABLE x ( -- 中文名` 的注释）。
- 属性单元格 `力量:55; 敏捷:40; 侦查:70`：中英文冒号、中英文分号 / 逗号 / 顿号 / 换行都分隔；值不是整数的条目、没冒号的条目整条跳过，不因为一格写坏就整块失败。
- 同一个角色：**主角表压过 NPC 表**；一张表里 `基础属性` 压过 `特有属性` / `特别属性`（同名以先写的为准）。
- 记录表没有再退回 MVU 变量（`chat/DiceStats.kt`，原来的那一层全留着）：有 `角色` 组时按角色分表，没有就整个 `stat_data` 当一个人的属性；`[值, "说明"]` 取 值；「$」开头的元数据键跳过。
- **查不到就明确失败**，并且说清楚在找什么：「记录表里没有「艾拉」的「游泳」。找的是：表名含 主角/玩家/… 或 重要角色表/NPC/… 的表，名称列含 姓名/名称，还要有一列列名含「属性」；这局导入的表：…；记录表里的角色：…」。脚本层抛 `DiceException`，`getAttributeValue` 按文档口径返回 null。不猜、不给默认值。
- **不能被表绑死**：没导入记录表、或这局还没填过表时，面板照常打开，只是退回 MVU / 纯掷骰；表读取抛异常也只会降级，不挡面板。

### 检定建议与行动选项

- `检定建议表` 的每一行在面板上是一个按钮（按 `展示文本` 列的字），点了按 `骰子命令` 执行并进流水。语法：`检定 <角色> <属性> [难度=<难度>]`、`对抗 <角色A> <属性A> vs <角色B> <属性B>`、`无` / `必成` / `必败`（不掷骰）。难度 `困难` / `极难` 换成 `-20` / `-40` 的修正，认不出的按普通算。
- 一行命令坏了不影响整张面板：那一行换成一行「这条命令用不了：…」，其余行照样是按钮。
- 行动选项：选项表 + 交互列，面板上点一下走 `PluginEffect.Input`（和外部插件同一条效果流，`PluginHost.notify`）把文字送进输入框，没有新造输入通道。
- **和 `OptionsPlugin` 不打架**：回复自带 `<options>` 时那就是正文的选项，表驱动的排在其后、同名的只留正文那条，界面上的 `Chips` 仍然只显示正文那一份（`ChatEngine.options` 没被改）。

### 非目标（及原因）

- **数据库本体（AutoCardUpdaterAPI）本身 / `sheet_*` 的导入导出**：那是另一个插件的功能（建表、编辑、备份、模板校验）。GoRP 有自己的记录表（`data/memory/Sheets` + `TableSql` + `MemoryStore`），骰子读的就是这一套，没有第二份。
- **仪表盘 / 关系图 / 地图模块 / 物品栏 / 装备展示 / 头像管理**：上游这些是 2MB 前端里的浮层 UI，GoRP 用原生 Compose 面板，没有对应物。骰子只取其中和掷骰有关的两样：属性、行动建议。
- **模板检验预设**：靠自定义预设配置表名映射、按 error/warning/info 分层检查缺表缺列，是给模板作者的工具栏。GoRP 这边表是用户自己导入的，骰子读不到时直接在面板上说清在找什么，不额外做一套检查器。
- **抽卡 / 骰子商店 / 卡池 / 碎片**：依赖商店 UI、物品目录、库存表和一套持久化，属于另一个功能而不是「掷骰」，验收也把它划在非目标里。`AcuDice.gacha` 因此只留一个明确返回「未支持」的桩。
- **配置方案 profiles / 备份**：上游是给整套骰子前端（主题、立绘、面板布局）用的配置包，GoRP 这边没有那套前端可配，搬过来只是空壳。`AcuDice.profiles` 同样只留桩。
- **教程引导、主题 / 立绘 / 表情、2MB 的前端界面**：那是 SillyTavern 里的浮层界面，GoRP 用原生 Compose 面板（`PanelNode`），复刻它既没意义也踩许可证红线。
- 骰子记录只放内存（`DiceLog`），不写楼层变量、不改卡，进程重启就没了；要跨会话留档是另一个功能（得落库、得能删），没做。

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
