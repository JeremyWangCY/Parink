# Parink

[English](README_EN.md) | 简体中文

**本地优先**的互动小说与角色扮演客户端：**Rust 领域核心（`core/`）+ Tauri 2 / React 客户端（`desktop/`）**，角色卡、世界书与预设原生支持，数据全部留在自己机器上。已发布 **Windows 桌面端**与 **Android 移动端（实验性 / Beta）**，**macOS / Linux** 规划中（Roadmap）。

## 下载

| 平台 | 产物 | 要求 |
|---|---|---|
| Windows x64 | `Parink_<version>_x64-setup.exe`（NSIS 安装包） | Windows 10 及以上；需 WebView2 Runtime（Windows 11 自带，Win10 缺失时安装包会提示） |
| Android | `Parink_<version>_arm64.apk`（v2 + v3 签名） | Android 7.0+（API 24），仅 arm64-v8a |

安装包、SHA-256 与签名指纹见 [Releases](https://github.com/JeremyWangCY/Parink/releases/latest)。macOS / Linux 尚未发布，这两个平台目前只能从源码运行（见下文「从源码运行」）。

只装应用的用户不需要读下面的源码部分，直接去 Releases 取对应平台的包即可。

## 核心能力

- **角色卡与世界书**：原生支持 V1 / V2 / CCv3 角色卡、世界书按需触发、预设管理、MVU 变量、EJS 模板、正则脚本与 HTML 交互面板
- **智能工作台**：独立 Agent 工作台，辅助分析与改造角色卡、世界书、预设与记录表
- **多阶段生成与记忆系统**：支持 OpenAI / Claude / Gemini 流式与工具调用、SQLite 结构化记录表、剧情纪要与多楼层回溯/分支
- **拓展与导出**：内置骰子检定、插图生成与管理、单文件插件扩展、纯小说 / 实录 EPUB（含文中插图与默认图片压缩）与 TXT 导出、跨端备份

### 兼容性矩阵（从别处搬过来的素材能不能直接用）

| 输入 | 支持 | 备注 |
|---|---|---|
| 角色卡 V1（PNG / JSON） | 是 | 原始 JSON 保留，不做有损改写 |
| 角色卡 V2 | 是 | 字段投影，未知键不丢 |
| 角色卡 CCv3 | 是 | 同上 |
| SillyTavern 世界书 JSON | 是 | 数组、`{ "entries": [] }`、`{ "entries": { "0": {…} } }` 三种形态都能导入；导出同样按 ST 格式写回 |
| SillyTavern 对话补全预设（JSON） | 是 | 读 `prompt_order`、提示词条目与采样参数；原始 JSON 可编辑后保存 |
| 角色卡内嵌正则脚本（ST 的 `extensions.regex_scripts`） | 是 | 直接读 ST 字段名（`findRegex` / `replaceString` / `placement` / `markdownOnly`…）；只存在酒馆全局设置里、不随卡走的脚本需要手工搬 |

## 目录结构

| 目录 | 内容 |
|---|---|
| `core/` | 跨平台 Rust 领域核心：角色卡/世界书/预设解析、宏与 EJS 引擎、MVU 状态机、正则引擎、SQLite 记录表与纪要、存储与事务、多模型客户端、骰子、插图、小说导出与备份 |
| `desktop/` | Tauri 2 + React + TypeScript 跨端界面（桌面端 & Android）：对话与楼层渲染、独立工作台、角色卡工作室、世界书/预设/插件/模型/记忆/插图/骰子管理 |
| `docs/` | 文档索引：[docs/README.md](docs/README.md)（架构说明、插件开发、沙箱边界、Web 桥、UIA 调试与 CI） |

## 从源码运行

需要 Node.js、Rust 与 Tauri 2 的平台依赖。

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

桌面端与 Android 构建流程见 [.github/workflows/desktop.yml](.github/workflows/desktop.yml)、[.github/workflows/android.yml](.github/workflows/android.yml) 与 [docs/ci.md](docs/ci.md)；Android 发版细节见 [docs/release-android.md](docs/release-android.md)。

开发术语（楼层、swipe、MVU、记录表等）见 [GLOSSARY.md](GLOSSARY.md)，改代码前先读一遍 [docs/architecture/desktop-first.md](docs/architecture/desktop-first.md)——它解释了为什么代码里还留着 `gorp` 字样。

## 版本升级与标识迁移

应用标识已从 `dev.gorp.desktop` 换成 `dev.parink.app`：Windows 首次启动会自动搬迁数据目录与系统钥匙串，旧目录原样保留可回滚；Android 因包名变更属于全新安装，换装前请先在旧版本里导出备份。详见 [docs/identifier-migration.md](docs/identifier-migration.md)。

历次版本的变更索引见 [CHANGELOG.md](CHANGELOG.md)；安装包的校验值与已知事项留在对应的 Release 里。

## 许可证

本项目基于 [MIT License](LICENSE) 开源。
