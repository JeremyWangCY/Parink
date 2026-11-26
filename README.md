# Parink

基于 **Rust 领域核心（`core/`）+ Tauri 2 / React 桌面端（`desktop/`）** 的原生互动小说与角色扮演客户端：支持 V1/V2/CCv3 角色卡、世界书、预设、MVU 变量、EJS 模板、正则与 HTML/脚本交互面板、Agent 工作台改造（角色卡 / 世界书 / 预设 / 表格）、多阶段生成、SQLite 记录表、插图、骰子检定与纯小说 EPUB/TXT 导出。

## 目录结构

| 目录 | 内容 |
|---|---|
| `core/` | 跨平台 Rust 领域核心：角色卡/世界书/预设解析、宏与 EJS 引擎、MVU 状态机、正则引擎、SQLite 记录表与纪要、存储与事务、OpenAI / Claude / Gemini 流式与 Tool-Calling 客户端、骰子、插图、纯小说导出与跨端备份 |
| `desktop/` | Tauri 2 + React + TypeScript 桌面客户端：对话与楼层渲染、独立工作台 Agent、角色卡工作室、世界书/预设/插件/模型/记忆/插图/骰子管理 |
| `docs/` | 架构说明、沙箱边界、UIA 调试与 CI 文档 |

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
3. **跨端备份与平滑兼容**：保留跨平台 `.zip` 备份包的读写与旧版数据迁移兼容。
