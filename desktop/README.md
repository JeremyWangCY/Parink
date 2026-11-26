# Parink（桌面端）

独立桌面 UI：React + TypeScript + Tauri 2。领域数据与生成协议位于仓库根目录的 `core/`。

版本号与产品名的唯一来源是 `src-tauri/tauri.conf.json`（当前 `Parink 0.2.0`）：安装包名、关于页、窗口标题、CI 产物名均从它派生。修改版本时只改这一个文件，再跑 `node scripts/check-version.mjs` 核对 `package.json` / `package-lock.json` / `Cargo.toml` / `Cargo.lock` / `index.html` 是否一致。

## 环境

- Windows 10/11，WebView2 Runtime。
- Node.js 22+。
- Rust stable 与 C++ 构建工具链。

## 运行

```powershell
npm install
npm run tauri dev
```

只调试前端界面时可运行 `npm run dev`，但卡片、数据库、生成等 IPC 功能需在 Tauri 窗口中使用。

## 验证

日常本地改动执行轻量前端快速检查（版本一致性校验 + `tsc --noEmit` + `vitest run`）：

- **任意平台（已在 `desktop/` 目录内）**：
  ```bash
  npm run check
  ```
- **Windows（PowerShell）**：
  ```powershell
  cd desktop; npm run check:version; npx tsc --noEmit; npx vitest run
  ```

全量 Rust 检查与 Windows NSIS 安装包构建见 [`.github/workflows/desktop.yml`](../.github/workflows/desktop.yml) 与 [`docs/ci.md`](../docs/ci.md)。

## 核心能力

- **卡库与角色卡**：JSON / PNG 导入、封面、档案 / 世界书 / 正则 / 扩展 JSON 编辑、卡导出；独立工作台支持角色卡、世界书、预设与记录表的分步改造、审校与试跑。
- **对话与生成**：多开场、对话列表、楼前分页、全文搜索、流式生成、停止保留、重生成、swipe、变量、分支、3 槽位安全回溯恢复、JSONL 与纯小说 EPUB/TXT 导出。
- **提示词与状态**：预设解析 / 编辑 / 采样、世界书激活、宏、正则脚本、MVU 变量、SQLite 记录表（DDL / keyed / periodic / SQL）、长期纪要、提示词预览、自动填表与模型结算。
- **写作与工具**：内置写作工具、剧情线程 / 伏笔 / 可选行动 / 剧本、正文评审与逐行 diff、骰子检定（含 COC 1d100）、正文插图与图库、浅色 / 深色 / 跟随系统主题。
- **跨端数据备份**：标准 `.zip` 跨平台整库备份与恢复。
