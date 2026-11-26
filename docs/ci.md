# CI 与本地轻量检查（Desktop / GitHub Actions）

桌面端（`core/` + `desktop/`）的重型编译、全量测试与 Windows 安装包构建统一放在 **GitHub Actions** 执行；日常本地开发只跑轻量前端快速检查，不在本机（尤其是 Linux 环境）例行执行 `npm run tauri build` 或全量 `cargo test --workspace`。

## 1. GitHub Actions 工作流与 Job 拆分

桌面端工作流位于 [`.github/workflows/desktop.yml`](../.github/workflows/desktop.yml)（Android 构建仍在独立的 [`.github/workflows/android.yml`](../.github/workflows/android.yml)，互不干扰）。

触发条件：
- `push` / `pull_request`（当 `core/**`、`desktop/**`、`Cargo.toml`、`Cargo.lock`、`.github/workflows/desktop.yml` 或 `docs/ci.md` 发生变化时触发）
- `workflow_dispatch`（手动触发）

四个 Job 并行/分段如下：

| Job ID | 运行环境 | 执行内容 | 失败定位含义 |
|---|---|---|---|
| `tsc` | `ubuntu-latest` | `npm ci`、`npm run check:version`、`npx tsc --noEmit` | 版本/产品名一致性漂移（`desktop/scripts/check-version.mjs`）或 TypeScript 类型错误 |
| `vitest` | `ubuntu-latest` | `npm ci`、`npx vitest run` | 桌面前端 Vitest 单元测试失败 |
| `cargo-test` | `windows-latest` | `cargo fmt --all -- --check`、`cargo test --workspace`、`cargo clippy --workspace --all-targets -- -D warnings` | Rust 格式不符、workspace 单测失败或 Clippy lint 告警 |
| `release` | `windows-latest`（`needs: [tsc, vitest, cargo-test]`） | `npm ci`、`npm run tauri build`（NSIS）、校验产物名为 `Parink_<version>_x64-setup.exe`、上传 Artifact | 前三项全部通过后才执行；失败代表 Vite 生产构建、Tauri/NSIS 打包或安装包命名校验异常 |

> 说明：`cargo-test` 使用 `windows-latest` 与既有的 Windows CI 保持一致；Linux 无 DBus Secret Service 时，全量 `cargo test -p gorp-desktop` 中的 `plugin::tests::web_search_config_round_trips_non_secret_fields` 可能因缺少系统凭据服务而失败。

## 2. 从 GitHub Actions 下载 NSIS 安装包

1. 打开仓库页面的 **Actions** 标签页，点进对应的 **desktop** 工作流运行记录。
2. 等待 `tsc`、`vitest`、`cargo-test` 与 `release` 全部变绿。
3. 在运行详情页底部 **Artifacts** 区域下载 `Parink-<version>-windows-x64`（内含 `Parink_<version>_x64-setup.exe`，保留 14 天）。

## 3. 本地轻量快速检查

首次或 `desktop/package-lock.json` 更新后，先在 `desktop/` 安装依赖：

```bash
cd desktop && npm ci
```

之后日常改动只需跑前端快速检查（仅执行 `check:version` + `tsc --noEmit` + `vitest run`，**不跑** `tauri build`、NSIS 或全量 `cargo test --workspace`）：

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

如仅针对特定 Rust/密钥环问题做按需自检，可在有需要时单独执行 `cargo test -p gorp-core` 或 `bash desktop/scripts/verify-model-settings-keyring.sh`，无需作为每次改动的默认必跑项。

## 4. 环境限制与本轮验证边界

- **Linux 无法构建 NSIS 安装包**：`desktop/src-tauri/tauri.conf.json` 的打包目标为 `["nsis"]`，仅限 Windows Runner / Windows 本机配合 NSIS 工具链生成；Linux 开发环境不应尝试 `npm run tauri build` 出安装包。
- **本轮未验证真实 `push` / `pull_request` 触发**：本轮改动未提交推送，也未在 GitHub 上打开 PR，因此无法在本轮实测 GitHub 远端 `push` / `pull_request` 事件自动拉起 workflow 的实际执行；当前仅通过本地 `actionlint` 静态校验 workflow 语法与本地前端快速检查。
