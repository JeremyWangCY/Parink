# Parink 桌面优先架构

## 决策

Parink 采用同仓库、多模块的桌面优先路线：

- `core/`：Rust 共享核心。领域模型、SQLite、事务、卡片解析、提示词装配、模型协议与可移植文件格式。
- `desktop/`：Tauri 2 + React + TypeScript。Windows 是第一目标平台，使用独立桌面 UI，并适配移动视口。

## 桌面信息架构

桌面以三栏工作区为默认布局：

1. 左栏：角色卡、对话、搜索、新建与导入。
2. 中栏：当前对话、楼层导航、流式生成、输入区和按需打开的工具弹层。
3. 右栏：状态、变量、记录表、提示词检查、生成阶段与运行日志。

设置、卡库管理、工作台和导入导出拥有独立桌面页面或多窗格弹层。键盘快捷键、鼠标菜单、窗口尺寸记忆和可折叠侧栏是一等能力。

## 共享核心边界

`core` 不依赖 Tauri 或特定宿主平台，允许在 Windows、Linux、macOS 和 Android 下运行：

- V1/V2/CCv3 卡片字段投影，原始 JSON 始终保留。
- 统一的 `cards / chats / messages` SQLite 数据模型。
- 显示分页与全历史提示词分离：UI 可以分页，提示词不得因显示分页而丢历史。
- 用户消息、生成回复、swipe、重新生成和分支通过事务提交。
- 重新生成成功前保留旧当前版本；新正文提交时把旧版本保留进 swipes。
- OpenAI / Claude / Gemini 兼容 SSE、取消、部分正文落库和重试边界。
- 卡片和对话文件先写临时文件再原子替换。

Tauri 命令只负责平台适配、事件和窗口生命周期，不复制领域规则。

## 跨平台备份格式

桌面端与移动端使用同一个 `.zip` 备份包：

- `parink-backup.json`：跨端恢复入口标记；同时仍写旧名 `gorp-backup.json`，因为 Android 原版 App 的恢复入口只认旧名。
- `databases/gorp.db`：SQLite 主数据库。`gorp.db` 是历史磁盘文件名（含 `-wal` / `-shm` / `-journal`），老用户磁盘上的库与 Android 原版恢复入口都用它，属于兼容锚点，不是品牌残留。
- `files/`：角色卡原始 JSON、封面、图片与其他私有资源。
- `files/parink-desktop-docs.json` 与 `parink-snapshot.json`：桌面完整快照，保留预设、记录表、记忆与设置。

读取时新旧条目名都认（旧为 `gorp-backup.json` / `gorp-snapshot.json` / `gorp-desktop-docs.json`），升级前导出的包仍可导入。

## 历史内部标识

早期内部技术标识是 `gorp`，现已统一为 `parink`。仅以下位置保留 `gorp` 字样，均为兼容锚点：

- 磁盘库文件名 `gorp.db` 及其 `-wal` / `-shm` / `-journal` 后缀、备份内 `databases/gorp.db` 入口。
- 旧备份标记 `gorp-backup.json`、旧快照条目 `gorp-snapshot.json` / `gorp-desktop-docs.json`、旧 `format` 字符串 `gorp-backup/1`。
- 旧插件清单标记 `/*@gorp`、旧预设宏 `{{gorp_*}}`、旧 `card.json` 扩展键 `gorpSettings` / `gorp_settings`、jsonl 字段 `gorp_state` / `gorp_seq` / `gorp_variables`、记录表模板键 `gorpKeywordColumns` / `gorpActiveFilter`、Android 交换包 `gorp-selective`。
- Android 原版类名 `dev.gorp.app.chat.*`（只在注释里作为历史来源说明）。
- 已迁移的旧应用标识：Tauri identifier `dev.gorp.desktop` 与系统钥匙串 service `dev.gorp.GoRP`。两者现在只作为迁移的读取源保留，新值统一为 `dev.parink.app`，详见 [标识迁移](../identifier-migration.md)。
- 密钥文件魔数 `GRPKEY1` 的字节值。

真实 API 密钥由平台安全存储（系统钥匙串）负责，不写 SQLite、日志或仓库。
