<p align="center">
  <img src="./docs/readme/hero-zh.svg" width="100%" alt="Parink — 本地优先的互动小说与角色扮演客户端">
</p>

<p align="center">
  <a href="./README_EN.md">English</a> · <strong>简体中文</strong>
  &nbsp;&nbsp;|&nbsp;&nbsp;
  <img src="https://img.shields.io/badge/desktop-Windows%20x64-2d6a4f" alt="Windows x64">
  <img src="https://img.shields.io/badge/mobile-Android%20arm64-b89a63" alt="Android arm64">
  <img src="https://img.shields.io/badge/core-Rust-24201a" alt="Rust core">
  <img src="https://img.shields.io/badge/license-MIT-5c5347" alt="MIT">
</p>

**Rust 领域核心（`core/`）+ Tauri 2 / React 客户端（`desktop/`）**，角色卡、世界书与预设原生支持，数据全部留在自己机器上。已发布 **Windows 桌面端**与 **Android 移动端（实验性 / Beta）**，macOS / Linux 规划中。

<p align="center">
  <img src="./docs/readme/section-01-zh.svg" width="100%" alt="01 · 下载">
</p>

| 平台 | 产物 | 要求 |
|---|---|---|
| Windows x64 | `Parink_<version>_x64-setup.exe`（NSIS 安装包） | Windows 10 及以上；需 WebView2 Runtime（Windows 11 自带，Win10 缺失时安装包会提示） |
| Android | `Parink_<version>_arm64.apk`（v2 + v3 签名） | Android 7.0+（API 24），仅 arm64-v8a |

安装包、SHA-256 与签名指纹见 [Releases](https://github.com/JeremyWangCY/Parink/releases/latest)。只装应用的话不需要读后面的源码部分。

<p align="center">
  <img src="./docs/readme/section-02-zh.svg" width="100%" alt="02 · 界面">
</p>

<p align="center">
  <img src="./docs/readme/shot-light.png" width="49%" alt="Parink 浅色主题：左侧导航（对话／角色卡／工作台／世界书），中间楼层渲染与候选行动，右侧 MVU 变量面板">
  <img src="./docs/readme/shot-dark.png" width="49%" alt="Parink 暗色主题：同一界面的角色卡列表与变量面板">
</p>

对话、角色卡、工作台、世界书四个入口在左侧导航；中间是楼层渲染与候选行动；右侧是 MVU 变量面板，可按字段编辑或切回原始 JSON。

<p align="center">
  <img src="./docs/readme/section-03-zh.svg" width="100%" alt="03 · 核心能力">
</p>

- **角色卡与世界书**：原生支持 V1 / V2 / CCv3 角色卡、世界书按需触发、预设管理、MVU 变量、EJS 模板、正则脚本与 HTML 交互面板。
- **智能工作台**：独立 Agent 工作台，辅助分析与改造角色卡、世界书、预设与记录表。
- **多阶段生成与记忆系统**：支持 OpenAI / Claude / Gemini 流式与工具调用、SQLite 结构化记录表、剧情纪要与多楼层回溯／分支。
- **拓展与导出**：内置骰子检定、插图生成与管理、单文件插件扩展、纯小说／实录 EPUB（含文中插图与默认图片压缩）与 TXT 导出、跨端备份。

<p align="center">
  <img src="./docs/readme/section-04-zh.svg" width="100%" alt="04 · 兼容性">
</p>

从别处搬过来的素材能不能直接用：

| 输入 | 支持 | 备注 |
|---|---|---|
| 角色卡 V1（PNG / JSON） | 是 | 原始 JSON 保留，不做有损改写 |
| 角色卡 V2 / CCv3 | 是 | 字段投影，未知键不丢 |
| SillyTavern 世界书 JSON | 是 | 数组、`{ "entries": [] }`、`{ "entries": { "0": {…} } }` 三种形态都能导入；导出同样按 ST 格式写回 |
| SillyTavern 对话补全预设（JSON） | 是 | 读 `prompt_order`、提示词条目与采样参数；原始 JSON 可编辑后保存 |
| 角色卡内嵌正则脚本（ST 的 `extensions.regex_scripts`） | 是 | 直接读 ST 字段名（`findRegex` / `replaceString` / `placement` / `markdownOnly`…）；只存在酒馆全局设置里、不随卡走的脚本需要手工搬 |

<p align="center">
  <img src="./docs/readme/section-05-zh.svg" width="100%" alt="05 · 从源码运行">
</p>

需要 Node.js、Rust 与 Tauri 2 的平台依赖。

```powershell
cd desktop
npm ci
npm run tauri dev
```

```bash
npm run check --prefix desktop            # 版本一致性 + tsc + vitest
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

---

<details>
<summary><strong>目录结构与文档</strong></summary>

| 目录 | 内容 |
|---|---|
| `core/` | 跨平台 Rust 领域核心：角色卡／世界书／预设解析、宏与 EJS 引擎、MVU 状态机、正则引擎、SQLite 记录表与纪要、存储与事务、多模型客户端、骰子、插图、小说导出与备份 |
| `desktop/` | Tauri 2 + React + TypeScript 跨端界面（桌面端 & Android）：对话与楼层渲染、独立工作台、角色卡工作室、世界书／预设／插件／模型／记忆／插图／骰子管理 |
| `docs/` | 文档索引见 [docs/README.md](docs/README.md)（架构说明、插件开发、沙箱边界、Web 桥、UIA 调试与 CI） |

开发术语（楼层、swipe、MVU、记录表等）见 [GLOSSARY.md](GLOSSARY.md)。改代码前先读 [docs/architecture/desktop-first.md](docs/architecture/desktop-first.md)——它解释了为什么代码里还留着 `gorp` 字样。

构建流程见 [.github/workflows/desktop.yml](.github/workflows/desktop.yml)、[.github/workflows/android.yml](.github/workflows/android.yml) 与 [docs/ci.md](docs/ci.md)；Android 发版细节见 [docs/release-android.md](docs/release-android.md)。

</details>

<details>
<summary><strong>版本升级与标识迁移</strong></summary>

应用标识已从 `dev.gorp.desktop` 换成 `dev.parink.app`：

- **Windows**：首次启动自动搬迁数据目录与系统钥匙串，旧目录原样保留可回滚。
- **Android**：因包名变更属于全新安装，换装前请先在旧版本里导出备份。

详见 [docs/identifier-migration.md](docs/identifier-migration.md)。历次版本变更索引见 [CHANGELOG.md](CHANGELOG.md)。

</details>

---

本项目基于 [MIT License](LICENSE) 开源。
