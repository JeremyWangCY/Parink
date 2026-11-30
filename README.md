# Parink

[English](README_EN.md) | 简体中文

基于 **Rust 领域核心（`core/`）+ Tauri 2 / React 客户端（`desktop/`）** 的原生互动小说与角色扮演客户端，支持 **Windows 桌面端**与 **Android 移动端（实验性 / Beta）**，**macOS / Linux** 规划中（Roadmap）。

## 核心能力

- **角色卡与世界书**：原生支持 V1 / V2 / CCv3 角色卡、世界书按需触发、预设管理、MVU 变量、EJS 模板、正则脚本与 HTML 交互面板
- **智能工作台**：独立 Agent 工作台，辅助分析与改造角色卡、世界书、预设与记录表
- **多阶段生成与记忆系统**：支持 OpenAI / Claude / Gemini 流式与工具调用、SQLite 结构化记录表、剧情纪要与多楼层回溯/分支
- **拓展与导出**：内置骰子检定、插图生成与管理、单文件插件扩展、纯小说 / 实录 EPUB（含文中插图与默认图片压缩）与 TXT 导出、跨端备份

## 目录结构

| 目录 | 内容 |
|---|---|
| `core/` | 跨平台 Rust 领域核心：角色卡/世界书/预设解析、宏与 EJS 引擎、MVU 状态机、正则引擎、SQLite 记录表与纪要、存储与事务、多模型客户端、骰子、插图、小说导出与备份 |
| `desktop/` | Tauri 2 + React + TypeScript 跨端界面（桌面端 & Android）：对话与楼层渲染、独立工作台、角色卡工作室、世界书/预设/插件/模型/记忆/插图/骰子管理 |
| `docs/` | 架构说明、插件开发文档、沙箱边界、UIA 调试与 CI 说明 |

## 快速启动与验证

```powershell
# 启动桌面端开发模式
cd desktop
npm ci
npm run tauri dev
```

前端检查（版本一致性 + `tsc` + `vitest`）：

```bash
npm run check --prefix desktop
```

Rust 核心与后端全量检查：

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

桌面端与 Android 构建流程见 [.github/workflows/desktop.yml](.github/workflows/desktop.yml)、[.github/workflows/android.yml](.github/workflows/android.yml) 与 [docs/ci.md](docs/ci.md)。

## 版本升级与标识迁移

应用标识已从 `dev.gorp.desktop` 换成 `dev.parink.app`：Windows 首次启动会自动搬迁数据目录与系统钥匙串，旧目录原样保留可回滚；Android 因包名变更属于全新安装，换装前请先在旧版本里导出备份。详见 [docs/identifier-migration.md](docs/identifier-migration.md)。

## 许可证

本项目基于 [MIT License](LICENSE) 开源。
