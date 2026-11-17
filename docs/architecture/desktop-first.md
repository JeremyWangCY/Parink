# GoRP 桌面优先架构

## 决策

GoRP 采用同仓库、多模块的桌面优先路线：

- `core/`：Rust 共享核心。领域模型、SQLite、事务、卡片解析、提示词装配、模型协议与可移植文件格式。
- `desktop/`：Tauri 2 + React + TypeScript。Windows 是第一目标平台，使用独立桌面 UI。
- `app/`：现有 Android 客户端暂时保留。后续通过 Rust JNI 逐步接入 `core`，Compose UI 继续按手机交互设计，不与桌面共用页面。

选择 Tauri 2 而不是把手机 Compose 页面搬到桌面，是为了同时获得 Rust 跨平台核心、桌面 Web 调试效率和独立前端技术栈。参考 TauriTavern / ElecKoi 时只借鉴架构与机制，不复制其 AGPL-3.0 代码。

## 不做的事

- 不把 Android WebView 或手机页面嵌入桌面窗口。
- 不以移动端路由、底部弹窗和单列导航作为桌面主界面。
- 不在第一阶段迁移或删除现有 Android 文件。
- 不让桌面与 Android 分别发展出不同的数据格式和生成语义。

## 桌面信息架构

桌面以三栏工作区为默认布局：

1. 左栏：角色卡、对话、搜索、新建与导入。
2. 中栏：当前对话、楼层导航、流式生成、输入区和按需打开的工具弹层。
3. 右栏：状态、变量、记录表、提示词检查、生成阶段与运行日志。

设置、卡库管理、工作台和导入导出拥有桌面页面或多窗格弹层。键盘快捷键、鼠标菜单、窗口尺寸记忆和可折叠侧栏是一等能力。小窗口只压缩布局，不退化为手机 UI。

## 共享核心边界

`core` 不依赖 Tauri 或 Android，允许在 Windows、Linux、macOS 和 Android JNI 下运行：

- SillyTavern V1/V2/V3 卡片字段投影，原始 JSON 始终保留。
- 与 Android Room 对齐的 `cards / chats / messages` 数据模型。
- 显示分页与全历史提示词分离：UI 可以分页，提示词不得因显示分页而丢历史。
- 用户消息、生成回复、swipe、重新生成和分支通过事务提交。
- 重新生成成功前保留旧当前版本；新正文提交时把旧版本保留进 swipes。
- OpenAI 兼容 SSE、取消、部分正文落库和重试边界。
- 卡片和对话文件先写临时文件再原子替换；数据库与文件不做跨存储的伪事务承诺。

Tauri 命令只负责平台适配、事件和窗口生命周期，不复制领域规则。

## 功能对齐清单

状态分为：已接入共享核心、桌面已适配、仅 Android 保留。PR 描述必须更新实际状态，不把页面占位当成功能完成。

| 能力 | 目标行为 |
|---|---|
| 卡库 | 导入、列表、搜索、原始卡读取、封面、删除、标签与多开场 |
| 对话 | 新建、重命名、删除、最近列表、楼前翻页、楼内搜索、转小说 |
| 生成 | 多服务模型、全历史提示词、流式、停止、重试、重生成、swipe |
| 分支 | 从楼层复制分支、查看关系、导出完整历史 |
| 预设 | 提示词、前后历史、预算、深度、正则和脚本层 |
| 状态 | 逐楼变量、记录表、全局变量、楼层日志、历史版本 |
| 长期记忆 | 世界书、关键词、影响、持续时间、纪要和按需历史查询 |
| 媒体 | 图库、正文插图、多服务配图、图片生成参数 |
| 工具 | 卡内工具、MCP、骰子、联网、思考过程和工具轨迹 |
| 工作台 | 改写预设、分阶段运行、状态恢复、提示词与卡片产物 |
| 设置 | 用户、界面、阅读、服务、定价、插件、备份和诊断 |

## 跨平台备份格式

Windows 和 Android 使用同一个 ZIP，而不是各自的私有备份：

- `gorp-backup.json`：Android 原版恢复的入口标记。
- `databases/gorp.db`：按 Android Room 2 版 schema、索引名、`user_version=2` 和 `room_master_table` identity hash 生成的兼容数据库。
- `files/`：角色卡原始 JSON、Android 使用的 `cover`、桌面 `cover.png`、图片和其他私有文件。
- `files/gorp-desktop-docs.json`：桌面专属预设、记录表、记忆、设置与模型配置的副本；Android 不读，但随 ZIP 保留，再次回到 Windows 时可恢复，避免跨端往返丢失。
- `gorp-snapshot.json`：桌面完整快照，保留预设、表格、记忆、设置等桌面扩展数据。

Windows 导出后可直接放入 Android 原版“从备份恢复”；Android 原版导出的同一个 `.zip` 可在 Windows 整库恢复。桌面恢复优先读快照，没有快照时从 Android SQLite 建立临时 Store 再恢复；旧 `.gorpbackup` 继续兼容。恢复是整库替换，不是追加合并。

## 验证要求

- Rust：卡片 V1/V2/V3、事务回滚、swipe 保留、全历史分页边界、SSE 分片。
- 前端：生成状态 reducer、事件去重、键盘操作、长列表分页。
- Windows：`npm run build`、`cargo test`、`cargo check`、`npm run tauri build`。
- 后续 Android：JNI 契约测试和现有 Gradle 测试，不因桌面改动跳过。

真实 API 密钥由平台安全存储负责，不写 SQLite、日志或仓库。Windows 第一阶段使用系统凭据库，Android 后续使用 Keystore 适配。

## 已完成的 Windows 验证（2026-11-16）

- Rust 核心 33 项测试通过：卡片解析、PNG 卡、世界书、完整历史分页边界、swipe、Android v1 迁移、fragmented SSE、三种协议解析、预设、宏、MVU、记录表、长期记忆、正则脚本、骰子、写作 Skill、正文评审、剧情工具、EPUB 小说、跨平台备份结构和 Android 无快照 ZIP 恢复。
- `cargo check --workspace --all-targets` 通过。
- `cargo clippy --workspace --all-targets -- -D warnings` 尚未通过：核心层仍有 17 条历史 clippy 提示，本轮未全部修完。
- 前端 TypeScript 与 Vite 生产构建通过（1597 个模块，JS 约 348 KB、CSS 约 52 KB）。
- `npm run tauri build` 通过，产出 `GoRP Studio_0.1.0_x64-setup.exe`。
- release 程序冒烟启动：窗口标题 `GoRP Studio`，进程响应正常，首次启动创建 `%APPDATA%\dev.gorp.desktop\gorp.db`。
- 未完成：使用真实 API Key 的端到端生成、用户手动导入真实角色卡的 GUI 走查、真实 Windows ↔ Android 备份互换的界面点击验收。上述项目不得写成已验证。
