# GoRP 桌面端 Kotlin 对齐计划

更新：2026-11-16  
工作树：`C:\Users\Laptop\GoRP-optimize`  
参考实现：`C:\Users\Laptop\GoRP`（Android Kotlin，只读）

## 0. 原则

1. 桌面端不是手机页面的放大版：采用桌面三栏工作台与手札视觉，不照搬手机底部导航。
2. 功能以 Kotlin 版为契约：同一份 SQLite、同一套预设/表格/世界书/记忆/正则/API 配置语义。
3. 一个通用 `.zip` 双向恢复：Windows 导出可给 Android 恢复，Android 导出的原版 `.zip` 可在 Windows 恢复；不再拆成“Android 备份导入”。
4. 先修真实阻断，再补页面，再统一逻辑，最后端到端检查；每一步都留验证证据。
5. 不能可靠迁移的数据不假装迁移：Android Keystore/密码加密的 Key 必须走显式的 Key 文件导入，不能静默丢失。

## 1. 当前已修（P0）

| 问题 | 处理 | 验证 |
|---|---|---|
| `NOT NULL constraint failed: messages.swipeId` | `core/src/store.rs` 的三处消息插入显式写 `swipeId=0`：建对话开场白、提交 assistant 回复、通用 `insert_message` | 新增 Android Room schema 回归测试 `inserts_into_android_room_messages_without_swipe_default`；`cargo test -p gorp-core` 34/34 |
| 首页/无对话时找不到填 API 的地方 | 左侧品牌栏新增全局设置齿轮；设置内“模型”页有文本 API Key，“插图”页有生图 API Key | 首页截图可见齿轮；模型/插图字段在设置中心 |
| 桌面图标不是浅黄手札 | 用 Android 实际自适应图标的前景/背景重生成全套 Windows PNG/ICO/Store 图标，旧图标备份在 `desktop/src-tauri/icons-before-notebook` | 图标预览为暖米色手札 + 赭红书签 |
| 桌面视觉偏冷、不像手札 | 把深色主题改为“台灯夜读”暖褐 + 陶土强调色，正文改为宋体栈；浅色主题保留纸张色方向 | 重新构建并截图检查 |

## 2. 逐项验收矩阵（历史需求 → 当前状态）

状态定义：`完成`=桌面已有且可操作；`部分`=有入口/有核心但缺交互或边界；`未做`=当前桌面没有对应实现。

| # | 历史要求 | 当前 | 证据/缺口 |
|---|---|---|---|
| 1 | 四套风格稿后选手札 | 部分 | 桌面已有暖褐/陶土方向，但尚无纸张点阵、胶带、手写批注等完整手札元素 |
| 2 | 四条硬性设计约束（单强调色、4 级字号、少用全大写/斜体/等宽、去发光毛玻璃嵌套卡） | 部分 | 颜色已收为陶土；仍需逐页清点字号、全大写 eyebrow、嵌套卡与阴影 |
| 3 | 删除壁纸取色 | 待核 | 桌面未见壁纸取色入口；需确认确实没有残留 |
| 4 | 角色卡导入/导出/改造卡 | 完成 | `import_card`、`export_card`、`CardStudio`、字段/扩展/世界书编辑 |
| 5 | 预设 prompt_order、采样、正则、原始 JSON | 完成 | `SettingsCenter` 预设页，启停/排序/采样/raw |
| 6 | 世界书扫描深度、token 预算、递归 | 完成 | `update_card_book` 与 `CardStudio` |
| 7 | MVU/TavernDB 表格、DDL、SQL 填表、keyed/periodic | 完成 | `SettingsCenter` 表格页、`run_table_sql`、`mvu.rs`、`sheets.rs` |
| 8 | 纪要不做独立总结阶段，归入变量填表；每 N 层更新 | 部分/待核 | 桌面同时存在 `settle_variables` 与 `summarize_memory`；需按 Kotlin `Stages.kt`/`TableSchedule.kt` 统一阶段顺序与周期 |
| 9 | `z插图.json` 作为内置 NAI V5 提示词插件 | 未做 | 当前无 NAI/`z插图` 资源与插件入口 |
| 10 | NAI 镜像 API（st-chatu8 三层容错、候选地址、返回解析） | 未做 | `core/src/imagegen.rs` 仅 OpenAI 兼容 `b64_json`/URL |
| 11 | 插图默认展开 | 未做 | `IllustrationStrip` 只在消息下显示选中图，无展开详情 |
| 12 | 插图四操作：重新生成/下载/查看参数/删除（删除二次确认） | 未做 | 只有“配图/重画”，无下载、参数、删除 |
| 13 | 左右滑查看同槽历史图并挑一张 | 未做 | 只渲染 `selected=true`，后端无“选为当前”命令 |
| 14 | 插图显示不全修复 | 待核 | 需在展开态检查图片容器高度/裁切 |
| 15 | 工作台抽屉顶部显示不全 | 待核 | 桌面 `Workbench` 自绘，需截图检查 |
| 16 | 重新设计所有图标 | 部分 | 应用图标已换；界面仍大量使用 Lucide 通用图标，未做手札线条图标集 |
| 17 | App 图标 | 完成 | 全套 Windows 图标已由 Android 浅黄手札图标生成 |
| 18 | NAI Key 可用性测试 | 未做 | 无 NAI probe；当前只有 OpenAI 兼容 `test_profile` |
| 19 | 导出所有设置/文本/插图/API，可勾选 | 部分 | 已有通用整包 `.zip`；API 配置/模型已支持逐项勾选并可选 `keys.enc`，导出结构为 Android `gorp-selective`；设置/文本/插图仍未分项 |
| 20 | 自测并修不顺手的点 | 进行中 | 已有 Rust 测试与首页/设置截图；聊天插入尚未完成 UI 点击复验 |
| 21 | 桌面端不复用手机 UI | 完成 | 三栏桌面布局，非手机页面 |
| 22 | 桌面名称 GoRP | 完成 | 窗口/标题/品牌均为 GoRP |
| 23 | 复用 Android 实际图标 | 完成 | 见 P0 |
| 24 | 桌面与 Kotlin 功能完整对齐 | 未完成 | 见下方缺口清单 |
| 25 | 单一通用 zip 双向备份 | 完成 | `export_backup`/`restore_backup`，文案明确不再区分 Android/桌面备份 |
| 26 | 迁移模拟器 Kotlin 数据（卡/预设/API/生图/改造卡） | 部分 | 卡、对话、预设、设置、生图 endpoint 已迁；文本/生图 Key 仍为 Android 加密态，Windows 凭据库为空 |
| 27 | 设置体验与 Kotlin 一致 | 部分 | 设置页已有模型/预设/表格/插图/写作/插件/用户/通用/图库；缺服务多配置细节、Key 文件导入、部分面板行为 |

## 3. 与 Kotlin 版的主要功能缺口

按 Kotlin 源码模块归类：

- 插图：`Illustrator.kt`、`IllustrationPages.kt`、`IllustrationViewer.kt`、`ImageClient.kt`、`NovelAi.kt`、`ImageOptions.kt`、`ImageReferences.kt`、`ImagePad.kt`。
- 插件：`plugin/PluginHost.kt`、`Plugin.kt`、`Builtin.kt`、`ImagePlugin.kt`、`WebPlugin.kt`；桌面目前只有文档级插件列表，没有 JS 宿主执行链。
- 提示词/阶段：`Stages.kt`、`PromptBuilder.kt`、`Macros.kt`、`PresetTune.kt`、`TableSchedule.kt`、`VariableQueue.kt`、`MemoryStore.kt`；需逐段对齐顺序、深度、周期更新。
- 聊天工具：`Agent.kt`、`WebTools.kt`、`Recall.kt`、`Checks.kt`、`CheckRoller.kt`、`PlanLog.kt`、`RoundStats.kt`、`PromptInspector.kt`、`TurnRail.kt`。
- 角色卡：`CardSetups.kt`、`CardProfiles.kt`、`CardFrames.kt`、`FrameBooks.kt`、`CardRegex.kt`；桌面已有基础字段/世界书，需核对 setup/profile/frame/regex 细节。
- 音频/朗读：`Speech.kt`；桌面未见 TTS 入口。
- 备份/Key：`Backup.kt`、`Transfer.kt`、`KeyVault.kt`；桌面需支持 Android `keys.enc` 密码导入，才能避免用户重复填 Key。

## 4. 分阶段执行计划

### P1 设置与数据契约（先做，风险最高）

1. 对照 `SettingsScreen.kt` 七个页面，把桌面设置页做成一一对应；每页字段列清单，逐项验证“保存 → 重启 → 仍生效”。
2. 文本模型：支持 Kotlin 的多服务/多模型配置结构（服务商、地址、模型、采样、默认选择），而不是只有一个 profile。
3. 生图：把 Kotlin `ImageSettings` 的 endpoint/model/size/style/negative/reference 等字段全部落表；保留当前已迁的 TokenRhythm 配置。
4. API Key：新增“导入 Android Key 文件（keys.enc）”入口，输入导出时设置的密码，解密后写入 Windows 凭据库；失败给出明确原因，不覆盖现有 Key。
5. 通用 `.zip`：在现有整包基础上加分项勾选（设置/文本/插图/API 配置/Key 文件），导出清单写入 manifest；恢复时按 manifest 选择性导入。
6. 验收：`cards/presets/sheets/profiles/settings` 数量与 Android 源一致；任一设置重启后仍生效；Key 导入成功可用 `test_profile` 验证。

### P2 插图完整链路

1. 消息下默认展示插图区；点击进入详情，不再只有缩略图。
2. 同槽历史记录横向分页：左/右切换、显示 `当前/总数`；新增后端 `select_illustration`，把选中项写回 `selected`。
3. 四个操作：重新生成、下载到本地、查看参数（prompt/negative/model/seed/size）、删除（二次确认）。
4. 修正容器高度/裁切，保证详情页完整显示。
5. 验收：生成 3 张同槽图 → 左右切换 → 选一张 → 关闭重开仍显示选中；删除一张后索引与文件都消失；下载文件能打开。

### P3 NAI 与内置提示词插件

1. 移植 `NovelAi.kt` 的请求/响应解析：候选地址回退、`use_new_shared_trial`、返回 zip/二进制解析、错误分类。
2. 落地 `z插图.json` 为内置 NAI V5 提示词插件，能在插图设置中查看/启用/编辑。
3. `ImagePlugin` 与插图生成阶段对接：正文 → 提示词 → NAI 请求 → 图片记录。
4. 验收：用镜像地址和用户已有 Key 实测一张；失败时显示 HTTP/解析层具体原因，不误报“Key 无效”。

### P4 插件宿主与生成阶段统一

1. 实现 Rust/JS 插件宿主：`run_plugin`、`plugin_result`、prompt/reply 链，支持 Android 内置插件的最小契约。
2. 对齐 `Stages.kt`/`TableSchedule.kt`：变量填表阶段生成纪要，不另开总结阶段；按 N 层周期更新。
3. 补齐 `Agent/WebTools/Recall/Checks/PlanLog/RoundStats/PromptInspector` 的桌面入口。
4. 验收：同一预设 + 同一表格，在 Android/桌面导出的 prompt 预览阶段顺序一致；纪要只出现在填表阶段。

### P5 视觉与交互收口

1. 手札元素：暖纸/点阵、胶带、赭红书签、手写批注；深色为“台灯夜读”暖褐。
2. 四条硬性约束逐页验收：单强调色、4 级字号、减少全大写/斜体/等宽、去发光/毛玻璃/嵌套卡。
3. 桌面图标集：把通用 Lucide 图标替换为与手札一致的自绘线条图标（至少导航、导入/导出、发送、插图、设置）。
4. 宽屏三栏检查：侧栏、正文、Inspector 在 1280/1440/1920 下无溢出、无遮挡；工作台抽屉顶部完整。

### P6 全量检查

1. Rust：`cargo test --workspace`。
2. 前端：`tsc --noEmit` + `vite build`。
3. 数据：Android DB 副本与桌面 DB 的 cards/chats/messages/presets/sheets/profiles 计数比对；`integrity_check=ok`。
4. UI：新建对话→发消息→收到回复→切 swipe→重新生成→配图→切历史图→删除→导出→恢复；截图留证。
5. 安装包：重新构建 NSIS，安装后检查图标、首页设置入口、API Key 保存、数据库插入。
6. 输出验收报告：每项 `完成/部分/未做`，未做项写明阻塞原因，不写“应该可以”。

## 5. 本轮下一步

先做 P1 的“设置页字段清单 + Key 文件导入”与 P2 的插图历史/四操作；这两块直接决定“能不能正常测试”和“体验是否像 Kotlin 版”。P1/P2 完成后再动 P3/P4，避免在没有可测 Key 和插图链路时空转。

## 6. 已落地进度（2026-11-16 下午）

- 设置入口：左侧栏新增带文字的“设置与 API Key”，不再依赖对话页齿轮；模型页字段名改为“文本 API Key”，插图页新增“生图 API Key”保存按钮、接口地址与生图模型。
- 模型配置：设置打开时自动载入已有 TokenRhythm 配置，不再默认落在空白“新配置”表单。
- 设置持久化：补全 `settings_bundle` 白名单，生图接口/模型/尺寸/风格、插图配置、写作、插件、阅读等已保存值重新打开设置后可见；此前这些字段会显示默认值或空白。
- 插图：消息下默认显示插图舞台，支持同槽左右翻页、当前序号、重新生成、下载、参数、删除（二次确认）；新增 `select_illustration` 把当前选择写回索引。
- Key 文件导入：新增 `core/src/keyvault.rs`，按 Kotlin `KeyVault.kt` 的 `GRPKEY1` + PBKDF2-HMAC-SHA256(210000) + AES-256-GCM 格式解密；设置-模型页新增“导入 Android Key 文件”，解密后写入 Windows 凭据库，已有 Key 不覆盖。跨语言验证：Rust 生成密文，用 Java 标准 AES-GCM/PBKDF2 成功解出同一份明文。
- 凭据持久化：修复 `keyring` 未启用 `windows-native`、实际退回内存 mock 的问题；此前文本/生图 Key 在进程重启后即丢失。现改为真正的 Windows Credential Manager。
- 验证证据：设置页增加“凭据库已保存 Key / 还没有 Key”状态。测试 `keys.enc` 导入后重启 App，状态仍为“已保存”；删除测试凭据后重启，状态回到“还没有 Key”。测试用假 Key 已清理，未写入数据库。
- 仍未做：`keys.enc` 导入仍只在当前选中的文本模型没有 Key 时写入第一个服务 Key；多服务映射 UI、设置/文本/插图类别的分项勾选仍待补；本次先打通 API 配置与 Key 的选择性分享。
- API 分项分享：新增 `desktop/src-tauri/src/api_transfer.rs` 的 `export_api_bundle` / `import_api_bundle`。导出写 Android `gorp-selective` 清单与 `api/services.json`，按勾选的配置生成服务/模型条目；勾选“包含 API Key”时用密码加密成与 Kotlin `KeyVault` 兼容的 `keys.enc`。导入可读同一格式，支持从 Android 或另一台 Windows 合并配置并写 Key。
- 验证：界面勾选 1 个配置导出得到 `gorp-export.json` + `api/services.json`（0.9 KB），`api` 类别计数/条目/ SHA-256 均正确；再通过界面导入同一文件，提示“已导入 1 个服务、1 个模型”。这证明桌面→Android 的 API/Key 分享包结构可用；插件、预设等其余类别仍走整库 zip。
- UI 实测：已从首页点角色卡 → 新建对话 → 输入并发送“测试消息：数据库插入”；数据库新增 `opening` 与 `user` 两条，`swipeId` 均为 0，`integrity_check=ok`。
- 仍待做：P1 的设置/文本/插图分项勾选、P2 的详情大图/显示边界检查、P3 NAI/`z插图`、P4 插件宿主与阶段统一、P5 图标集与逐页设计约束、P6 全量验收。

## 7. 最新进度（2026-11-16 晚）

- 模型页按 Kotlin `Service` 语义重构：`ModelProfile` 增加 `serviceId/serviceName/size/style/voice`；同一服务下多个模型共用 `service:<serviceId>` 的 Key，正文/填表/审稿都从这里取。
- 生图与语音服务也收进模型页：`image:<serviceId>`、`tts:<serviceId>` 各自独立 Key；插图页、图库页只选服务，不再出现地址/模型/Key；删除了跨服务回退 `image-service`，避免切服务时发错 Key。
- 移除模型页的 `gorp-selective` API-only 分享面板；全量导入导出统一在「设置 → 关于」，导出的单个 zip 带角色卡、对话、插图、预设、表格、记忆、插件、Skill、API 配置和 `keys.enc`。
- 五阶段内置 Skill（write/review/plan/update/image）已移植并可在写作页按阶段开关；TTS 朗读新增 OpenAI 兼容、Gemini、MiniMax 三种请求，朗读按钮在每条角色回复下。
- NAI 4.5/5 请求构造、镜像候选、zip/JSON/PNG 解码与 4 条单测已通过 `cargo test -p gorp-core`（41/41）。
- 前端 `npm run build` 通过；`profiles` 表已在本机 DB 上补齐 service 列并回填，`integrity_check=ok`。
- 仍阻塞：本机 rustc 编译 `windows 0.62.2` 时 `STATUS_STACK_BUFFER_OVERRUN`。已尝试 `[patch.crates-io] windows = 0.61.3` 绕开，结果见 `.check-windows61.log`；若仍失败，安装包无法重出，需换工具链或换机器编译。
- NAI 真实出图仍受 `image.novelai.net` TCP 超时阻塞，没有测试图；TTS 需要用户在模型页登记语音服务并保存独立 Key 后才能实测。
## 8. 构建与实测结果（2026-11-16 18:30）

- 构建环境已打通：本机 rustc 1.99 在大 crate 上 `memory allocation failed / STATUS_STACK_BUFFER_OVERRUN`。用 Rust 1.91.0 MSVC + 单 codegen unit + opt-level 1 + 增大 PE 栈的 rustc 包装器，成功编译并打出 NSIS。
- 新包：`target/release/bundle/nsis/GoRP_0.1.0_x64-setup.exe`，3,868,686 字节，2026-11-16 18:29。
- 已实测：新 exe 启动窗口标题 `GoRP`；`profiles` 13 列迁移完成；模型页按服务分组显示，凭据状态“已保存 Key”；底部“测试连接”返回“连通成功，模型回复：OK”。
- 已实测：关于页导出全量备份成功，得到 28.7 MB zip，36 个条目、无重名，含 `gorp-snapshot.json`、`files/presets/Izumi.json`、`keys.enc`；修复了同名预设导致 zip 重名失败的问题。
- NAI 仍未实测：`image.novelai.net:443` 连接拒绝（curl exit 7），本机无可用代理；NAI Key 已写入 `image:novelai-default.dev.gorp.GoRP`（136 字节）。
- TTS 代码已编译，但 `tts_services` 仍为空，需要用户在模型页登记语音服务并单独保存 TTS Key 后才能实测。
- 临时测试文件：`GoRP-test-backup-final.zip` 在聊天目录；旧的可删。
## 9. 2026-11-16 晚补强

- 修复同服务 Key 不同步：保存模型 Key 时，除写入 `service:<serviceId>` 外，同步该服务下所有模型的 `profile:<modelId>` 凭据；新模型保存时也写自己。与 Kotlin `Service` 共用连接 Key 的语义一致。
- 模型页生图/语音服务卡片新增“凭据库已保存 Key / 未填 Key”状态，保存后立即刷新。
- 全量恢复实测：用 `GoRP-test-backup-final.zip` 在关于页恢复，重新载入后 cards=3、chats=1、messages=3、profiles=1，`integrity_check=ok`；`image_services`、默认 `novelai-default` 与 TTS 空列表回显一致；凭据 `profile` 98B、`service` 98B、`image:novelai-default` 136B、`image:tokenrhythm` 98B 均在。
- 仍阻塞：NAI endpoint 连接被拒；TokenRhythm `/v1/images/generations` 返回 `MODEL_NOT_AVAILABLE: gpt-image-1`，所以“基元律动生图”服务需要换成该账号实际支持的图片模型。TTS 仍无服务 Key。

## 10. 模型删除与插件宿主（2026-11-16 深夜）

- 模型页新增“删除模型”：`delete_profile` 删除 `profiles` 行与 `profile:<id>` 凭据；同服务下还有别的模型时保留 `service:<serviceId>`，只剩最后一个时才清理服务 Key。删除后重新拉取模型列表并修正当前选择。
- UI 实测：在同一 TokenRhythm 服务下新增 `del-test`，凭据自动从服务 Key 复制为 98 字节；点“删除模型”并确认后，`profiles` 回到 1 条，`profile:039a9144-...` 凭据查询不到，真实 `profile:6e38afc5-...` 与 `service:6e38afc5-...` 仍为 98 字节。测试时误改的服务名已恢复为 `TokenRhythm`。
- 外部 JS 插件宿主落地：解析 Kotlin 同款 `/*@gorp {...} */` 清单（id/name/permissions/hooks/hosts/tools），在隐藏模板沙箱运行插件源码；`prompt` 钩子在正文生成前注入备注，`reply` 钩子在落楼后执行；`fetch` 只允许清单 hosts 内的 https，`ask` 走当前模型，二者各有次数上限；`storage` 写入 `plugin_storage:<id>` 设置，`toast/input/send` 效果返回界面。
- 插件页从“配置 JSON”改为真实源码编辑：可识别清单并显示权限/钩子，保存时后端校验清单，支持“运行一次”直接看沙箱返回；Android 备份里的 `plugins/*.js` 已按 `{source}` 存储，可直接加载。
- 仍未验证：`run_plugin` 的完整 UI 冒烟（保存 smoke-test 后点运行一次），以及带 prompt/reply 钩子的真实生成轮次。
- 仍阻塞：NAI `image.novelai.net:443` 连接拒绝；TTS 无服务 Key；TokenRhythm `gpt-image-1` 不被服务端支持。
- 插件 UI 实测：保存 `smoke-test`（permissions=storage/prompt，hooks=prompt）成功；点“运行一次”返回 `{done:true, ok:true, result:"这是插件的提示词备注：保持角色语气。", effects:[{type:"toast",text:"插件已运行 1 次"}], storage:{runs:1}}`，第二次运行 storage 继续递增，证明沙箱、效果与 storage 都已真实工作。
- 修复对话页在最大窗口下输入框被消息列表挤出屏幕：`.chat-workspace` 补 `min-height:0 / height:100% / overflow:hidden`，消息列表内部滚动，底部输入框固定可见。
- 仍未验证：带 prompt 钩子的真实生成轮次（需要发送一条消息后核对 storage 是否递增）；NAI/TTS 仍受网络与 Key 阻塞。
- 插件 prompt 钩子真实生成实测：在怪谈社对话发送“插件钩子测试，请简短回应。”，模型返回正文；`plugin_storage:smoke-test` 从 `{"runs":1}` 变为 `{"runs":2}`，说明 prompt 钩子进入了真实生成链路，不是只运行一次按钮。
- 对话页输入框修复实测：最大化 1920×1080 后，底部输入区完整可见，消息列表在内部滚动。
- Kotlin 插件通知语义落地：`plugin.rs::notify_effects` 在手动运行、prompt、reply 三处发 `plugin-notice`；`toast` 直接显示，`input/send` 只在对话可见且清单声明 `send` 时接收，Send 在生成中丢弃，失败也发“出错：…”提示。`App.tsx` 监听事件并按 chatId 过滤，`ChatView.tsx` 用 composerRef 填入草稿并聚焦。
- 实测：插件面板“运行一次”后右下出现“冒烟测试：插件已运行 3 次”；随后在怪谈社发送消息，prompt 钩子把“插件填入：继续调查走廊”填入输入框，生成结束后仍在，提示更新为“插件已运行 4 次”。
- 内置插件页按 Kotlin Builtins 补齐“剧本”“插图”开关；“剧本”关闭后 `load_generation_features` 不再注入剧本片段。移除未实现的 MCP 开关，避免假入口。
- 阅读参数从“设置里能填但正文不生效”改为真实控件：`App.tsx` 读 `reading_font_size/line_height` 并注入 `.chat-workspace` 的 CSS 变量，`.message-content` 使用变量；关闭设置时重新读取。
- 对话页新增“阅读排版”弹层：字号/行高滑块、实时预览、A+/A-、恢复默认；改动立即写回通用设置。新增桌面“阅读模式”，隐藏侧栏与检查器，Esc 退出。
- 模型下拉从原生 select 改为可搜索的自定义选择器，按服务/模型显示，当前项打勾，底部可跳到模型设置；替代原生下拉的桌面交互。
- 实测（阅读排版）：对话页“阅读排版”弹层可开；点 A+ 后字号从 16px 变为 17px，正文与预览同步放大；`reading_font_size=17` 已写入设置，测试后已还原为 16。
- 实测（阅读模式）：点击顶栏阅读模式按钮后侧栏与检查器隐藏，正文铺满工作区；按 Esc 恢复三栏。
- 实测（模型选择器）：顶栏自定义选择器可打开，显示“TokenRhythm · deepseek-v4.1-flash-1017”、当前项打勾、搜索框与“管理模型与 Key”入口。
- 对话页新增“本对话插图库”抽屉（顶栏 Images 入口）：按当前 chatId 读取全部插图，右侧抽屉含大图预览、楼层/提示词/模型种子、缩略图选择、空状态；点遮罩或关闭按钮退出。
- 实测：怪谈社当前无插图记录，抽屉显示“0 张 · 点缩略图预览”和“还没有插图”空状态；点遮罩可关闭。缩略图/大图路径使用 `api.illustrationData(chatId,id)`，与楼层里的插图一致；真实图数据因 NAI 端点不可达未生成。
