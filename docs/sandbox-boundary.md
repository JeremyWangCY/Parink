# 沙箱边界收口（2026-11-20）

模板 / 插件 JS 在隐藏窗口 `parink-template-sandbox` 里执行，这份材料只记录「它到底能碰到宿主什么」以及本次收口做了什么、怎么验的。

## 一、收口前的问题

1. `capabilities/main.json` 把 `main` 和 `parink-template-sandbox` 放进同一个 capability，沙箱窗口拿到 `core:default` + `dialog:default`（能弹宿主身份的系统对话框）。
2. 唯一拦阻是 `public/sandbox.js` 在 `sandbox_ready` 之后把 `__TAURI_INTERNALS__.invoke` 换成窄白名单。这层 JS 白名单和插件代码跑在同一个 JS 上下文里，插件可以用 `postMessage` / 重取原始引用等方式绕过。
3. Tauri 2 只对 **core / plugin** 命令做 ACL；应用自定义命令仅在「声明了 app ACL manifest」或「来源是非本地 URL」时才校验（`tauri-2.12.5/src/webview/mod.rs` 的 `has_app_acl_manifest` 分支）。Parink 没有声明 app manifest，所以 162 个自定义命令对任何有 IPC 的 webview 都敞开：`import_card_file`（读任意路径）、`run_table_sql`（任意 SQL）、`generate`（花用户 API Key）、`restore_backup`、`setting_set`……全在内。

## 二、本次改动

| 文件 | 改动 |
|---|---|
| `desktop/src-tauri/capabilities/main.json` | `windows` 只留 `["main"]`，沙箱不再获得 `dialog:default`。 |
| `desktop/src-tauri/capabilities/sandbox.json`（新增） | 独立的 `sandbox-capability`，`windows: ["parink-template-sandbox"]`，`permissions: []`（一个插件/Core 权限都不给）。 |
| `desktop/src-tauri/src/sandbox.rs` | 新增 `SANDBOX_LABEL`、`SANDBOX_COMMANDS`、`is_sandbox_command()`、`invoke_guard()`：沙箱窗口默认拒绝，只放行 `sandbox_ready` / `sandbox_debug` / `template_result` / `plugin_result` / `plugin_requests`。 |
| `desktop/src-tauri/src/main.rs` | `.invoke_handler` 外面包一层 `sandbox::invoke_guard`，其余窗口原样转发。 |

设计取舍：没有启用 Tauri 的 app ACL manifest（要给 162 个命令逐个写权限文件，改动面和风险都大），而是在宿主侧加一道 deny-by-default 守卫。守卫与 ACL 不冲突，将来补 manifest 时可以叠加。

## 三、验证

- `cargo fmt --all -- --check` 通过；`cargo clippy --workspace --all-targets -- -D warnings` 通过。
- `cargo test --workspace`（2026-11-20 收口基线历史快照，commit `a4e339f`）：core 221 passed，desktop 118 passed（含当时新增的 3 个沙箱守卫单测：白名单覆盖、宿主命令必须被拒、窗口标签与 capability 一致；当前实时用例数以实际运行 `cargo test --workspace` 为准）。
- 沙箱真跑（`PARINK_SANDBOX_SELFTEST=1`，先起 `npm run dev`，因为 debug 构建走 `devUrl`）：

  ```json
  { "ok": true, "value": { "outputs": { "selftest": "EJS OK 角色" } } }
  ```

  `%TEMP%\parink-sandbox-debug.log` 同时出现 `script-start` 与 `sandbox-ready; invoke=function`，说明 `permissions: []` 没切断 IPC、桥命令仍通达，模板渲染未回归。

## 四、仍未证明的部分

- **拒绝路径没有端到端证据。** `is_sandbox_command` 有单测，但「沙箱里真的去调 `list_cards` 被宿主拒掉」只能靠绕过 JS 白名单的原始 `postMessage` 探针才能证；本次没做这个探针，`window.eval` 改 `document.title` 也读不回来（wry 不会把 `document.title` 同步到原生窗口标题）。
- `plugin_requests` 仍是沙箱唯一的外发口子，它按 policy 白名单走宿主；policy 的严格程度未在本次复核。
- `sandbox_debug` 目前把任意文本追加到 `%TEMP%\parink-sandbox-debug.log`，生产包里也开着，后续可考虑只在 debug 构建启用。
