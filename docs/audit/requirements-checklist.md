# GoRP 需求审计清单

> 审计时间：2026-11-05 14:40～15:10（Asia/Shanghai）
> 审计基线：main = `e040d6d`；三条待合分支 `claude/stage-prompts-edit-bdadcf`（c397145）、`claude/table-sqlite-96f216`（93a73f9）、`claude/workbench-ui-5b96da`（86c5011）。
> 判定口径：**按「三条分支全部合并后」的状态**。因此凡只在分支里的实现也记为「已实现」，并注出分支名。
> 只读审计：未跑 gradle、未构建、未开模拟器、未修改任何生产代码，只写本文件。

## 0. 说明与证据约定

- 证据写法：`分支/相对路径:行号`。分支前缀四个：
  - `stage/` = `claude/stage-prompts-edit-bdadcf`（c397145）
  - `sqlite/` = `claude/table-sqlite-96f216`（93a73f9）
  - `ui/` = `claude/workbench-ui-5b96da`（86c5011）
  - `main/` = main（e040d6d）
  - 不带分支前缀的 `chat/xxx.kt`、`ui/xxx.kt`，指「三个分支里该文件内容一致」的公共部分，按所在分支根目录解析。
  - 路径根一律是 `<分支工作区>/app/src/main/java/dev/gorp/app/`；`assets/`、`docs/` 相对 `app/src/main/` 或仓库根。
- 「已实现 / 部分 / 未实现 / 无法判定」四个档：
  - **已实现**：找到直接对应的代码路径，且有测试或实际调用链。
  - **部分**：主功能在，但需求里的某个明确子句没有落地（缺口写在该条下）。
  - **未实现**：搜遍三个分支都没有对应实现。
  - **无法判定**：需求本身含糊、或只能靠真机/实测确认而本轮不能实测。
- **注意**：本轮不构建、不实测，所以「已实现」只代表**代码存在且路径通顺**，不代表真机跑通。
- 另一个重要事实：审计过程中发现**主工作区正在做集成分支**（`integrate/20261105`，已合入 stage + ui，正在合 table-sqlite，`Stages.kt` 与 `Sheets.kt` 有未解决冲突）。本报告按分支状态判定，不受集成进度影响。
- 需求来源缩写：
  - `TR` = 会话转录 `b808d660-….jsonl` 中**用户本人**的消息（共 385 条含 agent 噪声，筛掉图片/跨会话消息/系统事件后 **95 条真实用户消息**，编号 #001～#381 与附录一致）。
  - `H1` = `%TEMP%\gorp-handoff.md`（2026-11-04）；`H2` = `%TEMP%\gorp-handoff-20261105-2.md`（2026-11-05）；`H3` = `docs/handoff-20261105-083037.md`。
  - `M:x` = `~/.claude/projects/C--Users-Laptop/memory/x.md`。
  - `N` = `NOTES-components.md`。

---


## 一、核心玩法

### C01 统一输出标签体系

- **需求原文**：「选项统一成一个固定的标签，比如都叫 <options> 包裹；正文的标签都有 <content> 包裹，这个是我的诉求，你是在初始化里把类似的定下来，这样初始化之后好验证，也好改」（TR #285）；「extra 这种可以做除外的处理，还是叫吐槽这种……除此以外记得你是需要改正则的」（TR #292）
- **来源**：TR #283 #285 #292；M:gorp-review-default-on；N:54–57
- **是否实现**：**已实现**
- **证据**：`stage/chat/Tags.kt:18–29`（ALL 表：content/think/plan/options/status/recap/disclaimer + 旧写法 aliases）、`:29` PROTOCOL 保留 UpdateVariable/initvar/StatusPlaceHolderImpl/imgthink、`:57–61` META_NAME（吐槽/弹幕类兜底隐藏但不改名）、`:66/72/105/112` display/prompt/content/options、`:177` guide() 给工作台；测试 `stage/chat/TagsTest.kt`
- **缺口**：无

### C02 改标签必须同步改正则（新旧都认），并进验收

- **需求原文**：「改了这些标签，对应的正则也是需要改的」（TR #292）
- **来源**：TR #292；M:user-style-profile 第 7 条；H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/Tags.kt:162–174` regexMisses/regexGaps（拿 <旧>样例</旧> 与 <新>样例</新> 各试一次）；`stage/chat/Workbench.kt:388` regexTask 带入本卡改名清单；验收项走 Tags.regexGaps
- **缺口**：无

### C03 改了卡就要顺带改首楼/开场白

- **需求原文**：「这样改卡，可能首楼也要跟着改一下，你这个有做到吗」「改造的时候在卡改完之后顺带改好，行不行？」（TR #293 #294）
- **来源**：TR #293 #294；N:46,58
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:471–479`（Step.OPENING → rewriteOpenings → openingChecks）、`:489–494`（engine.syncOpenings 同步已有对话首楼）、改造路径 `:574`；`stage/chat/Tags.kt:135` rewrite、`:144` sameStory 校验
- **缺口**：卡设置关掉「用改造结果」时已同步的首楼不会自动换回（N:46 已记作 G14，属已知遗留）

### C04 正文评审默认开启，流程为 正文 → 评审 → 插图 → 输出

- **需求原文**：「评审就是默认开着的，这个才是优于传统 sillytavern 的地方，可以在正文的基础上优化掉问题」（TR #287）
- **来源**：TR #287；M:gorp-review-default-on
- **是否实现**：**已实现**
- **证据**：`stage/data/card/CardSetups.kt:40–41`（review Stage，注释写明「默认开」）；`stage/chat/ChatEngine.kt:809`（review 在落楼前、afterReply 之前）、`:857–878` review()；afterReply 里插图在 `:954–961` 插件分支
- **缺口**：无

### C05 评审只改表达（格式/语病/AI 味），不改剧情事实和变量，不动标签块

- **需求原文**：「评审也是有改正文和插图图片的能力的，再它评审完之后，需要把格式改成正确的，去语病和 ai 味然后再输出给我」（TR #284）
- **来源**：TR #284；M:gorp-review-default-on
- **是否实现**：**已实现**
- **证据**：`stage/chat/Review.kt:31–36` RULES（不改剧情走向/事实/对白意思）、`:73–79` PROTECTED（UpdateVariable/initvar/status/options/think/plan/recap/imgthink/disclaimer/StatusPlaceHolderImpl 与 image### 块）、`:85–98` apply 跳过保护块与带尖括号的替换；测试 `stage/chat/ReviewTest.kt`
- **缺口**：无

### C06 评审不复查插图

- **需求原文**：「不需要评审复查插图」（TR #286）
- **来源**：TR #286
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatEngine.kt:809–811` 评审只接收 text 并返回替换文本；插图在 `:954–961` 插件分支，两者无回写关系
- **缺口**：无

### C07 给正文 AI 的上下文去掉图片和变量等非正文内容

- **需求原文**：「（这个才是图文交错的内容给 rp 的人看的，去掉图片和变量等非正文内容之后给正文 ai 写后续）」（TR #284）
- **来源**：TR #284
- **是否实现**：**已实现**
- **证据**：`stage/chat/PromptBuilder.kt:156`（历史助手楼层过 Tags.prompt）、`stage/chat/Stages.kt:37` transcript 用 Tags.content、`stage/chat/ChatEngine.kt:1070` 填表用 Tags.content(Mvu.forPrompt(...))；图只存 Illustrations，不进楼层文本（N:94）
- **缺口**：无

### C08 评审开着时正文不流式显示；插图占位逐张填

- **需求原文**：「因为我们是要走评审和插图，所以正文往往不需要流式输出，你觉得呢？」→「按这个改」（TR #366 #367）
- **来源**：TR #366 #367；H2（12a2a36）
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatEngine.kt:73–79`（Generation.writing(text, hidden)，hidden 时只报「正文 · N 字」并把草稿放 draft）、`:768–769`（hidden = setup.review.enabled）；`stage/ui/chat/ChatScreen.kt:404–406`「看草稿」折叠；`stage/plugin/ImagePlugin.kt:90–98` illustrations.hold 先占位、`:100–103` 画好一张填一张；测试 `stage/chat/HiddenDraftTest.kt`
- **缺口**：无

### C09 构思 agent（输出 plan 块，可调工具）

- **需求原文**：「每轮几个模型：(1) planner —— 剧情规划并列出前文相关内容」（M:gorp-multi-model-vision，用户 2026-11-02 亲述设计）
- **来源**：M:gorp-multi-model-vision；N:74–83
- **是否实现**：**已实现**
- **证据**：`stage/chat/Stages.kt:60–88`（任务模板带 plan 块结构）、`stage/chat/ChatEngine.kt:881–909` plan()、`:1521` PLAN_CALLS = 10、`:900` agent.run 带工具；`stage/chat/StoryTools.kt`
- **缺口**：无

### C10 构思记忆召回 recall（分号前纪要编码、分号后表格行主键/别名，带理由，程序校验丢弃不存在的）

- **需求原文**：「构思输出 <recall>AM0003（理由）, …; 沈知遥, 档案室</recall>。分号前是纪要编码，分号后是绿灯行主键或别名；数量按需，每条要写理由；程序校验，不存在的丢弃」（H2 第二阶段）；「那就 1,2,4 吧……1 和 4 可以把它觉得相关的编码索引写入提示词给正文呀，本身就是剧情推进该做的事」（TR #381）
- **来源**：H2；TR #381
- **是否实现**：**已实现**
- **证据**：`stage/chat/Recall.kt:21–25` tag()、`:31–52` parse（括号里的理由不拆）、`:55–68` resolve/of、`:71` note()；任务提示词 `stage/chat/Stages.kt:80–86`；`stage/chat/ChatEngine.kt:763–765`（程序校验 + Log.w 记认不出的）；楼层召回详情 `stage/ui/chat/RoundStats.kt:127,135–145`（每条一行名字+理由，点开看全文）
- **缺口**：无

### C11 召回的条目算本轮已触发的绿灯，注入正文与填表，并与关键词触发去重

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatEngine.kt:766`（Stages.memory(older, lights, scan + plan, recalled.ids)）、`:748`（tools.tablesInPrompt = TableLights.active(lights, scan)）、`:773`（Recall.note(recalled)）；`stage/chat/Stages.kt:137–139`（渲染时过滤已召回 id）；`stage/chat/TableLights.kt:76–78` active()
- **缺口**：无

### C12 记录表：TavernDB 风格 SQL 表，填表阶段每轮用 SQL 更新

- **来源**：M:gorp-multi-model-vision；M:gorp-sanguo-reference-card；N:24
- **是否实现**：**已实现**
- **证据**：`stage/chat/Stages.kt:91–107` update 任务（只输出 tableEdit 里的 SQL）、`stage/chat/ChatEngine.kt:1057–1094` fillTables；执行引擎 `sqlite/data/memory/TableSql.kt`、`sqlite/data/memory/TableDb.kt`、`sqlite/data/memory/SqlEngine.kt`；存储 `data/memory/MemoryStore.kt`（按楼层 JSON 快照）
- **缺口**：无

### C13 候选行动由填表那一趟顺手产出，不再单独跑选项 agent

- **来源**：H3（ab1e229）；N:249
- **是否实现**：**已实现**
- **证据**：`stage/chat/Stages.kt:98`（填表提示注入 Checks.rules）、`stage/chat/ChatEngine.kt:1082`（解析 SQL 前 Tags.withoutOptions 切掉选项块）；候选条合并 `ChatEngine.options:1225–1234`；N:249 记录 OptionsPlugin/Stages.options/卡设置「候选」行已删除
- **缺口**：无

### C14 检定：6 个选项、开启时 3 条要检定、关闭时全部不检定；由设置控制

- **需求原文**：「主角信息表，重要角色表，全局数据表，纪要表，建议表（需要一个设置来控制检定是否打开，六个选项，三个需要检定，三个不需要怎么样？，如果不打开检定的设置，则全不需要检定）」（TR #352）
- **来源**：TR #352；H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/Checks.kt:15–16` COUNT=6 / CHECKED=3、`:35` checkedOf（关闭时返回 0）、`:47–53` note（规则写进建议表 note，开/关两种都写）、`:100–109` problem（填完校验条数与检定条数，不对交回重写）、`:62–70` prepare（row_id 上限改到 6）；`stage/data/card/CardSetups.kt:72–76` checks 开关；`stage/chat/Workbench.kt:372` 初始化时按卡与预设自动定默认值
- **缺口**：无

### C15 选中要检定的选项时由程序本地掷骰，结果以小字插入输入框且用户可编辑

- **需求原文**：「选择需要检定选项一般就是进行一次程序投，然后根据数值给判定结果（这个数值是放在输出框里面的，你可以把它的字缩小一点，不和输出内容大小一样）」（TR #353）
- **来源**：TR #353
- **是否实现**：**已实现**
- **证据**：`stage/chat/CheckRoller.kt:78–83` roll（随机源可注入）、`:104` withResult、`:107–115` insert（插入光标处）；`stage/ui/chat/ChatScreen.kt:746` checkStyle = SpanStyle(fontSize = 0.85.em, color = tones.faint) + visualTransformation = CheckMarks.transform（小字），输入框是 BasicTextField，可继续编辑
- **缺口**：无

### C16 有骰子按钮，可对任何人主动发起检定

- **需求原文**：「自己也可以和任意人主动发起判定来进行描述」（TR #353）
- **来源**：TR #353
- **是否实现**：**已实现**
- **证据**：`stage/ui/chat/ChatScreen.kt:354,769–771`（Casino 图标按钮 → rolling）、`:358` CheckPanel；`stage/ui/chat/CheckPanel.kt:53–91`（选角色/属性/难度 → CheckRoller.roll）；`stage/chat/ChatEngine.kt:1253–1259` checkBook（记录表 + MVU 合成属性书）
- **缺口**：无

### C17 选项永远不是唯一的路，用户可以自己写

- **来源**：TR #353；M:user-style-profile 第 4 条
- **是否实现**：**已实现**
- **证据**：`stage/chat/Checks.kt:39` RULES_TAIL「玩家也可以不选，自己写行动。」（写进建议表 note）；输入框自由输入无限制
- **缺口**：无

### C18 MVU 变量结算

- **来源**：M:gorp-sanguo-reference-card；M:gorp-multi-model-vision
- **是否实现**：**已实现**
- **证据**：`stage/chat/Mvu.kt:17–26`（initvar 初值、mvu_update 后台结算、UpdateVariable 直接执行、stat_data 楼层快照、StatusPlaceHolderImpl）、`:36–40`、`:343`；`stage/chat/ChatEngine.kt:938–942`（settle 先于填表与插件）、`:1322` settle()；ElecKoi 的 replace 类型守卫 `Mvu.kt typed()`（N:274）
- **缺口**：无

### C19 总结（每 3–5 轮一次；纪要表随总结写）

- **需求原文**：「(4) every 3–5 rounds a summarizer records those rounds」（M:gorp-multi-model-vision）
- **来源**：M:gorp-multi-model-vision
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatEngine.kt:1137–1151` summarize（`:1151` 按 setup.window 计轮数）；`stage/data/card/CardSetups.kt:43,156–157` DEFAULT_WINDOW = 4、WINDOWS = 2..8；周期表随总结写 `ChatEngine.kt:950–952`
- **缺口**：无（窗口做成 2–8 可选，比「3–5」更宽，属实现细化）

### C20 插图：独立插图 agent，挑 1~2 个瞬间，按锚点插入

- **来源**：N:88–102
- **是否实现**：**已实现**
- **证据**：`stage/plugin/ImagePlugin.kt:50–108`（插图 agent、draw_image、MAX_PER_FLOOR）、`stage/chat/Illustrator.kt`（guide/compose/weave/anchor）、`stage/data/image/Illustrations.kt`；`:24` 图不进楼层原文
- **缺口**：无

### C21 正文自带 image###…### 出图块照旧按块画

- **来源**：N:95
- **是否实现**：**已实现**
- **证据**：`stage/plugin/ImagePlugin.kt:111–135` drawBlocks；`stage/chat/ImageBlocks.kt`；测试 `ImageBlocksTest.kt`
- **缺口**：无

### C22 图不进楼层原文、不发给任何文字模型

- **来源**：N:94
- **是否实现**：**已实现**
- **证据**：`stage/plugin/ImagePlugin.kt:24` 注释与实现；`data/image/Illustrations.kt` 独立索引；PromptBuilder 组装路径无图
- **缺口**：无

### C23 剧本模式（导入 TXT/Markdown/EPUB，按进度喂给构思）

- **来源**：N:122
- **是否实现**：**已实现**
- **证据**：`stage/data/story/StoryScripts.kt:86–87`（EPUB 按 spine）、`stage/plugin/Builtin.kt`（ScriptPlugin 在 ALL 里）、构思注入 `stage/chat/Stages.kt:123–125` script()
- **缺口**：无

### C24 带要求重写最后一楼

- **来源**：N:110
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatEngine.kt:514` regenerate(chatId, feedback)（feedback 拼进 rewrite 注记 `:750`）
- **缺口**：无

### C25 多版本回复 swipes（切版本时编辑过的正文与变量不丢）

- **来源**：N:120
- **是否实现**：**已实现**
- **证据**：`chat/Swipes.kt`、`chat/SwipeState.kt`、`stage/chat/ChatEngine.kt:837–841` keepSwipes；测试 `SwipeStateTest.kt`
- **缺口**：无

### C26 调试 agent（玩家说哪里不对，读楼层/显示/变量/上一次请求判断归属）

- **来源**：N:121
- **是否实现**：**已实现**
- **证据**：`stage/chat/Debugger.kt`（130 行，只读、不重生成）
- **缺口**：无

### C27 每阶段独立选模型（含插图用单独的文字模型）

- **需求原文**：「不同的轮可以用不同模型和不同预设（填表和正文的预设肯定是不一样的）」（TR #124）；「(1) planner… (2) writer… (3) variables/insertions model；(4) summarizer」（M:gorp-multi-model-vision）
- **来源**：TR #124；M:gorp-multi-model-vision
- **是否实现**：**已实现**
- **证据**：`stage/data/card/CardSetups.kt:21–28` Stage(model, preset…)、`:33–41`（plan/write/update/summary/review 各一个 Stage）、`:58–59` imageModel；UI `stage/ui/settings/CardSetupSheet.kt:335`「模型」行；插图模型注入 `plugin/ImagePlugin.kt:108`
- **缺口**：无（preset 字段按 H3 的设计只归正文：CardSetups.kt:17 注释与 pruneSkills:119 显式去掉其它阶段的 ST 预设、改用 StagePresets 条目——这是后续演进，不算缺口）

### C28 模型设置与预设设置分开存放，支持多个模型多个预设

- **需求原文**：「Model settings and preset settings live in separate places; there are multiple models and multiple presets.」（M:gorp-multi-model-vision）
- **来源**：M:gorp-multi-model-vision
- **是否实现**：**已实现**
- **证据**：`data/llm/ModelSettings.kt`（多个服务 + profiles）、`data/preset/PresetStore.kt`（多个预设，`:42` 导入、`:67` 条目开关）、UI `ui/settings/ServiceList.kt` / `PresetList.kt` 分页
- **缺口**：无

### C29 填表与插图并行（都不改正文，变量结算先做）

- **来源**：N:250；H3（ab1e229）
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatEngine.kt:943–965`（coroutineScope + async 两支；分支各自 StageName 记用量 `:944–946`）；变量结算在 `:938–942` 先做
- **缺口**：无

### C30 三国演义参考卡（用户明确要求暂缓）

- **需求原文**：「When GoRP is nearly finished, the user will ask for a 三国演义 template card… Don't build it until asked」（M:gorp-sanguo-reference-card）
- **来源**：M:gorp-sanguo-reference-card
- **是否实现**：**未实现（用户明确要求暂缓）**
- **证据**：三个分支与 main 均无 assets 下的三国卡；NOTES-components.md 作为「做卡时对照」的笔记在维护
- **缺口**：等用户点单，届时逐项对照 NOTES-components.md 的组件清单

---


## 二、初始化工作台

### W01 工作台是 agent：能调工具、能联网搜索，不是一次性 prompt

- **需求原文**：「工作台不是 oneshot 的，它是要可以调用工具，可以调用网络去搜索的，像 agent 一样进行改造」（M:gorp-workbench-agentic）
- **来源**：M:gorp-workbench-agentic；TR #145「先做工作台」
- **是否实现**：**已实现**
- **证据**：`stage/chat/Agent.kt`（tool calling 循环，`:68` 说明）、`stage/chat/WorkbenchTools.kt:33` 工具清单（search_card / read_part / web_search / fetch_url / test_regex / check_sheet / render_opening / test_book）、`stage/chat/Workbench.kt:296–310` work() 走 Agent.run；联网开关 `ui/settings/WorkbenchSheet.kt:118`「联网」
- **缺口**：无

### W02 分步流程：盘点→精读→结构分析→契约→阶段要求→记录表→世界书→正则→验收→回修→开场白→保存，每步落盘可续跑

- **来源**：H2/H3；N:24；TR #145 #150 #152 #156
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:226–229` Step 枚举（INVENTORY/READ/ANALYZE/CONTRACT/SHEETS/GUIDE/BOOK/REGEX/VERIFY/FIX/OPENING/SAVE/CUSTOM）、`:312–497` 顺序执行、每步 save(cardId, run)；断点续跑 `Workbench.kt` Active 标记（N:64）
- **缺口**：无

### W03 精读：装得下就一次全给；装不下给目录 + 按需读（替代固定 3 万字切块）

- **需求原文**：「精读：材料装得下就一次全给；装不下就先给目录，再按需读条目。精读之后的各步共用同一段缓存前缀」（H1 已定设计）；「你这个思路比较好」「现在就让他改」（TR #313 #314）
- **来源**：H1；M:gorp-workbench-reading；TR #313 #314
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:312–328`（fits(parts, config) → readAllTask 或 readIndexTask；Run.readMode = READ_WHOLE / READ_INDEX）、`Workbench.kt:29`（N 记录）、工具 read_entries `chat/WorkbenchTools.kt`；上下文推断 `ContextWindow.guess`（N:63）
- **缺口**：无

### W04 每步产出校验不过就交回 agent 改，几次不过记错继续往下跑，不整步中止

- **需求原文**：H1/H2 的 P1 教训（回修产出建表语句不合法时整个初始化抛异常中止）
- **来源**：H2；N:25
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:348–359` attempt()（异常记 run.errors 后返回 null 继续）、`:364/374/381/388` 各产出步都用 attempt；网络类 IOException 例外（照常抛出、停在这步），`:352–353`
- **缺口**：无

### W05 验收：程序检查 + 独立评审 agent 逐条对照契约；未过项照样保存并显示

- **来源**：N:34；H3「验收 8 项未过」
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:399–405` verify()、`:1728–1745` CORE_SHEETS 等程序检查、`:402` reviewTask 模型评审；UI 显示未过项 `ui/settings/WorkbenchSheet.kt:84`（pending = 有未过项）
- **缺口**：无

### W06 回修：只提交补丁（guidance/sheets/book/regex），留最好的一版，未过项不减少就停

- **来源**：N:39–45,53；TR #156「做自动回修」
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:414–469`（while run.fixable，patch 合并、逐项校验 FIX_ITEM_RETRIES、`kept = after < failed.size` 决定采纳、否则 fixStopped）、`:734` FIX_ROUNDS = 2、`:784` FIX_CALLS = 12；测试 `stage/chat/WorkbenchFixTest.kt`
- **缺口**：无

### W07 回修能改预设调整（换文风、换互斥组默认项、改人称、补思考标签）

- **来源**：H2（d9b7707）
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:1170`（回修 JSON 的 tune 字段）、`:1292–1304`（`PresetTune.revise(out.tune, patch, preset)`）；`stage/chat/PresetTune.kt:52–75` choose/chooseStyle/linked
- **缺口**：无

### W08 改造（初始化之后按个人需求再改）走同一个工作台页，可写需求 + 可用预设

- **需求原文**：「跑完以后按钮会变成改造，根据个人的需求进行改造，比如要加入特殊的世界观，加人物什么的」（TR #251）；「改造按钮导向的也是工作台页呀……工作台也需要可以自己写需求，来让 ai 改（也要有预设让 ai 知道改后的格式，可以自己加预设）」（TR #267）
- **来源**：TR #251 #267
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:523` customize()、`:228–229` Step.CUSTOM；UI `ui/settings/WorkbenchSheet.kt:123`「改造」按钮（request 非空才可用）、`:145–151` 需求输入框、`:109``PresetPick`（工作台预设）；预设文件管理 `Workbench.kt:84–101`（savePreset/deletePreset，纯文本 .md）、UI `WorkbenchSheet.kt:316–333`
- **缺口**：无

### W09 改造是两个 agent：改造 + 独立评审打分，低于 7 分带着意见重做一次

- **来源**：N:50
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:540–569`（JUDGE 流程）、`:560`「评审」阶段
- **缺口**：无

### W10 改造可撤销（撤销最近一次改造，恢复阶段要求/世界书/开场白/已同步首楼）

- **来源**：N:58；TR #267（可加预设）
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:610` undoCustom()；UI `ui/settings/WorkbenchSheet.kt:159–161` 撤销按钮（仅最新一条）
- **缺口**：只能撤销最近一次（多次改造要逐次撤），符合 N:58 描述，不算缺口

### W11 记录表保护：五张表永远不能删

- **需求原文**：「主角信息表，重要角色表，全局数据表，纪要表，建议表（检定建议）一定不能删」（TR #349 #351 #352）；M:gorp-sheets-keep-priority
- **来源**：TR #349 #351 #352；M:gorp-sheets-keep-priority
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:1028–1052`（isOptionSheet / isGlobalSheet / isSummarySheet / isCharacterSheet / mustKeep）、`:1054–1060` coveredReason（drop 必须说明被变量/其它表覆盖）、`:1063` DROP_SHARE = 3（一次最多删 1/3）、`:1066–1094` sheetsTask 提示词、`:1662` 落表时 kept 校验、`:1736–1745` CORE_SHEETS 验收检查；测试 `WorkbenchTest.kt`
- **缺口**：无

### W12 初始化步骤重排：记录表在阶段要求之前（阶段要求对着具体表列写）

- **来源**：H3
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:227` Step 枚举顺序 SHEETS 在 GUIDE 前、`:362–377` 执行顺序；`guideTask(card, preset, run.sheets ?: template, checks)` 带入表
- **缺口**：无

### W13 初始化能读聊天预设（预设也在改造范围内）

- **来源**：N:59；H2 P3（契约里出现工作台做不到的验收项）
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt`（material 拼入 preset，N:59 描述）、UI `ui/settings/WorkbenchSheet.kt:110` ChatPresetPick；契约范围排除预设：`Workbench.kt:1099`「accept…只针对工作台能产出的东西」
- **缺口**：无

### W14 正文预设优化：思维链统一 think、挑 1-3 种文风只开最合适的、互斥组各选一个默认且正则跟着走、人称可改

- **需求原文**：「不是每个阶段一个预设呀，这个是要靠初始化来优化的，比如把思维链统一什么的，要在初始化里选好合适的 1-3 个文风。然后打开 ai 觉得最适合的。（角色里面需要填是第几人称，这个你记得要改，或者说正文预设里必须可以改），像这种吐槽呀，这类预设里选一个的，ai 在初始化中也会选较为合适的设置默认打开（正则甚至可以跟着开）」（TR #356）
- **来源**：TR #356；H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/PresetTune.kt:24–42`（entries/rewrites/regex/styles/groups/person/think/why）、`:52–61` choose/chooseStyle、`:64–75` linked（互斥组联动正则）、`:89–100` unifyThink/unifyThinkRegex、`:108` detectPerson；初始化里跑 `Workbench.kt:391–394`，模型判断 + 字面兜底；UI 可改 `ui/settings/CardSetupSheet.kt:163–172`（人称行 + 文风行 + 互斥组行）；应用 `ChatEngine.kt:194`（PresetTune.apply）、`:213`（personNote）；测试 `PresetTuneTest.kt`/`PresetTuneReviseTest.kt`/`PresetDecideTest.kt`
- **缺口**：无

### W15 每个 agent 有自己的「预设」目录（勾选的常驻生效、可编辑；信息类内容放世界书不放这里）

- **需求原文**：「不同 agent 的 skill 应该是不在一个目录里的，你这个应该是这么做的吧」（TR #350）；「勾选的 skill 是常驻激活，在这里也叫预设得了，反正也可以编辑是吧，把编辑功能一起集成了……信息类型的不要放进去，像什么世界观什么的」（TR #354）
- **来源**：TR #347 #350 #354；H3
- **是否实现**：**已实现**
- **证据**：`stage/data/story/StagePresets.kt:10–19`（五个阶段各一份，存 skills/<阶段>/<名字>.json）、`:42` enabled()、`:46–63` save/delete、`:156–157` isOn；UI `ui/settings/CardSetupSheet.kt:378–438` StagePresetSheet（开关、编辑、新建、内置徽标）；`ui/settings/SkillEditor.kt`；测试 `StagePresetsTest.kt`
- **缺口**：无

### W16 内置条目只读、只能开关或另存一份

- **来源**：H3；N:173
- **是否实现**：**已实现**
- **证据**：`stage/data/story/StagePresets.kt:174–238` BUILTIN、`:49` save 拒绝内置名、`:59` delete 不删内置；UI `ui/settings/CardSetupSheet.kt:413–419`（内置走 off 名单而非删除）
- **缺口**：无

### W17 阶段要求（guidance）可见可改

- **来源**：H2；N:48；TR #347「初始化更多还是依赖每个 agent 自己的提示词（这个要可以让人看到和编辑）」
- **是否实现**：**已实现**
- **证据**：`stage/ui/settings/CardSetupSheet.kt:296–304`（五个阶段各一行 Guide）、`:352–367` GuideEditor（可编辑 + 只读基础提示词对照）、`:287–289` 未初始化也能手写
- **缺口**：无

### W18 工作台面板 ≤ 2/3 屏、步骤两列、有查看/保存按钮、能看每步改了什么

- **需求原文**：「初始化卡，下面的内容太多了，不是说不行，只是别全都是竖行下来，也没有查看和保存的按钮，所以你要记得优化前端不要显示的那么拥挤，至少不能超过 2/3 的屏幕吧」（TR #360）；「现在初始化每一项点进去，怎么都不知道你改了什么，而且为什么失败的有的多」（TR #364）
- **来源**：TR #360 #364；M:ui-compact-no-filler-copy
- **是否实现**：**已实现**
- **证据**：`ui/settings/Kit.kt:481–496` CappedSheet（fraction = 2f/3，heightIn max）、`ui/settings/WorkbenchSheet.kt:100` 用 CappedSheet、`:136–139` PairGrid 两列格子、`:120`「查看」按钮、`:262`「保存」按钮；改动对照 `ui/settings/StepChanges.kt`（ADD/EDIT/DROP/KEEP）、`WorkbenchSheet.kt:220–226,281–283`；失败原因 `WorkbenchSheet.kt:354–356`「出错 N 次 · 重试 N 次」、`:422–427` 回修逐轮 tried/rejected；测试 `ui/settings/StepChangesTest.kt`
- **缺口**：**未在模拟器上截图验证**（H2 第 4 节列出的待办，本轮按约束不能开模拟器 → 见「无法判定」补充项 X01）

### W19 说明文档：初始化提示词改前改后对照

- **来源**：H2「初始化提示词改前改后对照：worktree stage-prompts-edit-bdadcf 下的 docs/workbench-prompts.md（改前 = b242587）」
- **是否实现**：**已实现**
- **证据**：`stage/docs/workbench-prompts.md`（该分支 docs/ 下唯一文件）
- **缺口**：无

### W20 初始化失败要能看出原因、能重试、能看被拒项

- **来源**：TR #364；H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:166–177` Issues（errors/retries）、`:450–465` Fix 记录含 rejected；UI `ui/settings/WorkbenchSheet.kt:354–356,422–427`、`:300–308` 重试轮次
- **缺口**：无

### W21 精读之后各步共用同一段缓存前缀（省钱靠缓存）

- **需求原文**：「保证效果的情况下怎么高缓存命中怎么省钱」（TR #354）；H1「精读之后的各步共用同一段缓存前缀」
- **来源**：H1；TR #354；N:63
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:344`（prefix = sharedSystem + 结构分析，各步复用）、`:103–107` system() 拼装；Spent.cached 记录与面板「命中 N%」N:63；`stage/data/llm/Meter.kt:99,115,122` 三种格式读缓存命中
- **缺口**：命中率依赖中转站是否透传（H2 实测 4%），代码侧无法保证；不算缺口

### W22 被杀后续跑（覆盖安装后自动接着跑）

- **来源**：H2 P7；N:64
- **是否实现**：**已实现**
- **证据**：`KeepAlive.kt`（前台服务）、`Resume.kt`（14 行，MY_PACKAGE_REPLACED）、`stage/chat/Workbench.kt:121–128` Active 标记与 resumes 次数（连续 3 次无进展就停）
- **缺口**：无

### W23 工作台每次改动前存快照，供对比与撤销

- **来源**：H2；N:58
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:178–179` Run.before（Before 快照）、`:396,477` before(card, run, template)；UI `ui/settings/WorkbenchSheet.kt:220–226` changes() 用 `run.before`
- **缺口**：无

---


## 三、世界书

### B01 每个对话一份世界书，写时复制（原书只读，对话里改过的条目单独存）

- **需求原文**：「每个对话一份，写时复制」；「每个不同对话都要是不同的」（H2、TR #358）
- **来源**：H2；TR #358
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatBook.kt:14–19`（类注释：原书只读、改动落 `<root>/<对话 id>/book/entries/<组>/<条目号>.json`）、`ChatBook.kt:20–39`（overrides/put）、`:47–51` writeIndex、`:100–111` apply（同号换掉、原书没有的追加）、`:114` nextUid；测试 `stage/chat/ChatBookTest.kt`
- **缺口**：无

### B02 全局世界书列表里不显示对话级世界书；世界书页能单独看某个对话当前的世界书

- **需求原文**：「每个对话它自己的世界书是不显示在总世界书里的，这个是和 tauritavern 不一样的……但是在世界书界面也可以单独看某个对话目前的世界书水平」（TR #359）
- **来源**：TR #359；H2
- **是否实现**：**已实现**
- **证据**：`stage/ui/cards/CardLibraryScreen.kt:435–486`（BookList：顶部单独一条「对话世界书」入口 `:449–460`，下面才是全局 books 列表 `:464–475`）、`:477` ChatPickSheet 选对话、`:479–486` ChatBookSheet；`stage/ui/cards/ChatBookSheet.kt:73–113`（按来源分组：原书/改动/新增/表格，标「生效中」）；ViewModel `ui/cards/CardLibraryViewModel.kt:101–121`
- **缺口**：无

### B03 世界书做成文件夹格式，所有 agent 都能查，次数不限

- **需求原文**：「而且也不只有构思 agent 可以查数据库，应该是都可以的，你可以把世界书做成文件夹的格式，让 agent 对应的去查」（TR #358）；「不要限制查询次数」（TR #359）
- **来源**：TR #358 #359
- **是否实现**：**部分**
- **证据**：文件夹式目录 `stage/chat/ChatBook.kt:78–97,118–120`（Item.folder / folder(entry)）、工具 `stage/chat/StoryTools.kt:57–100`（list_book / read_entries / search_book）；查询次数无上限（不设上限的只有「查书」这一个维度）
- **缺口**：**「所有 agent 都能查」只做到了构思与正文**——`stage/chat/ChatEngine.kt:744` 只给 `storyTools(…)` 一处生成工具集，`:752` `writeTools = tools.takeUnless { setup.plan.enabled }`；填表（`:1079`）、总结（`:1124`）、评审（`:869`，maxCalls = 0）、变量结算都不带任何工具。
- **裁定（2026-11-05，X05）**：**确认为真缺口，要做**。用户原话「所有 agent 都能查」按字面就是全部阶段，不停留在构思与正文。本条保持「部分」直到补齐；补法见 10.2。

### B04 条目标题标出解锁条件（〔条件〕标题）

- **需求原文**：「很多卡是需要某个变量超过哪个值才激活，原版是看不到的，我们的版本你可以在初始过程中把解锁条件也标注出来（在世界书的条目标题？）」（TR #359）；H2「条件标题「〔条件〕标题」只给人看、发给模型时去掉」
- **来源**：TR #359；H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/WorldCond.kt:10–17`（gorp_condition 字段；界面写成「〔条件〕标题」；发给模型的条目内容里没有这个前缀）、`:36–39` of()、`WorldCond.kt` title/splitTitle/withCond；UI `stage/ui/cards/ChatBookSheet.kt:129`（`titleOf(item) = "〔$it〕" + title`）、`:168–215`（标题栏带条件的编辑与校验）；工作台写入条件 `stage/chat/Workbench.kt:1333–1338`（bookTask 的 condition 字段说明）
- **缺口**：无

### B05 变量条件条目：满足时生效，放在稳定前缀之后、历史之前

- **来源**：H2；TR #358「变量比如好感大于 30 常驻打开的，也是要判断变量的」
- **是否实现**：**已实现**
- **证据**：`stage/chat/WorldCond.kt:19–31`（Op 六种运算符、Cond.test(paths)）、`:35–39` of()（明写优先，空串明确不要，否则从 EJS 推）；激活 `stage/chat/WorldBook.kt:35,41`（`Activation.conditional`）；位置 `stage/chat/PromptBuilder.kt:237–238,357`（conditional 放在断点之后、历史之前）、`:275` presetAssemble 同理；开关 `CardSetups.kt:79–80` worldConditions
- **缺口**：无

### B06 书写时复制 + 撤销改动/删除新增

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/ChatBook.kt:32–39` put、revert（`ChatEngine.kt:293` revertChatEntry）、`:114–115` nextUid；UI `ui/cards/ChatBookSheet.kt:119–120`（canRevert /「撤销改动」/「删除」）；测试 `ChatBookTest.kt`
- **缺口**：无

### B07 记录表也进对话世界书（「表格」文件夹），蓝灯/绿灯

- **需求原文**：「表格内容你可以查看，它的功能本质也是写世界书（是写入当前卡的表格世界书，你可以查看我之前给你的参考）」（TR #359）
- **来源**：TR #359；H2（第二阶段）
- **是否实现**：**已实现**
- **证据**：`stage/chat/TableLights.kt:17–107`（Light BLUE/GREEN、Entry、export 读 SheetExport、entries() 生成、active() 触发、render() 拼段）、`stage/chat/ChatBook.kt:96,142–156`（TABLES = 「表格」、tables() 生成目录项，标「表格·常驻/表格·关键词」）；对模型可见 `stage/chat/StoryTools.kt:53–55,131–135,189–194`；测试 `stage/chat/TableLightsTest.kt`（180 行）
- **缺口**：无

### B08 表格蓝灯不进稳定前缀（每轮都变），放历史之后；绿灯扫本轮输入 + 最近 N 楼 + 本轮构思

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/TableLights.kt:14`（注释：蓝灯不进稳定前缀，和本轮触发的绿灯一起放历史之后）、`:75–78` active()；注入位置 `stage/chat/Stages.kt:133–140` memory()（【记录表】段落在 notes 里 → 附在最后一条玩家消息）、`ChatEngine.kt:741,766`；扫描范围 `ChatEngine.kt:738–740`（scan = 最近 scanDepth+1 楼，`:1518` DEFAULT_SCAN = 2；构思之后 `:766` 把 plan 追加进 scan）
- **缺口**：无

### B09 不拆行的表 → 一条蓝灯；拆行的表 → 每行绿灯（关键词=主键列/姓名+别名）+ 一条蓝灯索引；套用 injectionTemplate / extraIndexInjectionTemplate

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`stage/data/memory/SheetExport.kt:9–16,30–52`（split / keywords（优先 gorpKeywordColumns）/ index / indexName / template / indexTemplate / activeColumn+activeValues / inject）、`stage/chat/TableLights.kt:41–73`（不拆行一条蓝灯 `:56`；拆行先加索引蓝灯 `:63`，每行按主键列拆关键词 `:66`，active 列命中则升蓝灯 `:67`，套模板 `:70`）
- **缺口**：无

### B10 界面用同一套蓝灯/绿灯图标，标「来自记录表·只读」

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`stage/ui/cards/ChatBookSheet.kt:94`（表格组后标 FROM_TABLES）、`:103`（`leading = { Lamp(blue) }`）、`:116`（TextSheet 的 note = FROM_TABLES）
- **缺口**：无

### B11 老模板 exportConfig.enabled=false 的表按蓝灯处理；检定建议表不进世界书

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`stage/data/memory/SheetExport.kt:14–15`（注释与实现：enabled=false 靠全局注入的按蓝灯处理，只有 injectIntoWorldbook=false 才不进）、`:41`（`inject = injectIntoWorldbook != "false"`）；`stage/chat/TableLights.kt:42–47`（CHECK/OPTION 表返回 null 不进）
- **缺口**：无

### B12 自定义扩展字段 gorpKeywordColumns / gorpActiveFilter 语义要实现

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`stage/data/memory/SheetExport.kt:31–51`（`list("gorpKeywordColumns")`、`config["gorpActiveFilter"]` 取 column/constant）；内置模板里确实带这两个字段（`stage/assets/sheets/default.json` 的 sheet_zhong_yao_jue_se_biao.gorpKeywordColumns / sheet_ren_wu_biao.gorpActiveFilter）
- **缺口**：无

### B13 内置「默认表格」模板（基于用户计事簿2，删列、加别名、检定建议表 6 行带类型列、物品表 note 改货币）

- **需求原文**：「微调后的表格改名为默认表格」「把奖励字段和 交互选项 资源数据 探索状态 重要度这几个删掉作为默认表格」（TR #377 #378）
- **来源**：TR #376 #377 #378；H2
- **是否实现**：**已实现**
- **证据**：`stage/assets/sheets/default.json`（10 张表：全局数据/世界地图点/地图元素/势力/主角信息/重要角色表/物品装备表/任务表/纪要表/检定建议表）；核对结果：
  - 删列要求已满足——全表列名中**未出现**「重要度 / 探索状态 / 交互选项 / 资源数据 / 奖励」；
  - 重要角色表含「别名」列 ✔；
  - 检定建议表 5 列含「类型」列、row_id 上限 1-6 ✔，note 写明「恰好 3 条要检定」✔，规则写进 note ✔；
  - 物品表 note 含「货币/点数也记在本表」✔；
  - 灯位写在 exportConfig（检定建议表 `injectIntoWorldbook=false`）；
  - 读取入口 `stage/data/memory/SheetStore.kt:11,87–88`（BUILTIN =「默认表格（内置）」、ASSET = sheets/default.json）
- **缺口**：无（注意：该模板含用户的计事簿2结构，属**用户同意内置**的例外；审计只核对结构，不复制内容）

### B14 世界书预算：卡没写 token_budget 时不限；test_book 列出超预算未注入

- **来源**：H2 P2；N:27
- **是否实现**：**已实现**
- **证据**：`stage/chat/CharacterCard.kt`（tokenBudget = 0 不放上限）、`stage/chat/WorkbenchTools.kt`（test_book「超预算未注入：…」）；测试 `stage/chat/WorldBookBudgetTest.kt`
- **缺口**：无

### B15 世界书按需读工具（list_book / read_entries / search_book）+ 目录进稳定前缀 + 本轮必读提示

- **来源**：H2（9ca28e2）；N:281
- **是否实现**：**已实现**
- **证据**：`stage/chat/StoryTools.kt:57–82` 三个工具、`:179–196` catalog()（稳定前缀目录，不标本轮状态）、`:198–200` mustReadNote()（本轮必读，不进稳定前缀）；测试 `StoryToolsTest.kt`
- **缺口**：无

---


## 四、记录表

### T01 五张保护表：主角信息、重要角色、全局数据、纪要、检定建议

- **来源**：TR #349 #351 #352；M:gorp-sheets-keep-priority
- **是否实现**：**已实现**
- **证据**：见 W11（`stage/chat/Workbench.kt:1028–1052`）
- **缺口**：无

### T02 模板里其他表只有被变量或 MVU 覆盖的部分才可以裁

- **来源**：H2；M:gorp-sheets-keep-priority
- **是否实现**：**已实现**
- **证据**：`stage/chat/Workbench.kt:1066–1094` sheetsTask 提示词（逐张默认 keep；只有「被 MVU 覆盖」或「两张表记同一件事」才动；drop 的 why 不说明覆盖会被退回；一次最多 drop 1/3）、`Workbench.kt:1054–1060` coveredReason 校验
- **缺口**：无

### T03 记录表 SQL 执行换成真 SQLite（Android 自带），JSON 楼层快照仍是持久格式

- **需求原文**：「用 Android 自带 SQLite 开内存库作执行引擎，JSON 楼层快照照旧是持久格式」（H2 第 2 节）
- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`sqlite/data/memory/SqlEngine.kt:36–41`（`AndroidSqlDriver`：`SQLiteDatabase.openDatabase(":memory:", …)`）、`sqlite/data/memory/TableDb.kt:3–6`（一次填表用的内存库，用完即关）、`sqlite/data/memory/TableSql.kt:3–8`（SQLite 只当执行引擎，持久格式仍是按楼层 JSON 快照）
- **缺口**：无

### T04 每条语句用 SAVEPOINT，失败只回滚那一条

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`sqlite/data/memory/TableDb.kt:87–95` execute()（`db.transaction { … }`，抛异常整条回滚并转成 SqlException）、`sqlite/data/memory/TableSql.kt:35–46`（逐条 try/catch，失败只记入 failures 其余照常）
- **缺口**：实现上用的是「每条一个事务」而非显式 `SAVEPOINT` 语句，语义等价（单条失败只回滚该条）。`SqlDb.transaction` 见 `SqlEngine.kt:26–27`。**语义满足，写法不同**，不算缺口。

### T05 补 SELECT 宏（只读，失败时写「（查询失败：原因）」）

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`sqlite/data/memory/TableSql.kt:92–134`（MACRO 正则 `{[sql "SELECT …"]}`、runMacro 只允许 SELECT / WITH…SELECT、失败写 `（查询失败：…）`、结果按「 | 」拼、空结果写「（无结果）」）、`:96–119` expand；接入 `sqlite/data/memory/Sheets.kt:143–160`（rules(sheets, data) 展开宏）
- **缺口**：无

### T06 `TableSql.apply` / `validate` 的签名不变

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`sqlite/data/memory/TableSql.kt:25` `apply(sheets, data, sql): Applied`、`:60` `validate(sheets, data): List<String>`；main 分支同名同参（`main/data/memory/TableSql.kt`），调用点 `stage/chat/ChatEngine.kt:1082`、`ChatEngine.kt:1038`（手改校验）无需改动
- **缺口**：无

### T07 一并修 `Schema.parse` 忽略中文列名的问题

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`sqlite/data/memory/DdlParser.kt:1–11`（重写建表语句解析：中文/带引号列名、类型可缺省、每列中文名取后面 `-- 注释`）、`:32–50` repairCommas（逗号写在注释后面时挪回）；提交 e7e862b / 2d54a65 / 93a73f9 的说明分别为「记录表的 SQL 执行换成真正的 SQLite，并展开 note 里的 SELECT 宏」「理顺中文表头 ↔ ddl 列名：重写建表语句解析，模板表头按位置覆盖列名」「ddl 里逗号写在注释后面时挪回注释前」
- **缺口**：无

### T08 单测用 sqlite-jdbc 或 Robolectric

- **来源**：H2
- **是否实现**：**已实现**
- **证据**：`sqlite/app/src/test/java/dev/gorp/app/data/memory/JdbcSqlDriver.kt`（67 行，JVM 侧 SqlDriver 实现）、`sqlite/app/src/test/java/dev/gorp/app/data/memory/TableSqliteTest.kt`（240 行）；驱动选择 `sqlite/data/memory/TableSql.kt:13–21`（Dalvik 用 AndroidSqlDriver，否则反射找 JdbcSqlDriver）
- **缺口**：无（未运行测试，见 X02）

### T09 记录表可重填 / 手改 / 回退楼层时表格跟着回退

- **需求原文**：「填表需要可以重填……记得在回退楼层的时候也要把表格回退到回退的状态」（转录中用户原话，见 `%TEMP%/gorp-audit/report.md` 引用的 brief2）
- **来源**：TR（同段原话）；main 已有 table-refill 分支合入
- **是否实现**：**已实现**
- **证据**：`main/chat/ChatEngine.kt` refillTables/refillPeriodic（`stage/chat/ChatEngine.kt:1016` refillTables、`:1101` refillPeriodic）、`chat/TableRefill.kt`（main 分支）、`chat/EditRecompute.kt`；存储裁剪 `data/memory/MemoryStore.kt:86,111–127`
- **缺口**：无

### T10 界面显示记录表（状态面板/表格页）

- **来源**：N:124；M:gorp-sanguo-reference-card
- **是否实现**：**已实现**
- **证据**：`ui/chat/StatePanel.kt`（354 行，平板右栏 MVU + 记录表）、`ui/chat/StorySheets.kt`（291 行）、`ui/settings/SheetList.kt`
- **缺口**：无

### T11 记录表模板的导入/导出

- **来源**：N:262（非目标里说明 GoRP 有自己的记录表体系）；H2
- **是否实现**：**部分**
- **证据**：`sqlite`/`stage` 分支有 `stage/data/memory/SheetExport.kt`（**这是「表怎么进世界书」的设置，不是文件导出**）；`stage/data/memory/SheetStore.kt` 有内置 + 导入（`files/sheets`）
- **缺口**：未找到「把当前记录表模板导出成 TavernDB JSON 文件」的入口。用户没有明确要求过导出模板（只在 N:262 里把「sheet_* 的导入导出」列为**非目标**），因此**不算未实现的需求**，仅备注。

---

## 五、UI 与交互

### U01 紧凑：没有说明文字和多余标题；非内容面板一屏放得下

- **需求原文**：「no descriptive text/section titles; non-content panels fit one screen, no long scrolling pages」（M:ui-compact-no-filler-copy）
- **来源**：M:ui-compact-no-filler-copy
- **是否实现**：**已实现**
- **证据**：`ui/settings/Kit.kt` 的 Group/GroupRow/ValueRow/SwitchRow/NavRow/AddRow 都是「标签 + 值」两段式，无说明段；`ui/settings/CardSetupSheet.kt:331–341`、`ui/settings/WorkbenchSheet.kt:100–164`
- **缺口**：个别面板仍有 Faint 说明行（如 `WorkbenchSheet.kt:436`「常驻约 N tok，偏长」、`ChatBookSheet.kt:94` 分组说明）。属状态提示而非装饰性说明，按 M:ui-compact-no-filler-copy 的例外条款（"state messages are fine"）可接受。

### U02 面板最多占屏幕 2/3

- **来源**：TR #360；M:ui-compact-no-filler-copy
- **是否实现**：**已实现**
- **证据**：`ui/settings/Kit.kt:481–496` CappedSheet（fraction 默认 2f/3，`heightIn(max = …)`，header 固定 + 中间滚动 + ActionBar 固定）；使用方 `ui/settings/WorkbenchSheet.kt:100`；`ChatBookSheet` 用 twoThirds()（`stage/ui/cards/ChatBookSheet.kt:89`）
- **更新（2026-11-07）**：用户放宽为「当时前端很糙，现在怎么顺眼怎么改」。现行规则见 `ui/settings/SheetCap.kt`：内容短的随内容变矮、贴底；内容长的长到状态栏下留 56dp 遮罩为止，再长在面板内滚动；矮窗口至少半屏。2/3 的上限作废。
- **缺口**：未截图验证（X01）

### U03 深浅色主题 + 壁纸取色

- **来源**：N:114
- **是否实现**：**已实现**
- **证据**：`ui/theme/Appearance.kt:6–14`（Mode: 跟随系统/浅色/深色 + dynamic）、`ui/theme/Theme.kt:41–69`（Hue 浅深两套）
- **缺口**：无

### U04 全应用只有一组固定颜色（槽位七个，不出现裸 Color(0x…)）

- **来源**：N:145–157
- **是否实现**：**已实现**
- **证据**：`ui/theme/Theme.kt:41–69` Hue、`:76–` Tones 七槽（page/raised/rule/faint/tint/good/warm）；`ui/theme/chartHues()`；测试 `ui/theme/PaletteTest.kt`（78 行，钉死对比度）
- **缺口**：无

### U05 正文排版可调（字号 15–22sp、行距三档、宋体开关）

- **来源**：N:157
- **是否实现**：**已实现**
- **证据**：`ui/theme/Reading.kt`（52 行）+ `ui/settings/ReadingSheet.kt`（119 行）；测试 `ui/theme/ReadingTest.kt`
- **缺口**：无

### U06 动效遵循 Emil Kowalski 规则（按压 0.97/160ms、进入 scale 0.95+fade、退出更快、UI 动效 <300ms）

- **来源**：M:frontend-emil-kowalski-rules
- **是否实现**：**已实现**
- **证据**：`ui/theme/Motion.kt`（59 行：EaseOutStrong 等 + pressScale）；调用点遍布 `ui/settings/WorkbenchSheet.kt:131–132`（220/160/120ms）
- **缺口**：无

### U07 关键按钮（查看、保存）必须有

- **来源**：TR #360；M:ui-compact-no-filler-copy
- **是否实现**：**已实现**
- **证据**：`ui/settings/WorkbenchSheet.kt:120`「查看」、`:262`「保存」、`:506–516` PrimaryAction/SecondaryAction、`:493` ActionBar 固定在底部
- **缺口**：无

### U08 前端统一 Claude 风格（暖纸底、衬线阅读字体、珊瑚色强调）；在功能落地前新界面只用主题 token 和 Kit 组件

- **需求原文**：「因为加了功能前端你最好也要记得优化，逻辑写好，就用 Claude 的风格也行，苹果的风格也行，但是要统一」（TR #363）；H2「前端统一改成 Claude 风格（暖纸底、衬线阅读字体、珊瑚色强调）。功能落地之前，新界面只用主题 token 和 Kit 组件」
- **来源**：TR #363；H2；M:gorp-later-directions
- **是否实现**：**未实现**
- **证据**：主题仍是 DeepSeek 风格——`ui/theme/Theme.kt:43–44` 蓝 `#3D5AF1` / 浅蓝 `#E8EFFF`，页面底是灰阶（`N:149–155`），不是暖纸底；无珊瑚色、无衬线正文默认（衬线只是开关，`Appearance.kt` reading 里的 serif 选项）。
- **缺口**：整体 Claude 风格重做**尚未开始**。按 H2 的排序，「功能落地之后」另开会话统一改，且 M:gorp-later-directions 明确「前端大改留到功能完成后」。**这不是遗漏，是既定排期**；但若用户此刻验收「UI 风格」这一项，答案仍是未做。
- **补充**：新界面确实遵守了「只用主题 token 和 Kit 组件」——所有新面板引用 `LocalTones`/`Hue`，无裸色值。

> **原 U09「Claude 风格待办清单类 UI」已删除。** 2026-11-05 主会话核实：这是 task-3 任务描述里的措辞失误（把「Claude 风格」误写成「Claude 风格待办」），用户从未提出过待办清单 UI。该条**已并入 U08**，不再单列、不计入统计。

### U10 长对话分页（界面按范围读，提示词照旧读全量）

- **来源**：N:133–143
- **是否实现**：**已实现**
- **证据**：`ui/chat/ChatPaging.kt`、`chat/FloorSearch.kt`、`data/db` 的 `observeTail/before/peek`；`chat/TurnCache.kt`；测试 `PagingTest.kt`、`ScaleTest.kt`、`FloorSearchTest.kt`
- **缺口**：无（「不改发给 AI 的上下文」是硬约束，代码里 PromptBuilder 仍读全量）

### U11 平板布局（≥840dp 左栏 + 中栏；≥1200dp 加右栏状态面板）

- **来源**：N:124
- **是否实现**：**已实现**
- **证据**：`MainActivity.kt`（133 行，宽度分支）、`ui/chat/StatePanel.kt`
- **缺口**：无

### U12 楼层右侧导航 TurnRail（≥4 次玩家输入才出现）

- **来源**：N:279
- **是否实现**：**已实现**
- **证据**：`ui/chat/TurnRail.kt`（101 行，含拖动预览与 150ms 重校）
- **缺口**：无

### U13 每轮用量面板（RoundPill / RoundSheet），按阶段分色占比

- **来源**：N:277–278；H3（StageName 计量归属）
- **是否实现**：**已实现**
- **证据**：`ui/chat/RoundStats.kt:48–130`（RoundPill + RoundSheet：请求/输入/缓存命中/费用/总耗时 + 各阶段明细）、`data/llm/Meter.kt`、`data/llm/Pricing.kt`
- **缺口**：无

### U14 提示词可见可编辑（透明）

- **来源**：M:user-style-profile 第 5 条；N:52
- **是否实现**：**已实现**
- **证据**：`ui/chat/PromptInspector.kt`（349 行）；入口 `stage/ui/chat/ChatScreen.kt:308,576`
- **缺口**：无

### U15 正文残留标签兜底渲染（`</tucao>`、HTML 注释等不漏出）

- **来源**：H3（3cecdbb）；TR 中用户多次反馈渲染问题（「我看你的图都没有渲染呀」#076）
- **是否实现**：**已实现**
- **证据**：`stage/chat/Tags.kt:57–63,78–83`（META_NAME 兜底 + COMMENT 去注释）；三条纯文本路径 `stage/ui/chat/ChatScreen.kt`；测试 `TagsTest.kt`
- **缺口**：无

---


## 六、生态兼容

### E01 酒馆预设（ST chat-completion preset JSON）导入与组装

- **来源**：M:gorp-multi-model-vision；M:user-style-profile 第 9 条；N:34
- **是否实现**：**已实现**
- **证据**：`stage/chat/Preset.kt:21–40`（prompts / prompt_order / marker / injection_position+depth / sampling / wi_format / squash）、`stage/chat/PresetStore.kt:42` import；组装 `stage/chat/PromptBuilder.kt:183–294`（presetSegments + presetAssemble，marker 换成卡字段/世界书/聊天记录，按 depth 注入）、`:274` 缓存断点；测试 `PresetTest.kt`、`PromptCacheTest.kt`
- **缺口**：无

### E02 角色卡导入（PNG tEXt/zTXt/iTXt、JSON V1/V2/V3、CHARX zip）

- **来源**：N:18；H1
- **是否实现**：**已实现**
- **证据**：`stage/data/card/CardFiles.kt:17–43`（PNG 里 ccv3 优先于 chara、CHARX）、`CardExport.kt`（导出 V3 + PNG 双 tEXt）；测试 `CardFilesTest.kt`、`SampleCardsTest.kt`、`TavernWorldTest.kt`
- **缺口**：无

### E03 卡正则（regex_scripts）：显示侧与发送侧、深度、宏

- **来源**：N:128–131
- **是否实现**：**已实现**
- **证据**：`stage/chat/CardRegex.kt`（427→431 行，含 requiredLiterals 加速与预判、编译缓存）；发送侧 `PromptBuilder.kt:152–157`；测试 `CardRegexTest.kt`、`RegexCompileTest.kt`（ICU 规矩回归）
- **缺口**：无

### E04 MVU 变量卡协议

- **来源**：M:gorp-sanguo-reference-card；M:gorp-multi-model-vision
- **是否实现**：**已实现**
- **证据**：见 C18（`stage/chat/Mvu.kt`）
- **缺口**：无

### E05 酒馆助手脚本层（tavern_helper.scripts 在 WebView 里跑、触摸分流、按钮）

- **来源**：N:104–106；M:gorp-sanguo-reference-card
- **是否实现**：**已实现**
- **证据**：`stage/chat/ScriptLayer.kt`（92 行：import 改写成 await import、主体包 async）、`stage/chat/CardFrames.kt`（101 行：document 拼装、ORIGIN 固定 gorp.local）、`stage/chat/FrameCalls.kt`（262 行：TavernHelper 取数接口、写接口拒绝）、`ui/chat/ScriptOverlay.kt`（115 行）、`assets/frame/helper.js` / `scripts.js`；测试 `ScriptLayerTest.kt`、`DiceBridgeTest.kt`
- **缺口**：脚本层会为 zod 从 jsdelivr 拉一次远程模块（`assets/frame/scripts.js:104`），与「不在运行时从远程加载代码」的约束有张力——见 X03

### E06 变量卡 / 世界书的 EJS 模板（ST-Prompt-Template）

- **来源**：M:user-style-profile 第 9 条；N:33
- **是否实现**：**已实现**
- **证据**：`template/SandboxTemplateEngine.kt:14–25`（androidx.javascriptengine 隔离环境 + ejs/lodash/runtime）、`template/JsSandbox.kt`、`template/GlobalVariables.kt`、`template/TemplateJob.kt`；接入 `PromptBuilder.kt:69–105`（compose 多轮渲染 + activewi 补激活）；测试 `TemplateTest.kt`
- **缺口**：无

### E07 世界书（character_book）导入：常驻/关键词/深度/位置/预算

- **来源**：N:37
- **是否实现**：**已实现**
- **证据**：`stage/chat/WorldBook.kt`（202 行，activation 含 conditional）、`stage/data/card/Worldbooks.kt`（245 行，全局世界书 + 卡绑定）、`PromptBuilder.kt:192,257–263`（按 position 0..6 放位）
- **缺口**：无

#### 补记（2026-11-06）：SillyTavern World Info 特性的「导入保留 / 不开放编辑」范围决策

**口径澄清**：E07 的「已实现 / 缺口：无」只对 N:37 自定范围（常驻、关键词、深度、位置、预算）成立，**不等于 SillyTavern World Info 全特性覆盖**。下表字段**不是功能被砍掉**，而是「随卡导入时原样保留、本版本不提供编辑入口」的 UI 范围决策。

**结论（2026-11-06 用户确认）**：这些字段是卡作者在 SillyTavern 侧配置好的元数据，**「导入之前有就好了」**——自己玩卡时基本不会修改，所以不必在 GoRP 的条目编辑器里暴露。判断依据是完整保真链：`WorldEntry.raw`（`CharacterCard.kt:101,115`）存导入时整条 JSON → `edited()` 用 `base + 覆盖 6 字段`（`ChatBookSheet.kt:202-216`）、`WorldCond.withCond` 用 `raw + extensions`（`WorldCond.kt:55-57`），均不重建对象 → 导出 `CardExport.json` 用 `book.entries.map { it.raw }`（`:22-23`）原样回灌 ST。**导入、对话内编辑、导出三段都不丢字段。**

**与运行时语义的关系**：GoRP 引擎确实不执行概率、时效、组竞争等逻辑；但本批卡这些字段恒为 ST 模板默认值（`probability=100` 等价于每次插入、`sticky/cooldown/delay=0` 等价于无状态、`triggers=[]` 官方语义即全部生成类型），**执行与不执行行为等价**，因此不计为缺口，也不应表述为「有意不支持」。仅当未来导入偏离默认值的卡时，「保留值但不执行」才会产生行为差异；届时才需要导入侧的**条件性提示**（见实现策略 3）。

**实测样本**：从设备 `files/cards/*/card.json` 导出 6 张带 `character_book` 的卡，共 **1291 条条目**（另有「路人甲」无世界书）。每条条目的 `extensions` 都完整保留了 ST 字段，可逐项核验。

| 卡 | 条目 | 禁用 | 常驻 | 含 EJS/STscript |
|---|---:|---:|---:|---:|
| 创世回廊6.0 | 739 | 562 | 109 | 124 |
| 龙族remake：世界的重启 | 478 | 136 | 21 | 2 |
| 学园偶像大师 | 46 | 1 | 10 | 16 |
| 怪谈社 | 26 | 2 | 21 | 18 |
| 艾拉 / 合成测试卡 | 1 / 1 | — | — | — |

**依据**：ST 官方 `docs.sillytavern.app/usage/core-concepts/worldinfo/` 与 release 分支 `public/scripts/world-info.js` 的 `newWorldInfoEntryTemplate` / `addMissingWorldInfoFields()`。这批字段是**新建条目时按模板回填的默认对象**，作者从未修改也会写进文件；本批 1291 条的值与模板默认值逐项一致、零例外，即「不是关掉了，是从没配置过」。

**下表「处理」列统一含义**：按导入值原样保留、导出无损，**不开放编辑**；引擎不执行其运行时语义，但因卡内恒为默认值，行为等价。

| ST 设置（截图口径） | 字段 | ST 官方语义 → 卡内恒为默认 | 处理 |
|---|---|---|---|
| 包含组 / 组评分 / 组权重 / 确定优先级 / 「只有一个带有」 | `group`、`group_weight`、`group_override`、`use_group_scoring` | `group=''`、`weight=100`、两个开关 false；**没有任何组存在**，全部无作用对象 | 不开放编辑；GoRP 预算竞争由 `insertion_order` 降序裁决（`WorldBook.kt:154`） |
| 自动化 ID | `automation_id` | 全 `''`；用于联动 Quick Replies / STscript | 不开放编辑；GoRP 无该扩展模型 |
| 绑定角色或标签 / 排除 / RE 角色列表 | `character_filter`、附加匹配源 `match_*`、正则 actor 前缀 | 卡内**根本没有 `character_filter` 字段**；六个 `match_*` 全 false（默认只扫当前对话） | 不开放编辑；GoRP 是「卡↔书」绑定（`Worldbooks.Binding`），无 swipe/regenerate 模型 |
| 筛选生成触发器（正常／继续／AI 答辩／滑动） | `triggers` | 全 `[]`；官方语义为「未选 = 所有生成类型都可激活」 | 不开放编辑；GoRP 单一生成路径，天然等价 |
| 触发 % 100 | `probability` / `useProbability` | 全 `100`；官方语义为「每次激活都插入」 | 不开放编辑；不实现随机即等价，且随机会破坏评审/填表可复现性 |
| 黏性／冷却／延迟 | `sticky` / `cooldown` / `delay` | 全 `0` 或 `null`，官方语义为「无时效、无状态」 | 不开放编辑；跨轮状态由对话世界书、recall、记录表蓝绿灯承担 |
| 延迟到递归 | `delay_until_recursion` | 全 `false` | 不开放编辑；见下方递归例外 |
| 向量召回 | `vectorized` | 全 `false` | 不开放编辑；`NOTES-components.md:282` 已明确「ElecKoi 没有向量召回，GoRP 也不做」 |
| 无视回复限额 / outlet / 扫描深度 | `ignore_budget`、`outlet_name`、`scan_depth` | `ignore_budget=false`、`outlet_name=''`；`scan_depth` 仅怪谈社 4 条写 2（GoRP 默认即 2） | 前两项 GoRP 已实现/透传，卡内未用；`scan_depth` 已实现 |

**实现策略（确定）**：

1. **编辑范围收敛**：上表字段做进「导入元数据」只读区、不给编辑入口；运行时也不引入概率随机、跨轮时效、组竞争、脚本联动（这些是「单流 prompt 拼装」时代的旋钮，与 GoRP 五段 agent 流水线 + 稳定前缀缓存语义冲突）。对本批卡，两者行为等价。
2. **守住保真**：`WorldEntry.raw` 整条保留（`CharacterCard.kt:101,115`）、`CardExport.kt:22-23` 导出回灌 ST 无损；对话里编辑时 `edited()`（`ChatBookSheet.kt:202-216`）用 `base + …` 只覆盖 6 个可编辑字段，`WorldCond.withCond`（`WorldCond.kt:55-57`）也只叠加 `extensions`，均不重建对象，其余字段不丢。
3. **导入侧只做条件性提示**（待实现，口径已按用户 2026-11-06 反馈修正）：**仅当**某字段值偏离 ST 模板默认值时，才在导入报告提示「按导入值原样保留，本版本不提供编辑或运行语义」；全为默认值时不提示、不列清单。理由：本批 1291 条逐项全默认，无条件罗列「不支持」只是噪音，也会把保真设计误写成功能缺失。
4. **递归例外**：`exclude_recursion=true` 有 1142 条、`prevent_recursion=true` 有 1164 条，看似启用；但 `CharacterCard.kt:94` 的 `recursive = book.bool("recursive_scanning") ?: false`，本批卡均无该字段 → 书级递归为 false，`WorldBook.activate()` 首轮即 `break`。故这些标记是死值，**当前不需要补入向过滤**；仅当未来导入 `recursive_scanning=true` 的卡时才需要补。出向 `prevent_recursion` GoRP 已实现。
5. **边界（对话内新建条目）**：`EntrySheet(raw = null)` 经 `edited(null, …)` 与 `BookEdits.added()`（`BookEdits.kt:141-147`）只写 6 个默认字段，不带 `extensions` 模板。这不是丢字段——本就没有导入值，且 ST 导入时会由 `addMissingWorldInfoFields()` 回填默认模板。仅当未来要支持「在 GoRP 里新建带高级配置的条目」时才需补模板，当前不需要。

**真正的兼容风险（不是这些旋钮）**：

- **EJS / STscript 内容 160 条**（`<%_ getvar('stat_data') _%>`、`_.get()`、`{{user}}` 等）：怪谈社 18/26、创世回廊 124/739。初始化盘点原文即写「正文和显示会执行；后台阶段只取渲染文本，不回写变量」。这是实打实的语义缺口，优先级高于任何旋钮。
- **25 条「空 keys 且非常驻」**（创世回廊 24、怪谈社 1）：ST 里靠脚本 `activewi` 注入；GoRP 有 `forced` 机制但只在模板运行时生效，否则永不触发。用户 2026-11-06 反馈截图里那条「主要关键字为空」即属此类（怪谈社另有 21 条空 keys 是 `constant=true`，可正常常驻）。
- **`use_regex` 全 1289 条 true 也是模板值**：GoRP 不读该字段，改按 `/…/` 显式语法识别（`WorldBook.kt:187-194`）。8 条含元字符的 key 中仅 2 条是真正则，能正确处理；其余 `{白}`、`[InitVar]` 按纯文本匹配反而更安全。记为语义差异即可。
- **`@D` 深度注入 1236 条 `depth=4`、23 条 `role=1`**：GoRP 已实现（`WorldBook.depth()` / `role()`、`PromptBuilder` placement 4），需实测确认角色插入位置。

**前端改造（2026-11-06 用户反馈，已实施）**：

- **「容易退出去」**：`ChatBookSheet.kt:83` 与 `EntrySheet:175` 是两层叠放的 `ModalBottomSheet`（`:114-126` 顺序调用），默认 dragHandle + `skipPartiallyExpanded`，点遮罩／返回键／下滑手势即 dismiss；`SheetActions` 的「取消」直接 `onDismiss`（`ui/settings/Kit.kt:193`），**无草稿保存、无未保存确认**；`EntrySheet:176` 外层 `verticalScroll` 内嵌多行 TextField，与 sheet 滑动手势冲突。本批卡最长条目 6234 字，编辑长文本时极易误关丢稿。全项目这些 sheet 均未使用 `BackHandler` 或 `confirmValueChange` 拦截。
- **「功能缺失」需拆成两类（2026-11-06 口径修正）**：
  - **A. 该给没给（真缺口）**：`EntrySheet` 只暴露 6 个字段（标题／内容／关键词／常驻／启用／条件前缀），`edited()` 也只回写这 6 个；而用户玩卡时**确实会改**的次要关键词 + 四档次要逻辑、`insertion_order`、`position`、`@D depth/role`、`scan_depth`、`ignore_budget`、递归三项均不可见。这部分应补进编辑器。
  - **B. 不开放编辑（非缺口）**：上表那批 ST 元数据按导入值保留即可，用户明确表示「导入之前有就好了，自己玩卡一般不改」。不暴露是范围决策，不列为功能缺失；只需一个默认折叠的只读区说明「随卡保留／导出无损／本版本不提供编辑」。
  - 另：`subtitleOf`（`:131-133`）只有触发方式／字数／已关闭，26 条尚可，739 条无搜索、无筛选、无排序。
- **建议改法**：① 条目编辑改全屏页面，或加 `BackHandler` + 草稿保留 + 未保存确认，去掉 dragHandle／用 `confirmValueChange` 拦截下滑；② 编辑器主区补齐 A 类高频字段，把 B 类收进「导入元数据」只读折叠区（承接条件性提示；全默认值时甚至不必展开）；③ 补搜索、按来源/状态筛选、按 `insertion_order` 排序；④ 长内容用独立全屏编辑器，消除嵌套滚动。
**实施记录（2026-11-06）**：只改 `app/src/main/java/dev/gorp/app/ui/cards/ChatBookSheet.kt` 一个文件，未提交、未切分支。

- **退出保护**：`EntrySheet`（两层叠放的 `ModalBottomSheet`）改为 `EntryPage` —— 全屏 `Dialog`（`usePlatformDefaultWidth=false` + `decorFitsSystemWindows=false`），没有下滑手势与遮罩误触；`onDismissRequest` 在 `draft != origin` 时弹「放弃未保存改动」确认；草稿按条目 id 存在 `ChatBookSheet` 层，误退后重开仍在，保存/撤销时清除。操作按钮全部放顶栏，沿用 `OpeningPreviewSheet` 记录的「Dialog 窗口底部约 128px 被裁」实测结论。
- **A 类字段已补进编辑器**：次要关键词 `secondary_keys`、`selective`、`selectiveLogic` 四档、区分大小写、完整单词、插入顺序 `insertion_order`、位置 0..6、@D `depth`/`role`、扫描深度 `scan_depth`、不计入预算 `ignore_budget`、内容不参与递归 `prevent_recursion`。取值全部对齐 `WorldBook.activate()` / `matches()` / `keyMatch()` / `placement()` 的实际读法。
- **一处口径微调**：`exclude_recursion` / `delay_until_recursion` 归 B 类只读区，不给编辑入口 —— 本批卡书级递归关闭，这两项当前不产生行为差异，做成开关会误导。上文 A 类清单里的「递归三项」按此收窄为出向 `prevent_recursion` 一项。
- **B 类只读区**：「导入元数据」默认折叠，自动列出 `extensions` 中所有非 `EDITABLE_EXT`、非 `gorp_` 前缀的键及值，副标题写明「随卡保留 · 导出无损 · 本版本不提供编辑」。新增 ST 字段无需改代码即可显示。
- **长内容**：主编辑器内的正文框 +「全屏编辑正文」切换到同窗口的纯 `TextField` 视图（`weight(1f)`、无外层 `verticalScroll`），消除嵌套滚动抢手势；不是叠第三层弹窗。
- **列表检索**：`SearchBox`（标题／条件／触发方式）、6 个筛选 chip（全部／生效中／已关闭／改动／新增／表格）、4 种排序（按来源／插入顺序降序／标题／字数）；展平视图用 `LazyColumn.items` 逐条渲染，739 条不会一次性组合。
- **保真**：`edited()` 改成「只写真正改过的字段」，逐项与 `EntryDraft.of(raw)` 的初始值比较，未改的顶层字段与 `extensions` 一律不碰；新增条目无 raw 才写全套。改位置时同时写顶层 `position`（`before_char`/`after_char`/`at_depth`）与 `extensions.position`，避免 `WorldBook.placement()` 的字符串分支短路数字 placement。
- **编译验证**：`./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --console=plain` 退出码 0、`BUILD SUCCESSFUL`（编译 1m25s、含单测 1m04s）；仅有 `Icons.Outlined.Sort` / `MenuBook` 弃用与既有测试里 `Json` 重复创建等无关警告，无新增错误。
- **真机 UI 实测（2026-11-06 15:10–15:13）**：`./gradlew :app:assembleDebug` 产出 `app-debug.apk`，用本机 `Android Debug` 证书确认与设备已装的 `gorp-a851a35-local.apk` 签名 SHA-256 完全一致（`de52f5a3…94397`），`adb install -r` 覆盖成功且卡数据（6 张卡、run/profile）完好。实测结果：
  - 列表页：搜索框、6 个筛选 chip、「共 26 条 · 26 条总计」计数、来源分组与蓝/绿灯标记正常；排序 chip 位于横向 `LazyRow` 末尾，需横滑才可见（**可发现性偏弱，待优化**）。
  - 编辑器：确为全屏 `Dialog`，无遮罩、无 dragHandle；顶栏「关闭 / 编辑条目 / 保存」；次要关键词、四档逻辑、区分大小写、完整单词、插入顺序（130）、扫描深度（2）、位置等 A 类字段均正确读出该条目的导入值；底部无按钮裁切，内容可正常滚动。
  - 退出保护：在标题后追加 `ZZTEST` 后按返回键，弹出「有没保存的改动，先放弃？（草稿会留着，下次打开还在）」+「取消 / 放弃」；点「放弃」后重开同一条目，标题仍为 `[白物语]改写判定ZZTEST`，**草稿保留生效**。测试输入未保存，重启应用后即消失，卡数据未被改动。
- **仍未做**：实现策略 3 的「导入报告条件性提示」（需改导入流程代码）；列表页排序 chip 的可发现性；739 条大列表的实际滚动性能（本次只验了 26 条的怪谈社）。

### E08 全局世界书（跨卡）与卡内世界书并存

- **来源**：N:37
- **是否实现**：**已实现**
- **证据**：`data/card/Worldbooks.kt`（Binding）、`stage/chat/ChatEngine.kt:341` bindBooks、`:307` primaryBook；UI `ui/cards/CardLibraryScreen.kt:435–475` 世界书页 + 挂卡勾选
- **缺口**：无

### E09 插件系统（.js + 文件头清单、12 项权限、JS 隔离环境、声明式面板）

- **来源**：TR #209「开始做插件」；N:159–169
- **是否实现**：**已实现**
- **证据**：`plugin/Plugin.kt`（171 行，清单解析）、`plugin/PluginHost.kt`（288 行，事件 prompt/reply/tool/panel）、`plugin/PluginStore.kt`（100 行，开关 + 权限弹窗）、`assets/plugin/runtime.js`、`template/JsSandbox.kt`；UI `ui/settings/PluginPanel.kt`、`ui/chat/PluginSheet.kt`；测试 `PluginTest.kt`
- **缺口**：无

### E10 插件只放附加功能；构思/正文/填表/MVU/总结/评审/skill/联网搜索留在引擎

- **需求原文**：「agent 基础功能不要做成插件」（TR #279）；「搜索是基础功能」（TR #280）
- **来源**：TR #279 #280；M:gorp-core-not-plugins
- **是否实现**：**已实现**
- **证据**：`plugin/Builtin.kt` 的 ALL 只有剧本/插图/骰子（N:175）；评审写在 `chat/ChatEngine.kt:809`、构思 `:881`、填表 `:1057`、总结 `:1137`、MVU `:1322`、skill `data/story/StagePresets.kt`、联网 `stage/chat/ChatEngine.kt:1283`（web.takeIf { setup.web } → StoryTools）
- **缺口**：无

### E11 骰子插件：纯 Kotlin 重写（AFPL 上游，不搬代码、不远程加载）

- **需求原文**：「这个系统你要知道，你看看怎么加进去（做为插件）」（TR #339，附 jerryzmtz/my-tavern-scripts 的 jsdelivr 加载代码）
- **来源**：TR #339；H1 骰子章节；N:184–188
- **是否实现**：**已实现**
- **证据**：`stage/chat/Dice.kt`（404 行，NdM/dM/d%/dF、kh/kl/dh/dl、递归下降、上下限、Random 可注入）、`DiceStats.kt`、`DiceService.kt`、`DiceLog.kt`、`DiceWire.kt`、`DiceCalls.kt`、`DiceTables.kt`（310 行）、`DiceBook.kt`、`DiceCommands.kt`、`plugin/DicePlugin.kt`（277 行）、`assets/frame/acu-dice.js`（只转发不掷骰）；N:186–188 记录上游是 AFPL、JS 与 stable.js 一行未进仓库；测试 `DiceTest.kt`、`DiceTablesTest.kt`、`DicePluginTest.kt`（437 行）、`DiceCommandsTest.kt` 等 9 个测试文件
- **缺口**：无

### E12 骰子插件默认关闭

- **来源**：H1；N:208
- **是否实现**：**已实现**
- **证据**：`stage/plugin/Builtin.kt:82` DEFAULT_OFF = setOf(DICE.id)
- **缺口**：无

### E13 掷骰结果能作为变量或上下文交给正文 AI

- **来源**：H1
- **是否实现**：**已实现**
- **证据**：提示词注记 `stage/plugin/DicePlugin.kt`（prompt(turn) 读未用过的结果、落楼后 consume，N:210）；检定注记 `stage/chat/Checks.kt:116–124` WRITE_NOTE 注入 `ChatEngine.kt:776`
- **缺口**：无

### E14 掷骰逻辑配单元测试，随机种子可注入

- **来源**：H1
- **是否实现**：**已实现**
- **证据**：`stage/chat/Dice.kt`（Random 参数）、`CheckRoller.kt:78`（random 参数默认 Random.Default）；测试 `DiceTest.kt`（276 行，含种子一致性）、`CheckRollerTest.kt`
- **缺口**：无

### E15 骰子属性从记录表来（记录表优先，MVU 补充），表名/列名按关键词识

- **来源**：TR #352（骰子跟记录表息息相关，见 N:221）；N:219–242
- **是否实现**：**已实现**
- **证据**：`stage/chat/DiceTables.kt`（310 行）、`stage/chat/DiceBook.kt:1–20`（先记录表后 MVU，查不到时说清在找什么）；N:224–241 详述规则；测试 `DiceTablesTest.kt`、`DiceStatsTest.kt`
- **缺口**：无

### E16 不使用运行时远程加载代码（插件/骰子）

- **来源**：H1「不要在运行时从远程加载代码，有供应链风险。插件要写在本地」
- **是否实现**：**已实现**（commit 578b271，2026-11-06）
- **证据**：骰子与插件本体全部在本地（`chat/Dice.kt`、`plugin/*`、`assets/plugin/runtime.js`、`assets/frame/acu-dice.js`）。原先 `assets/frame/scripts.js:104` 从 testingcf.jsdelivr.net 动态 import zod，已改成本地加载：zod 4.1.12（MIT，`assets/frame/zod.LICENSE.txt`）打包进 `assets/frame/zod.js`，来源 npm tarball，sha256 `2ef9d7a7…b67b43fa`，并与 registry 公布的 sha512 integrity 核对一致；`tools/bundle-zod.py` 只把包内 CommonJS 构建原样拼接，不改代码。`CardFrames.document` 在卡的脚本用到 zod 时内联它。测试 `LocalAssetsTest` 扫描 `assets/`，不允许出现 `https://` 的 import/fetch/importScripts。
- **缺口**：无。（另：`CardFrames` 仍从 cdnjs 异步加载 Font Awesome 的 **CSS**，属于样式资源，不是代码，不在本条范围内。）

### E17 插件工具缺失时预设要给提示（references 候选）

- **来源**：N:289（ElecKoi 借鉴的候选清单，**未采纳**）
- **是否实现**：**未实现（候选，非用户明确要求）**
- **证据**：无对应代码
- **缺口**：N:284–291 明列为「候选（还没做）」。**不作为缺口计入统计**。

---

## 七、成本与性能

### P01 缓存顺序：基础/内置/预设 → 本卡要求 → 卡 + 常驻世界书 → 目录 →【断点】→ 历史 → 本轮触发的条目 + 任务

- **来源**：H2「已定的需求要点」；M:user-style-profile 第 3 条
- **是否实现**：**已实现**
- **证据**：`stage/chat/PromptBuilder.kt:332–363`（无预设路径：system = STORY + lead（含开着的预设条目/本卡要求/人称）+ 人物卡 + 常驻世界书；messages = SEED（末条 cache=true 断点）+ 条件条目 + 历史（最后一条 assistant cache=true）+ tail（本轮触发世界书 + 附加要求 + notes））；`:225–294` presetAssemble：`:274` 历史前断点、`:278` 历史里最后一条 assistant 断点、`:275` 条件条目放断点后历史前、`:269` 触发的条目挪到深度 0 注入、`:271` notes 放末尾
- **缺口**：无

### P02 历史前断点 + 历史里最后一条 assistant 断点（省下一轮的前缀重算）

- **来源**：N:63；H2
- **是否实现**：**已实现**
- **证据**：`stage/chat/PromptBuilder.kt:274,278`（preset 路径）、`:358`（非 preset 的 SEED 末条 + 历史最后一条）；Claude 侧 `data/llm/LlmClient.kt:276,315–325`（system 与标 cache 的消息打 cache_control）、`data/llm/Tools.kt:172,245`
- **缺口**：无

### P03 记缓存命中并在界面/日志显示

- **来源**：N:63；H2
- **是否实现**：**已实现**
- **证据**：`data/llm/Meter.kt:98–122`（DeepSeek prompt_cache_hit_tokens / OpenAI cached_tokens / Claude cache_read_input_tokens）、`ui/chat/RoundStats.kt:57,89,115`（RoundPill「命中 N%」、RoundSheet「缓存命中」列）；工作台侧 `CardProfiles.Spent.cached` + 面板「命中 N%」
- **缺口**：无

### P04 省钱靠缓存和结构，不靠砍效果、不限制查询次数

- **来源**：TR #354 #359；M:user-style-profile 第 3 条
- **是否实现**：**已实现**（2026-11-05 主会话裁定 X04 后由「部分」改判）
- **证据**：世界书预算不设上限（B14）；缓存断点与跨步前缀复用（P01/P02/P10）；上下文裁剪 `Stages.fitBudget`（`stage/chat/Stages.kt:197–210`，PROMPT_CHARS = 48k）属结构兜底而非砍效果；工具上限 `stage/chat/ChatEngine.kt:1521–1522` PLAN_CALLS = 10 / WRITE_CALLS = 6
- **缺口**：无。「不限查询次数」的语境是**不要靠限制世界书查询来省 token**（H2 原文），每轮工具调用上限是防跑飞的工程保护，两者不是一回事。**但**主会话要求上限值要宽松到实际用不满，收尾审计时再核。
- **2026-11-06 用户改口**：「构思和正文查资料(查本地的）都限制到20次吧」——构思、正文各自每轮本地查询上限 `Agent.LOCAL_CALLS = 20`（联网、插件不计入），用完提示模型直接用已有资料继续，不让这一轮失败。
- **注意**：B03 的「所有 agent 都能查书」是另一条独立缺口，不要与本条混谈。

### P05 token 用量按阶段统计（构思/正文/评审/填表/总结/插图 分列）

- **来源**：H3；N:251
- **是否实现**：**已实现**
- **证据**：`data/llm/Meter.kt:66,92–93`（StageName 挂协程上下文）、`stage/chat/ChatEngine.kt:944–946,1007–1009`；UI `ui/chat/RoundStats.kt:106–124`
- **缺口**：无

### P06 长对话性能：几千楼不整表拉正文、显示路径无平方级开销

- **来源**：H3「长对话性能」；N:133–143
- **是否实现**：**部分**
- **证据**：`ui/chat/ChatPaging.kt:1–42`、`chat/TurnCache.kt:1–41`、`chat/FloorSearch.kt:1–29`、`stage/chat/ChatEngine.kt:1225–1234` options 用 tail+ids 轻量读；`ui/chat/ChatViewModel.kt` renderDisplay 带位算 + 指纹
- **缺口**：**提示词侧仍读全量历史**（`stage/chat/ChatEngine.kt:723` messages.all(chatId)），只靠 fitBudget 从字符预算裁剪。这是 N:142 的**硬约束**（不改发给 AI 的上下文），属既定设计，不按缺陷改；但 H3 明确说这条路径**还没单独验证**，真机性能待验（X07）。

### P07 上下文长度没填时按模型名推断

- **来源**：N:63
- **是否实现**：**已实现**
- **证据**：ContextWindow.guess（N:63 记录：deepseek/gpt-4o/qwen 128k、claude/gpt-5 200k、gemini 1M，推不出才 64k）；调用点 `stage/chat/Workbench.kt:316`
- **缺口**：无

### P08 上游临时错误自动重试（408/429/5xx/超时/断连，指数退避，遵守 Retry-After）

- **来源**：H2 P9；H3
- **是否实现**：**已实现**
- **证据**：`stage/data/llm/LlmClient.kt`（Retry.run 包裹 complete/stream）、`stage/data/llm/Retry.kt`（N:70 记录 1s/2s/4s + 抖动、最多 3 次、Retry-After ≤60s）；测试 `stage/data/llm/RetryTest.kt`（162 行）
- **缺口**：无

### P09 费用估算（Pricing）

- **来源**：N:277；H2
- **是否实现**：**已实现**
- **证据**：`data/llm/Pricing.kt`（37 行）+ `ui/chat/RoundStats.kt:60,90`；测试 `PricingTest.kt`
- **缺口**：无

### P10 工作台各步共用缓存前缀

- **来源**：H1；N:63
- **是否实现**：**已实现**
- **证据**：见 W21（`stage/chat/Workbench.kt:344`）
- **缺口**：无

---


## 八、用户偏好（打分维度，不计入功能清单）

> 依据：`user-style-profile.md`（用户 2026-11-05 明确要求「把我的个人风格总结出来，后续都按我的个人风格评审」，TR #362）。
> 评审时的打分顺序：**写作/核心效果 > 功能完整与连带一致 > 用户掌控与透明 > 原生成熟度与 UI 紧凑 > 生态兼容 > 成本与性能**。
> 本节每条按**代码证据**给「符合 / 部分符合 / 不符合」的初判，实际打分留给主会话/评审方综合实测数据。

### S1 成熟、原生、可商业（不接受「能跑就行」）

- **判据**：核心流程有多阶段 agent、有重试、有断点续跑、有用量面板、有主题与排版体系
- **初判**：**符合**
- **证据**：分阶段引擎（`chat/ChatEngine.kt`）、Retry（`data/llm/Retry.kt`）、断点续跑（`chat/Workbench.kt:121–128`）、用量面板（`ui/chat/RoundStats.kt`）、主题七槽（`ui/theme/Theme.kt`）+ 排版（`ui/theme/Reading.kt`）
- **风险**：UI 风格尚未统一到 Claude 风格（U08），「原生」这一项会拉低观感分

### S2 功能不丢、查漏补缺

- **判据**：ST 侧的功能是否都有对应物
- **初判**：**部分符合**
- **证据**：世界书/正则/预设/脚本/MVU/变量卡/EJS/导入导出都齐（`E01–E08`）；缺口见第四节 T11（模板导出未做，且已列为非目标）；E16 已修（578b271）
- **风险**：无系统性遗漏，个别边角留白

### S3 效果第一，省钱靠缓存和结构

- **判据**：缓存断点、命中率可视化、不砍上下文
- **初判**：**符合**
- **证据**：P01/P02/P03 全部落地；N:142 硬约束「裁剪会掉文笔」被遵守（`ui/chat/ChatPaging.kt` 只影响显示）
- **风险**：`ChatEngine.kt:1521–1522` 的工具次数上限与「不限查询次数」有字面冲突（P04）

### S4 AI 给聪明的默认值，人有完全掌控（一切看得到、改得了、能撤销）

- **判据**：初始化由 AI 判文风/互斥/检定默认；界面能改；改造可撤销
- **初判**：**符合**
- **证据**：`chat/PresetTune.kt`（AI 判断 + 字面兜底）、`ui/settings/CardSetupSheet.kt:163–172`（文风/人称/互斥组可改）、`chat/Workbench.kt:610` undoCustom、`ui/settings/WorkbenchSheet.kt:159–161` 撤销按钮、`stage/chat/Workbench.kt:372` 检定默认值写进卡设置后仍可改
- **风险**：撤销只能退最近一次改造（W10）

### S5 透明（把原版藏着的东西摆出来）

- **判据**：解锁条件进标题、每对话世界书可单独看、提示词可见可编辑、阶段要求可见可编辑
- **初判**：**符合**
- **证据**：B04（〔条件〕标题）、B02（对话世界书单独入口）、U14（PromptInspector）、W17（GuideEditor）
- **风险**：无

### S6 统一规范，方便验证

- **判据**：统一标签 + 初始化先定约定 + 可验证
- **初判**：**符合**
- **证据**：C01（Tags.ALL）、C02（regexGaps 逐条验证）、Tags.ACCEPT 固定验收项（`chat/Tags.kt:97`）、`chat/Workbench.kt:1096` 契约的 accept 项
- **风险**：无

### S7 连带修改必须跟上（改标签→改正则；改卡→改首楼；改图标→改 README）

- **判据**：是否有程序化校验而不靠模型自觉
- **初判**：**符合**
- **证据**：C02 regexGaps 是**程序**检查；C03 syncOpenings 是**程序**同步；验收项里这两条都是程序项而非模型评审项
- **风险**：README/文档侧的连带更新无机制，靠人工

### S8 保护用户资产（表格模板、预设不乱删乱写）

- **判据**：核心表不可 drop；预设文件不被改写
- **初判**：**符合**
- **证据**：W11（mustKeep 五类表 + DROP_SHARE 1/3）、`chat/PresetTune.kt:12–14`「作为条目的开关覆盖和改写，**不写回预设文件**」、`data/memory/SheetStore.kt` 导入模板独立存放、`chat/BookEdits.kt` 只存改动清单不存整本书
- **风险**：无

### S9 兼容 SillyTavern 生态，又要超越它

- **判据**：支持变量卡/MVU/酒馆助手/正则/预设；差异点是评审默认开、对话级世界书、多 agent 分阶段
- **初判**：**符合**
- **证据**：第六节 E01–E15 全部落地；差异点 C04（评审默认开）、B01–B03（对话级世界书）、C09/C12/C19（多 agent 分阶段）
- **风险**：E16（zod 远程依赖）已在 578b271 改成本地加载，生态侧不再有远程代码

### S10 架构：核心留引擎、附加做插件；工作台是 agent；按阶段配多模型

- **判据**：见 E10、W01、C27
- **初判**：**符合**
- **证据**：E10（Builtin.ALL 只有剧本/插图/骰子）、W01（WorkbenchTools 原生 tool calling + 联网）、C27（CardSetups.Stage 每阶段 model）
- **风险**：无

### S11 借鉴不照搬（ElecKoi/dsh-tavern/TavernWeave/智绘姬/st-chatu8/TauriTavern）

- **判据**：许可证合规、思路有改造
- **初判**：**符合**
- **证据**：N:186–188（骰子上游 AFPL，JS 与 stable.js 一行未进仓库，只对齐 API 行为）；N:270–282（ElecKoi AGPL，只列已采纳思路）；`assets/frame/NOTICE.txt`、`assets/template/NOTICE.txt`
- **风险**：无

### S12 UI 紧凑、无说明文字、面板 ≤2/3 屏、DeepSeek 美学、Emil Kowalski 动效

- **判据**：U01/U02/U04/U06 全部对应
- **初判**：**符合**
- **证据**：见 U01、U02、U04、U06
- **风险**：美学方向已由用户改为 Claude 风格（TR #363），当前仍是 DeepSeek 风格 → 这一项在**下一次评审**里会被判不符合（U08）

### S13 协作方式：高度放权、消息短、需求一点点追加、讨厌重复说、喜欢推荐方案、重实测

- **判据**（对主会话的要求，非产品）：转录里用户明确说过「你是不需要干活的，你只是派 agent 干活来提升效率」（TR #275）、「他们的反馈你要转达给我，并且给出你自己的建议」（TR #277）、「也不需要我同意，现在就一直按照你的改，直到没有 bug」（TR #324）
- **初判**：不适用于产品审计，作为**流程要求**单列

---

## 九、无法判定与待确认项

> **2026-11-05 更新**：X03～X06 已由主会话裁定，结论写在各行「状态」列；X01/X02 属于**本轮环境限制**（禁止构建、禁止开模拟器），不是产品条目，等集成 CI 出来后由主会话补实测结论。

| 编号 | 事项 | 状态 / 裁定 | 后续动作 |
|---|---|---|---|
| X01 | 初始化面板是否真的 ≤2/3 屏、改动对照/失败原因在真机上是否可读 | **待验**（环境限制：本机内存紧、emulator-5554 被别的会话占用） | `install -r` x86_64 debug APK 到 gorp35，浅色/深色各截一张工作台（H2 第 4 节的清单） |
| X02 | 单测是否真的全绿、集成分支是否真能编译 | **待验**（环境限制：本轮禁止 gradle/构建） | 等 `integrate/20261105` 的 CI run，或本地 `./gradlew testDebugUnitTest assembleDebug` |
| X03 | `assets/frame/scripts.js:104` 的远程 zod | **确认为真问题，要修**。用户明确要求不运行时远程加载代码（供应链风险），不因「zod 是知名库」放宽 | 把 zod 打进 `assets`，本地加载；**已完成**（578b271），E16 改判已实现 |
| X04 | 单轮工具调用上限（构思 10 / 正文 6）是否算「限制查询次数」 | **不算违反**。用户说的「次数不限」语境是「不要靠限制世界书查询来省 token」（H2 原文），每轮工具上限是防跑飞的工程保护，两者不是一回事 | 但**上限值要宽松到实际用不满**，主会话收尾审计时再核；P04 不再算缺口 |
| X05 | 「所有 agent 都能查世界书」（B03）的口径 | **确认为真缺口，要做**。用户原话「所有 agent 都能查」，字面就是全部阶段 | 给填表 / 总结 / 评审 / 变量结算挂只读查书工具；B03 保持「部分」直到补齐 |
| X06 | U09「Claude 风格待办」这条需求是否存在 | **已核实：U09 不存在**，系 task-3 任务描述笔误（把用户原话的「Claude 风格」写成「Claude 风格待办」）；Claude 风格需求归入 **U08** | 已删除 U09，报告正文有说明；统计已相应调整 |
| X07 | 长对话真机性能（几千楼） | 待验（需真机） | 造 3000 楼数据后测打开/滚动/AI 输入耗时 |
| X08 | 缓存命中率 | 待验（依赖中转站是否透传，H2 实测 4%；代码侧只能记录） | 换官方接口或换中转站复测 |

---

## 十、统计

### 10.1 按节统计（逐条点数所得，与正文一一对应）

| 节 | 条数 | 已实现 | 部分 | 未实现 | 无法判定 |
|---|---|---|---|---|---|
| 一、核心玩法（C） | 30 | 29 | 0 | 1（C30 三国卡，用户要求暂缓） | 0 |
| 二、初始化工作台（W） | 23 | 23 | 0 | 0 | 0 |
| 三、世界书（B） | 15 | 14 | 1（B03，X05 已确认要补） | 0 | 0 |
| 四、记录表（T） | 11 | 10 | 1（T11，非用户需求） | 0 | 0 |
| 五、UI 与交互（U） | 14 | 13 | 0 | 1（U08 Claude 风格） | 0 |
| 六、生态兼容（E） | 17 | 16 | 0（E16 已修，578b271） | 1（E17，候选，不计） | 0 |
| 七、成本与性能（P） | 10 | 9 | 1（P06） | 0 | 0 |
| **正文合计** | **120** | **114** | **3** | **2** | **0** |

**变动说明（2026-11-05 主会话裁定后）**：
- 删除 U09（任务描述笔误，Claude 风格需求归入 U08）→ UI 节 15 → 14，总数 121 → **120**，无法判定 1 → **0**；
- X04 裁定「不算违反」→ P04 从「部分」改判**已实现** → P 节部分 2 → 1、已实现 8 → 9，全表已实现 112 → **113**、部分 5 → **4**。

**剔除 2 条非用户需求后（用于汇报）**：
- E17（插件工具缺失提示）—— NOTES 里明列的「候选（还没做）」，**不是用户需求**；
- T11（模板导出）—— 用户从未要求，N:262 明确把「sheet_* 的导入导出」列为**非目标**，标「部分」只因没找到入口。

| 口径 | 总数 | 已实现 | 部分 | 未实现 | 无法判定 |
|---|---|---|---|---|---|
| 正文全部条目 | 120 | 114 | 3 | 2 | 0 |
| **计入需求口径** | **118** | **114** | **2** | **2** | **0** |

> 计入需求口径下的 2 条部分：**B03**（X05 确认要补：所有 agent 都要能查书）、**P06**（长对话提示词侧未验证）；E16 已在 578b271 修好（zod 本地化），改判已实现；
> 2 条未实现：**C30**（三国卡，用户要求暂缓）、**U08**（Claude 风格，既定排期：功能落地后再做）。

### 10.2 真实缺口（排除「用户要求暂缓」与「既定排期」）

> 2026-11-05 主会话裁定后的待办清单。X03/X05 已确认为**要做的真缺口**；X04 已排除；U08 保持既定排期。

| 编号 | 内容 | 属性 | 优先级 | 建议 |
|---|---|---|---|---|
| B03 | 「所有 agent 都能查世界书」只做到构思与正文；填表 / 总结 / 评审 / 变量结算不带工具 | 部分（**X05 确认要补**） | 高 | 给 fillTables、summarize、review、settle 挂只读查书工具（list_book / read_entries / search_book），注意别把书籍目录撑进每步的稳定前缀 |
| E16 | 酒馆助手脚本层从 jsdelivr 动态 import zod | ~~部分~~ **已实现**（578b271） | — | zod 已打包进 `assets/frame/zod.js` 本地加载；全仓 assets 已核，无别的远程 import/fetch（`LocalAssetsTest` 守住） |
| P06 | 长对话只优化了显示侧，提示词侧仍读全量历史 | 部分（**既定设计**，N:142 硬约束） | 中 | 不改「发给 AI 的上下文」这条，只做真机验证（X07）；若几千楼实测卡顿，从 TurnCache / 正则缓存下刀 |
| U08 | UI 仍是 DeepSeek 风格，未统一到 Claude 风格 | 未实现（**既定排期**） | 中（排在功能之后） | 按 H2 / M:gorp-later-directions 的顺序，等功能三支合并进 main 后另开会话统一改 |
| — | 单轮工具调用上限 构思 10 / 正文 6 | ~~部分~~ **已排除**（X04） | 低 | 不算违反「不限次数」；但主会话要求**上限值宽松到实际用不满**，收尾审计时再核 |

### 10.3 已记录在案的遗留小缺陷（来自 NOTES / handoff，非本轮新发现）

| 编号 | 内容 | 来源 |
|---|---|---|
| G14 | 卡设置关掉「用改造结果」时，已同步的首楼不会自动换回 | N:46 |
| G26→已修 | 导入对话 openingId 为空，跑工作台会被换成第一个开场白 | main 分支 c1f86ad 已修（commit「修 G26 导入哨兵边界」） |
| G09 | syncOpenings 只换首楼正文，不动后续楼的变量快照/记录表/纪要 | N:46 |
| — | 工作量：验收仍有未过项（H3 记录 8 项未过、回修 1 轮没消完） | H3 |

---

## 附录 A：数据来源与处理方式

| 来源 | 处理方式 |
|---|---|
| `%TEMP%\gorp-handoff.md`、`%TEMP%\gorp-handoff-20261105-2.md`、`docs/handoff-20261105-083037.md` | 全文读取（69 / 124 / 59 行） |
| memory 目录 18 个 .md | 全部读取 |
| `NOTES-components.md`（54KB / 291 行） | 分段读取（1–200、200–291），未一次吞 |
| `b808d660-….jsonl`（209,310,315 字节 / 26,506 行） | **`python -I` 流式逐行**解析：只取 `type=="user"` 且 content 为字符串或 text 块的行，剔除 tool_result / system-reminder / task-notification / artifact / 跨会话消息 / sid-sessions-event / 图片占位，得到 385 条候选 → 再筛掉噪声得 **95 条真实用户消息**（8,765 字符）。全程未整体读入上下文。 |
| 三个分支 + main 的 Kotlin 源码 | 用 grep/read 定点取证（共 130–140 个 .kt 文件、2.5–2.8 万行） |
| 内置默认表格 `assets/sheets/default.json` | 用 `python -X utf8 -I` 读结构核对列名与灯位，未把内容写进报告 |

## 附录 B：审计中发现的、与任务描述不符的环境事实

任务描述说「三个待合分支各有独立 worktree，直接读，**不要 checkout**」。实测：

1. **主工作区 `C:\Users\Laptop\GoRP` 当前不在 main**：HEAD 是 `integrate/20261105`（b60ae40），已合入 stage-prompts-edit 与 workbench-ui，**正在合 table-sqlite**（`.git/MERGE_HEAD` = 93a73f9，`Stages.kt`/`Sheets.kt` 两个文件冲突未解）。
2. main 本身仍是 `e040d6d` 未动，所以按分支取证的口径不受影响。
3. 主工作区 `docs/` 下除 `handoff-20261105-083037.md` 外，本轮新增了 `docs/audit/`（本报告），未动其它文件。
4. 本报告**没有**执行任何 git 写操作（无 add/commit/checkout/stash/reset/push），也没有跑 gradle、构建、模拟器。

## 附录 C：真实用户消息总量说明

- jsonl 共 26,506 行，其中 `type=="user"` 3,697 条。
- 3,279 条是 `tool_result`；23 条是 system-reminder/local-command 噪声；9 条过短（<4 字符）。
- 385 条进入候选池；其中 146 条是 artifact 摘要 / 图片占位 / 跨会话消息 / side-sessions-event，**95 条是用户本人写的**。
- 这 95 条里，有 41 条是「继续 / 请再试一次 / 这张可以吗」之类推进语，**54 条含实质需求或明确决策**。
- 本清单的 C/W/B/T/U/E/P 共 121 条需求，主要来自这 54 条 + memory 18 条 + 三份 handoff + NOTES-components.md。

---

## 附录 D：UI/UX 设计系统与交付门禁（2026-11-06 补记）

用本地 UI/UX 设计引擎（`ui-ux-pro-max`）对 GoRP 做了一轮整体规范推导，结论与落地如下。引擎是离线方法论推导、非审美终审；`audit` 是 HTML 启发式，对 Compose 的「缺 `<th>` / `onclick` 键盘等价」判定属误报，不作为缺陷计入。

### D.1 推导结果与设计决策

| 项 | 引擎输出 | 本项目决策 |
|---|---|---|
| 产品类型 | Mobile App (Consumer)，置信 6.695；长文本阅读又接近 Blog / Publishing | 按「阅读型移动 App」对待：信息密度高、以正文与表格为主 |
| 技术栈 | Jetpack Compose：Composable 拆分、Material 3 主题、状态上提、Window size classes | 沿用；平板右栏已有 `SIDEBAR`，表格页再加屏宽自适应 |
| 风格 / 配色 | Apple HIG / Material You / Editorial；ink + paper + 单 accent | **不换配色、不换字体**：现有 `LocalTones`（page / ink / faint / rule）本来就是 ink + paper 关系，算法调色板只是色彩关系，不是本项目的品牌资产 |
| 反模式 | 忽略平台规范、触控目标过小、无深色模式 | 已有深浅双主题；补触控目标与正文对比度 |

### D.2 三条产品级规则

1. **内容型面板走整页，轻量操作才用底部弹层。** 要看很多行的内容（摘要、变量与表格、提示词、评审对照）用全屏页：有标题栏、有明确返回、没有小横条、不会下滑误退。底部弹层只留给瞬时、少量内容的操作（工具箱、用量明细、确认框）。用户 2026-11-06 明确反馈「这种弹层一个两个地方用得了，已经太滥用了」；引擎 UX-016 虽把 bottom sheet 列为移动端主路径的 P2 建议，但**实际用户反馈优先于通用建议**，且 UX-050（持久可发现的主导航）、UX-070（跨屏行为一致）、UX-084（总有返回路径）都支持整页。
2. **记录表必须是表格，不是 `key：value` 文本流。** 顶部一行切换表，下面表头 + 一格一格的数据行；列名取卡里 `Sheet.schema.columns[].label`（中文表头），卡里没定义的列按实际数据键兜底 —— 这样卡内脚本 / 骰子系统自定义的表也能显示，不写死列名。行可点开手改。
3. **数据展示不靠单一颜色、不显示金额。** 蓝灯 / 绿灯要配文字；用量只报请求数、token、命中率、耗时，按用户 2026-11-06 15:38 的指示不显示、不记录金额。

### D.3 P0 门禁 → Compose 落地对照

| 门禁 | 落地方式 |
|---|---|
| UX-001 可交互元素有可访问名称 | 表格行 `clickable(role = Role.Button)`，行名由单元格文字合并；tab 用 `FilterChip` 自带 label |
| UX-002 正文对比度 ≥ 4.5:1 | 单元格从 `tones.faint` 改为 `onSurfaceVariant`，表头 `onSurface` |
| UX-003 不靠颜色单独表意 | 见规则 3（蓝绿灯文字待迁移） |
| UX-013 / UX-024 触控目标 ≥ 48dp、不重叠 | 表格行 `heightIn(min = 48.dp)`；列多时整表横向滚动并给出「← 左右滑动查看全部 N 列 →」提示，提示条件是**表格总宽 > 屏宽**而非列数（两列也可能超屏） |
| UX-033 移动端正文 ≥ 16px | 单元格 `bodyLarge`(16sp)，表头 `labelLarge` 加粗 |
| UX-041 破坏性操作确认 | 纪要删除保留二次确认；世界书退出保留「放弃未保存改动」确认 |
| UX-042 空状态要设计过 | 表格空行、整局无变量/表格均有明确空状态文案 |
| UX-050 / UX-084 导航与返回 | 全屏页标题栏 + 返回按钮，`Dialog.onDismissRequest` 接系统返回键 |
| UX-070 跨屏一致 | 「摘要」与「变量与表格」共用同一个整页容器与标题栏 |

### D.4 本轮已落地（均已编译 + 单测通过，真机截图见 `docs/e2e/g5-11` ~ `g5-13`）

- `app/src/main/java/dev/gorp/app/ui/chat/StatePanel.kt`：分组文本流 → `PanelTab`（`Text` / `Grid`）页签模型；`GridTable` 真表格；列取 `sheetDefs` 中文表头 + 数据键兜底；行编辑沿用 `ChatEngine.editTables` 校验写回。
- `app/src/main/java/dev/gorp/app/ui/chat/ChatScreen.kt`：`peeking` 从 `ModalBottomSheet` 换成全屏 `Dialog` 整页，带返回按钮和标题栏。
- `app/src/main/java/dev/gorp/app/ui/chat/RoundStats.kt`：删除用量胶囊与用量明细的金额展示（`money()` 一并删除）；`Pricing` / `Meter` 的底层计算保留，只是不展示。
- 真机验证：全屏页无小横条；顶部一行中文表名（变量 / 全局数据表 / 世界地图点 / 地图元素表 / 主角信息 / 重要角色表 / 检定建议表）；`检定建议表` 显示 6 行、其中 3 行带检定；界面无 `$` / 费用字样。

### D.5 待迁移（给续跑会话）

1. 按 D.2 规则 1 把 ⋮ 里其余内容型面板（提示词、评审对照、日志）也改成整页；`Toolbox`、`RoundSheet` 保持弹层。
2. 按 D.2 规则 3 给蓝灯 / 绿灯补文字标签，不只靠颜色（`ui/settings/Kit.kt` 的 `Lamp`、`chat/ChatBook.kt`）。
3. 全屏 `Dialog` 在浅色主题下仍有一条系统深灰状态栏，与页底色断开。试过用 `DialogWindowProvider` 染 `statusBarColor` 未生效（已撤回，不留无效代码）；需要配合 window flags / insets 再查。
4. 739 条世界书大列表滚动性能、排序 chip 可发现性、导入时「字段偏离 ST 默认值」的条件性提示仍未做。
5. 引擎 `audit` 提到的 `UX-004` 键盘等价：Compose 的 `clickable` 已带语义与键盘支持，无需按 HTML 结论改。

> D.5 的第 1、2 项已在附录 E 落地；第 3 项（状态栏）已修复：Dialog 窗口补 `FLAG_LAYOUT_NO_LIMITS` + 满屏 layout，真机复查图标可见，证据见 E.5；第 4、5 项仍有效。

## 附录 E：全 App 整体优化与骰子系统表格显示调研（2026-11-06 16:21–16:45）

### E.1 调研对象与来源

用户要求「查查骰子表格的表格是怎么显示的，他是一部分卡片模式，多调研」。对象是他此前贴的卡内脚本实际加载的 SillyTavern 骰子系统：

```js
const version = await getLatestVersion();   // GET api.github.com/repos/jerryzmtz/my-tavern-scripts/tags
import(`https://testingcf.jsdelivr.net/gh/jerryzmtz/my-tavern-scripts@${version}/dist/骰子系统/stable.js`);
```

- 仓库 `jerryzmtz/my-tavern-scripts`：公开，`default_branch=main`，最新 tag `v6.32`（2026-11-06 查）。
- 实读文件：`dist/骰子系统/stable.js`（2.4 MB 打包产物）、`src/骰子系统/styles.ts`（672 KB）、`database-ui-override.ts`、`table-template-requirements.ts`、`docs/UIUX评审基线.md`（66 KB）、`docs/表格模板兼容说明.md`、`docs/table-template-requirement-preset-agent-prompt.md`。快照在 `scratchpad/dice/`，不入库。

### E.2 「一部分卡片模式」到底是什么

教程文案（`stable.js` 内 `tutorial` 的 `table` 域）原文：

> 通用表格会以单独标签页呈现，每一行都会整理成一张卡片。单击卡片可以添加、编辑、删除或收藏条目；新增行和发生变化的单元格会默认高亮。

所以它不是行列网格，而是三层结构：

| 层 | DOM / 类名 | 呈现 |
|---|---|---|
| 顶层 · 表切换 | `#acu-data-area` tab + `.acu-header-actions` | 每张表一个标签页；右上角集中放教程 / 表格专用入口 / 排序 / **切换视图** / 搜索 / 面板高度 / 关闭 |
| 中层 · 一行一卡片 | `.acu-data-card` = `.acu-card-header` + `.acu-card-body` + `.acu-card-actions` | 卡片标题是 `#序号` + 名称列（模板建议第 1 列 `row_id`、第 2 列名称/标题）；底部按表名 / 列名 / 内容关键字生成互动按钮（前往、探索、交谈），无匹配规则则不显示；有分页 |
| 内层 · 字段行 | `.acu-card-row` = `.acu-card-label` + `.acu-card-value` | 每字段一条：label 左浮动灰色小字，value 主文本色且 `white-space: pre-wrap`；整行可点编辑；变化单元格高亮 `acu-highlight-diff` / `acu-highlight-manual` |

两种视图（`styles.ts:1737` 起）：

- `view-list`（默认）：字段行单列、行间细分隔线、label 与 value 同一行。
- `view-grid`：`display:grid; grid-template-columns:1fr 1fr`，每个字段变成带边框圆角的小卡，label 在上、value 在下；长文本 / 指定字段加 `acu-grid-span-full` → `grid-column:1/-1` 占满整行。
- 统一件：`.acu-empty-state`（居中 160px 空状态）、34×34 图标按钮、收藏 / 锁定 / 标签过滤 / 单元格右键菜单 / 分页条。

`docs/表格模板兼容说明.md` 说明表结构由卡与模板自定义，脚本按表名关键词和列名识别功能，因此列名不能写死：

> 可视化表格编辑｜任意表都能显示。建议第 1 列为 `row_id`，第 2 列为名称/标题，方便卡片标题、跳转、锁定和差异对比。
> 检定建议表｜表名包含 `检定建议`。需要 `展示文本` 列和 `骰子命令` 列；找不到时默认用第 2、3 列。

`docs/table-template-requirement-preset-agent-prompt.md` 还明确：「表名和列名只是检验要求，**不是运行时展示布局**」——布局是 UI 层独立决定的。

### E.3 与 GoRP 的对照与取舍

| 骰子系统 | GoRP 本轮之前 | 本轮落地 |
|---|---|---|
| 每张表一个标签页 | 已做（顶部 `FilterChip` 行） | 保留 |
| 一行一卡片、字段名→值 | 只有行列网格，长文本被 200dp 列截断 | 新增「卡片」视图 `CardTable`：一行一卡、字段纵向、长文本整行换行 |
| `view-list` / `view-grid` 可切换 | 无 | 顶部「表格 / 卡片」切换，`modeOverride` 记住选择；默认 **卡片**（用户指定） |
| 卡片标题取名称列 | 无 | `cardTitle()` 取含「名称/姓名/标题/文本/地点…」的列，退化到第一个非空值 |
| 卡片内每字段可点编辑 | 编辑只靠点整行 | **每个单元格/字段单独点击、精准编辑**：只弹该列一个输入框，写回只覆盖该格，其余列与 `ROW_ID` 原样保留 |
| 空状态 / 分页 | 空状态一句小字 | 统一 `EmptyState`；分页用 `LazyColumn` 惰性加载替代 |
| 互动按钮（前往/探索/交谈） | 对话页候选行动已承担 | 不复制，避免两套行动入口 |

明确不做：不执行卡内远程脚本、不实现收藏 / 锁定 / 标签过滤 / 右键菜单。GoRP 的记录表是「落楼后的状态快照」，不是通用数据库编辑器。

### E.4 全 App 整体优化清单（本轮实际改动）

1. `ui/theme/ContentPage.kt`（新）：统一整页壳。标题栏 + 返回按钮 + 分隔线 + 可选 actions；内容区交调用方决定滚动，壳层不额外套 `verticalScroll`（避免与 `LazyColumn` 冲突）；另有统一 `EmptyState`。
2. 内容型面板批量迁移 6 处：`StatePanel`（变量与表格 / 摘要）、`PromptInspector`（提示词与世界书）、`ChatSearchSheet`（搜索正文）、`StorySheets`（诊断 / 评审对照 / 剧本）、`RoundStats.RoundSheet`（本轮用量）。保留轻量操作型弹层：工具箱、单条召回详情、确认框、设置页短表单。`RoundSheet` 后按「非内容类一屏显示完」改回紧凑 `ModalBottomSheet(dragHandle = null)`。
3. 给剩余 23 处 `ModalBottomSheet` 统一加 `dragHandle = null`，消除「下滑误退」的暗示；返回键 / 点外部关闭仍可用。
4. `StatePanel`：卡片视图 + 视图切换 + 行列数提示 + 表格双向滚动；文本页 `bodySmall` → `bodyMedium`。
5. 蓝绿灯不只靠颜色（UX-003）：`Kit.Lamp` 加读屏 `contentDescription`；`ChatBookSheet.subtitleOf()` 与召回列表副标题加「蓝灯·常驻 / 绿灯·触发」可见文字。
6. 状态栏：`ContentPage` 向上遍历 parent 找到 `DialogWindowProvider`（实测 `provider=DialogLayout`、`window=true`），定位到深灰来自 **Dialog 的 dim 遮罩**而非 statusBarColor（设完读回仍是 transparent）。改为 `setDimAmount(0f)` + 透明状态栏 + `WindowInsetsControllerCompat(window, window.decorView)` 控制图标明暗，深灰断点消除。二轮排查发现 Dialog 窗口 frame 是 `[0,128][1079,2337]`，根本没铺到状态栏，那一条其实还是底层 Activity 的内容；补 `FLAG_LAYOUT_NO_LIMITS` + `setLayout(MATCH_PARENT, MATCH_PARENT)` 让整页真正铺满，图标明暗才和页面底色一致。
7. 金额：按用户 15:38 指示，报告与界面都不显示；本轮真机 UI dump 再次确认无 `$` / 费用字样。
8. 表格默认视图改为卡片（`modeOverride ?: TableMode.CARD`）；「表格」仍是行列网格，双向滚动，只在用户主动切换时出现。
9. 变量编辑修复：`message.stat_data` 实际是嵌套对象，旧代码只把顶层 `JsonPrimitive` 做成可编辑行，所以真机上一行都点不动。改为 `PanelLine.Variable(path: List<String>)` + `variableLines()` 展开全部叶子 + `setAtPath()` 精确替换；`typedValue()` 保留数字、布尔与 MVU `[值, 说明]` 格式。真机实测 `角色状态 › 白川绮罗香 › 好感度` 由 `1` 改 `2` 再改回 `1`，类型始终为整型。
10. 精准单元格编辑：`PanelLine.Editable` 增 `column` / `label`，`GridTable` / `CardTable` 的 `onCell(rowIndex, colIndex)` 只带目标列；编辑框只显示该列一个输入框，写回时 `row.toMutableMap()` 复制原行、只覆盖该格。真机点「当前详细地点」保存后，6 列全部保留、弹框正常关闭。
11. 去 AI 味文案（用户写入长期记忆的准则）：全 App 删除「点击修改」「点按编辑这一行」「← 左右滑动查看全部 N 列 →」、字段括号解释、教学式 Toast / 确认框 / 空状态；`ChatBookSheet` 的 `FROM_TABLES` 副标题压成「记录表」；`SkillEditor`、`ServiceList`、`ReadingSheet`、`IllustrationDetail`、`ChatViewModel` 的长说明压成短语或删除。
12. 设置页巡检（18:10 后）：世界书页没有独立世界书时，原来是一个悬在页面中间的蓝色「导入世界书」TextButton，看着像坏了；改为一行灰字「没有独立世界书」+ 一条带图标的「导入世界书」行，和其它列表行对齐。
13. 相对时间中文化：`ui/theme/Motion.kt` 的 `whenText()` 原来用 `DateUtils.getRelativeTimeSpanString`，跟系统语言走——设备是英文环境时，整屏中文里会冒出「34 minutes ago」「3 days ago」。改为自己算：刚刚 / N 分钟前 / N 小时前 / N 天前，超过一周仍交给 `formatDateTime` 写日期。
14. 通用页「阅读排版」的尾值 `18 sp · 标准` 顶到卡片右边缘（其它行的开关有 10dp 内边距），补 `padding(end = 10.dp)` + 单行省略，和上下行对齐。

### E.5 验证

- `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest :app:assembleDebug` → `GRADLE_EXIT=0`，BUILD SUCCESSFUL。
- 真机 `emulator-5554` 覆盖安装（`install -r`，保留卡与对话数据），截图 `docs/e2e/g5-14` ~ `g5-18`：
  - `g5-14` 卡片视图默认（全局数据表 1 行 6 列，字段纵向、整卡可点编辑）
  - `g5-17` 点「表格」后切回行列网格 + 横滑提示
  - `g5-18` 提示词与世界书整页（UI dump 含「返回 / 提示词与世界书」）
  - `g5-15` / `g5-16` 状态栏修复前后
- UI dump 关键词：无 `$`、无「费用」；「表格」「卡片」chip 与「1 行 · 6 列」提示存在。

第二轮（17:40 后，含状态栏与文案收尾）安装同包复查：

- 整页窗口 `frame=[0,0][1080,2400]`（此前是 `[0,128][1079,2337]`），状态栏图标（时间 / 3G / 电量）可见、无深灰断点，页面底色与状态栏一致 → `docs/e2e/g5-31-contentpage-statusbar.png`。
- 全局数据表进入即卡片视图：字段名→值纵向排列、长值换行，无「左右滑动查看全部 N 列」提示。
- 点「当前详细地点」只出现 1 个输入框，标题就是该列名，取消后回到卡片。
- 三轮生成（`seq=10 / 12 / 14 / 16`）的构思都没有输出 `<recall>`，用量弹层因此不显示召回段（按设计：无召回不占位），`g5-30-usage-detail.png` 是这一形态。召回解析与注入由 `TableLightsTest` 的 `parsesRecallWithEitherPunctuation`、`resolvesAliasesAndDropsUnknown`、`recalledRowsAreInjectedOnceAndEmptyRecallAddsNothing` 覆盖，`testDebugUnitTest` 全绿。

第三轮（18:10 后，全 App 巡检）：

- 深色主题下重看整页：`g5-32-dark-contentpage.png`，状态栏图标可见、页面底色与状态栏一致；字段名灰字对浮起面的对比度算得 4.7:1（AA 通过）。
- 对话列表时间由英文改为中文：`g5-33-chat-list-zh-time.png`（`35 分钟前` / `2 小时前` / `3 天前`）。
- 世界书空状态：`g5-34-book-empty.png`。
- 通用页尾值对齐：`g5-35-general-aligned.png`。

### E.6 已知限制（不硬修，留给续跑）

1. ~~整页壳状态栏图标不可见~~ 已修：给 Dialog window 补 `FLAG_LAYOUT_NO_LIMITS` + `setLayout(MATCH_PARENT, MATCH_PARENT)`，窗口真正铺满（`frame=[0,0][1080,2400]`），图标明暗按页面底色走。真机复查见 E.5 第二轮。
2. 设置页 15 个文件里的短表单仍是底部弹层（已统一去掉小横条）；按 D.2 规则 1 属「轻量操作型」，暂不迁移。
3. 骰子系统的收藏 / 锁定 / 标签过滤 / 互动按钮 / 单元格右键菜单未移植（见 E.3 取舍）。
4. 739 条世界书大列表滚动性能、排序 chip 可发现性、导入时「字段偏离 ST 默认值」的条件性提示仍未做。
5. 记忆召回段依赖构思主动输出 `<recall>`；`tokenrhythm · deepseek-v4.1-flash-1017` 本组四轮构思都没输出，所以只验证了「无召回时不显示」这条分支，有召回时的列表样式要等一个会写 `<recall>` 的模型或换预设再看。

---

## 附录 F：版面与分层（用户 19:32 纠正后重做）

用户原话：**「有设计的设计不是指这种风格，而是说逻辑，各个层的功能，熟练使用各种工具，排版，争取所有非介绍文字内容都在一个屏幕显示完整这种」**。
即：前一轮做的是 token 层（颜色、字体、圆角），属于「风格」；这一轮改的是**版面层**——谁属于哪一层、用什么控件、一屏放不放得下。

### F.1 分层原则（本轮据此逐页改）

| 层 | 职责 | 不该放的东西 |
| --- | --- | --- |
| 顶栏 | 页面身份 + 页面级操作（返回、⋮） | 楼级操作、输入 |
| 正文 | 内容本身（消息、条目、清单） | 固定工具条 |
| 正文末尾 | **对这一轮/这一条的命令**（候选行动、脚本按钮、继续、配图） | 常驻功能 |
| 底栏 | 只放输入区（输入框 + 发送 + 工具） | 会随内容变高的面板 |

三条判据：**作用于内容的控件跟着内容走；作用于页面的控件待在页头；高度会变的不要钉在底栏**。

### F.2 改动

1. **对话页底栏拆层**（`ui/chat/ChatScreen.kt`）：候选行动、脚本按钮、快捷条原本叠在 `bottomBar` 里，最高时把正文压到半屏。改为 `LazyColumn` 的 `item(key = "tail")`，跟在最后一楼之后随正文滚动；`bottomBar` 只剩 `Composer`（+ 检定面板）。生成中（`generation != null` / `running`）整个 tail 不出现，正文拿到满屏。
2. **命令行合并**（同文件）：`ScriptButtons` 增加 `extra: List<Pair<String, () -> Unit>>`，把「继续 / 配图」并进脚本按钮那一行；删掉 `QuickBar` 组件（其中的「重写」与楼内动作条的「重新生成」重复）。
3. **候选行动去卡片化**（同文件）：四条带边框的卡片 → 编号清单（`01`–`04` 衬线等宽 + 发丝线分隔），行高从 44+6 收到 22+11；去掉每行尾部的 `›`（整行可点，箭头是假承诺）。高度约减半。
4. **脚本层让开输入区**（`ui/chat/ScriptOverlay.kt`）：`bottomMargin` 由「导航栏」改为「导航栏 + `COMPOSER`(124dp)」。酒馆的 `#sheld` 本来就不含 `#send_form`；此前脚本挂在底部的状态条正好压住输入框占位提示。
5. **抽屉分组**（`ui/cards/CardLibraryScreen.kt`）：九项平铺（每项 56dp + 12dp 内边距）→ 两组「内容 6 / 系统 3」，行高 46dp，组标题用 `SectionLabel(rule = false)`；`scrimColor` 由默认 32% 提到 38%。
6. **通用页三改**（`ui/settings/GeneralPanel.kt` + `ServiceList.kt`）：
   - 外观：三张 76dp 的图标卡 → 行内三段控件 `InlineSegments`（26dp），和「壁纸取色」「阅读排版」同级同高；
   - 默认模型：生图 / 向量 / 重排 / 语音四行的默认值都没配时是四行「—」（216dp 空白），改为**只在配过服务时出现**；
   - 组间改为由 `Group` 自己提供 14dp（见下），删掉调用方手写的 `Spacer`。
7. **Group 从盒子改清单**（`ui/settings/Kit.kt`）：灰底圆角块 → 上下各一条发丝线夹住的一列行；行高 56→54，`Monogram` 36dp 圆形浅蓝底 → 28dp 无底色墨蓝线稿/衬线首字；`AddRow` 的图标装进 28dp 格子，和上面的图标列对齐（原来偏左 10dp）。
8. **写作页改阶段切换**（`ui/settings/WritingPanel.kt`）：五个阶段（正文 / 评审 / 构思 / 填表 / 总结）加剧本组，原本十九行铺一列，最后一个阶段必须滚动才看得见；改为顶部一排阶段标签（选中压 2dp 墨蓝短线），下方只渲染当前阶段 → 一屏 4 行。
9. **开关统一**（`Kit.GorpSwitch`）：M3 默认关态轨道是 `surfaceContainerHighest`，在纸色页面上几乎同色，一列关着的开关像几块空白。改为发丝线轨道 + 淡边 + 白圆点。替换 6 处调用（Kit×2、通用、插件、插件面板、提示词检查器×2）。
10. **模型页**（`ServiceList.kt`）：当前默认模型加 `Tag("默认")`；行内 `Monogram` 与 `AddRow` 对齐。

### F.3 验证

- `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest :app:assembleDebug` → `EXIT=0`，单测全绿（含 `TableLightsTest`、`ScriptLayerTest`、`CardRegex` 系列）。
- 真机覆盖安装（保留数据）逐页看：
  - `e6-chat4.png` 对话页：正文 → 动作条 → 候选清单 → 命令行 → 输入框，底栏只剩输入框；
  - `e8-general3.png` 通用页：三组、组间 14dp、外观为行内三段，一屏；
  - `e10-writing2.png` 写作页：六个阶段标签 + 当前阶段条目，一屏；
  - `e13-plugins2.png` 插件页：关态开关可见；
  - `e14-dark-chat.png` 深色：纸近黑、正文米白、气泡深蓝灰，层级与浅色一致。
- 一屏核对：通用 / 写作 / 插件 / 预设 / 表格 / 插图 / 模型 / 图库均为单屏无滚动；世界书条目、对话楼层、消息列表属内容类，允许滚动。

### F.4 遗留

1. 抽屉的 scrim 在真机上仍然偏淡（默认值与 38% 都试过，右侧卡片墙亮度变化不明显），疑与 M3 版本有关，暂以「抽屉不透明 + 圆角 + 分组」区分，未再追。
2. 插图页副标题是完整英文提示词，单行截断为 `masterpiece, best quality, …`；属于内容，未改。
3. 脚本挂在底部的浮层按脚本自己的定位走，抬高 `#sheld` 后它落在输入框上沿；要彻底隔离需要让脚本层知道自己被嵌入进一个更小的视口，属于脚本侧改动。

---

## 附录 G：控件选型（用户 20:08「要安排最合适的控件给不同的功能」）

附录 F 解决的是「东西放哪一层」，这一层解决「这一项该用什么控件」。同一个值用错控件，
用户要多点一次、要猜、或看不到还有别的选择——这是版面之外的另一半设计工作。

### G.1 选型表

按「这个值是什么」定控件，不按「哪里有空」定。

| 值的性质 | 判据 | 控件 | 反例（本轮改掉的） |
| --- | --- | --- | --- |
| 布尔 | 只有开 / 关，且关不是一个「值」 | 整行开关 `SwitchRow` | chip 当开关用（读起来像筛选） |
| 互斥枚举，2–3 项且标签短 | 一眼能看全 | 行内分段 `SegmentRow`（右端） | 下拉菜单：点开再点选，两次点击，看不到其他选项 |
| 互斥枚举，4 项以上或标签长 | 塞不进一行 | 分段换行占满（`SegmentRow` 自动）／7 项以上用 `ValueRow` 下拉 | 4 项硬塞进右端 → 标题被挤成省略号 |
| 有序小整数 | 连续、档位 ≤10 | 步进 `StepperRow` | 输入框：要弹键盘、要校验 |
| 连续数值 | 范围宽 | 滑块 + 右端数值 | 输入框：无法感知相对位置 |
| 数值 + 常用档 | 既要能填任意值，也有几个常用值 | 输入框 + 快捷胶囊（上下文长度） | 只有胶囊：填不了别的 |
| 多选 | 可同时成立 | 胶囊（带勾） | 开关列表：占三倍高度 |
| 从一组内容里筛出子集 | 不改变任何值 | 胶囊条（`FilterChip`） | —— 这是 chip 唯一该出现的地方 |
| 展开 / 收起一段只读或可选内容 | 开合不代表值为真假 | 带箭头的行 `RevealRow` | chip：会被读成「这一项被选中了」 |
| 进入下一层 | 有子页 | 可点行 + `›`（`NavRow`） | 弹层里再套弹层 |
| 执行动作 | 不保存状态 | 按钮 / 行尾图标 | 开关 |

### G.2 本轮改动

1. **新增 `SegmentRow`**（`ui/settings/Kit.kt`）：按选项数自动选形状——≤3 项且标签总宽 ≤168dp 塞进行右端；
   否则标题占一行、分段在下方均分。调用方只写一次，不判断形状。
2. **`InlineSegments` 补 `enabled` 与 `fill`**：均分模式下内边距收窄（9→6dp），四字标签不再被裁；
   禁用时保留选中块（否则看不出当前值）。
3. **世界书条目「次要关键词逻辑」**（`ui/cards/ChatBookSheet.kt`）：4 项下拉 → 分段；
   标签统一四字（`任一命中 / 未全命中 / 全未命中 / 全部命中`），五字在窄屏必被截。
4. **世界书条目「@D 插入角色」**（同文件）：3 项下拉 → 分段（system / user / assistant 一眼看全）。
5. **阅读排版「行距」**（`ui/settings/ReadingSheet.kt`）：三个胶囊 → 行内分段，和上方「字号」步进同一列对齐。
6. **两处 chip 展开**（`SkillEditor` 样文提炼、`GuideEditor` 基础提示词）→ `RevealRow`：展开型控件不该长得像筛选项。
7. **世界书条目副行去重**：`蓝灯·常驻 · 常驻 · 1840 字` → `常驻 · 1840 字`；绿灯才是 `触发 · 关键词：…`。
8. **选对话面板补区分信息**：同名卡（如四个「艾拉」）原来四行完全一样，右端补上标题与相对时间。
9. **删掉阅读排版的说明副标题**（「只影响显示，发给模型的内容不变」），按去 AI 味规则。

### G.3 明确保留的 chip

`FilterChip` 只在三类地方出现，其余位置一律换成上表里的控件：

- 内容筛选：世界书条目的「全部 / 生效中 / 已关闭 / 改动 / 新增 / 表格」，预设页的「全部 / 基础 / 角色 …」；
- 多维取值的快捷档：上下文长度（32k / 64k / 128k …）、图片尺寸；
- 工具条里的开关态：工作台的「联网」——工具条不是表单，胶囊表示「当前开着」不会误读成筛选。

### G.4 验证

- `:app:compileDebugKotlin :app:testDebugUnitTest :app:assembleDebug` 全绿。
- 真机：`f11-entry.png`（世界书编辑页，四段逻辑与三段角色均完整显示）、`f12-entry2.png`（滚动后的位置区）、
  `f13-reading.png`（字号步进 + 行距分段 + 宋体开关，一屏）。
- 通用 / 写作 / 插件 / 表格 / 插图 / 模型页控件未变，仍为单屏。

---

## 附录 H：世界书条目的三态（用户 22:20「蓝和绿灯和禁用应该是做成一个选择器」）

### H.1 为什么该合

酒馆把激活方式存成 `enabled` + `constant` 两个布尔。四组取值里有一组没有意义：

| constant | enabled | 实际含义 | 旧界面 |
| --- | --- | --- | --- |
| 真 | 真 | 蓝灯，常驻 | 「常驻」开 + 「启用」开 |
| 假 | 真 | 绿灯，关键词触发 | 「常驻」关 + 「启用」开 |
| 假 | 假 | 关闭 | 「常驻」关 + 「启用」关 |
| 真 | 假 | 关掉的常驻条目 | 「常驻」开 + 「启用」关 ← 没有意义的格子，但允许存在 |

灯色是状态的结果，不是第四个开关。两个布尔摆在一起，用户要在两个控件之间推演「现在到底是什么灯」，而且能摆出第四格。

### H.2 改成一个选择器

**激活：常驻 / 触发 / 关闭**（`SegmentRow`，行右端三段，一次点到）。

写回时拆回两个字段（`ChatBookSheet.withMode`）：

- 常驻 → `enabled = true, constant = true`
- 触发 → `enabled = true, constant = false`
- 关闭 → `enabled = false`，**`constant` 不动**：原来常驻的条目重新打开还是常驻，不会自己变成关键词触发。

JSON 仍然写两个字段，`edited()` / `diff` 未改，导入导出无损。

### H.3 字段随状态出现

「启用次要关键词逻辑」与「次要关键词逻辑」只在**触发**时出现；常驻和关闭下不显示。
值留在 draft 里，不写回也不丢——切回触发时还是原样。

选了触发但主要关键词为空，行下出现一行灰字「没有关键词」。这是状态本身不成立，不是说明文案。

### H.4 灯补第三态

`Lamp(blue, enabled)`：关闭时画成空心圈（发丝线描边），与实心蓝、实心绿并列。
列表副行在关闭时只说「已关闭 · 279 字」，不再像以前那样写成「常驻 · 279 字 · 已关闭」自相矛盾。

### H.5 验证

- `:app:compileDebugKotlin :app:testDebugUnitTest :app:assembleDebug` 全绿。
- 真机：`g1-books.png`（入口）、`g2-entry.png`（常驻选中，三段完整无裁切）、
  `g3-trigger.png`（切触发，次要关键词两行出现）、`g4-off.png`（切关闭，两行消失）、
  `g5-list.png`（列表三态灯：蓝实心 / 绿实心 / 空心圈）。

---

## 附录 I：通用控件清单对照（用户 22:49 给出的一览表）

清单是移动端通用控件目录，不是待办列表。逐条对着现有页面走一遍，结论分三类：已经有对口的件、这个产品用不上、确实缺。

### I.1 已经有，且已经是「对口的那个」

| 清单项 | 本 App 的落地 |
| --- | --- |
| 底部导航栏 | `Chrome.NavBar`（60dp，选中项压一条短线，不做胶囊） |
| 顶部应用栏 | `Chrome.PageHeader`（起首线 + 衬线标题 + 返回 + 页面级操作） |
| 导航抽屉 | 主页 `ModalNavigationDrawer` + `SettingsDrawer` |
| 标签栏 Tabs | `Chrome.ScrollTabs`（记录表分节、产出的四个阶段） |
| 主 / 次 / 文本 / 图标按钮 | `PrimaryAction`、`SecondaryAction`、`OutlinedButton`、`IconButton`、`AddRow` |
| 分段按钮 | `InlineSegments` / `SegmentRow`（2–3 项在行右端，4 项以上换行铺满） |
| 浮动按钮 | 对话页 `ExtendedFloatingActionButton`（回到最新）、`SmallFloatingActionButton`（回到底部） |
| 开关 | `GorpSwitch` / `SwitchRow` / `TrailingSwitch` |
| 单选组 | `InlineSegments`、世界书激活三态 |
| 复选框 | 世界书批量选择、工作台勾选 |
| 滑块 | 温度自定义档、插图强度 |
| 步进器 | `StepperRow`（扫描深度、@D 深度、字号） |
| 下拉菜单 | `ValueRow`、`SheetTitle` 的 ⋮ |
| Chip | `FilterChip`（仅筛选语义）、`Tag`（不可点的小方标） |
| 搜索框 | `SearchBox`（胶囊，带清空） |
| 列表项 / 卡片 | `GroupRow`（发丝线清单）、`CardTile`（3dp 切角封面） |
| 分隔线 | `Chrome.Hairline`、`Group` 的上下线 |
| 折叠面板 | `RevealRow`、`Collapsible` |
| 骨架屏 | `CardSkeleton` |
| 进度条 | `SegmentBar`（多步任务）、`CircularProgressIndicator`、`Working` |
| 底部弹窗 | `CappedSheet`（最高 2/3 屏）、`ModalBottomSheet` |
| 确认弹窗 | `Confirm` |
| Snackbar / Toast | 主页 `SnackbarHost`、复制后 Toast |
| 模态全屏 | `ContentPage` |
| 侧滑抽屉 | 同上 |
| 滑动操作 | 主页对话列表 `SwipeToDismiss` |
| 长按菜单 | 楼层长按菜单（复制 / 选择文字 / 编辑 / 重写 / 配图 / 评审 / 分支 / 删除，按组划线） |

### I.2 这个产品用不上

- **轮播图 / 分页指示器**：没有 banner 位，首页是目录不是信息流。
- **评分控件**：没有评价场景。
- **密码 / 验证码输入框**：不登录；API Key 是本地存的配置项，用普通输入框加显隐就够，分格验证码没有对应流程。
- **滚轮 Picker / 多级联动**：没有日期、时间、省市区这类层级取值。唯一的数值型边界（上下文长度、最大输出）用输入框 + 常用档胶囊更直接。
- **头像 / 头像组**：身份由角色卡封面承担，没有多人协作。
- **工具提示**：移动端 tooltip 要长按触发，而长按在本 App 里已经分配给楼层菜单；同一手势两种语义会打架。
- **下拉刷新**：对话、角色卡、插图全部落在本地库，没有可拉取的远端分页。生图任务是本地队列推进，刷新不会让它更快。
- **导航侧栏 Rail**：一级入口只有三个，平板横屏用底栏也不挤；加 rail 属于为形态而形态。
- **拖拽排序**：世界书条目的现有排序是「字数 / 名称 / 触发词」的查看排序，数据层没有可调整的注入序号，做拖拽等于凭空造一个字段。

### I.3 这次补上的三个

三处都是「功能在、但缺一个对口的件」，不是新功能。

1. **`Chrome.Blank` 空状态**：原来五处空态都是屏幕正中一行灰字，读得懂但走不出去。改成起首线 + 衬线标题 + 轮廓胶囊出口。
   已接：对话（→ 挑一张角色卡）、角色卡（→ 导入角色卡）、工作台（→ 导入角色卡）、图库（→ 在对话里配图）。
2. **`Chrome.Notice` 页内常驻提示**：和 Snackbar 分工——一次性的「已复制」照旧一闪而过；「模型未配置」这种不解决就没法用的状态常驻在顶栏下方，右侧直接给出口。
3. **`Chrome.CountBadge` 数字角标**：挂在「回到底部」的小钮上。上翻看旧楼时新落了几楼，钮上直接标出来。

### I.4 验证

- `:app:compileDebugKotlin :app:assembleDebug` 通过。
- 空状态与角标需构造数据（清库或删卡）才能看到，本轮只做代码级验证；Notice 的显示条件是 `settings.config.ready == false`。

### I.5 复验这一轮（23:05 之后）

- **模型编辑面板**：类型五段完整，顶部（圆角 + 10dp）不再裁上沿。截图 `docs/ui-verify/j2-model-edit.png`。
  面板内容一屏放下（五段 / 连接 / 地址 / Key / 协议 / 模型 / 上下文 + 最大输出 / 常用档 / 思考 / 温度 / 检测 / 动作），没有滚动条。
- **顶栏 ⋮ 菜单**：十三项原来一列排到底，靠图标分不出类。按「看内容 / 读法 / 排查 / 带走 / 结构」压了四条发丝线分五段，
  顺序也按段重排（插图库从末尾提到内容段，导出两项并到一起）。截图 `j4-menu.png`。
- **插图提示词**：详情页顶部提示词原来固定两行、溢出省略号，英文提示词看不全也没法复制。
  改成点一下铺开到八行、再点收起，长按整条复制（Toast「已复制」）。点击不会穿透到「点图关闭」。截图 `j6-detail.png`。
- **搜索无结果的空状态**：角色卡页搜不到时原来是一片空白。改为 `Blank("没有匹配的角色卡", action = "清除条件")`，
  一次点击清掉关键词和标签、回到全部。截图 `j9-blank.png`（空态）、`j11-cleared.png`（恢复后）。
- 编译 / 单测 / 打包全绿。

## 附录 J：全页走查的 A/B/C 三类问题与处置（2026-11-06 23:00–次日 00:40）

走查报告在 `docs/ui-verify/walkthrough-2026-11-06.md`（逐页截图 + 每条问题的现象与建议），
处置清单在同一文件第七节。这里只记与需求/规范相关的判断，便于下次审计接续。

### J.1 两处「看起来是正则，实际是渲染」的 bug

- `</details>` 漏进正文的正则在 `chat/CardRegex.kt` 里改好了，真机却照样显示。原因是 `ChatScreen` 有一条兜底路径
  把整段 Mvu 内容塞进单个 `Segment.Text`，完全不经过切分函数。**结论：改清洗函数时必须把所有渲染入口都数一遍**，
  这个 App 里正文有两个入口（正常块渲染 + 兜底渲染），只改一个等于没改。
- 卡里的换行是 CRLF。`split('\n')` 之后每行带 `\r`，任何以 `$` 收尾的行级判定都会失效。
  `CardRegex.segments()` 现在入口处统一归一。**结论：凡是对卡文本做行级判断的地方，先归一 CRLF。**

### J.2 搜索应按「屏幕上能读到的字」建索引

隐藏块（`think` / `plan` / 面板标签）原来能被搜到，搜出来点进去又看不到那行字。
`chat/FloorSearch.kt` 的 `visible()` 现在走 `Tags.display()` 再收空白，`ChatEngine.searchFloors`
多取一倍候选、逐楼转可见文本后判定与切片。这条同时满足「搜索结果里不应出现用户读不到的内容」。

### J.3 一条报告判断有误，未改代码

B7 说画风列表没有选中标记。核实后：画风不是全局单选，设置页是模板库（点行进编辑器），
每个对话用哪个画风在「卡片设置 → 画风」里定。加选中态会造出一层不存在的语义，因此不改。
**引申为规则：报告里「少了某个标记」的判断，先确认那个「当前值」在数据层是否真的存在。**

### J.4 计数与单位（用户反复提过的两类）

- 三位以上数字要给单位与主语（`输入 1.5k tok · 输出 300 tok · 缓存命中 80%`），不能只写 `377k 20k 3m3s`。
- 两个数并排时必须能看出谁是分子分母（`已开 58 / 180`、`筛出 12 / 35 条`），否则就是一行看不懂的裸数字。

### J.5 一屏与长页面

本轮又确认一次：非内容类页面（设置九页、工具箱、检定、工作台抽屉）都要一屏放下，
格子里的文字要压到不截断为止（工作台用量从三组数字压成 `377k → 20k tok · 3m3s`）。
内容类（正文、世界书条目、表格记录）才允许滚动。
