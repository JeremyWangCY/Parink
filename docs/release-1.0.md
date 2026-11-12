# GoRP 1.0 发布就绪审计

> **2026-11-12 重新打分**。本节是现状，对照 `integrate/20261105` @ `4ad7684`；从「历史审计」一行起是 11-05 ~ 11-10 逐轮追加的记录，保留原样，其中的分数、行号和「现在」列以本节为准。逐模块的验证状态见 [STATUS.md](STATUS.md)。

## 现状打分（11-12）

| 维度 | 权重 | 11-08 | 现在 | 依据 |
|---|---|---|---|---|
| 写作 / 核心效果 | 30 | 8.5 | 8.0 | 一轮流程在设备上跑通，纪要由填表在第 5 层写出；但去掉总结后「纪要进下一轮提示词」设备上看不到，只有代码证据；初始化验收 38–40 项过，少数原书 EJS 降级 |
| 功能完整与连带 | 25 | 9.8 | 9.3 | 新增插图查看页 / 历史版本、阶段条目开关、每表频率、填表管理、镜像兼容、带搜索选择器；但「历史 / 设为当前 / 停止后重试」没在设备上验过，失败卡片「删除」点了没反应，查看参数模型名对不上 |
| 用户掌控与透明 | 15 | 9.5 | 9.5 | 失败详情可展开可复制且已脱敏，查看参数脱敏已设备验证，单表清空有确认，丢稿有确认 |
| 原生成熟度与 UI | 15 | 9.5 | 9.0 | 手札风格 + `DesignRulesTest` 把颜色 / 字号 / 阴影 / 图标钉死；转屏保留弹层、草稿、搜索词已验；扣分：手札改造后没整套重走，弹层键盘只验了工作台，`material-icons-extended` 仍在依赖里 |
| 生态兼容 | 10 | 9.0 | 9.0 | 未动 |
| 成本与性能 | 5 | 8.5 | 8.5 | 未动；长对话仍只有 JVM 侧 3000 楼数据，真机内存曲线没测 |

**加权总分约 91 / 100**（11-08 自评 92，降的是功能侧新增面还没验完、核心记忆缺设备证据）。
**发布就绪度约 82**：签名 Secrets 状态未核、release 包没跑过真实模型、四项设备验证欠账。

## R1–R16 现状

| # | 项 | 状态 |
|---|---|---|
| R1 | 版本号 | 规则已定（`major*10000+minor*100+patch`），当前 0.2.0 / 200；发 1.0 时改成 `1.0.0` / `10000` |
| R2 | release 签名与 CI | 代码与 workflow 已就位（四个 `GORP_*` 环境变量，缺一个出未签名包）；**正式 keystore 与 GitHub Secrets 是否配好本次没能核对**，仍是外部条件 |
| R3 | debug → release 签名断层 | 已走通：备份 → 卸载 → 装 release → 恢复（§7.25，§6.4）；CHANGELOG 写了升级步骤 |
| R4 | R8 / 资源裁剪 | 已开，release 包 2.8 MB；空库、卡库、对话、MVU、备份恢复在 R8 包上验过 |
| R5 | 崩溃兜底与日志导出 | 已做（`data/CrashLog.kt`，脱敏） |
| R6 | 首次启动空态 | 已做 |
| R7 | Room schema 与迁移 | 已做（`app/schemas/` + 迁移测试） |
| R8 | 文件格式升级 | 已做（只加不改名、`ignoreUnknownKeys`、`GorpState.version`） |
| R9 | 整库备份恢复 | 已做并在设备上验（`ui-verify/20261111-ba2dac9`）；备份不含 Key，换包后要重填 |
| R10 | 权限声明 | 已核 |
| R11 | 明文 HTTP | 设计如此，隐私说明已写 |
| R12 | 许可证 | 已做（`licenses.md`、App 内入口） |
| R13 | 隐私说明 / Key 存储 | 已做（Keystore AES/GCM；`privacy.md`） |
| R14 | 包体 | debug 22 MB，release 2.8 MB；`material-icons-extended` 尚未移除 |
| R15 | 更新日志 | 已写，11-12 已同步到现状（无总结阶段、手札、查看页、取消 / 超时、镜像、失败详情、搜索选择器）；1.0 定稿时再收尾 |
| R16 | 发布前回归 | **部分**：release 包只验了不依赖模型 / 生图的部分；debug 包上有一轮真实对话 + NovelAI 真实出图（`9169787`）；release 包 + 真实 Key 的全流程、release → release 同签名覆盖升级没做 |

## 离 1.0 还差

**阻塞项**

1. **正式 release keystore 与四个 GitHub Secrets**（R2）：项目所有者生成并离线备份，配到仓库；没配 CI 只出未签名包。外部条件，写代码补不了。
2. **release 包 + 真实模型的全流程回归与同签名覆盖升级**（R16）：初始化 → 2 轮对话 → 分支 → 导出导入 → 整库备份恢复 → 出图 → 覆盖升级到下一个测试版本号。
3. **去掉总结后的长对话记忆设备证据**：造一个有纪要行的对话，在提示词检查器里看全文，确认纪要进了下一轮；这是去掉总结阶段后核心能力的唯一缺口。
4. **插图查看页的设备欠账**：重新生成进历史、左右滑历史版本、设为当前、停止后立刻重试。要出 1–2 张图，网络稳定时一次做完。

**重要（1.0 前应修，不阻塞）**

5. 合入 `claude/fix-disabled-danger-action`（禁用的危险按钮不再显示红色，对应「纪要表 0 行点清空没确认框」）。
6. 失败卡片「删除」点了没反应，先查。
7. 查看参数里的模型名与设置页不一致，先查。
8. 评估 `claude/ui-recheck-fixes`、`claude/image-overhaul` 是否过期，合或删。
9. 定怎么把 `integrate/20261105` 带回 `main`（`origin/main` 仍是初始提交）。

**可选**：B9 WebView 复用池、B15 菜单重排、内置 NAI V5 提示词的行为验证、去掉 `material-icons-extended`、封面占位、手札整套逐页重走、真机 3000 楼内存。

## 建议执行顺序

1. 先做不花额度、不依赖外部的：合入 `fix-disabled-danger-action`，查失败卡片「删除」与模型名不一致两个小问题，修好（各一个小提交，CI 绿）。
2. 网络稳定的一次设备会话里，一次做完 3 和 4（共用同一个有纪要行的测试对话，出图 1–2 张）。
3. 项目所有者生成 keystore、配好 Secrets，让 CI 出签名 release 包。
4. 用签名 release 包做 2（全流程 + 同签名覆盖升级），顺手看一眼手札各页和弹层键盘。
5. 处理 8、9，清理 [STATUS.md](STATUS.md)「可清理」里已合入的分支和目录。
6. 改版本号为 1.0.0，CHANGELOG 定稿，打 tag。

---

## 历史审计（11-05 ~ 11-10，以下保持原样）

- 基线：`integrate/20261105` @ `3e261d6`。CI run `42374574633` 绿（`testDebugUnitTest` + `assembleDebug`），debug APK 产物 21.3 MB（zip 后）。
- 方法：只读代码，不跑构建。路径都相对 `app/src/main/java/dev/gorp/app/`（另注明的除外），行号以 `3e261d6` 为准。
- 需求来源：
  - 需求记忆（`gorp-*`、风格画像）
  - `docs/audit/requirements-checklist.md`（2026-11-05，120 条，下称「11-05 清单」）
  - `docs/handoff-20261105-083037.md`、`docs/handoff-20261107-012029.md`
  - `NOTES-components.md`
  - `docs/e2e/group1-20261106.md`（第三次实测）
  - `docs/ui-verify/walkthrough-2026-11-06.md`、`walkthrough-2026-11-07.md`
- 分级：
  - **阻塞**：1.0 发布阻塞。
  - **应修**：应该在 1.0 修。
  - **后**：1.0 后再说。

**读法**：1.2 / 1.3 / 1.4 三张表记的是 `3e261d6` 这个基线上的状态，`现在` 列不等于今天。基线之后已修掉的会在该行末尾用 `→ 已修` 标出，细节看第五节和第七节。截至 2026-11-09 23:40，基线后已落地并核实过的有：B03（评审 / 填表 / 总结都挂上只读查书）、G09 / G14（`43617da`）、生成中写变量的提示噪声（`3ece44f`）、R1 版本号规则（现 `0.2.0` / `200`）、R2 release 签名、R4 R8 与 keep 规则、R6 卡库空态两行动作、R7 Room schema 入库、R8 私有段 `version`、R12 许可清单与页面、R13 隐私说明、R5 崩溃记录与日志导出、R9 备份恢复改成先校验再整体换入并比对库版本、R15 更新日志。11-10 凌晨补验了备份的四条拒绝分支（高版本 / 不是备份 / 路径穿越 / 半截包，现在都出中文）和「导出日志」。

**结论先行（基线时）：功能侧基本到位，发布工程侧还没起步。** 11-05 清单的 118 条计入需求里，114 条在当前代码里仍然成立。两次 UI 走查的 A/B 类问题已全部处置。当时挡住 1.0 的是下面五件事：

- release 签名、R8 和 keep 规则
- 崩溃兜底
- 数据库 schema 与迁移护栏
- 备份恢复的安全性
- debug 包升级到 release 包时的签名断层

前四件在基线之后已经落地：签名读 `GORP_KEYSTORE_*`、R8 与 `shrinkResources` 开、`proguard-rules.pro` 就位、`app/schemas/` 与 `DbMigrationTest` 入库、`CrashLog` 兜住未捕获异常、`Backup` 改成先解到 `cacheDir/restore` 校验再整体换入并比对库版本。**第五件（R3 签名断层）和 R16 那次 release 包全流程回归，11-10 上午也补完了**：自建了一个 RSA 4096 的 release keystore，出了一份签名包，卸载 debug 包 → 装 release → 恢复整库备份的过渡路径实测走通；release 包上的冷启动、卡片、对话、MVU 脚本、工作台、世界书、备份 / 日志 / 对话导出全部正常。细节见 7.25，剩下没覆盖的只有真实模型生成（`apiKey` 不进备份，要重填）和生图。

---

## 一、需求审计

### 1.1 11-05 清单复核

11-05 清单逐条带了证据，这里不再逐条重抄。下面只列状态有变化、或需要重新确认的条目，其余 114 条已实现的条目抽查了关键几条，仍然成立：

- 评审默认开：`data/card/CardSetups.kt:22-28` 的 `Stage.enabled = true`；`chat/ChatEngine.kt:870` 按 `setup.review.enabled` 跑评审。
- 核心表不删：`chat/Workbench.kt:844-864` 的 `isOptionSheet` / `isSummarySheet` / `mustKeep`。
- 按阶段配模型、发几轮原文：`CardSetups.kt:35-43`，含 plan / write / update / summary / review 与 `window`。
- 模型页只存模型、不做向量召回：全仓没有 embedding 调用。`vectorized` 只出现在 `data/card/Worldbooks.kt:103,158`，作用是兼容 ST 世界书字段。
- 工作台是会联网的 agent：`chat/WorkbenchTools.kt:61` 的 `WebTools.of(web)`。
- 工具上限宽松：构思、正文都是 `Agent.SAFETY_CALLS = 64`（`chat/Agent.kt:167`），查书另计 `BOOK_CALLS = 64`（`Agent.kt:165`）。11-05 的 X04 要求「宽松到实际用不满」，已满足。
- 远程代码：zod 已本地化（`app/src/main/assets/frame/zod.js`，头注释带来源与 sha256）。

| 编号 | 需求 | 11-05 | 现在 | 证据 | 分级 |
|---|---|---|---|---|---|
| B03 | 所有 agent 都能查世界书 | 部分 | **部分**（基线）→ 已做 | 只有构思、正文挂了 `StoryTools`（`ChatEngine.kt:966`、`:856`）。评审是 `agent.run(config, prompt, emptyList(), maxCalls = 0)`（`:935`）。填表、总结直接 `ask(...)`（`:1148`、`:1199`、`:1229`）。基线后：评审 `:983`、填表 `:1071`、总结 `:1074` 都改传 `books`（`StoryTools.reading`，只有 `list_book` / `read_entries` / `search_book` 三件），`maxCalls = 0` 只放行查书、不放行别的工具，提示词前缀没动。 | 应修 → 已修 |
| P06 | 几千楼长对话性能 | 部分 | **部分** | 显示侧已分页（提交 `4f5afe7`、`13df846`），候选只读末楼（`ChatEngine.options` 用 `messages.tail`）。提示词侧按 `setup.window`（默认 4 轮）取窗口 + 48,000 字符兜底，不读全量历史（见 6.1）；真机 3000 楼滚动 / 内存曲线仍未测。 | 应修（实测） |
| U08 | Claude 风格统一 | 未实现 | **部分** | 主题已是纸色 + 墨蓝（`ui/theme/Theme.kt:43-49`），动效收成 token（`ui/theme/Motion.kt`）。风格方向有两份记录：一份写 DeepSeek 美学，一份写 Claude 风格，两者不一致，要先定方向。 | 后 |
| C30 | 三国参考卡 | 暂缓 | 暂缓 | 按既定安排，等明确再做 | 后 |
| T11 / E17 | 表模板导入导出 / 插件工具缺失提示 | 非需求 | 非需求 | `NOTES-components.md:285` 起的「候选」 | 后 |

### 1.2 遗留缺陷（G 编号）

| 编号 | 内容 | 现在 | 证据 | 分级 |
|---|---|---|---|---|
| G01 | 分支丢记录表 / 纪要 / 记忆 | **已做** | 提交 `830072f`；`chat/StateBundle.kt:23` 拷插图目录；`app/src/test/.../chat/StateBundleTest.kt:27-39` | — |
| G02 | 导出导入丢记录表 / 纪要 | **已做** | `830072f`、`6014899`；`ChatEngine.kt:476-516` 的 jsonl 首行 `gorp_state` 私有段，按新楼 id 重映射；`StateBundleTest.kt:128` 起是往返测试 | — |
| G26 | 导入对话被换成第一个开场白 | **已做** | `ChatEngine.kt:503,1607` 的 `IMPORTED_OPENING` 哨兵 | — |
| G05 | 插图序号错位 | **没法确认** | 代码和提交记录里都找不到 G05 的修复或复现。两份交接都写着「未动」 | 应修（先复现） |
| G09 | 改写开场白只换首楼正文，后续楼的变量快照、记录表、纪要不跟 | **没做**（基线）→ 已收口（`43617da`） | `43617da`：`ChatEngine.syncOpenings` 换首楼时按新开场白重算 MVU 初值快照（`openingVariables`），只有首楼的对话顺手清掉首楼挂的记录表 / 选项。首楼之后的楼层不清，是有意的——已经聊出来的表不能回头删。`StateSyncTest` 三条覆盖（快照重算 / 无 initvar 回落 / 非 MVU 卡不动） | — |
| G14 | 卡设置关掉「改造版」后，已同步的首楼不换回 | **没做**（基线）→ 已修（`43617da`） | `CardSetupSheet.kt:207` 的开关改调 `Workbench.switchProfile`，关掉走 `syncOpenings(restore = beforeFloors)`，改造期间新开的对话用 `except` 兜住。实测（11-09 23:30，阿芙拉 2 个对话）：关 → 首楼 200 字带 `<status>` 恢复成 189 字原文；开 → 回到 200 字，`profile` 字段随开关增删 | — |

### 1.3 第三次实测（8298351）发现的问题

| 问题 | 现在 | 证据 | 分级 |
|---|---|---|---|
| 召回日志恒为空（`tag()` 调了两次） | **已做**，未复测 | `70f39e2`；`ChatEngine.kt:821` 现为 `Recall.of(planned, lights)` | 应修（复测） |
| 初始化 think 并层只修一半 | **已做**，未复测 | `70f39e2`：按栈配对，验收加了「`<think>` 开闭配对」 | 应修（复测） |
| 别的卡专属条目漏出（`<erii_memo>` 类） | **已做**，未复测 | `70f39e2`：`chat/PresetTune.kt` 的 `foreign` | 应修（复测） |
| 回修整轮被丢 / 「填表：填表：」 | **已做**，未复测 | `70f39e2`：`chat/InitFlow.kt`、`Workbench.kt` | 应修（复测） |
| 没改过的世界书条目 EJS 报 `Unexpected token 'catch'`，降级成静态文字 | **部分** | `70f39e2` 只防止工作台把条目改坏（`chat/EjsCheck.kt`）。原书条目里引擎不认的语法仍走降级 | 应修 |
| 卡脚本在生成中途写变量，每轮弹 2～4 次「变量没存上」 | **没做**（基线）→ 已修（`3ece44f`） | 生成中卡片脚本写的变量排进 `VariableQueue`（同类型同楼层只留最后一次），这一轮结束再写，不再抛「正在生成，稍后再写变量」。实测（11-09 23:31，怪谈社 × MVU 脚本跑两轮）：`变量没存上` 在 logcat 里 0 次，脚本两次 `Commit success`，三楼的快照都落盘 | — |
| 初始化验收 39 项过 37（约 95%） | 部分 | 剩 2 项是内容冲突（卡自身矛盾），不是程序错 | 后 |

### 1.4 UI 走查（11-06、11-07）未处理条目

两份走查的 A 类 3 条、B 类 34 条全部已处置：

- 11-06：`walkthrough-2026-11-06.md` 第七节
- 11-07：`walkthrough-2026-11-07.md` 的「处置 / 处理」列，已合入 `bc784d9`、`d7b38f8`

C 类剩下的：

| 条目 | 状态 | 分级 |
|---|---|---|
| C9 封面异步加载，卡片墙跳一下 | 没做（11-06 第七节） | 应修 |
| C11 冷启动约 3 秒 | 没做，没测过真机 | 应修（先量） |
| 图片查看器全屏、状态栏跟黑底 | 已改，**未真机验证**（11-07 图库一节） | 应修（复测） |
| 弹幕 WebView 每楼约 760px | 不改：高度来自卡自己的 HTML | 后 |
| 卡脚本 toast 压在输入框上 | 不改：Android 11+ 文本 Toast 不能挪位置，要改成页内提示，得动 CardFrame 消息通道 | 后 |
| `[mvu_update]` 常驻却不显示「生效中」 | 不改：规则一致，这类条目应另起分组 | 后 |
| 「改造」禁用时不给原因 | 部分改 | 后 |

### 1.5 NOTES 里的候选（不是需求，列出备查）

都放 1.0 后：

- 工作台结果命名版本与回滚
- 渐进式工具披露
- 工作台编辑先预览再保存
- 预设引用插件工具、插件缺失时提示
- `required_variables`
- 压缩摘要模板
- 骰子记录落库（`NOTES-components.md:269`）
- ElecKoi 未跟的几项（`:283`）

---

## 二、发布工程缺口

| # | 项 | 现状（证据） | 缺口 | 分级 |
|---|---|---|---|---|
| R1 | 版本号 | `app/build.gradle.kts:18-19`：`versionCode = 1`、`versionName = "0.1.0"` | 改 `1.0.0`，定 versionCode 规则（建议 `major*10000 + minor*100 + patch`，即 `10000`），之后只增不减 | 阻塞 → 已修 |
| R2 | release 签名 | `build.gradle.kts:22-26` 的 release 块只有 `isMinifyEnabled = false`，没有 `signingConfigs`。CI 只出 debug 包（`.github/workflows/android.yml` 的 `assembleDebug`） | 加 `signingConfigs.release`，从环境变量或 CI Secrets 读 keystore（不入库），CI 加 `assembleRelease` 任务和产物 | 阻塞 → 已修 |
| R3 | **debug → release 签名断层** | 现有安装都是 debug 签名，release 签名不同，系统不允许覆盖安装 | 升级只能卸载重装，会丢数据。要在更新日志和 README 写明「先在 设置 → 通用 导出整库备份，装 1.0 后恢复」，并实测这条路径（见 R8） | 阻塞 → 路径已实测走通（7.25），CHANGELOG 待补说明 |
| R4 | R8 / minify | 关着。根目录 `build.gradle.kts` 用 AGP 8.7.3，模块里没有 `proguard-rules.pro` | 开 `isMinifyEnabled` + `isShrinkResources`，新建 `app/proguard-rules.pro`。至少 keep 三类：`ui/chat/CardFrame.kt:155` 的 `@JavascriptInterface` 方法（被混淆后卡页面的 JS 桥会整个失效）；kotlinx.serialization 的 `@Serializable` 类（插件已带规则，但 `chat/StateBundle.kt` 的私有段和各 Store 的 JSON 要回归一遍）；`androidx.javascriptengine` 的反射入口 | 阻塞 → 已修 |
| R5 | 崩溃兜底与日志导出 | 全仓没有 `setDefaultUncaughtExceptionHandler`；日志只走 `Log.w`（例如 `ChatEngine.kt:735,941,972`）；没有导出入口。诊断（`chat/Debugger.kt`）只分析单楼 | 加崩溃记录：异常写进 `filesDir/crash/`，下次启动用 `Notice` 显示一行，带「复制」「导出」。另加一个环形日志缓冲（只留 GoRP 自己的 tag、脱敏），在 设置 → 通用 导出 | 阻塞 → 已修 |
| R6 | 首次启动引导 | 对话页没配模型时有常驻提示（`ui/chat/ChatScreen.kt:391`，`Notice("模型未配置", "去设置")`）。卡库空时没有入口指引 | 卡库空态放两行动作：「导入角色卡」「配置模型」。不写教学文案，和 UI 约定一致 | 应修 → 已修 |
| R7 | Room 迁移 | `data/db/GoRPDatabase.kt:146`：`version = 2, exportSchema = false`；`:154` 只加了 `SWIPES`（1→2，`:157`）。没有 `fallbackToDestructiveMigration`，是好的 | 没有 schema 存档，也没有迁移测试：以后改实体，漏写 Migration 会直接崩，不会丢库，但打不开。要开 `exportSchema = true`、把 `app/schemas/` 入库、加 `MigrationTestHelper` 的 1→2 测试 | 阻塞 → 已修 |
| R8 | 文件结构升级 | 各 Store 存 JSON，28 处 `Json {}` 里 26 处带 `ignoreUnknownKeys`（另两处是 `Mvu.kt:342` 宽松解析、`StoryTools.kt:306` 只用来输出），老文件读得进来。已有迁移先例：`GoRPApp` 里 `StagePresets.migrate(setups)`、`CardSetups` 旧卡级 skills 迁进 `write.skills` | 文件格式没有版本号，要靠「字段只加不改名」的约定，不成文。在 `NOTES-components.md` 写成规则，并给 `StateBundle` 私有段加 `version` | 应修 → 已修 |
| R9 | 整库备份恢复 | `data/Backup.kt`。导出时 WAL 先 checkpoint（`:26`），API Key 清空（`:21,34`）；恢复时校验标记文件、防路径穿越（`:45`），保留本机的 `model.xml` / `image.xml`（`:22,58-61`） | 三个问题。① **非原子**：先删掉整个 `filesDir`（`:52`）再拷贝，中途失败数据全没。② **不查版本**：高版本备份恢复到低版本 App 时，Room 打不开（`:29` 写了 `version:1`，但恢复时不读，也不比对库的 `user_version`）。③ 导出时每个文件 `readBytes()` 整读进内存（`:31-32`），插图多、库大时会 OOM。要改成流式拷贝、恢复前比对版本、先拷到旁路目录再整体替换，失败就回滚 | 阻塞 → 已修 |
| R10 | 权限声明 | `AndroidManifest.xml`：`INTERNET`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS`（运行时申请：`ChatScreen.kt:287-290`）；`allowBackup="false"`；`KeepAlive` 前台服务 `dataSync` | 都有用处，没有多余权限。注意 targetSdk 35 下 `dataSync` 前台服务每天合计 6 小时上限，生成任务远到不了，但 `KeepAlive.kt:32` 起服务失败时要确认有降级（现在是 `stopSelf()`） | 应修（核对） |
| R11 | 明文 HTTP | `res/xml/network_security_config.xml` 全局 `cleartextTrafficPermitted="true"`，注释说明是给局域网 / 本机模型用的 | 设计如此。隐私说明里要写清楚：填 `http://` 地址时流量不加密 | 应修（写进隐私说明） |
| R12 | 第三方许可证 | 前端资源有 NOTICE：`assets/frame/NOTICE.txt`、`zod.LICENSE.txt`、`assets/template/NOTICE.txt`，涵盖 jQuery、zod、lodash、ejs。Gradle 依赖（AndroidX、Compose、OkHttp、Coil、kotlinx、Room，都是 Apache-2.0）没有清单，App 里也没有「开源许可」页；仓库没有 `LICENSE` | 加 `docs/licenses.md`，或用 `oss-licenses` 插件生成；设置 → 通用 加一行「开源许可」；仓库补 `LICENSE`。对外分发前必须有 | 阻塞（对外分发时） → 已修 |
| R13 | 隐私说明 / Key 存储 | **Key 已本地加密**：`data/llm/ModelSettings.kt:351-378` 用 AndroidKeyStore 的 AES/GCM 存密钥，`:210` 存密文，`:339` 读时解密。生图 Key 也走 `ModelSettings`（`data/image/ImageSettings.kt:64-72`）。备份不含 Key。联网搜索免 Key，只发 GET，不碰内网（`data/web/Web.kt:12`） | 缺一份隐私说明（`docs/privacy.md` + App 内入口）：数据全在本机；网络只发往用户填的模型和生图地址，以及搜索时的 DuckDuckGo / Bing；卡片页面 WebView 跑卡自带脚本；不收集统计 | 应修 → 已修 |
| R14 | 包体 | debug APK 21.3 MB（zip 后，run `42374574633`）。`material-icons-extended` 未裁剪是大头；assets 965 KB，zod 596 KB 最大 | 开 R8 + `shrinkResources` 后应明显下降。1.0 前在 CI 产物里记下 release 包体，写进更新日志 | 应修 |
| R15 | 更新日志 | 没有 `CHANGELOG.md` | 新建，1.0.0 一节按「对话 / 初始化 / 世界书与记录表 / 插件 / 界面 / 已知问题」整理，写明 R3 的升级方式 | 阻塞 → 已修 |
| R16 | 发布前回归 | 三次 e2e 都在模拟器上跑 debug 包；`70f39e2` 之后没再实测 | release 包（R8 开）跑第 1 组全流程：初始化 → 2 轮对话 → 分支 → 导出导入 → 整库备份恢复 → 升级覆盖安装（同签名） | 阻塞 → release 包已跑（7.25）：冷启动 / 卡片 / 对话 / MVU 脚本 / 工作台 / 世界书 / 备份 / 日志 / 对话导出全过；真实生成与同签名覆盖升级仍未跑 |

---

## 三、执行清单（按顺序）

### 第一批：发布阻塞

1. **版本号与 CHANGELOG**（R1、R15）
   - 改：`app/build.gradle.kts`（`versionCode = 10000`、`versionName = "1.0.0"`）；新建 `CHANGELOG.md`。
   - 验收：CI 产物 `aapt dump badging` 读出 `versionName='1.0.0'`；CHANGELOG 有 1.0.0 一节，写了升级说明。
2. **Room schema 护栏**（R7）
   - 改：`data/db/GoRPDatabase.kt`（`exportSchema = true`）；`app/build.gradle.kts`（`ksp { arg("room.schemaLocation", "$projectDir/schemas") }`，测试依赖 `room-testing`）；新增 `app/schemas/…/2.json`；新增 `app/src/androidTest/.../MigrationTest.kt`，或者用 JVM 侧 sqlite-jdbc 做等价测试。
   - 验收：1→2 迁移测试绿；schema 文件已入库；改实体不写迁移时 CI 失败。
3. **备份恢复安全**（R9）
   - 改：`data/Backup.kt`。
   - 改法：导出改流式 `copyTo`。备份标记写入 `dbVersion`，恢复前比对：备份的版本高于本机就拒绝，并提示升级 App。恢复先解到 `cacheDir/restore`，把现有 `filesDir` / 库挪到 `cacheDir/rollback`，再整体拷入；任一步失败就回滚。
   - 测试：新增 `BackupTest`，用合成数据做往返、版本过高被拒、中途失败回滚、路径穿越被拒。
   - 验收：测试绿；真机上 500 MB 量级（插图多）导出不 OOM。
4. **崩溃兜底与日志导出**（R5）
   - 改：`GoRPApp.kt`（`onCreate` 里装 `UncaughtExceptionHandler`，把堆栈、版本号、时间写进 `filesDir/crash/`，然后交回系统默认处理）；新增 `data/CrashLog.kt`（环形缓冲 + 脱敏：过滤 `apiKey`、`Authorization`、`sk-` 前缀）；`ui/settings/GeneralPanel.kt` 加「导出日志」；首页（卡库）有崩溃记录时显示 `Notice`。
   - 验收：注入一个测试崩溃后，重启出现提示，导出文件里有堆栈、没有任何 Key 片段。
5. **R8 + keep 规则**（R4、R14）
   - 改：`app/build.gradle.kts`（`isMinifyEnabled = true`、`isShrinkResources = true`、`proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")`）；新建 `app/proguard-rules.pro`，keep `@JavascriptInterface` 成员、`@Serializable` 伴生 `serializer()`、javascriptengine 入口。
   - 验收：release 包能打出来；卡页面按钮（JS 桥）、MVU 变量、导出导入、EJS 模板都可用；包体记入 CHANGELOG。
6. **release 签名与 CI**（R2）
   - 改：`app/build.gradle.kts`（`signingConfigs.release` 从 `System.getenv` 读，缺失时回退成不签名，本地开发不受影响）；`.github/workflows/android.yml`（新增 `assembleRelease` 任务，keystore 由 Secrets 解码到临时文件，产物上传，只对 tag 或手动触发运行）。
   - 验收：tag 触发的 run 产出已签名的 `app-release.apk`；`apksigner verify` 通过；仓库里没有 keystore 和密码。
7. **许可证**（R12）
   - 改：新增 `LICENSE`、`docs/licenses.md`（Gradle 依赖 + assets 里的四个 JS 库）；`GeneralPanel.kt` 加「开源许可」一行，打开整页列表，读 `assets/licenses.txt`。
   - 验收：依赖清单与 `build.gradle.kts` 一一对应；App 内可查看。
8. **升级断层与发布回归**（R3、R16）
   - 做：按 CHANGELOG 的升级说明走一遍「debug 包备份 → 卸载 → 装 release → 恢复」；再用 release 包跑第 1 组全流程，并做一次同签名的覆盖升级（1.0.0 → 1.0.1 测试版本号）。
   - 验收：恢复后卡、对话、记录表、纪要、插图、设置齐全（Key 需重填，符合设计）；`70f39e2` 的四项修复（召回、think 并层、别的卡专属、回修保留）在实测里成立；图片查看器全屏在真机上正常。

### 第二批：应该修

9. **B03 查书工具补到填表 / 总结 / 评审**
   - 改：`chat/ChatEngine.kt`。`review`（`:923`）、`fillTables`（`:1123`）、`summarize`（`:1206`）改走 `agent.run`，只挂只读的 `list_book` / `read_entries` / `search_book`；目录不进稳定前缀，免得破坏缓存。`chat/StoryTools.kt` 拆出一个只读子集。
   - 测试：`StagesTest` 补「三个阶段的工具表只有只读查书」。
   - 验收：三阶段能查书，提示词前缀不变，缓存命中不下降（用量面板对比）。
10. **G14 / G09 开场白连带** — **已做（`43617da`）**
    - 改：`ui/settings/CardSetupSheet.kt:207`，开关改调 `Workbench.switchProfile`：打开时 `syncOpenings`，关掉时按 `beforeFloors` 恢复、`except` 兜住改造期间新开的对话。`ChatEngine.syncOpenings` 换首楼时同步重算 MVU 初值快照。
    - 验收：11-09 23:30 模拟器实测（阿芙拉，2 个对话）关 / 开各一次，首楼 200 字 ↔ 189 字双向对得上，`setups` 里 `profile` 字段随开关增删；单测 `openingSwapRecomputesMvuSnapshot` 等三条覆盖快照重算。
11. **G05 插图序号**
    - 做：先用合成对话复现（多楼配图 → 删中间楼 / 分支 / 重画），定位到 `chat/Illustrator.kt` 或 `plugin/ImagePlugin.kt` 再修，并补测试。
    - 验收：复现脚本写进测试，修后通过；复现不了就在本文件把 G05 标「已不复现」，写明步骤。
12. **EJS 兼容与变量提示噪声** — **已做（`3ece44f`）**
    - 改：`template/runtime.js` 编译前把「`<% } %>` + 下一块 `<% catch/finally/else %>`」这类只隔空白的块并成一块（`joinClauses`），不再报 `Unexpected token 'catch'`；`ChatEngine.setVariables` 生成中改写进 `VariableQueue`，落楼后按顺序写，不再报「正在生成，稍后再写变量」。状态面板手改仍明确拒绝，免得提示「已保存」其实没写。
    - 验收：11-09 23:31 怪谈社（26 条世界书、115 个脚本块、MVU）跑两轮真实生成，logcat 里 `变量没存上` 0 次，监护脚本两次 `Commit success`，opening / user / assistant 三楼快照全部落盘；`VariableQueueTest`、`TemplateTest` 各补合成用例。
13. **首次启动空态**（R6）
    - 改：`ui/cards/CardLibraryScreen.kt`，空库时放两行动作。
    - 验收：新装后 3 次点击内能进入第一个对话的前置步骤，页面上没有说明性文字。
14. **隐私说明与权限核对**（R10、R11、R13）
    - 改：新增 `docs/privacy.md`；`GeneralPanel.kt` 加入口；`KeepAlive.kt` 起服务失败时在通知 / 日志里留痕。
    - 验收：说明覆盖 Key 存储、网络去向、明文 HTTP、卡脚本、无统计五点。
15. **文件格式版本约定**（R8）
    - 改：`NOTES-components.md` 写「JSON 字段只加不改名、解析一律 `ignoreUnknownKeys`」；`chat/StateBundle.kt` 的 `GorpState` 加 `version`。
    - 验收：新增字段的往返测试；旧格式（无 version）仍能导入。
16. **性能实测**（P06、C9、C11）
    - 做：造 3000 楼合成对话，量打开、滚动、单轮输入 token；冷启动用 `adb shell am start -W` 量。
    - 改：C9 在 `ui/cards/CardLibraryScreen.kt` 和图库给封面固定宽高比占位。
    - 验收：数字写进本文件；冷启动有骨架或书名页；封面不跳。

### 第三批：1.0 后

17. 视觉方向定稿后统一风格（U08）。
18. 三国参考卡（C30）。
19. NOTES 候选（1.5 节），以及弹幕折叠、卡脚本 toast 改页内、`[mvu_update]` 另起分组。
20. 骰子记录落库、ElecKoi 设定库的剩余几项。

---

## 四、当前版本打分

按风格画像的六个维度、从高到低加权（30 / 25 / 15 / 15 / 10 / 5）。

| 维度 | 权重 | 得分（10 分制） | 依据 |
|---|---|---|---|
| 写作 / 核心效果 | 30 | 7.5 | 五段流水线、评审默认开、表驱动候选、阶段 Skill 都在。初始化验收通过率约 95%。扣分在三处：B03 只做一半；`70f39e2` 的四项核心修复没复测；原书 EJS 仍有降级 |
| 功能完整与连带一致 | 25 | 8.0 | 计入需求 118 条，已实现 114 条；G01 / G02 / G26 收口，G09 / G14 也已收口（`43617da`，11-09 双向实测）。剩 G05 状态不明（复现不了）。分数未动：这一维扣的是「已做未复测」的存量 |
| 用户掌控与透明 | 15 | 8.5 | 对话级世界书可看可开关（行尾开关、正则标签）；构思原文、诊断、评审对照、用量都能查；工作台改动可撤销。缺工作台结果的版本回滚 |
| 原生成熟度与 UI 紧凑 | 15 | 6.0 | 两轮走查 A / B 全清，控件按语义选型，动效统一成 token。但没有崩溃兜底、没有 release 签名和混淆，冷启动约 3 秒，封面会跳，查看器没真机验证。离「可商业」还差发布工程这一层 |
| 生态兼容 | 10 | 8.5 | 变量卡、MVU、酒馆助手脚本层、正则、预设、ST jsonl 导出导入都通，前端资源全部本地化。生成中写变量已排队（`3ece44f`，11-09 实测两轮无提示）；个别卡脚本语法仍会降级 |
| 成本与性能 | 5 | 6.5 | 稳定前缀复用，实测缓存命中 36%～52%（依赖中转站）；显示侧分页。长对话提示词侧和包体都没量过 |

**加权总分：约 77 / 100。**

- 功能侧：约 82 分。
- 发布就绪度：约 55 分。第一批 8 项做完，能到 85 左右。

### 主要缺陷（按影响排序）

1. 没有 release 签名和 R8；现有用户从 debug 升级会因签名不同而丢数据（R2、R3、R4）。
2. 整库恢复非原子、不查版本，导出整文件读入内存。这是唯一的数据兜底，本身却可能丢数据（R9）。
3. 没有崩溃兜底和日志导出，出了问题用户没法反馈（R5）。
4. Room 没有 schema 存档和迁移测试，下次改表容易打不开库（R7）。
5. 「所有 agent 都能查世界书」只做到构思和正文（B03）。
6. G05 插图序号状态不明（代码和提交记录里都找不到修复或复现）。
7. `70f39e2` 的核心修复和查看器改动都没有真机复测。
8. 缺许可证清单、隐私说明、更新日志（R12、R13、R15）。

---

## 五、第一批落地记录（第 1、2、5、6、7 项）

> 版本号调整：这一版发 **0.2.0**（`versionCode = 200`），不发 1.0.0；规则不变。第三节第 1 项里的 1.0.0 / 10000 以此为准。

### 5.1 改了什么

| 项 | 文件 | 说明 |
|---|---|---|
| 1 版本号与 CHANGELOG | `app/build.gradle.kts`、`CHANGELOG.md` | `versionCode = 200`、`versionName = "0.2.0"`；CHANGELOG 第一节就是 0.1.x → 0.2.0 的升级步骤 |
| 2 Room schema 护栏 | `data/db/GoRPDatabase.kt`、新增 `data/db/DbMigrations.kt`、`app/build.gradle.kts`（`ksp { arg("room.schemaLocation", …) }`）、`app/schemas/`、新增 `app/src/test/.../data/db/DbMigrationTest.kt`、CI「Room schema committed」一步 | `exportSchema = true`；迁移集中到 `DbMigrations.ALL`。测试在 JVM 上用 sqlite-jdbc 代替 `MigrationTestHelper`，查四件事：当前版本有 schema 文件；每一步正好一个迁移；逐步迁移后的列、主键、索引、外键和导出的 schema 一致；1 版的数据迁移后还在。1 版早于 schema 导出，所以按 2 版去掉两列来还原。CI 编译后比对 `app/schemas`，和仓库里的不一致就失败 |
| 5 R8 与 keep 规则 | `app/build.gradle.kts`（`isMinifyEnabled`、`isShrinkResources`）、新增 `app/proguard-rules.pro` | keep 的内容：`@JavascriptInterface` 成员、kotlinx.serialization 的 Companion / `serializer()`、行号。测试专用的 `JdbcSqlDriver` 加 `-dontwarn` |
| 6 release 签名与 CI | `app/build.gradle.kts`、`.github/workflows/android.yml`（新增 `release` job） | 签名只从环境变量读，四个变量缺一个就不签名。CI 的 release job 在每次推送时都跑：有 Secrets 就解码 keystore 并签名、用 `apksigner verify` 校验；没有就跳过签名，照样产出未签名包。包体写进 run 的 Summary，`mapping.txt` 作为产物 `r8-mapping` 保留 30 天 |
| 7 许可证 | 新增 `docs/licenses.md`、`app/src/main/assets/licenses.txt` | App 内入口不在本批，`assets/licenses.txt` 就是给入口读的文本。仓库自身的 `LICENSE` 留给项目所有者决定 |

### 5.2 需要配置的 GitHub Secrets

在仓库 **Settings → Secrets and variables → Actions** 里添加下面四个。全部配好才会签名，少一个就出未签名包。

| Secret 名 | 内容 |
|---|---|
| `GORP_KEYSTORE_BASE64` | release keystore 文件的 base64（例：`base64 -w0 release.jks`） |
| `GORP_KEYSTORE_PASSWORD` | keystore 密码 |
| `GORP_KEY_ALIAS` | 签名用的 key alias |
| `GORP_KEY_PASSWORD` | 这个 key 的密码 |

本地打签名包用同名环境变量，只是第一个换成文件路径：`GORP_KEYSTORE_FILE`。keystore 一旦用于发布就不能换，丢了之后的版本都没法覆盖安装，要离线备份。

### 5.3 R8 包要在模拟器上回归的点

CI 只证明 release 包打得出来，下面这些要装 release 包实测。R8 出问题的典型表现是功能静默失效，不一定会崩。

1. **卡页面 JS 桥**：卡面按钮（开局类按钮）能发出消息；酒馆助手脚本能读写变量；`AcuDice` 能掷骰；卡脚本 toast 能弹出。
2. **MVU 变量**：开场楼层的初值快照正确；一轮对话后变量结算、变量面板显示正确；`[mvu_update]` 规则生效。
3. **JSON 持久化**（kotlinx.serialization）：卡设置、阶段 Skill、写作条目、画风模板、插件开关改完杀进程重开还在；工作台改造结果和撤销正常。
4. **对话导出导入**：导出 jsonl → 导入，记录表、纪要、伏笔、评审跟着回来（`StateBundle` 私有段）。
5. **整库备份恢复**：导出 → 恢复 → 重启后数据齐全，Key 需重填。
6. **EJS 模板与插件沙箱**：带 EJS 的世界书条目能渲染；内置插件（骰子、联网、剧本、插图）能开能用。
7. **网络**：OkHttp 流式输出正常，包括 OpenAI 兼容、Claude、Gemini 三类；生图（至少一个后端）正常。
8. **Room**：在 0.1.x debug 包上建的数据，经备份恢复进 release 包后能打开（库版本 2）。
9. **崩溃堆栈**：故意触发一次异常，用 `r8-mapping` 产物 `retrace` 能还原出源码行号。
10. **包体**：记下 run Summary 里的 release 包大小，写进 CHANGELOG。

---

## 六、补分记录与重估（2026-11-08 01:00–01:30）

按第四节的六个维度逐条补，先更正几处上一节与代码的偏差，再记实测。截图在
`docs/ui-verify/full/f*.png`（本地，不入库）。

### 6.1 先更正

- App 内「开源许可」入口此前已经存在（`GeneralPanel.LicensesPage`）；上一轮评估说缺入口，是误判。
- **C9 封面宽高比占位早已做**：`CardTile` 用 `aspectRatio(2f/3f)`，加载骨架也是同一比例。
- **P06「提示词读全量历史」与代码不符**：`ChatEngine.windowStart` 按 `setup.window`（默认 4 轮）
  取窗口，`Stages.fitBudget` 再按 48,000 字符兜底，更早的楼由纪要、记录表和世界书补。
  README 第一条「装配提示词时照样读全量历史」已改成与代码一致。
- **检定当时不是没有规则，只是和记录表不是一套**：`CheckRoller` 掷 d20，把 ≤30 的属性按 d20 体系、
  >30 的按百分制折算成加值，难度词映射成 DC 8/12/16/20；脚本层 `Dice.check` 却是 1d100 ≤ 属性目标值。
  2026-11-08 已统一成 d100（见 7.6），别再按这段旧描述改代码。
- CHANGELOG 的「已知问题」此前还列着 B03、G09/G14、EJS 降级三条已修项，已更正。

### 6.2 本轮补的

| 项 | 改动 |
| --- | --- |
| R13 隐私说明 | 新增 `docs/privacy.md` 与 `assets/privacy.txt`；`LicensesPage` 泛化成 `AssetPage`，通用页加「隐私」行，深浅色都一屏放完 |
| R6 首次启动 | `Blank` 支持第二个动作，卡库/工作台空态加「配置模型」（跳设置页模型分页），不写说明句 |
| R8 格式约定 | `GorpState` 加 `version`，`encode()` 显式写入（`encodeDefaults=false` 会吞掉带默认值的字段）；`NOTES-components.md` 定下「字段只加不改名、一律 ignoreUnknownKeys」，旧格式仍能导入 |
| R10 前台服务 | `KeepAlive` 起服务 / 起通知失败时写进崩溃日志，不再静默 `stopSelf()` |
| 新问题 4 | 插图顶行不再重复拼 `family.label`；实机显示 `NovelAI · nai-diffusion-4-5-full` |
| 新问题 7 | （当时）检定弹层属性下拉显示折算后的 d20 加值（`力量 52 +0`）；统一 d100 后属性直接写目标值，折算已移除 |
| C11 冷启动 | `GoRPApp.onCreate` 的 `workbench.resume()` 从主线程挪到 Default 协程；它会触发整套 lazy 对象图（读盘、开库），原来直接压在首帧上 |
| U08 风格冲突 | `NOTES-components.md` 定稿：以 `Theme.kt` 的纸墨配色为准，另一份记录只作历史参考 |

### 6.3 实测数字（本机 gorp35，1080×2400）

| 项 | 结果 |
| --- | --- |
| 单测 | 726 个用例，0 失败，2 跳过；`assembleDebug` / `assembleRelease` EXIT=0 |
| 3000 楼 | 合成 3000 楼 / 600 万字，`TurnCache` 转换 18ms（`ScaleTest` 的 system-out），线性未退化 |
| 冷启动 debug | 优化前 5303 / 6863 / 7765ms → 优化后 3733 / 3803 / 3569ms（约 -45%） |
| 冷启动 release | **867 / 856 / 839ms**（R8 包，三次） |
| 包体 | debug 22 MB → release **2.8 MB**（R8 + shrinkResources，约 -87%）；`mapping.txt` 已产出 |
| 提示词窗口 | `DEFAULT_WINDOW = 4` 轮、`PROMPT_CHARS = 48,000`、`MAX_SUMMARIES = 30`；显示侧 `TAIL = 60` / `PAGE = 40` |

### 6.4 签名断层与升级路径（真机走通）

用一把**仅本地验证、用完即删**的 keystore 给 release 包签名（v2+v3 校验通过），
`apksigner` 走 `build-tools/35.0.0/lib/apksigner.jar`（Git Bash 里没有可执行的 `apksigner`）：

1. 已装 debug 包时 `adb install -r` 签名 release 包 → `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，
   **签名断层这条事实已实测**，CHANGELOG 的升级说明是对的。
2. `pm clear` 后首屏出现「导入角色卡 / 配置模型」两个动作（R6 验收）。
3. 卸载 debug 包，装 release 包，首屏正常、无崩溃。
4. 从 root 备份的设备数据按 `Backup.write` 的格式构造合法 zip（marker + files/ + databases/gorp.db +
   shared_prefs/，Key 清空），走 **App 自己的「从备份恢复」** 导入 → 重启 →
   7 张卡、34 MB 数据完整回来，首屏显示怪谈社等卡，无崩溃。
5. R8 后 `assets/privacy.txt` 与 `assets/licenses.txt` 都能读出来，资源裁剪没吃掉文本。

临时 keystore、签名包、备份 zip 与设备上的中间文件均已删除；**正式发布用 keystore 仍待项目所有者
另建并离线备份，GitHub 的四个 Secrets 也还没配**。

### 6.5 重估（第六节之后的状态）

| 维度 | 权重 | 11-08 00:40 | 现在 | 变化依据 |
|---|---|---|---|---|
| 写作 / 核心效果 | 30 | 8.5 | 8.5 | 引擎没动；仍是 40/41、1 项硬失败、少数原书 EJS 语法降级 |
| 功能完整与连带 | 25 | 9.0 | 9.5 | 空态引导、隐私、格式版本、检定换算、插图文案；缺工作台按版本回滚 |
| 用户掌控与透明 | 15 | 9.0 | 9.0 | 隐私说明与日志留痕补齐，版本回滚仍缺 |
| 原生成熟度与 UI | 15 | 7.5 | 9.0 | R8 包实测、签名断层、备份恢复、冷启、许可与隐私入口；仍缺 Secrets 与完整 release 回归 |
| 生态兼容 | 10 | 9.0 | 9.0 | 未动 |
| 成本与性能 | 5 | 6.0 | 8.5 | 3000 楼 18ms、release 冷启 0.85s、包体 2.8M、窗口与预算核实；初始化 14 分钟未优化 |

**加权总分约 90 / 100**（功能侧约 94），**发布就绪度约 88**（第一批目标 85 已越过）。

### 6.6 到 100 还差的，按性质分

**外部条件（不是写代码能补的）**

1. 四个 GitHub Secrets 与一次 push；push 后 CI 才会在合并态上跑（`origin` 上还没有这批提交）。
2. 正式发布 keystore 由项目所有者生成、离线备份；本地验证用的已删。
3. §5.3 十项里依赖真实模型 / 生图账号的：流式生成（三类协议）、生图、卡面 JS 桥与酒馆助手脚本、
   MVU 结算、`[mvu_update]`。已在模拟器上验过的是首屏、空态、设置与合规页、整库备份恢复、
   R8 后 assets、冷启动、签名断层。
4. 真机 3000 楼滚动与内存曲线（本轮只做了 JVM 侧的 3000 楼纯逻辑转换）。

**功能缺口**（5、7 已在第七节补掉，这里保留当时的判断）

5. ~~工作台改造结果只能撤销最近一次，不能按版本回滚。~~ → 第七节：任意版本可退，首楼与开场白一起恢复。
6. 初始化验收 40/41 的那 1 项硬失败是卡自身内容冲突；少数原书 EJS 语法仍降级。
7. ~~0 个 instrumentation / UI 自动化测试：离线 Gradle 缓存里没有 `ui-test-junit4` 与 jacoco，
   本轮没能补上；界面回归仍靠人工截图。~~ → 第七节：联网后依赖可下载，已有 3 个设备用例与 CI 护栏；
   仍缺覆盖率报告与静态检查。

**设计取舍（不建议为分数改）**

8. 初始化约 14 分钟 / 117 万输入 token，来自「不砍上下文」；砍了会掉文笔。

---

## 七、代码侧收口与最终重估（2026-11-08 01:40–02:10）

要求是把 6.6 里**纯代码能补**的缺口全部清零再 push。这一轮只动了工作台回滚和 UI 自动化两处，
外加把验证链补齐；剩下的都是外部账号、正式 keystore 或产品取舍，改代码解决不了，所以不报 100。

### 7.1 工作台改造按版本回滚（补掉 6.6 第 5 项）

数据其实早就在：`CardProfiles.Profile.customs` 每条都存着改造前的世界书、五段要求、开场白和
`beforeFloors`，缺的只是没有入口。新增：

| 位置 | 改动 |
| --- | --- |
| `data/card/CardProfiles.kt` | `Profile.undoTo(index)` 逐条 `undoLast()` 退到第 index 次改造之前。逐条退而不是直接取那条快照，是为了让旧记录里没存全的 `beforeUpdate` / `beforeSummary` / `beforeReview` 仍按原兼容口径保持现值 |
| `chat/Workbench.kt` | `undoCustom(cardId, index = Int.MAX_VALUE)`；新增 `floorsBefore(customs, at)`，只收被撤销的这些改造动过的首楼，从新往旧覆盖、同一个对话以最早那版原文为准。仍保留的早期改造动过的首楼不动 |
| `ui/settings/WorkbenchSheet.kt` | 历史不再只显示最近 3 条；每行带回滚入口，行首标 `vN`；退到更早版本先确认会丢掉之后几次改造。最新一条仍直接撤销 |

`ChatEngine.syncOpenings(restore = …)` 只改 map 里出现的对话，所以多版本合并不会误伤别的对话。
数据格式没动，旧档案照常读。

### 7.2 UI 自动化从 0 到 1（补掉 6.6 第 7 项）

第六节说「离线缓存缺依赖，补不上」——那是 `--offline` 造成的，网络通了之后依赖可以下载。
用 **UiAutomator 黑盒**而不是 Compose test rule：不依赖 Compose 的 idle 判定（持续动画不会卡住），
也不用给 debug 包塞 `ui-test-manifest`，对 debug / release 签名都不敏感。

| 文件 | 用例 |
| --- | --- |
| `app/src/androidTest/.../UiSmokeTest.kt` | `homeTabsAreVisible`：底栏四个标签；`generalSettingsFitOneScreenAndPrivacyOpens`：抽屉 → 通用 → 五项数据行的 `visibleBounds` 全在屏高内（把「非内容页一屏放完」变成自动断言）→ 隐私页正文可读 |
| `app/src/androidTest/.../ProfileRollbackTest.kt` | 真实文件系统上写盘再读，验证 `undoTo` 之后的档案仍是合法 JSON |
| `app/build.gradle.kts` | `testInstrumentationRunner` + 四个 `androidTestImplementation` 依赖 |
| `.github/workflows/android.yml` | build job 加 `assembleDebugAndroidTest`（每次推送编译测试代码，腐化就红）；新增 `ui-test` job，`workflow_dispatch` 时起 API 35 模拟器跑 `connectedDebugAndroidTest`，不拖慢每次推送 |

### 7.3 验证（本机 gorp35，联网）

| 项 | 结果 |
| --- | --- |
| JVM 单测 | **728** 个用例，0 失败，2 跳过（比第六节 +2：`undoToRestoresChosenVersion`、`floorsBeforeOnlyCoversRolledBackRange`） |
| 设备测试 | `connectedDebugAndroidTest`：**3 个用例，0 失败**，13.3s → 补了落盘用例后重跑仍全绿 |
| 全套构建 | `testDebugUnitTest assembleDebug assembleDebugAndroidTest assembleRelease` **BUILD SUCCESSFUL**（4m09s） |
| lint | 这次**没有跳过** `lintVitalRelease` / `lintVitalAnalyzeRelease`。第六节写的「本机只能 `-x lint` 跳过」是离线缓存缺 `lint-gradle:31.7.3` 导致的，联网后已不成立 |
| Room schema | `git status --porcelain -- app/schemas` 为空，CI 那步会绿 |
| CI 配置 | YAML 解析通过，三个 job：`build` / `release` / `ui-test` |

### 7.4 重估（第七节之后）

| 维度 | 权重 | 6.5 之后 | 现在 | 变化依据 |
|---|---|---|---|---|
| 写作 / 核心效果 | 30 | 8.5 | 8.5 | 引擎未动；仍是 40/41、少数原书 EJS 降级 |
| 功能完整与连带 | 25 | 9.5 | 9.8 | 改造可退到任意版本，五段要求 / 世界书 / 开场白 / 首楼一起恢复 |
| 用户掌控与透明 | 15 | 9.0 | 9.5 | 历史不再截断、回滚前确认、真实文件系统往返验证 |
| 原生成熟度与 UI | 15 | 9.0 | 9.5 | 设备 UI 自动化 + CI 编译护栏 + lintVitalRelease 也过；仍缺覆盖率与静态检查 |
| 生态兼容 | 10 | 9.0 | 9.0 | 未动 |
| 成本与性能 | 5 | 8.5 | 8.5 | 未动 |

**加权总分约 92 / 100，发布就绪约 91。**

### 7.5 「满分」的边界

我能控制的这一层已经清零：6.6 的功能缺口 5、7 已补，发布工程链路（构建、lint、schema、单测、
设备测试、签名断层、备份恢复、R8、冷启动、隐私与许可）都有验证。剩下的分数**不是写代码能拿的**：

1. 四个 GitHub Secrets、正式 release keystore 由项目所有者生成并离线备份； Secrets 没配时 CI 出的是未签名包。
2. §5.3 里依赖真实模型 / 生图账号的回归（三类协议流式生成、生图、卡面 JS 桥与酒馆助手脚本、MVU 结算、`[mvu_update]`）。
3. 真机 3000 楼滚动与内存曲线（目前只有 JVM 侧 3000 楼 `TurnCache` 18ms）。
4. 覆盖率报告与静态检查（jacoco / lint 全量规则 / detekt）尚未接。
5. 初始化 14 分钟 / 117 万 token 与初始化验收那 1 项卡内容冲突：前者是「不砍上下文」的取舍，后者是卡自身矛盾，都不建议为分数改。

把 92 报成 100 需要假装上面五条不存在，所以不报。

### 7.6 一致性收口（2026-11-08 只读走查后修的）

同一段文本原来有四条清洗链、检定有两套数值口径；按「会改变行为的先修」处理，没有新增功能：

| 项 | 改动 |
| --- | --- |
| 渲染链 | `CardRegex.shown()` 成为显示侧唯一顺序（卡正则 → 去协议块 → 统一标签）；楼层、兜底、工作台两个预览工具、初始化验收、开场白大预览、搜索索引全改走它。工作台原先「先 strip 再 apply」会让脚本看不到变量块、验收假通过 |
| 预览 / 搜索 | 大预览不再只取 `<content>` 块；`FloorSearch.visible()` 不再把协议块、隐藏块收进索引（脚本注入的可见文字仍不索引，已注明） |
| 插图 | `ImageBlocks.scan()` 让 `parse` / `split` 共用一份块清单，没写场景的块不占序号；补了多块夹空块的单测 |
| 检定 | 默认表格属性是百分制成功概率，内置 `CheckRoller` 统一成 1d100；旧 `d20=…` 结果文本仍能识别。**当时难度仍是 `modifierOf` 的 -20/-40 修正，7.8 已改成门槛制**，别按这一格改代码 |
| 文档 | CHANGELOG / NOTES / P06 三处「上下文不裁剪」改成与代码一致；NOTES 里写着「硬约束」那句最容易让下一位误改窗口 |
| 冗余 | 15 个死 import、数字格式化、动效裸毫秒、重复 `bearer` 扩展一并清理 |

评分维持 **92 / 100、发布就绪 91**：这些是内部一致性修正，7.5 列的外部门槛一条没变。

### 7.7 验证、口径取舍与刻意保留

**验证**（本机 gorp35 + 联网 Gradle）

- `testDebugUnitTest`：**730 个用例 / 0 失败 / 2 跳过**。新增两条回归：`ImageBlocksTest.invalidBlocksDoNotShiftImageIndexes`
  （两个出图块中间夹一个没写场景的块，序号仍为 0/1，且该块原文不凭空消失）、
  `CardRegexTest.shownRunsDisplayScriptsBeforeStrippingProtocols`（先 apply 才能看见脚本注入的面板，
  兜底路径只删协议块，搜索索引同源）。
- `connectedDebugAndroidTest`：3 个设备用例全绿（`homeTabsAreVisible`、
  `generalSettingsFitOneScreenAndPrivacyOpens`、`rollbackSurvivesDiskRoundTrip`）。
- `testDebugUnitTest assembleDebug assembleDebugAndroidTest assembleRelease`：**BUILD SUCCESSFUL 3m31s**，
  这次 `lintVitalRelease` / `minifyReleaseWithR8` 都实跑，没有 `-x` 跳过；`app/schemas` 无变动。

**d100 的口径取舍**（用户确认：默认表格属性顶格就是 100）

> 这一小节的难度语义**已被 7.8 取代**：当时 `困难/极难` 是 `-20/-40` 的掷点修正，
> 现在改成 `目标÷2 / 目标÷5` 的门槛。属性当目标值、四档成败、`PATTERN` 兼容旧文本这几条没变。

- 属性数值直接当目标值，不再折算任何加值；查不到属性取 `DEFAULT_TARGET = 50`。
- 内置结果只写四档（大成功 / 成功 / 失败 / 大失败），1–5 / 96–100 的大成功大失败与脚本层共用。
- `PATTERN` 只认「→ 档位」结尾，历史楼里旧的 `d20=… / DC … → 成功` 仍能识别，不会被当成正文。

**刻意保留，别当冗余再删**

- `undoLast()`：`undoTo()` 逐条退回时复用它，旧记录缺字段才不会丢；5 处测试仍覆盖。
- `ServiceList.tokens`（上下文窗口只有整千，写 `128k` 不写 `128.0k`）、
  `PromptInspector.Int.short`（中文「万」）、`Spent.time()` 与 `RoundStats.seconds()`
  （格子里的 `3m3s` vs 详情里的 `3.2 秒`）：共用 `Format.number()` 之后，剩下这几处是**展示差异**，
  已在 `Format.kt` 注释里写明，不要合第二次。
- CI 三个 job 的 setup 步骤重复：Actions 不支持跨 job 共享步骤，平台限制。
- 全仓库粗筛出 195 条「未引用 import」，其中绝大多数是 `by remember` 隐式使用的 `getValue/setValue`
  以及页面拆分后留下的历史 import，文本扫描无法判定；本轮只清了 grep 逐字确认零引用的 15 条动画 import，
  不为凑数扩大改动面。

### 7.8 难度门槛制与二轮 bug 走查（2026-11-08 03:20 之后）

用户要求「AI 根据这个动作选择难度」，并给出 COC 三档：**侦查 75 → 普通 ≤75、困难 ≤37、极难 ≤15**。
7.7 里「难度是 -20/-40 掷点修正」的语义因此作废；下面以本节为准。

**改动**

| 处 | 现在的行为 |
| --- | --- |
| `DiceCommands.Difficulty` | `REGULAR/HARD/EXTREME` 三档，`threshold(target) = floorDiv(target, 1/2/5)`；取代 `modifierOf`，全仓库不再有第二套难度规则 |
| `Checks.DIFFICULTY_RULE` | 写进建议表 `note()` 与填表提示 `rules()`：按动作阻力逐条挑难度，附 75/37/15 例子；`WRITE_NOTE` 告诉正文怎么写「困难成功 / 极难成功」 |
| `CheckRoller` | `Result` 带 `difficulty / threshold / grading`；`tierOf` 按门槛判成败，评级按原始目标算。结果文本如 `（检定：侦查 d100=28 / 困难 ≤37 · 困难成功 → 成功）`，结尾仍是四档以便 `PATTERN` 与历史楼兼容 |
| `Dice.check` / `DiceService` | 新增 `requiredTarget`：成败按门槛、评级仍按 `target`；建议表命令把 `难度=困难` 翻成门槛传给引擎，`Check.required` 记下这次要求 |
| `CheckPanel` | 三档下拉直接显示 `困难 ≤37`，不再让玩家猜难度对应多少 |

**二轮 bug 走查：6 条候选，修 5 留 1**

| 候选 | 处置 |
| --- | --- |
| `Result.text` 把含全角括号的角色名原样拼进去，`PATTERN` 匹配失败 → `Checks.writeNote` 丢掉「既定事实」 | `safe()` 清理括号与换行，补回归用例 |
| 配图侧 `parse` 吃楼层原文、显示侧 `split` 吃清洗后文本；`<think>` 里的块会被画出来却没占位 | `ImagePlugin.draw` 改吃 `CardRegex.shown()`；新增 `CardRegex.displaySegments()` 跨多个 Text 段累计图片序号（HTML 面板分隔时不再每段从 0 开始） |
| 大预览 `renderSource` 没把宏应用到卡正则的 `replace`，面板里显示字面 `{{user}}` | 用现有的 `render` lambda 展开脚本替换文本，补用例 |
| `rollCommand` 主角行叫「主角」、主角本名是「小明」时查不到属性，静默按 50 掷 | **当时「`heroNames()` 逐个试别名」的处置已被 7.9 取代**：主角表整表常驻、行名固定，别名解析收口到 `DiceBook.resolve`。「查不到**不掷**」这一条仍成立 |
| `Format.number(999999)` 写成 `1000k`，与 `1000000 → 1M` 断档 | 四舍五入到 1000 时直接归 M 档，新增 `FormatTest` |
| 大预览从 `Tags.content` 改成 `Tags.display` 后，`<content>` 块外文字和 `<status>` 会显示 | **刻意不改**：真实楼层走 `display`，大预览要的就是「和楼层一致」；小卡片预览仍用 `content` 只取正文，两者用途不同 |

**验证**：`testDebugUnitTest` **738 用例 / 0 失败 / 2 跳过**（新增难度门槛、评级、提示词规则、图片跨段序号、隐藏块同源、宏展开、数字断点等 8 条）；
模拟器 `connectedDebugAndroidTest` 3 个用例全绿；`testDebugUnitTest assembleDebug assembleDebugAndroidTest assembleRelease`
**BUILD SUCCESSFUL 3m30s**（`lintVitalRelease`、R8 实跑）；`app/schemas` 无变动。

评分维持 **92 / 100、发布就绪 91**：这一轮是规则正确性修复，7.5 列的外部门槛（四个 Secrets、正式 keystore、
真实模型/生图回归、真机 3000 楼内存曲线、覆盖率与静态检查）一条没变。

### 7.9 主角常驻口径收口与三轮 bug 走查（2026-11-08 10:39 之后）

用户指出「主角不是常驻激活的吗？」——默认模板的主角信息表 `splitByRow=false` / `entryType=constant`，
`TableLights.entries()` 对不拆行的表整表给蓝灯，主角那行每轮都在提示词里，姓名列固定写「主角」。
所以问题从来不是「数据不在上下文」，而是提示词和程序都拿主角本名去对这张常驻表；
7.8 把「逐个试主角别名」塞进判定层是方向错了。本节以常驻表为准，一并修掉三轮走查里其它真 bug。

**改动**

| 处 | 现在的行为 |
| --- | --- |
| `DiceTables.SheetBook.heroNames` | 读主角表时记下行名；`DiceBook.resolve()` 把主角本名与 `HERO_ALIASES` 认回那一行，表里精确命中（包括真叫「我」的 NPC）优先 |
| `DiceBook` | `attributes / value / sheetValue / source` 统一过 `resolve`；`forHero()` 每次现取主角名。判定层、主动检定面板、脚本层共用一份解析 |
| `CheckRoller` | 删掉 `heroNames()` 逐个试；`isHero` 改用 `DiceBook.isHeroAlias`；别名表只有 `DiceBook.HERO_ALIASES` 一份 |
| `CheckPanel` | 用 `book.forHero(hero)`，选本名也能列出常驻主角表的属性；roster 按 `resolve` 去重，不再出现本名与「主角」两个指向同一行的选项 |
| `Checks` | `COMMAND_FORMAT` 只写「检定 + 三档难度」；新增 `ROLE_RULE` 让模型照表里姓名列写；`needsCheck` 只给本地能掷的 `DiceCommand.Check` 加骰子标记；`prepare` 清掉老卡 note 里的旧规则段。**「照姓名列写」已被 7.10 取代**（角色名改为可选），其余仍成立 |
| `DiceCommands` | 剥掉老卡的 `奖惩=…` 尾巴；难度词尾标点不进难度名；`对抗` 保留给骰子面板 |
| `default.json` | 建议表 note 不再自带第二套检定规则（旧格式含奖惩 / 对抗 /「角色写具体姓名」），改为引用整理后放在开头的【候选行动规则】 |
| `DicePlugin` / `GoRPApp` / `ChatEngine` | 构造属性书时传入设置里的主角名，骰子插件的建议表按钮同样认得主角本名 |

**三轮走查修的真 bug**

| 问题 | 处置 |
| --- | --- |
| 主动检定面板用主角本名查常驻主角表，属性列表空、目标值退化成默认 50 | `book.forHero(hero)` + `resolve`，面板与本名共用一行数据 |
| 建议表提示词教模型写 `奖惩=奖励1`，解析器把「奖惩=…」当成属性名 → 点了不掷骰，还弹「属性表里没有这项」 | 提示词去掉；`DiceCommands.check` 剥掉老尾巴，按三档门槛正常掷 |
| 建议表提示词教模型写 `对抗`，内置本地掷不出来 → 按钮点了没结果、提示同样误报 | 提示词去掉；`Checks.needsCheck` 只标记本地能掷的命令，对抗留在骰子面板（填表验收仍按「不是 无/必成/必败」统计） |
| 默认表 note 里的旧检定说明与 `Checks.prepare` 前置的新规则并存，模型一轮看到两套 | 默认表改成引用；`prepare` 用 `LEGACY_RULES` 清掉旧卡那段，保留卡自己的口吻 |
| 主角别名逐个试可能盖过 NPC 同名行，并把命名问题藏在判定层 | 收口到 `DiceBook.resolve`，精确命中优先，补 NPC 叫「我」的回归用例 |

**验证**：`testDebugUnitTest` **742 用例 / 0 失败 / 2 跳过**（新增主角常驻解析、老命令剥奖惩、骰子标记收敛、旧规则清理 4 条）；
模拟器 `connectedDebugAndroidTest` 3 个用例全绿；`testDebugUnitTest assembleDebug assembleDebugAndroidTest assembleRelease`
**BUILD SUCCESSFUL 2m48s**（`lintVitalRelease`、R8 实跑）；`app/schemas` 无变动。

评分维持 **92 / 100、发布就绪 91**：仍是内部正确性修复，7.5 的外部门槛一条没变。
**AI 是否真的按动作挑对难度仍需真实模型跑一轮建议表**（依赖模型账号的回归，未跑）。这些提交同样**未 push**。

### 7.10 检定命令角色名改为可选（2026-11-08 15:40 之后）

用户指出 RP 里绝大多数只判主角，偶尔才拿文中出现的人的属性做比拼，而且那些人的属性本来就在同一份表里。
7.9 之前的格式 `检定 <角色> <属性>` 强制多写一格角色名，于是才引出「写主角还是写主角本名」的解析问题
（7.9 把解析收口到 `DiceBook.resolve` 是对的，但格式本身的这一格是多余的）。本轮把格式改成
`检定 [角色] <属性> [难度=…]`：不写角色就是主角，程序直接落到常驻主角表那一行。

**改动**

| 处 | 现在的行为 |
| --- | --- |
| `DiceCommands.check` | 只给一段时那一段就是属性名、角色名为空；两段以上仍按「角色名（可含空格）+ 属性」从后往前切；难度词单独占一段（`检定 力量 困难`）也认 |
| `DiceBook` | `resolve("")` 落到 `SheetBook.heroNames` 的主角行；`value / attributes / source` 空名仍按「不分角色」读 MVU 兜底；`missing` 报「主角」而不是「角色」组 |
| `Checks` | `COMMAND_FORMAT` 与 `ROLE_RULE` 改成「只判主角不写角色名，判文中出现的人才带姓名」 |
| `default.json` / `Workbench` | 建议表 note 与建表说明同步；老卡带角色名、主角本名或别名的命令照旧能掷 |
| `CheckRoller` / `DiceService` | 空角色名走主角行取目标值，结果文本仍不写名字；NPC 命令不受影响 |

**没有变的**：数值仍由程序从 `latestTables` 结构化读取，模型只给「属性 + 难度」。
常驻注入给模型的是文本，用来写剧情和挑难度；让它把数值或算好的门槛写进命令，等于把判定权交出去——
同一轮上下文里还混着旧楼数值和剧情描述，模型报数没有校验，玩家也无从察觉。
NPC 表是绿灯 / 索引注入，模型只在文中提到时看得到那一行；程序侧读的是同一份表的全量数据、不依赖触发，
所以比模型那侧更全，不需要额外加载机制。

**验证**：`testDebugUnitTest` **745 用例 / 0 失败 / 2 跳过**（新增「不写角色名解析」「脚本层空名取主角行」
「本地掷骰空名取主角行 + MVU 兜底」3 条）；模拟器 `connectedDebugAndroidTest` 3 个用例全绿；
`assembleDebug assembleDebugAndroidTest assembleRelease` **BUILD SUCCESSFUL 2m35s**（`lintVitalRelease`、R8 实跑）；
`app/schemas` 无变动。评分维持 **92 / 100、发布就绪 91**，7.5 的外部门槛一条没变。
这些提交同样**未 push**。

### 7.11 候选行动可以有一条来自外界（2026-11-08 16:50 之后）

用户提出：四条候选里可以有一种不从主角动机出发的推进，而是外界造成的（突如其来、意外之喜），这种也不需要判定。
这类选项不是玩家主动要做的动作，没有可判定的能力对抗，所以不检定。

**改动**

| 处 | 现在的行为 |
| --- | --- |
| `Checks.OUTSIDE_RULE` | 新增一条：可以有一条不是主角主动去做、而是外界撞上来的（有人敲门、意外的来信、旁人捎来的传话、突如其来的变故或好事），写成「突然发生什么」，玩家点它就是让它发生；这条不检定，骰子命令写「无」 |
| `Checks.note` / `Checks.rules` | 同一条常量同时进建议表 note 和填表提示（老卡没有当前规则时走整段兜底），不各写一套 |
| `default.json` | 建议表 `action_type` 的 CHECK 加上「外界」；SQL 示例改成三条不带角色名的检定 + 一条外界事件（命令「无」）；note 里「下一步可选的行动」改成「下一步可以怎么走」 |
| `Workbench` | 建表说明的展示文本改成「每行一条下一步的可能：自己做，或者外面突然发生的事」 |
| 判定链路 | 不用改：外界那行命令是「无」，`Checks.needsCheck` 只认 `DiceCommand.Check`，本来就不带骰子标记、不进掷骰；`problem` 也只数要检定的行，所以三条检定 + 一条外界仍是满 4 条 |

**为什么不做成新命令**：外界事件没有可判定的对象，写成 `检定` 反而得给它编一个属性；
写「无」既不用掷骰，也复用「稳稳能做到」那条既有路径——按钮渲染、点击送字、掷骰流水都不用动。

**兼容**：`action_type` 的枚举只写在各自卡片的建表语句里，老卡仍是旧的六个值。
规则本身没有要求模型非写「外界」不可，所以老卡照旧能填；新建的卡多出这一个值可用。

**验证**：`testDebugUnitTest` **746 用例 / 0 失败 / 2 跳过**（新增「外界事件是一条选项但不检定」1 条）；
模拟器 `connectedDebugAndroidTest` 3 个用例全绿；`assembleDebug assembleDebugAndroidTest assembleRelease`
BUILD SUCCESSFUL（`lintVitalRelease`、R8 实跑）；`app/schemas` 无变动。
评分维持 **92 / 100、发布就绪 91**，外部门槛未变。这些提交同样**未 push**。

### 7.12 四轮走查：MVU 卡的主角别名、难度重复、API 越界与两处界面刷新（2026-11-08 18:05 之后）

继续修上一轮留下的实际问题，并第一次把 `lintDebug`（不是只在 release 跑 `lintVitalRelease`）拉通。

| 处 | 症状 | 现在的行为 |
| --- | --- | --- |
| `DiceBook` | 没有记录表的 MVU 卡上，`检定 主角 力量` 或写玩家本名都查不到属性，反而 `检定 力量` 能查到——MVU 里没有名为「主角」的分支就返回空表 | 新增 `mvuName()`：不写角色名走不分角色的视图；主角别名在 MVU 里没有同名分支时同样退回去，跟不写名字走同一条路。NPC 名字不做这个回退，查不到就是查不到 |
| `DiceBook.missing` | 查不到属性时提示「记录表里没有「主角」的「游泳」」，玩家看不到自己的名字 | `displayName()`：别名换成设置里的主角名，没设才叫「主角」 |
| `DiceCommands.check` | 难度写了两遍（模型顺手补一个、老卡残留）时，`DIFFICULTY` 只删第一处，剩下那截「难度=极难」被当成属性名 → 点了查不到属性 | 所有 `难度=` 片段全部剥掉，第一个算数 |
| `PluginPanel` | 导入外部插件在 Android 12L 及以下必崩：`InputStream.readNBytes` 是 **API 33** 才有的，minSdk 是 26 | 自己按 8KB 分块读到上限；流打不开时抛一句「打不开这个文件」，不再 `!!` 空指针 |
| `CardLibraryScreen` | 组合里直接读 `settings.userName.value`（`StateFlow`），改了名字不会重组 | 改成 `collectAsStateWithLifecycle()`（两处） |
| `CardFiles` / `StoryScripts` | 3 处 `removePrefix("﻿")` 里的 BOM 字面量被 lint 判为 `ByteOrderMark` | 改成 `\uFEFF` 转义，行为不变 |

**lint 现状**：`lintDebug` 从 **8 errors / 10 warnings** 变成 **0 errors / 10 warnings**。
剩下 3 个 `ProduceStateDoesNotAssignValue` 是 Compose lint 的误报（三处 producer lambda 里都确实赋了 `value`，
界面上卡名和产出照常显示），已在源码里逐个加了带说明的 `@Suppress`，别的 lint 问题不再被它们淹没。
其余 10 条警告是既有的修改建议（Modifier 参数顺序、`allowBackup` 弃用、未用资源等），不影响运行。

**验证**：`testDebugUnitTest` **749 用例 / 0 失败 / 2 跳过**（新增「MVU 卡上的主角别名」「报错写主角名」
「难度重复不吞属性名」3 条）；`lintDebug` 0 error；模拟器 `connectedDebugAndroidTest` 3 个用例全绿；
`assembleDebug assembleDebugAndroidTest assembleRelease` BUILD SUCCESSFUL 2m19s（`lintVitalRelease`、R8 实跑）；
`app/schemas` 无变动。中途把 R8 和设备测试塞进同一条 Gradle 命令时守护进程又被系统内存不足杀掉
（`hs_err_pid*.log`），拆开重跑全绿，不是代码问题。
评分维持 **92 / 100、发布就绪 91**。这些提交同样**未 push**。

### 7.13 模拟器走查：卡片底部被裁、手填属性没写门槛、预设「不用」被判成未选（2026-11-08 19:30 之后）

这一轮不是读代码，是在模拟器上从「全新安装 → 导入卡 → 进对话 → 手动检定 → 工作台 → 设置」按真实用户
路径点了一遍，逐屏截图看。下面 6 条都是点出来的，不是推出来的。

| 处 | 症状 | 现在的行为 |
| --- | --- | --- |
| `CardFrames` + `frame/helper.js` | 带面板的卡（示例卡 `avra` 的 `.avra-panel` 有 `margin:18px 0`）在正文里**底部被直角切掉**：圆角和下边框都不见了，字贴着切口 | body 加 `display:flow-root` 建 BFC，子块外边距不再穿透 body；`measure()` 再按每个正常流子块的下边缘 + 下外边距兜一次高度（老 WebView 不支持 flow-root 时也够）。面板四角、金边、下留白都回来了 |
| `CheckPanel` | 手填一个表里没有的属性（或整张表都没建）时，难度那一格只写「普通」，掷出来却是 `普通 ≤50 → 失败`——**门槛凭空出现** | 门槛一律按 `targetOf(target)` 算，查不到就是 50，下拉直接写「普通 ≤50」，下面补一行「表里没有这项，按 50 算」。写出来的数和掷的数同源 |
| `WorkbenchSheet` | 聊天预设选「不用」后，红字「未选聊天预设」还在——选项说不用，下面说没选 | `none` 只认「跟设置且没有全局预设」；选「不用」是明确的选择。提示也改成灰字「还没有聊天预设，正文按内置提示词写」，不再当错误 |
| `CardLibraryViewModel.delete` | 删卡只删卡文件和卡设置，`CardProfiles` 里按卡 id 存的记录表状态 / 自定义表 / 回滚快照全留着；重新导入同一张卡会把旧状态带回来 | 删卡一起 `profiles.delete(id)` |
| `CardLibraryViewModel.import` | 重复导入一张已有的卡，提示仍是「已导入：X（已存在）」——看着像覆盖了 | 分成两句：「已导入：…」和「库里已有，没有覆盖：…」 |
| `DeepSeek 等网络异常` | 断网时红框里是原文 `Unable to resolve host api.deepseek.com`，中文界面里冒出英文 | 新增 `Failures`：`UnknownHost` / 超时 / 连接中断 / SSL 翻成中文，并带上「生成失败：」这类前缀；服务方自己的错误（`HTTP 401：…`、`模型没有返回正文（…）`）原样露出，不改写。4 处 `catch` 都走它，原始异常照旧写 logcat |
| `SettingsScreen` 总列表 | 一个模型都没配时，模型那行显示 `deepseek-chat`（空配置回落到厂商默认模型名），可对话页横幅写着「模型未配置」 | 没有模型时显示「未配置」 |
| `StatePanel` | 单独打开「变量与表格」只显示「无数据」，看不出是什么没有 | 改成「还没有记录表」 |

**没改但值得知道的**：
- 手动检定在**整张表都没有**时仍允许掷（手填属性按 50）。这是面板本来的用法（表里没有的属性也得能掷），
  现在门槛明写出来，不再是暗中的 50；要彻底禁止得先决定「没有表的卡能不能手填检定」，属于产品取舍。
- 点自己的消息气泡不会弹菜单（只有长按弹）。长按是隐藏手势，但改点击行为会影响选字和链接，这轮不动。
- 模拟器是英文系统，首次发送时弹的「Allow GoRP to send you notifications?」是系统权限对话框，不是应用文案。

**验证**：`testDebugUnitTest` **753 用例 / 0 失败 / 2 跳过**（新增 `FailuresTest` 4 条）；`lintDebug` **0 error**；
`assembleDebug assembleDebugAndroidTest assembleRelease` BUILD SUCCESSFUL 2m51s（`lintVitalRelease`、R8 实跑）；
模拟器 `connectedDebugAndroidTest` 3 个用例全绿；`app/schemas` 无变动。
面板底部、预设提示、手填门槛三处在设备上重装后逐屏复验过。
评分维持 **92 / 100、发布就绪 91**，外部门槛（四个 Secrets、正式 keystore、真实模型/生图回归、
真机 3000 楼内存曲线、覆盖率与静态检查）一条没变。这些提交同样**未 push**。

### 7.14 每轮正文字数区间、初始化读卡收口（2026-11-09 01:00 之后）

两件事：卡设置里能定「每轮正文多少字到多少字」（如 1500–2000），初始化读卡时按卡定这个区间、玩家随时能改；
顺带按上一次实测把初始化读卡收口。

| 处 | 之前 | 现在 |
| --- | --- | --- |
| `CardSetups.Setup` | 正文长度只有 STORY 里一句「篇幅服从剧情需要」，卡自己写多少算多少 | 新增 `words`（下限/上限，300–6000，`null` 跟随初始化推荐）；`CardProfiles.Profile.words` 存初始化给的推荐值 |
| `ChatEngine.writeLead` | 正文常驻部分只有条目、本卡要求、人称 | 多一段 `【篇幅】每轮正文 min–max 字（不含变量块）…`，排在本卡要求之后：老卡要求里遗留的「两三档/两三段」会被设置压过 |
| `PromptBuilder.STORY` | 「篇幅服从剧情需要」 | 「有【篇幅】要求时按它控制长度，没有就服从剧情需要」 |
| 卡设置 | 无 | 「篇幅」一行，点开填上下限，附 800–1200 / 1200–1800 / 1500–2000 / 2000–3000 四个常用区间；有初始化推荐时按钮是「跟随初始化」，没有时是「不限」 |
| `InitFlow.readTask` | 只产出分析 + goal / keep / accept | 多一项 `words:[下限,上限]`；写坏了丢掉这一段（按不限）并记进「没采纳的额外项」，不拦整次初始化 |
| `Workbench.guideTask` | write 要求里点名写篇幅 | 不写篇幅（和卡设置打架），改由程序注入 |
| `InitFlow.readTask` | 读卡没有收口措辞，`STEP_BUDGET[READ]` 30 万 | 加「一次批量读完就写分析、最多两轮工具调用」；`READ_CALLS = 10`，预算降到 18 万 |
| `Workbench.start` / `WorkbenchSheet` | 初始化默认联网 | 默认不联网（`start` / `customize` / `Run.web` / `Active.online` 一起改成 false）；要核对改编原作时手动打开 |
| `CheckRoller.Result.text` | `… / 困难 ≤37 · 困难成功 → 成功`，同一件事说两遍 | `… / 困难 ≤37 → 困难成功`；普通成功也写明，`PATTERN` 同时认新旧格式 |

**实测**（模拟器 `gorp35`，deepseek-v4.1-flash-1017，`avra` 卡重新初始化）：

- 读卡分析：**3 次请求 / 3 次工具 / 15,822 输入 / 1m10s**。上一次同一张卡开着联网是 25 次请求、54 次工具、
  177k 输入还在反复查。这次材料 14 项一次全给（`readMode=full`），三次调用读完就写分析。
- 模型给的字数区间是 **800–1200**（雨夜酒馆、慢节奏卡），落进 `profiles/<id>.json` 的 `words`；卡设置里手动设过的
  1500–2000 优先，点「跟随初始化」清掉后显示 800–1200，提示词里的 `【篇幅】` 同步换过来。
- 整次初始化 11m19s，读卡 1m10s、记录表 1m22s、世界书 37s（重试 2 次）、正则 12s、验收 7m56s（含 2 轮回修，1 项未过）。
  验收首轮遇到两次「上游模型响应超时」，重新「回修」续跑后完成——是网关超时，不是代码。
- 未过的 1 项是「填表要求点名具体的表和列」：任务表只写「更新进度」，没点出两条任务行名。属于既有质量问题，
  和这次改动无关，记在案。

**验证**：`testDebugUnitTest` 全绿（新增 `CardWordsTest` 5 条、`InitFlowTest.readTakesWordsRange`、检定文本 3 条断言）；
`lintDebug` 0 error；`assembleDebug` 成功；模拟器上逐屏看过篇幅设置、保存、跟随初始化、提示词里的 `【篇幅】`。
这些提交同样**未 push**。

### 7.15 联网总闸：插件里关掉后工作台也拿不到联网工具（2026-11-09 08:45）

界面上联网一直是"插件页打开才出现"：`ChatScreen` 的 `webOn` 要求插件启用且卡开了查资料，`CardSetupSheet` 的「联网」行也只在插件启用时渲染。但**执行侧有一处绕过**：`Workbench.start` / `customize` 只认自己的「联网」按钮，插件停用后工作台照样搜网页、读网页，模型也能拿到 `web_search / fetch_url`。

| 位置 | 原来 | 现在 |
| --- | --- | --- |
| `GoRPApp.webGateOn()` | 无 | 总闸唯一判断：`plugins.store.isEnabled(Builtins.WEB.id)` |
| `Workbench` 构造 | 无 | 多一个 `webGate: () -> Boolean`，`start` / `customize` 里 `online && webGate()`；续跑同样过这一道，不看上次存的 `online` |
| `Workbench.system()` | 工具说明写死 `web_search / fetch_url` | `%TOOLS%` 占位，`toolLine(web)` 按开关拼；关着时提示词里连工具名都没有 |
| `Workbench.customTask()` | 写死「涉及现实或原作的设定可以联网核对」 | 同上，按 `web` 插值 |
| `WorkbenchSheet` 底栏 | 无条件显示「联网」chip | 插件启用后才显示（和输入框的地球图标同一个规矩） |

验证：`testDebugUnitTest` 762 条 0 失败（新增 `WorkbenchPromptTest` 2 条：关时提示词不含 `web_search`、开时含）；`lintDebug` 0 error / 10 warnings；`assembleDebug` 成功。未 push。

### 7.16 变量结算也能查书；填表要求必须点名表和列（2026-11-09 08:55）

两条都是用户点出来的：结算不知道该增减什么、也不知道幅度；初始化时模型把填表要求写成了「更新进度」这种不点名的空话，验收判它不过。

| 处 | 之前 | 现在 |
| --- | --- | --- |
| `ChatEngine.settle` | 直接 `client.stream`，一个工具都没有 | 和填表 / 总结 / 评审一样走 `stageAsk` + `books()`：能翻世界书、看记录表当前行；卡设置关掉「查资料」时 `books()` 返回空，仍旧是纯文本请求 |
| `Workbench.guideTask` 的 update | 「具体到表里的列」 | 一条一个规则，必须写成「哪张表 · 哪一列 ← 写什么」；明令禁止「更新进度」「记录当前状态」这类不点名的说法；新增行要写清往哪张表加；该累加还是覆盖、什么时候清零要写明 |
| `Workbench.reviewTask` | 固定验收项只有一句「点名具体的表和列」 | 加判法：逐句看填表那段，有一句不点名、或点了表没点列，判不通过；表名列名要和【记录表】一致，用错名字也不通过 |

**顺带纠正一处旧结论**：B03「只有构思和正文能查书」在清单里一直挂着，实际 `fillTables` / `summarize` / `review` 早就通过 `books()` 拿到了只读查书工具（`ChatEngine.kt:1053`、`:1189`、`:974`），漏掉的只有变量结算。清单没跟上，以本条为准。

验证：`testDebugUnitTest` 764 条 0 失败 / 2 跳过（`WorkbenchPromptTest` 从 2 条加到 4 条：填表要求含「哪张表 / 哪一列」、验收提示含「不点名的空话」）；`lintDebug` 0 error / 10 warnings；`assembleDebug` 成功。真实模型跑一轮初始化验收还没做，需要可用 Key。未 push。

### 7.17 填表看结算后的变量（2026-11-09 09:05）

用户问「填表和变量不应该是同一个 agent 吗」。查下来两者本来就共用 `setup.update` 那一个模型槽和 `books()` 那套只读查书工具，只是输出协议不同（`<tableEdit>` SQL / `<JSONPatch>`），分成两次请求；合并只会让一次回复里混两套协议、出错时说不清是哪半边。真正不对的是顺序：

| 处 | 之前 | 现在 |
| --- | --- | --- |
| `Stages.update` | 只有表格规则、当前表格、新正文 | 多一个 `stat: JsonObject? = null`，任务段在【当前表格】和【新正文】之间插【当前变量】，走 `Mvu.withoutMeta` 去掉 `$meta`。非 MVU 卡整段不出现，提示词不变 |
| `ChatEngine.afterReply` | `history` 在结算**之前**取，结算写回变量后填表和总结仍用旧列表，EJS 的 `getvar` 看到旧值 | 结算完按 `replyId` 重读楼层、重算 `index`，填表和总结都用新快照 |
| `fillTables` | 不传变量 | `Mvu.enabled(card)` 时取这一楼结算后的 `stat_data` 传进去；手动「重填表」走同一函数 |

验证：`testDebugUnitTest` 765 条 0 失败 / 2 跳过（新增 `StagesTest.fillSeesTheSettledVariables`）。提交 `4c51bd3`。未 push。

### 7.18 新增「验收」：只读核对四样，重做由玩家点（2026-11-09 09:40）

用户提出评审应该在最后，理由是插图也要看表格里的外貌衣着。先把两处事实对上：**插图 agent 现在不读记录表**（`ImagePlugin.illustrate` 只有卡设定、本楼正文段落和 `setup.appearances` 外貌库，衣着来自外貌库和正文）；**评审是改正文而不是验收**（`Review.apply` 用 find/replace 替换后落楼，结算、填表、插图都从落稿派生），挪到最后就得把三样全部重算。所以新增的是另一条线：一个只读的验收阶段，天然放最后。

| 处 | 内容 |
| --- | --- |
| `chat/Audit.kt` | 提示词把正文、变量（去 `$meta`）、`Sheets.forUpdate` 的表快照、本楼选中插图一起给模型，只报确凿的不一致，输出 `score / issues / actions`；`parse` 宽松解析 JSON，三类动作映射成 `Fix.Tables / Variables / Image`，认不出的 kind 只显示文字不给按钮 |
| `ChatEngine.audit` | 用评审那一个模型槽（不再多开阶段设置），只读、不挂任何工具；`imagesAt` 只认选中版本，验收和一键重画看到同一批图 |
| `StorySheets.AuditSheet` | 打开就跑；分数、逐条问题、建议重做；按钮分别是「重填本楼记录表」「重算本楼状态」「重画本楼插图」。重填/重算只支持最后一楼，重画哪楼都行。提交后标「已提交」，不自动再验一遍——立刻验看到的多半还是旧结果，还白烧一次请求；要复核点底部「重新验收」 |
| 入口 | 楼层长按菜单（非玩家楼）+ 顶栏「更多」里最新一楼也留一个：楼层的 WebView 卡片会吃掉长按 |

**当时为什么不做自动修**：验收只读，发现问题后由玩家点按钮，避免它来回改、越改越偏。评审仍然在落楼前，负责改字；验收在全部产出之后，负责查一致性。**7.19 起改为引擎自动修**，面板退成回看；这一节记的是第一版设计。

模拟器实测（gorp35，真实模型）：顶栏「验收」→ 约 40 秒出报告「5 分 · 4 处」，逐条点名地图元素表的列名和 `avra_status` 与正文的矛盾，给出 3 个重填表 + 1 个重算状态；点第一个重填表按钮显示「重做中…」，约 20 秒后变「已提交」，其余按钮和「重新验收」恢复可用，候选行动随表格刷新而变，用量行显示 `1 次请求 · 入 9.8k（命中 98%）· 出 1.9k`。

验证：`testDebugUnitTest` 769 条 0 失败 / 2 跳过（新增 `AuditTest` 4 条）；`compileDebugKotlin`、`assembleDebug` 成功。未 push。

### 7.19 卡片一次摊开、摘要并进表格页、验收自动修、初始化只做减法（2026-11-09 10:50）

用户连着点了四处，都是「别让我多点 / 别把它们拆开」：

| 处 | 之前 | 现在 |
| --- | --- | --- |
| `StatePanel.CardTable` | 一张卡只露前 3 列，其余折进「还有 N 项」 | 所有列一次摊开，每列仍单独可点改；视图切换段改成「卡片 \| 表格」，默认项在前 |
| 顶栏 ⋮ | 「摘要」和「变量与表格」两个独立入口，后者看不到摘要 | 只留「变量与表格」一个入口，摘要 / 变量 / 各张表在同一页切页签；摘要条目只给改不给删 |
| `ChatEngine.autoAudit` | 验收报告弹面板等玩家点按钮 | 一轮末尾另起兄弟任务（先 `join` 主任务，避免占同一个任务槽时自锁）静默验收；等插图落定最多 45 秒；按报告去重后自动重填表 / 重算状态 / 重画插图，**只做一轮不再验**；失败只记日志，不挡下一轮。手动「验收」入口保留，但直接读缓存报告，不重复烧请求 |
| `ChatEngine.writePeriodic` | 模型给的 `<tableEdit>` SQL 没写或没过 CHECK，纪要表就一直是空的，面板里连页签都不出现 | SQL 没让纪要表多出一行时，由 `ChronicleRow` 按四列各自的功能补一行：`AM0001` 递增、时间跨度接上一条的结束时间、概览在 30 字内断到句读（常驻索引不能是半句话）、纪要正文按句末截到 500 字；仍走 `TableSql.apply` 过模板自带的 CHECK，不改列、不放宽约束 |

**默认表格的规矩（用户明确过）**：有模板时初始化**只能做减法**——不许 `new` 加表，`keep / edit / drop` 里非核心表最多 drop 三分之一且要写明被什么覆盖；主角 / 重要角色 / 全局数据 / 纪要 / 检定建议这五类**整张冻结，连 `edit` 都不给**。纪要表四列是定式：编码索引供 `<recall>` 按 `AM0001` 回查、时间跨度按格式校验、概览做常驻索引、纪要正文有 100–500 字约束，改列名、CHECK、note、periodic / keyed / index 都会让召回和总结接不上。提示词、`sheetPlan`、回修 `edit_sheet` 三处一起收紧。没模板时才允许 `new` 从零建齐五张核心表（`design` 里有硬性检查）。

**查证据时发现的两件事**（`run-as` 读模拟器数据）：这张卡工作台存了 11 张表，比内置默认模板多一张「场景天候」，`sheetPlan` 里明写 `new`，理由正是「全局数据表没有天气列又不能改列，另建单行小表」——旧规则没挡住加表。纪要表本身倒是 `keep` 且 ddl / note 与默认模板逐字一致，**没被改坏**；但对话记忆里 `chronicle` 一行都没有，5 份表快照都不含它，所以状态面板只显示非空表、压根没有「纪要表」页签，玩家看到的「摘要」是另一套 `memory.summaries` 文字。这才是「摘要要放表格里」的实际缺口。

验证：`testDebugUnitTest` 775 条 0 失败 / 2 跳过（`ChronicleRowTest` 5 条；`WorkbenchTest` / `StageGuideTest` 改为锁住核心表冻结、只许非核心表 edit）；`compileDebugKotlin`、`assembleDebug`、`lintDebug` 0 error / 10 warnings。

模拟器实测（gorp35，真实模型）：⋮ 里已无独立「摘要」项，「变量与表格」页签含「摘要」、切换段是「卡片 \| 表格」、6 列一次摊开没有「还有 N 项」。装新包后从楼层菜单点「重写纪要表」，约 37 秒完成；`run-as` 读记忆文件确认 `chronicle` 从 0 行变 1 行：`AM0001` / `2024-10-17 21:22 ~ 2024-10-17 21:22` / 概览 / 100–500 字正文，四列都过了模板 CHECK；面板随之多出「纪要表」页签，切过去显示「1 行 · 4 列」且四列全摊开。发一轮真实消息后 logcat `自动验收：7 分，5 处，重做 [Tables, Variables]`，全程没弹面板、没死锁、没有失败日志。

**遗留（数据层，不是规则层）**：这张老卡的工作台里还有旧规则加的「场景天候」表。新规则只约束今后的初始化，不会回头删已经建好的表；要清掉得手动改这张卡的表格或重新初始化。未 push。

### 7.20 世界书两个入口合并、无预设卡的验收提示词（2026-11-09 14:10）

用户截图里「对话」下的「对话世界书」和「角色卡世界书 1 / 阿芙拉 6 条」确实是重复功能：两个入口最后都打开同一个 `ChatBookSheet`（每个对话自己的一本 = 卡自带原书 + 对话里的改动 + 记录表），差别只是选对话时后者按卡过滤了一层。而 `ChatPickSheet` 每行本来就显示卡名、对话标题和最后发言时间，按卡找对话不需要先点卡。

| 处 | 改动 |
| --- | --- |
| `CardLibraryScreen.BookList` | 删掉「角色卡世界书」整段，`picking` 从「`String?` 区分全部 / 按卡」简化成 `Boolean`；世界书页只剩「对话世界书」+「独立世界书」 |
| `CardLibraryViewModel` | 删掉只为那个分区服务的 `cardBooks` StateFlow 和 `loadCardBooks()`（每次进页面都要按卡读一遍世界书） |
| `Workbench.reviewTask` | 没选聊天预设的卡不再被要求「文风只开一个 / 互斥组 / 人称 / 思考块」四项：上次重新初始化最后 4 项红就是这个原因，模型照固定清单凭空造四项未过，回修又调不了 `edit_tune`，会一直卡着判不完。有预设时原逐项核对不变 |
| 单测 | `WorkbenchPromptTest` 两条分别锁住无预设 / 有预设分支；`WorkbenchFixTest.reworkCannotAddTablesOrRewriteCoreSheets` 补上真实流程里 `run.sheets != null` 时回修拒绝加表、拒绝整张改写核心表的路径（上次实测模型没尝试改表，这条路径没被跑到） |

验证：`testDebugUnitTest` 778 条 0 失败 / 2 跳过；`compileDebugKotlin`、`lintDebug` 成功。模拟器（gorp35）装包后世界书页实测只剩「对话世界书」一行和「独立世界书 0」，点开仍能列出全部对话。覆盖安装后冷启动出现过一次系统「无响应」对话框，冷启动完成后界面正常，logcat 无应用崩溃堆栈，未为此改代码。未 push。

### 7.21 触控热区补到 48dp（2026-11-09 23:00）

按 `mobile-design-system` 的 16 项门禁走查全 App：安全区（`enableEdgeToEdge` + `fullScreenStatus/NavigationPadding`，独立 Dialog 窗口另做 insets 兜底）、底部抽屉（统一 `BottomSheet` + `FlingGuard` 防滚动穿透）、键盘避让（`imePadding` 覆盖输入区）、主 CTA 唯一、空态带出口、底栏 4 槽位，都合格。不合格的只有两项：最小触控热区和相邻按键间距。

| 处 | 之前 | 现在 |
| --- | --- | --- |
| 输入区发送键 | 40dp | 48dp 热区包 40dp 视觉，样子不变 |
| 联网开关 | 40dp | 48dp |
| 搜索框清空 × | 18dp | 48dp（`Chrome.IconAction`） |
| 正文搜索清空 × | 30dp | 48dp |
| 字号等步进器 −/+ | 36dp | 48dp（胶囊视觉仍 36，`GroupRow` 加 `verticalPad`，行高仍 54） |
| 检定 / 工具 / 发送 | 紧贴 | 各让 8dp |
| 卡设置「本卡要求」 | 点遮罩静默丢稿 | 改脏后先问「放弃修改？」 |

新增 `TouchTargetTest` 在源码层扫：`IconButton` 被 `size()` 压到 48dp 以下、可点节点小于 48dp，直接失败。没有套用这套规范里偏 Web 的部分（`env(safe-area-inset-*)`、`inputmode`、`position:fixed`）——Compose 用 insets、`imePadding`、`ModalBottomSheet` 已经覆盖。

验证：`testDebugUnitTest` 781 条 0 失败；`lintDebug` 0 error。模拟器实测：在字号胶囊**视觉外 20dp** 处点 −，字号从 16 sp 掉到 15 sp，48dp 热区确实生效；加清空键后搜索框高度未变。

### 7.22 带预设跑一轮初始化：表只做减法成立，think 配对改成按整体看（2026-11-09 23:22）

用 Claude 那边同款的「怪谈社」卡 + `Izumi` 预设（213 条、180 条在注入顺序里、50 条启用），真实模型 `TokenRhythm · deepseek-v4.1-flash` 跑完整初始化。这是 7.19「默认表格只做减法」和 7.18「验收不伪造」第一次在有预设的卡上实测。

**表：只做减法成立。** `sheetPlan` 10 条全是 `keep`，没有一条 `new`、没有 `drop`，理由是逐张说明「MVU 哪个变量覆盖不了这张表的哪一列」；核心表（全局数据 / 主角信息 / 重要角色 / 纪要 / 检定建议）整张没动。回修两轮改的都是提示词段和 2 条正则，没碰表。

**验收 40 项过 37。** 三条不过里两条是验收自己的粒度问题：

`thinkUnbalanced` 原本**逐条**数 `<think>` 开闭。但预设的常规写法是把开标签写在「思维链」那条、闭合交给模型续写（预填充起点），`卡思维链（K）` 正是 1 开 0 闭。逐条数会把这种写法全判成错，任何用预填充的预设都永远过不了这条。

改成按注入顺序整体看，并且允许末尾留一个没闭合的开标签——那是给模型续写的开口。只报两种真坏：多出闭标签（先闭后开，正文会漏进思考块），或一条里又套了一层（并层没并干净）。条内出错时深度收回本条入口的样子，不把多出来的开标签传染给后面每一条。验收文案也跟着从「每个预设条目 `<think>` 开闭配对」改成「预设的思考块开闭配对」。

**剩下那条是真的，不是误判。** `思维链-龙` 在 `prompt_order` 里是 `enabled: true`（条目对象自己写的是 false，ST 以顺序表为准），改写后 3 开 4 闭、出现先闭后开——它本来就是龙族卡的思维链，不该开着。这条验收如实报出来了，符合 7.18「验收只报告、重做由玩家点」的设计；要自动关得扩充 `foreign` 的识别（现在只认 `{{user}} 不是 X` 和「X 的备忘」两种写法），属于另一个改动。

验证：`testDebugUnitTest` 783 条 0 失败 / 2 跳过（新增 `EngineFixesTest.thinkMayOpenInOneEntryAndCloseInAnother`、`thinkExtraCloseIsReported`）；`lintDebug` 0 error。已 push（`307a33c`，21 个提交一起推的）。

### 7.23 三条「没做」其实 11-07 就修了：G14 双向实测、变量噪声归零（2026-11-09 23:35）

本文件 1.2 表里 G09 / G14 / 「变量没存上」都标着「没做」，但 `43617da`（G14 开关连带首楼、G09 重算首楼快照）和 `3ece44f`（生成中写变量排队、EJS 并块）11-07 就进了主线。是这一栏没回头改。这轮补实测，不是补代码。

**G14：开关来回拨，首楼双向对得上。** 阿芙拉（V3 卡，2 个对话，改造版开场白 200 字带 `<content>` / `<status>`，原卡开场白 189 字）：

| 动作 | `messages.seq=0` | `setups` 文件 |
|---|---|---|
| 关「改造版」 | 两个对话都是 189 字，无 `<status>` | `{"profile":false,...}` |
| 再打开 | 两个对话都回到 200 字，带 `<status>` | `profile` 字段被删（默认 true） |

首楼之外没有别的楼层被动过，`beforeFloors` 里记的原文和恢复出来的正文逐字一致。

**变量噪声：两轮生成，一次也没弹。** 怪谈社（26 条世界书、115 个 EJS 脚本块、MVU）新建对话，点卡里的「启封初遇」触发真实生成：

- logcat 里 `变量没存上` **0 次**（修复前每轮 2～4 次）
- 监护脚本两轮都是 `Turn Start → Passing-through changes to MVU → Commit success → Turn End`
- 落盘：opening / user / assistant 三楼各有 163 字节快照，最新一份是完整 `stat_data`（游戏状态、白川绮罗香好感度、日历、灵力）

**G09 剩下的部分不是缺陷。** 首楼连带已做；首楼之后的楼层不清表、不改快照是刻意的——已经聊出来的记录表不能因为改了开场白就回头删。多楼对话的连带只到首楼为止，写进了 1.2 表。

三条状态已在本文件改正；分数没动，这一维扣的是其他「已做未复测」的存量。


### 7.24 整库备份恢复实测：R9 重构后第一次跑通（2026-11-09 23:45）

R9 的实现改过（先解到 `cacheDir/restore` 校验、再把现有数据挪到 `cacheDir/rollback`、失败挪回），但只在 `BackupTest` 里用临时目录验过，没在真机上走过一遍。这轮补上。

**导出。** 设置 → 通用 → 备份全部数据 → `Downloads/GoRP-20261109-1537.zip`，10.77 MB。包内 36 个条目：`gorp-backup.json`（`{"version":2,"dbVersion":2}`）、4 张卡的 `card.json` 与 3 个 `cover`、世界书 / 记录表 / 记忆 / 笔记 / 预设（`Izumi.json` 679 KB）/ 插件、`databases/gorp.db`（81 KB，导出前做过 `wal_checkpoint(FULL)`）、6 个 `shared_prefs`。`model.xml` 里 `apiKey` 是空串——密钥确实没进备份。

**造变更。** 用 `run-as rm` 删掉 `files/profiles/3052ed79-….json`（怪谈社 186 KB 的改造档案）。

**恢复。** 从备份恢复 → 选 zip → 确认「用备份替换现有的全部数据？」→ 恢复并重启。

| 项 | 备份前 | 删档后 | 恢复后 |
|---|---|---|---|
| `cards` | 4 | 4 | 4 |
| `chats` | 3 | 3 | 3 |
| `messages` / 总字数 | 18 / 7481 | 18 / 7481 | 18 / 7481 |
| 怪谈社改造档案 | 有 | 删了 | 回来了 |

App 自己重启（新 pid），重启后对话列表照旧：怪谈社 3 楼、阿芙拉 13 楼、阿芙拉 2 楼。

**暂存目录清干净了**：`cacheDir` 只剩 `WebView`、`gorp.db.lck`、`oat_primary`，`restore` 与 `rollback` 都没留下。滚动失败回滚那条路只有 `BackupTest` 的注入用例覆盖，真机没造过失败。

**拒绝分支在模拟器上逐个试过**（11-10 00:35，debug 包）：`dbVersion` 改成 99 → 「恢复失败：这份备份来自更新版本的 GoRP（数据库第 99 版，本机第 2 版）…」；只放一个 `readme.txt` 的包、以及只有标记没有 `databases/gorp.db` 的包 → 「恢复失败：不是 GoRP 的备份文件」；带 `../evil.txt` 的包 → 「恢复失败：备份文件不对：里面有跑出目录的路径」；真备份截掉一半 → 「恢复失败：备份文件不完整（可能没传完），重新导出一份再试」。五次之后 `cacheDir` 里没有 `restore`，数据一条没少（3 张卡 / 1 局 3 楼）。

后两条是这次才补的中文：真机上 `../` 这类条目在 `ZipInputStream.nextEntry` 就被系统的 `SafeZipPathValidatorCallback` 拦下，抛的是英文 `java.util.zip.ZipException: Invalid zip entry path`，代码里那条中文判断根本轮不到（JVM 单测里反而走得到，所以单测一直是绿的）；截断的包抛 `EOFException`，原来会原样露出 `unexpected end of stream`。现在两者各给一句中文，`BackupTest` 补了截断用例。

**`导出日志` 点过了**（11-10 00:33）：抬头是 `GoRP 日志 / 版本：0.2.0 (200) / Android 15（API 35）/ Google sdk_gphone64_x86_64`，接着「没有崩溃记录」「本次运行记录」「系统日志」三段，8.4 KB；文里没有 `sk-`、apiKey、Authorization 字样。

未验：恢复中途断电，以及 `install` 中途失败的回滚（只有 `BackupTest` 的注入用例）。

**测试卡清理**（11-10 00:20）：上一版留的「场景天候」旧表没法就地改，直接删了阿芙拉这张旧卡（连两局对话），现在库里是 3 张卡 / 1 局 3 楼。删卡时发现按对话存的文件（纪要、记忆、分支、插图）和工作台档案没跟着走，另修（见 `CHANGELOG`）。

### 7.25 release 签名落地，R3 断层与 R16 回归实测（2026-11-10 08:20–08:35）

前几轮一直卡在两件事上：这台机器没有 keystore，`assembleRelease` 只能出 unsigned 包，装不上设备，于是 release 包的全流程回归和「debug → release 卸载重装」这条路都没法验。这轮自己建了一个。

**密钥。** `rsa4096`、`validity 10000`（≈27 年，满足 Google 的 2033 线）、`PKCS12`、alias `gorp`，存放在仓库外的 `C:/Users/Laptop/.gorp-signing/gorp-release.jks`，密码与四个环境变量名写在同目录 `signing.env`。证书 `SHA-256: 77:46:7F:80:27:C9:1F:E2:56:C6:A0:08:0F:82:9A:EA:D1:E8:40:E2:D0:AC:05:B0:39:97:9A:CE:B1:EF:23:B1`，`apksigner verify` 与 `keytool -list` 两边一致。`canSign` 的四个变量一配齐，`:app:assembleRelease` 直接出签名包，2.9 MB。**这个文件丢了就再也签不出同一身份**，得单独备份。

**断层过渡。** 卸载 debug 包前先导出整库备份（`GoRP-20261110-0019.zip`，10.68 MB / 29 条目 / 3 张卡），然后 `pm uninstall` → 装签名 release 包 → 冷启动（空库，正确显示「还没有角色卡 / 导入角色卡 / 配置模型」）→ 从备份恢复 → App 自己重启。3 张卡连封面、怪谈社 3 楼、工作台「已初始化」与上次初始化记录（7 步、用时 25m48s、验收修正 3 项未过重试 1 次）、世界书 37 条、预设 Izumi 47/168 全回来了。**R3 的路子走通了，代价是一次卸载重装 + 一份备份包。**

**`apiKey` 是导备份时就抹掉的**，不是恢复时才清的（`shared_prefs/model.xml` 里就是空串），恢复后模型条目、服务商 `TokenRhythm`、上下文 1000k / 输出 16384 都在，标签显示「未填 Key」，要重填一次。这个设计是对的，只是每次换机都得重新输入。

**R16 在 release 包（R8 + `shrinkResources` 开）上过的项目**：冷启动建库、卡库与封面、对话正文 / 候选行动 / 楼内工具栏、MVU 脚本（logcat 里 `[怪谈社监护脚本] ----- Turn Start -----` / `Turn End`，WebView 与 JS 桥没被裁）、工作台档案与初始化记录、世界书 37 条与过滤器、预设页、表格页、插件页（`smoke-test.js` 注册成「冒烟测试插件 1.0.0」）、整库备份导出（10.68 MB，与 debug 版差 3 字节）、日志导出（`0.2.0 (200)` / Android 15 / 无崩溃记录 / 无敏感字样）、对话导出 `怪谈社.jsonl`（5 条，SillyTavern 兼容格式，含 `gorp_state.floorIds`）、空 key 下点发送的失败提示「生成失败：先在设置里填好模型和 API Key」。设备 `adb reboot` 之后冷启动同样正常，数据完整。

**没覆盖的**：真实模型生成（`apiKey` 被抹，没有可用 key）、生图（缺账号）、同签名覆盖升级（要另打一个 1.0.1 版本号）。

**顺带记住一条**：release 包不可调试，`run-as` 直接报 `package not debuggable`，私有目录读不了。以后在设备上核对数据只有两条路——装 debug 包，或者让 App 自己导出备份再解开看。

### 7.26 出图参数收进「插图」页，角色外貌库整个删掉（2026-11-10 09:40–10:10）

**分层定了**：卡设置只管「开不开插图、用哪套预设、进预设去改」；分镜模型、尺寸、种子、间隔是全局一份，放在 **设置 → 插图** 页最上面那组。原来这四个挤在卡设置里，每开一张卡都要重配一遍，和「预设才是画风」的说法也对不上。

- `data/image/ImageSettings.kt`：新增 `storyboardId` / `size` / `seed` / `interval` 四个 `StateFlow`，存 `image` prefs；`plugin/ImagePlugin.kt` 改从这儿读，`CardSetups.Setup` 里的 `imageModel` / `imageSeed` / `imageInterval` 三个字段连 `SeedField` 序列化器一起删掉（老 json 里的键会被 `ignoreUnknownKeys` 忽略）。
- 尺寸的语义是「覆盖」：选「跟模型」就空着，用生图模型自己那一档（`image.config.size`），选了值就把 `config.size` 换成它，各家接口的取整 / 宽高比换算照旧在 `ImageFormats` 里做。选项列表按当前生图模型给（OpenAI 三档、NovelAI 竖横方、其余四档），模型没配时这一行不可点。
- 种子从「按卡」变成「一份」：填 0 随机，填了数每张图都照它来（重画时脸和构图更稳，重抽仍强制换 seed）。

**角色外貌库删了**（用户 09:57 定：表格会记主要角色）。`Setup.appearances`、`Illustrator.compose` 的 `library` 参数、`Composed.learned`、`agentTask` 里的「角色外貌库」段全部移除；插图 agent 提示词改成「人物外观以卡设定和记录表为准」。语义变化：同一个人物跨楼不再被固定成第一张图写的样子——一致性交给记录表的角色列。`ImagePlugin` 因此不再需要 `CardSetups` 注入，构造参数由 5 个减到 4 个。

**设备实测**（模拟器，release 签名的 debug 包）：插图页五行 + 五套预设 + 新建行一屏放下；种子填 `123456` → 返回再进仍是 `123456`，清空保存回到「随机」；间隔选 `10 秒` 生效、改回「不等」；分镜模型下拉列出「同正文 / TokenRhythm · deepseek-v4.1-flash-1017」；卡设置插图组只剩「插图 / 绘画预设 / 编辑预设」三行。单测 785 条 0 失败（删 3 条种子序列化用例、改 1 条插图拼接用例），`lintDebug` 无 error。

### 7.27 绘画预设收成一套完整设置，卡设置只留选择器（2026-11-10 10:10–10:55）

**用户改的分层**（原话：「为什么是编辑预设呀，应该是直接进入绘画设置，在预设的选择器右边放设置按键；尺寸、分镜模型、种子、间隔这些也要进入预设，生图模型也是放预设里面的」）。7.26 把四个参数提到全局一份，读起来是「预设管画风、页面管参数」，和「预设就是这套画法」对不上：换预设不换尺寸、不换间隔，还得回设置页改。

- `Illustrator.Style` 加 `size` / `storyboardId` / `seed` / `interval` 四个字段，连同已有的 `configId`（生图模型）一起，一套预设就是一份完整的绘画设置。
- `ImageSettings` 里 7.26 加的四个 `StateFlow` 和 `setStoryboard / setSize / setSeed / setInterval` 全删，prefs 只剩 `default` 和 `styles`。旧的四条全局值不迁移：原本就没有「属于哪套预设」的语义，硬塞给默认预设反而会改掉玩家现在的画法。
- `ImagePlugin`：`styleOf(setup)` 统一取当前预设，`configOf` 用预设的尺寸覆盖模型自带的那档，`storyboardOf` 用预设的分镜模型（null 回落卡的正文模型），间隔与种子都从预设读。`generate()` 多带一个 `setup` 参数，只为在内容审核改写时拿到分镜模型。
- 卡设置：`绘画预设` 行改成「标题 + `Pick` 选择器 + 齿轮」，`编辑预设` 那一行删掉。齿轮直接开这套预设的绘画设置，选和改分成两个动作；在卡里改预设改过名时把 `imageStyle` 指到新名字，不然还按旧名字找。
- 设置 → 插图：不再有顶部那组全局行，整页就是预设列表，点一行进同一张设置表。列表副标题改成「模型 · 尺寸 · 提示词开头」，没配模型时写「还没配生图模型」。

**设置表的样子**：名称、生图模型、尺寸、分镜模型、间隔、种子六行在上（尺寸档跟选中的生图模型走，模型没配时这一行不可点），下面按 SD 标签 / NovelAI / 自然语言分三段提示词，底部固定取消 / 保存，自建预设多一个删除。

**设备实测**（模拟器，release 签名的 debug 包）：插图页五套内置预设 + 新建行；卡设置显示「插图 / 绘画预设 ［默认 ▾］ ⚙」；齿轮打开设置表，六行 + 三段提示词可滚；间隔选 20 秒、种子填 `123456` 保存后退出重进仍是这两个值；内置「水彩」改完变成列表第一行（画笔图标、不再挂「内置」），删掉又回到内置；预设切到水彩、再切回默认都即时生效。单测 785 条 0 失败（2 跳过），`lintDebug` 无 error。

**还是没覆盖**：真实出图（没配生图模型），所以「预设里的尺寸真的传给了接口」只在代码层确认，没在画面上验。

### 7.28 绘画设置改成「选择器 + 就地改」，生成参数收进预设（2026-11-10 10:40–11:10）

**用户改的三处**（原话：「绘画设置应该是选择器，选择预设之后在下面改，要可以复制预设」「这种设置都有了吗，要在预设里」「应该是可以识别生图模型之后匹配对应的设置」）。7.27 的预设还是一张张点进去改的底部面板，选和改分成两步；步数 / CFG / 采样器 / 质量词 / 负面预设留在模型页，和「预设就是这一套画法」对不上。

- 结构：`ImageList` 拆成选择器 + `PaintingSettings`。页面顶上是一格带边框的选择器（当前预设名 + ▾），右边一枚复制键；下面直接是这一套的全部内容，改哪存哪（`draft` + `LaunchedEffect` 比对后 `saveStyle`），没有取消 / 保存。内置的第一次改动另存一份同名的，之后这一份底部出现「删除」。
- `Illustrator.Style` 再加 `steps` / `cfg` / `sampler` / `quality` / `uc` 五个字段，`ImageTuning` 里这几项改由预设给：`ImagePlugin.configOf` 里 `config.tuning.copy(steps = style.steps, …)`，只有连接（地址、Key）还留在模型页。
- 模型页的 `ModelKind.IMAGE` 分支删掉质量词开关、负面预设、步数 / CFG / 采样器三行，留尺寸、风格、Anlas 余额、出图间隔（这一个是 NovelAI 账户限流，不是这张图的参数）和工作流。
- 参数行跟着预设选的生图模型的后端出现：SD WebUI / ComfyUI / NovelAI 出步数、CFG（NovelAI 标「提示词强度」）和采样器；NovelAI 再多质量词和负面预设；OpenAI / Gemini 这几项都不摆。提示词的分段也跟着切到那类后端（换模型时 `family` 重新按 `api.family` 取），不会给 NovelAI 停在「自然语言」的框上。
- 卡设置：齿轮打开的面板换成 `SheetTitle(绘画设置, 预设名) + ⋮(复制 / 删除) + ✕` 加同一份 `PaintingSettings`，改的也是同一份数据。

**设备实测**（模拟器，release 签名的 debug 包）：插图页选择器列出五套内置预设；给预设选上 NovelAI 生图模型后，尺寸变「跟模型（1024x1024）」、多出步数 / 提示词强度 / 采样器三栏和「质量词 / 负面预设」两行，提示词自动切到 NovelAI 段；步数填 23、提示词强度填 6.5，切到「水彩」再切回来仍在；复制生成「默认 副本」并自动选中，内容整套带过去；改过的预设底部出现「删除「默认」」。卡设置齿轮打开的面板标题是「绘画设置 默认」，行和值跟设置页一致。单测 785 条 0 失败（2 跳过），`lintDebug` 无 error（10 条警告全是旧的：3 条 Modifier 参数顺序在 GalleryUi / Kit，其余是 ObsoleteSdkInt、UnusedResources 一类）。

**还没覆盖**：真实出图仍然没验（生图模型没有可用 Key），所以「预设里的步数 / CFG / 采样器真的进了请求体」只在代码层确认。智绘姬里还有、我们暂时没做的：VAE / 调度器 / 高清修复 / 放大倍数 / 去噪强度 / 透明图片（straight_alpha）/ Prompt Guidance Rescale / 提示词替换规则 / 福瑞数据集 / 修图与视频模型——这些要先在后端实现，只加输入框没意义。

### 7.29 绘画预设补齐高级参数、参考图、局部重绘与视频（2026-11-10 11:10–13:08）

**把智绘姬 3.2.1 里我们还没做、且后端能直接支撑的项一次补齐**（用户原话「你都要实现呀」）。预设仍是这一套画法的全部，连接（地址、Key）留在模型页。

- 每楼张数从写死的 `MAX_PER_FLOOR = 2` 改成预设里的 `shots`（默认 2，agentTask 的「N~M 个瞬间」跟着走；预设 [storyboard] 段可自定义「最多 {{count}} 张…」，空就用内置文案）。
- 新增「AI 选尺寸」开关（[autoSize]）：开着就把尺寸清空，交给 draw_image 的 size 在 `AUTO_SIZES` 里按画面自己挑；关着才手动选档。
- 提示词清洗：预设 [clean] 打开时 `compose` 走 `PromptSyntax.dedupe` + `tidy`——去重复标签、清多余逗号和双空格；但带 `{}` / `::` 的写法整条不动，拆了会坏。`PromptSyntax.replace` 按预设 [replace] 的「旧 => 新」逐行改写（空值行等于删掉这个词）。
- 分镜提示词可改：预设 [storyboard] 段替换内置的「挑精彩瞬间」文案，agentTask 以它开头、不再带「宁缺毋滥」。
- 高级出图参数收进预设、按后端生效：
  - SD WebUI / ComfyUI：`scheduler`（Karras 等）、`vae`、`clipSkip`、`hires`（高清修复：放大倍数 / 放大算法 / 二阶段步数 / 去噪强度）、`adetailer`（出图后自动修脸）。WebUI 请求体按 `enable_hr` / `hr_scale` / `hr_upscaler` / `hr_second_pass_steps` / `denoising_strength` / `scheduler` / `override_settings{sd_vae,CLIP_stop_at_last_layers}` / `alwayson_scripts.ADetailer` 拼；ComfyUI 内置工作流自动串 VAE / CLIPSetLastLayer / scheduler 节点。
  - NovelAI：`cfgRescale`（Prompt Guidance Rescale）、`transparent`（直出透明 PNG，straight_alpha）。
  - 这些项只有对应后端才在设置表里出现，0 / 空就是后端默认。
- 参考图（NovelAI 的 Vibe Transfer / Character Reference）：预设 [refs] 是图路径列表，设置表底部「参考图」面板从相册选图，人物参考需要 V4.5 以上模型；出图时按 `reference_image_multiple` / `reference_strength_multiple` / `director_reference_images` 拼进 NovelAI 请求体。
- 局部重绘：插图详情 / 图库详情里「画笔」按钮开 `MaskCanvas`（在图上涂遮罩），连同原图、提示词、强度调 `inpaint`，结果作为新版本进同一槽位；只 NovelAI / SD WebUI / ComfyUI 这类能收遮罩的后端支持。
- 视频生成：详情里「做成视频」把这张图的提示词交给视频模型（`VideoClient` 接 OpenAI 兼容的 Sora 与 Gemini 的 Veo，预设 [videoModel] 可指定模型名），产物是同 id 的 mp4，存在图旁边，点同一按钮用系统播放器打开。**7.31 按用户要求整条删掉**。

**图库**：
- 顶栏右侧显示占用统计（张数 + 字节数，不到 1MB 用 KB、再往上一位小数）。
- 顶栏一枚清理键，确认后删掉没有对应记录的孤立图片文件（删对话时已级联删记录，历史残留靠它清）。

**还没做（需要翻译模型或 NovelAI 专属数据集，只加输入框没意义）**：见 7.30 收尾——当时这句话写早了：提示词翻译和图片折叠框在同一批里已经落地，福瑞数据集在 7.30 补上；智绘姬对照清单到此全部覆盖。

**设备实测**（模拟器，release 签名的 debug 包）：绘画设置页整页一屏放下，含 AI 选尺寸开关、参考图面板（从相册选一张后进列表）、图库统计与清理键；单测 794 条 0 失败（新增 9 条：去重 / 替换规则 / 高清修复 + VAE + CLIP Skip + ADetailer 进 WebUI 请求体、cfgRescale + straight_alpha + 参考图进 NovelAI 请求体、内置工作流接 VAE / CLIP Skip / scheduler 节点、compose 走替换规则与清洗、agentTask 用 shots 与自定义文案），`lintDebug` 0 error（10 条旧警告）。

### 7.30 对照清单收尾：福瑞数据集与图片默认折叠（2026-11-10 13:30–13:50）

7.29 结尾把「提示词翻译 / 图片折叠框」写成还没做，是笔误：`Style.translate` + `ImagePlugin.translated()`（中文才翻、翻不成按原文发）、`ChatScreen` 长按「收起」都已经在同一批里。真正剩的是福瑞数据集，和「折叠框」缺一个全局初值开关。

- **福瑞数据集**：`Style.furry` → `ImageTuning.furry` → `ImageFormats.novelAiBody` 在拼好质量词后把 `fur dataset, ` 放到提示词最前面（NovelAI 靠这个标签切 Furry 数据集，权重最高的是开头）。V4 的 `v4_prompt.caption.base_caption` 和 V3 的 `input` 都带上，别的后端不收这个参数，所以「福瑞数据集」开关只在 NovelAI 那组里出现。
- **图片折叠框**：`Reading.collapseImages` + `Appearance` 的 `reading_collapse_images` 首选项，阅读设置里「新插图默认折叠」；`ChatScreen.Illustration` 的 `rememberSaveable(record.id)` 初值改读它，玩家手动展开过的图状态自己留着，不会被设置改回去。
- 顺手删掉 CHANGELOG 里重复的一行「不再记角色外貌库」。

**验证**：796 条 JVM 单测 0 失败（新增 2 条：`novelAiFurryDatasetLeadsThePrompt` 验 V3 / V4 都在提示词开头带 fur dataset、关着时不带；`imagesAreExpandedByDefaultAndCopyKeepsTheChoice` 验默认展开且改字号不抹掉折叠选择），`lintDebug` 0 error。真机出图仍缺可用生图 Key，参数进请求体由单测钉住。

### 7.31 去掉视频，补齐预设操作（2026-11-10 14:00–14:35）

**用户两句话**：「做视频的功能可以不要，但是这些功能是需要的」（配智绘姬「提示词预设操作」弹层截图：预设管理 / 导入与导出 / 危险操作三组按钮）、「可视化不需要做」。于是删视频、做其余八项，可视化不做。

**删干净视频**：`VideoClient.kt`、`Style.videoModel`、`ImagePlugin.animate`、`ChatEngine.animate`、两个 ViewModel 的 `animate`、`IllustrationDetail` 的「做成视频 / 播放」按钮与 `playVideo`、`FileProvider` 与 `res/xml/file_paths.xml`、插图页的「视频模型」输入行全部移除。详情顶栏只剩关闭和局部重绘。图库统计 / 清理仍认 `.mp4`，历史残留文件照样能清掉。

**预设操作面板**：选择器右边保留原来的复制键，再加一枚 ⋮ 打开一屏放完的面板——
- 预设管理：保存（改动即存，这里只确认落盘；内置且没改过时跳过，不制造副本）、新建（默认画法 + 命名）、另存为（整套复制 + 命名）、重命名。
- 导入与导出：导出当前 / 导出全部走系统「另存为」，导入走系统文件选择；格式见 `PresetArchive`，`kind = gorp-painting-presets`，参考图按原路径把图片字节 base64 一起装进去，导入时写回 `files/refs`。也认一串预设或单个预设的裸 JSON。
- 危险操作：删除预设（内置不可删，按钮灰掉）。
- 重名一律不覆盖：导入自动叫「X (导入) / X (导入2)」，命名框里重名时确定键不可点。

**顺手修的两个真问题**：
- 预设选中项原先只在页面内存里，退出插图页再进来会跳到列表第一项。现在存进 `image_styles.xml` 的 `selected`，跟预设一起走备份。
- 重命名 / 删除会让卡设置里的 `imageStyle` 指向旧名字，`CardSetups.renameImageStyle(from, to)` 遍历所有卡一起改（删除传 null 回默认）。

**验证**：800 条 JVM 单测 0 失败（新增 4 条：`PresetArchiveTest` 往返带参考图字节 / 认裸数组与单对象 / 重名不覆盖，`CardSetupsStyleTest` 改名与删除跟着每张卡走），`lintDebug` 0 error（10 条旧警告）。模拟器实测：⋮ 面板一屏放完八项；新建「新预设」→ 重命名 `Trip` → 导出当前得到 1417 字节 JSON → 导入回来自动叫「Trip (导入)」并选中 → 删除后回落到列表首项；保存前后预设条数不变；插图详情顶栏只剩关闭与局部重绘。

### 7.32 内置预设不允许「假重命名」（2026-11-10 14:40–14:55）

复盘 7.31 时发现的语义错乱：没改过设置的内置预设（`own = false`）点「重命名」，`confirmName` 的 else 分支走 `saveStyle(style.copy(name = 新名))`——内置预设是 `Illustrator.Styles.builtIn` 里的常量，改不掉，于是列表里变成「内置 + 一份内容相同的副本」，同时 `setups.renameImageStyle(旧名, 新名)` 还把卡设置里指向内置名的引用一并改掉。实际等于「另存为 + 误改卡引用」，而「删除预设」本来就按 `own` 置灰，两处不一致。

修法只在 `ImageList.kt`：`PresetActionsSheet` 的「重命名」也按 `own` 置灰；`confirmName` 的 RENAME 在 `!own || name == style.name` 时直接返回，去掉 else 兜底，只走 `renameStyle`。内置预设改过任意设置会被 `PaintingSettings` 的即存 effect 落成同名自建项，那时重命名、删除自然可用，不需要给内置项另做一套改名机制。顺手删掉 CHANGELOG 里重复的一句「图库顶栏显示占用并可以清理孤立图片」。

**验证**：800 条 JVM 单测 0 失败、`lintDebug` 0 error（10 条旧警告）。模拟器实测：选中未改动的内置「厚涂」，⋮ 面板里「重命名」「删除预设」两格 `enabled=false`、其余六格 `enabled=true`；切到自建「Trip」后两格都 `enabled=true`，重命名没被误伤。

### 7.33 ⋮ 就地展开，预设菜单收口（2026-11-10 15:00–15:20）

**用户反馈**：「我点的是三个点，请你从三个点那里展开呀，为什么也要做成下沉的抽屉，这类抽屉做的太多了」；「复制也放管理里面」「不要出现导出全部，只留导入，导出，删除」「删除要二次确认」「不要写危险操作这四个字」「不要纯抄别人的结构」；补充「另存为指的是我会换个名字存，不改之前的保存呀」。另要求全项目检查同类「点在上、结果从下冒出来」的交互。

**改法（`ImageList.kt`）**：
- 删掉 `PresetActionsSheet` / `ActionTile` / `SpacerTile` 和那一层 `BottomSheet`，⋮ 换成 `PresetActionsMenu`：`Box { IconAction(MoreVert); DropdownMenu(...) }`，菜单贴着锚点展开。项目里 `ChatScreen` 顶栏 ⋮、`Kit.kt` 的 `SheetTitle` / `RowMenu` 早就是这个范式，预设页此前是唯一例外。
- 顶部「复制预设」图标撤掉，复制进菜单。8 项平铺、无分组标题，不照搬参考项目的「预设管理 / 导入与导出 / 危险操作」三组九宫格；只在删除前留一条分隔线并标红。
- 「导出当前 / 导出全部」合成「导出」，只导当前这套：`export()` 不再接 `all`；`exportStyles` 底层仍能装多套，只是 UI 不再暴露。
- 「另存为」改成真的不动之前：`saveStyle(style.copy(name = name))` 之后不再 `selectStyle(name)`，原预设内容、当前选中都不变；因为界面没变化，补一句极短回执「已存为 X」。新建仍切到新预设，重命名由 `renameStyle` 内部同步 selected。
- 删除仍走 `Confirm`（`Kit.kt:383` 是 `AlertDialog`，本来就是居中二次确认，不是底部抽屉）。

**全项目同类审计**（只读，未改动）：30 处 `BottomSheet` / `CappedSheet` 调用点里，「锚点在上方却从底部升起」的还有 5 处，按不直观程度：
1. `ChatScreen.kt:367` 顶栏 ⋮「阅读排版」→ `ReadingSheet.kt:39`（4 个设置项，一屏完）；同一面板另有 `GeneralPanel.kt:184` 列表行入口。
2. `CardLibraryScreen.kt:571` 世界书页首行「对话世界书」→ `ChatBookSheet.kt:94`「选一个对话」短列表。
3. `CardLibraryScreen.kt:598` 世界书列表行 → `:634`「挂到哪些卡」勾选列表（多选，就地菜单点一项就关，不适合直接照搬）。
4. `ChatScreen.kt:382` 顶栏 ⋮「用量」→ `RoundStats.kt:84` 一屏用量明细（另有 `ChatScreen.kt:499` 正文末尾 pill 这个天然底部入口）。
5. `ServiceList.kt:276` → `:174` `VendorSheet`（底部抽屉里再叠一层短选择列表）。

其余内容型（长表单 / 键盘输入 / 长列表 / 大图）和锚点本就在底部的，从底部出合理。第 1、2 处适合改成锚点就地展开或居中弹窗，第 3 处多选要另定交互；本轮按「先检查」只列清单、未动。

**验证**：800 条 JVM 单测 0 失败、`lintDebug` 0 error（10 条旧警告）。模拟器实测：⋮ 点开后菜单从 y≈506 就地展开（⋮ 在 y≈385），8 项文案与启用态正确，无「导出全部」、无分组标题；另存为前 8 套、选中「Trip 副本 副本」，另存后 9 套、选中与页面顶部都仍是「Trip 副本 副本」；删除弹出居中「删除预设「…」？ / 取消 / 删除」确认框，取消后预设没少。
