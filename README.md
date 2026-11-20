# GoRP

基于 **Rust 领域核心（`core/`）+ Tauri 2 / React 桌面端（`desktop/`）** 的角色扮演客户端：支持 SillyTavern V1/V2/CCv3 角色卡、世界书、预设、MVU 变量、EJS 模板、正则与 HTML/脚本交互面板、Agent 工作台改造、多阶段生成、记录表、插图与骰子检定。

> 原生 Kotlin Android 旧版已完整迁移至 Rust 核心并归档于 Git 标签 `archive/kotlin-android`；后续 Android 端同样复用 `core/`。

## 目录结构

| 目录 | 内容 |
|---|---|
| `core/` | 跨平台 Rust 领域核心：卡片/世界书/预设解析、宏与 EJS 引擎、MVU 状态机、正则引擎、记录表与纪要、SQLite 存储、OpenAI / Claude / Gemini 流式与 Tool-Calling 客户端、骰子、插图、备份与旧 Android 备份包兼容导入 |
| `desktop/` | Tauri 2 + React + TypeScript 桌面客户端：对话与楼层渲染、工作台改造 Agent、角色卡工作室、世界书/预设/插件/模型/记忆/插图/骰子管理 |
| `docs/` | 架构设计、功能对齐清单与 CI 说明 |

## 快速启动与验证

```powershell
# 启动桌面端开发模式
cd desktop
npm ci
npm run tauri dev
```

前端轻量检查（版本一致性 + `tsc` + `vitest`）：

```bash
npm run check --prefix desktop
```

Rust 核心与桌面端后端全量检查：

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

Windows NSIS 安装包构建与全量 CI 见 `.github/workflows/desktop.yml` 与 `docs/ci.md`。

## 开发约定

1. **不靠裁剪上文省资源**：长对话在显示层分页，提示词装配优先保留完整上下文语义。
2. **密钥与真实测试夹具不进仓库**：API Key 走系统钥匙串，真实角色卡/预设/密钥表格不纳入 Git 追踪；测试使用合成数据或隔离临时目录。
3. **兼容老数据**：保留 `core/src/backup.rs` 对旧版 Android 备份包的导入兼容。
4. **参考项目只参考思路，不搬代码**。

## 文档

- `NOTES-components.md` — 组件笔记与历史功能索引。
- `NOTES-helper-scripts.md` — 酒馆助手脚本层接口与沙箱说明。
