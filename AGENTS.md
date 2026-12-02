# Parink — Agent 指南

原生互动小说与角色扮演客户端：Rust 领域核心（`core/`）+ Tauri 2 / React 客户端（`desktop/`）。Windows 桌面端为主，Android 实验性，macOS / Linux 规划中。

## 常用命令

```bash
# 前端：版本一致性 + biome + tsc + vitest
npm run check --prefix desktop

# Rust：格式 + 全量测试 + lint
cargo fmt --all -- --check
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings

# 开发运行
cd desktop && npm ci && npm run tauri dev
```

改 `core/` 的 serde 结构后 ts-rs 会重导 `desktop/src/generated/bindings`，必须一起提交（CI 用 `git diff --exit-code` 卡住漂移）。

需要真模型的 `#[ignore]` 实测用例靠环境变量驱动：`PARINK_TEST_DATA_DIR`、`PARINK_TEST_FIXTURES`、`PARINK_TEST_DRAGON_DIR` 与 `PARINK_LIVE_TEST_URL` / `PARINK_LIVE_TEST_MODEL` / `PARINK_LIVE_TEST_KEY`，输出目录见 `PARINK_PLAYTEST_OUT` 等（用例清单在 `desktop/src-tauri/src/workbench_assets_tests.rs`；新增门控用例统一加 `#[ignore = "needs PARINK_TEST_..."]` 并在辅助函数里校验 `is_dir()`，避免静默跳过制造假绿）。

## 开发心得与关键约束

### 构建、链接与跨端环境
- **Windows 资源链接**：`desktop/src-tauri/build.rs` 仅输出 `cargo:rustc-link-search=native=<OUT_DIR>`，由 `src/lib.rs` 中 `#[cfg(all(windows, test))] #[link(name = "resource", kind = "static")]` 仅供单测链接——既避免 MSVC `bin` 重复链接 `resource.lib` 触发 `CVT1100/LNK1123`，又兼容 `windows-gnu` 的 `libresource.a`。
- **全量验证覆盖 `bin`**：改动 Rust 依赖、构建脚本或发版前，跑完整 `cargo test --workspace` 与 `cargo build -p parink-desktop`（单跑 `--lib` 会漏掉 `bin` 链接错误）。本机默认带 `CARGO_NET_OFFLINE=true`、`CARGO_BUILD_JOBS=2`、`CARGO_PROFILE_RELEASE_LTO=false`。
- **Android 构建**：`desktop/src-tauri/Cargo.toml` 平时保持 `crate-type = ["rlib"]`；构建 APK 时临时改为 `["staticlib", "cdylib", "rlib"]` 并在构建后还原，产物用 `aapt2 dump badging` 核验 `application-label` 与 `versionName`。

### 备份、存储与并发安全（`core/` & `desktop/src-tauri/`）
- **恢复先落回滚再持锁替换**：全量/分项恢复先将 `gorp.db*` 与全部数据目录（`cards`、`worldbooks`、`setups`、`illustrations`、`images`、`scripts`）备份至 `rollback/`，再经 `Store::lock_restore()` / `with_closed_connection()` 持锁完成关库 → 替换 → 重开，避免并发命令访问空 `:memory:` 库或中途失败丢库。`gorp.db*` 是**沿用历史磁盘文件名**的兼容锚点，不是漏改，原因见 [docs/architecture/desktop-first.md](docs/architecture/desktop-first.md)。
- **路径与 Android URI**：ZIP 解压统一走 `safe_archive_relative`（拒绝 `\`、`:`、`..` 与非 `Normal` 组件防 Windows Zip Slip）；临时目录用 RAII `tempfile::Builder::new().tempdir()` 而非 `std::env::temp_dir()`；Android 导出/导入经 `tauri_plugin_fs` 兼容 `content://` URI；密钥脱敏统一走 `sanitize_setting`。
- **互斥锁恢复**：生产路径使用 `Store::lock_conn()` 或 `unwrap_or_else(|e| e.into_inner())` 替代直接 `.lock().unwrap()`。

### 前端状态、预览与移动端交互（`desktop/src/`）
- **浏览器预览**：Vite 预览加 `?preview=1` 走 `previewMock.ts`；新增后端命令时同步补齐 mock，并对返回值做 `Array.isArray` 等空值兜底。
- **竞态与并发锁**：切卡/切对话（`selectCard` / `openChat`）用单调递增 `selectionSeq` 拦截过期响应并包裹 `try/catch`；并发写操作（如 `BackupPanel` 与 `ExportPanel`）保持双向互斥锁。
- **返回栈与 `Escape`**：全屏/模态面板（如 `HistoryReader`、`SettingsCenter`）同时注册 `useBackHandler` 支持多级 `history.back()`，并在 `window` 捕获阶段拦截 `Escape`（`stopImmediatePropagation`），避免失焦失效或穿透到全局监听。

### 桌面端与移动端同步
- **改 UI 一律双端同改**：桌面端覆盖层（`Workbench.tsx`、`SettingsCenter`、`CardStudio`）与移动端（`MobileLibrary.tsx` 的四分区底栏、`CardStudioMobileView.tsx`）共享同一批业务组件时，步骤名、标签、空态、按钮文案与交互状态必须在同一次改动里对齐；只改一端视为未完成。

### 发版与提交习惯
- **先真跑 CI 再打 tag**：先推 `main` 确认 `desktop.yml` 与 `workflow_dispatch` 触发的 `android.yml` 双绿，再同步 6 处版本号（`core/Cargo.toml`、`desktop/src-tauri/Cargo.toml`、`desktop/src-tauri/tauri.conf.json`、`desktop/package.json`、`desktop/package-lock.json`、`Cargo.lock`）并打 `v*` tag。
- **按主题拆 commit**：`cargo fmt` 格式化、行尾归一化（记入 `.git-blame-ignore-revs`）与逻辑修复分开提交；对外 `README` 保持克制，不展开插件 SDK v2 与生图后端版本号细节。

## Agent skills

### Issue tracker

Issues 与 spec 走 GitHub Issues（`gh` CLI，仓库 `JeremyWangCY/Parink`）。见 `docs/agents/issue-tracker.md`。

### Domain docs

single-context：根 `GLOSSARY.md` + `docs/adr/`（均尚未创建，按需由 `/domain-modeling` 惰性生成）。见 `docs/agents/domain.md`。
