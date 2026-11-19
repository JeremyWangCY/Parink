# GoRP（Windows 桌面端）

独立桌面 UI：React + TypeScript + Tauri 2。领域数据与生成协议在仓库根目录的 `core/`，不嵌入 Android 页面。

版本号与产品名的唯一来源是 `src-tauri/tauri.conf.json`（当前 `GoRP 0.2.0`）：安装包名、关于页、窗口标题、CI 产物名都从它派生。改版本时只改这一个文件，再跑 `node scripts/check-version.mjs` 核对 `package.json` / `package-lock.json` / `Cargo.toml` / `Cargo.lock` / `index.html` 是否跟上。

## 环境

- Windows 10/11，WebView2 Runtime。
- Node.js 22+。
- Rust stable（MSVC）与 Visual Studio Build Tools：C++ 工作负载、Windows SDK。

## 运行

先打开 **Developer PowerShell for VS 2022**（Rust MSVC 链接和 bundled SQLite 需要它提供的环境），在本目录执行：

```powershell
npm install
npm run tauri dev
```

只调试浏览器可见部分时可运行 `npm run dev`，但卡片、数据库、生成等 IPC 功能必须在 Tauri 窗口中使用。

### Linux

Debian / Ubuntu 需安装 Tauri 2 的系统依赖（WebKitGTK 4.1、GTK 3、AppIndicator、patchelf 等），以及 **Rust 1.90+**（推荐 rustup 安装 `1.91.0` 或更新的 stable；系统仓库的 rustc 1.85 不够编译当前 Tauri 2）。然后在本目录执行同样的 `npm install`、`npx tsc --noEmit`、`npx vitest run` 与 `npm run tauri dev`。不要设置 Windows 专用的 `RUSTUP_TOOLCHAIN` / `RUSTC=rustc-bigstack.exe`。

若当前会话没有可用的 GPU/显示，可用前端预览代替窗口走查：

```bash
npm run dev
# 浏览器打开 http://localhost:1420/ ，视口 1280×800
```

无边框窗口（`decorations: false`）与拖拽缩放热区在浏览器预览里不会生效；IPC 调用也会失败，属预期。`tauri.conf.json` 的打包目标仍是 Windows NSIS，Linux 上请用 `tauri dev` 做窗口验证，不要指望 `npm run tauri build` 产出安装包。

## 验证

日常本地改动只需跑**轻量前端快速检查**（仅包含版本一致性校验、`tsc --noEmit` 与 `vitest run`，不编译完整 Rust workspace 或 NSIS 安装包）：

- **Linux / macOS（Bash）**：
  ```bash
  bash desktop/scripts/quick-check.sh
  ```
- **任意平台（已在 `desktop/` 目录内）**：
  ```bash
  npm run check
  ```
- **Windows（PowerShell 一行命令）**：
  ```powershell
  cd desktop; npm run check:version; npx tsc --noEmit; npx vitest run
  ```

重型编译与打包统一交给 **GitHub Actions**（[`.github/workflows/desktop.yml`](../.github/workflows/desktop.yml)）：`tsc` 与 `vitest` 在 `ubuntu-latest` 并行，全量 `cargo fmt` / `cargo test --workspace` / `cargo clippy` 与 `npm run tauri build`（Windows NSIS 安装包）在 `windows-latest` 执行，Linux 本机不要尝试用 `npm run tauri build` 打 NSIS 安装包。详细 Job 划分、失败定位与从 Actions 下载 NSIS 安装包的方法见 [`docs/ci.md`](../docs/ci.md)。

按需局部编译（仅在改动 Rust 核心时）：可在仓库根目录跑 `cargo test --package gorp-core`。

### Linux 隔离密钥环（opt-in）回归

模型设置（文本 `save_profile` / 生图 `save_image_service_key` / 语音 `save_tts_service_key`）的跨 D-Bus 会话持久化回归默认标记为 `#[ignore]`，以便默认 `cargo test -p gorp-desktop --features tauri/custom-protocol` 不依赖宿主系统凭据服务。需要验证跨会话持久性时，可在无图形界面环境中执行隔离脚本（全部状态放在 `/tmp/`，不触碰真实用户密钥环，不写入明文密钥）：

```bash
bash desktop/scripts/verify-model-settings-keyring.sh
```

截至 2026-11-16 的本机历史记录：Rust 核心 33 项测试全部通过，`cargo check -p gorp-desktop --all-targets` 通过，前端 TypeScript + Vite 生产构建通过，NSIS 安装包由当时源码重新生成。真实 API Key 生成、真实角色卡 GUI 走查和真实 Windows ↔ Android 备份互换尚未做 GUI 验收，不能写成已验证。

## 当前能力

- 卡库与角色卡：JSON / PNG 导入、封面、档案 / 世界书 / 正则 / 扩展 JSON 编辑、卡导出、工作台分步改造、契约与验收、记录表方案、定向改造、开场白统一。
- 对话与生成：多开场、对话列表、楼前分页、全文搜索、流式生成、停止保留、重生成、swipe、变量、分支、JSONL 与 EPUB 小说导出。
- 提示词与状态：ST 预设解析 / 编辑 / 采样、世界书激活、宏、正则脚本、MVU 变量、TavernDB 记录表（DDL / keyed / periodic / SQL）、长期纪要、提示词预览、自动填表与模型结算。
- 写作工具：四条 Android 内置写作 Skill（只读、默认关闭）、剧情线程 / 伏笔 / 可选行动 / 剧本、正文评审与逐行 diff / 应用 / 恢复。
- 骰子：NdM、kh/kl/dh/dl、修正值、优势 / 劣势、对抗检定、骰志与统计。
- 媒体与设置：九个分区的设置中心（模型、预设、表格、插图、写作、插件、用户、通用、图库）、图片生成与图库、模型连通测试、浅色 / 深色 / 跟随系统主题。
- 数据：一个跨平台 `.zip` 双向恢复。桌面导出包含 `gorp-backup.json`、Room 兼容的 `databases/gorp.db`、`files/` 和完整桌面快照；Android 原版可直接“从备份恢复”，Android 导出的原版 `.zip` 也能在桌面整库恢复。旧 `.gorpbackup` 仍可恢复。

## 未做 GUI 验收与仍属平台专属的部分

- 真实模型 Key 的端到端生成、真实卡导入后的逐页点击走查。
- Android 的 JS/EJS 模板运行时、MCP 外部工具进程、手机通知 / 手势等平台交互没有桌面等价实现；桌面以 Rust 核心和内置工具为准，不伪造占位页。
- Android 原版没有随 APK 打包默认预设或 TavernDB 模板；桌面同样不内置虚构模板，默认表格直接沿用原版规则：导入 TavernDB JSON 后启用，卡工作台也可按卡生成表方案。
