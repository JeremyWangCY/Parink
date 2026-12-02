# 术语表（GLOSSARY）

代码、界面与文档里同时出现的词，按一句话定义 + 实现位置给出。改动这些概念前先看实现文件，不要只按界面文案猜语义。

## 会话与生成

- **楼层（floor）**：一条消息在会话里的位置，可回溯、可分支。实现：`core/src/model.rs`（`Message.seq` / `ChatSummary.floors`），界面渲染在 `desktop/src/components/ChatView.tsx`。
- **swipe**：同一楼层的多个生成候选；重新生成时旧正文保留为一个 swipe，可来回切。实现：`core/src/model.rs`（`Message.swipes` / `swipe_id`、`SwipeVersion`），前端 `desktop/src/lib/swipeGuard.ts`。
- **回溯（rewind）**：回到较早楼层继续生成，其后的楼层被截断或保留为分支。实现：`core/src/threads.rs`（`rewind()`）；阅读视图 `desktop/src/components/HistoryReader.tsx`。
- **多阶段生成**：plan → write → review 等分阶段调用模型，阶段各自记账。实现：`core/src/story.rs`、`core/src/review.rs`、`core/src/usage.rs`。

## 素材

- **角色卡（card）**：V1 / V2 / CCv3 三种格式的角色定义，含开场白、示例对话与内嵌世界书。实现：`core/src/card.rs`；卡文件读写 `core/src/card_file.rs`。
- **世界书（worldbook）**：按关键词/正则触发的设定条目集合。触发匹配在 `core/src/worldbook.rs`，文件导入导出与目录管理在 `core/src/worldbooks.rs`，检索选条 `core/src/booktools.rs`。
- **预设（preset）**：提示词条目顺序（`prompt_order`）与采样参数，兼容 SillyTavern 对话补全预设 JSON。实现：`core/src/preset.rs`。
- **正则脚本**：读卡内 `extensions.regex_scripts`（ST 字段名）在渲染/发送前做替换。实现：`core/src/regex_scripts.rs`。
- **宏（macro）与 EJS**：提示词里的 `{{…}}` 变量与 `<% %>` 模板。实现：`core/src/macros.rs`、`core/src/ejs.rs`。

## 记忆

- **记录表（sheet）**：SQLite 里按表结构维护的剧情数据（主角信息、任务、地图等），由模型按模板填表。实现：`core/src/sheets.rs`。
- **纪要（chronicle）**：定期生成的剧情摘要行，导出切章也用它。实现：`core/src/memory.rs`。
- **MVU**：变量状态机，驱动卡内数值随剧情变化。实现：`core/src/mvu.rs`。
- **状态包（state bundle）**：导出/移植时打包的变量与表格快照。实现：`core/src/state_bundle.rs`。

## 交互与扩展

- **检定（dice check）**：COC 风格 d100 检定，把属性值与难度换算成成功等级；结果会拼进玩家输入交给模型。通用实现 `core/src/dice.rs`，对齐 Android 原版的完整规则在 `core/src/acu_dice.rs`。
- **工作台（workbench）**：独立 Agent 流程，用来分析与改造角色卡 / 预设 / 世界书 / 记录表，多步执行并带固定验收项。实现：`core/src/booktools.rs`，界面 `desktop/src/components/Workbench.tsx`。
- **插件（plugin）**：单个 `.js` 文件，带 `/*@parink {…} */` 清单头，可挂工具与界面钩子。实现：`core/src/plugin_manifest.rs`，文档 `docs/PLUGIN_SDK.md`。
- **web 桥**：桌面进程内起的 `127.0.0.1` HTTP/SSE 服务，让浏览器里的前端调用同一批命令。实现：`desktop/src-tauri/src/webserve.rs`，文档 `docs/web-bridge.md`。
