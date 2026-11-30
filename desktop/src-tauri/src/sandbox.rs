use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::Duration;

use serde_json::Value;
#[cfg(mobile)]
use tauri::{AppHandle, Emitter, State};
#[cfg(desktop)]
use tauri::{AppHandle, Manager, State, WebviewUrl, WebviewWindowBuilder};
use tokio::sync::{oneshot, Notify};

use crate::AppState;

/// 隐藏沙箱窗口的标签。除 [`SANDBOX_COMMANDS`] 之外，任何从这个窗口发起的 IPC 都会被
/// [`invoke_guard`] 拒绝——插件源码是用户内容，不能让它触达 `import_card_file`、
/// `run_table_sql`、`generate` 这类宿主命令。
pub const SANDBOX_LABEL: &str = "parink-template-sandbox";

/// 沙箱唯一允许的命令：把结果交回宿主、上报日志，以及插件经宿主策略代理的请求。
pub const SANDBOX_COMMANDS: &[&str] = &[
    "sandbox_ready",
    "sandbox_debug",
    "template_result",
    "plugin_result",
    "plugin_requests",
];

/// 命令名是否在沙箱白名单内（纯函数，便于单测）。
pub fn is_sandbox_command(command: &str) -> bool {
    SANDBOX_COMMANDS.contains(&command)
}

/// 主机侧守卫：沙箱窗口默认拒绝，只有白名单放行；其余窗口原样交给真正的 handler。
///
/// Tauri 2 只对**插件/Core** 命令做 ACL 校验，应用自定义命令在未声明 app ACL manifest
/// 时不做校验（见 `tauri/src/webview/mod.rs` 的 `has_app_acl_manifest` 分支），所以
/// 这里必须由宿主自己兜底，不能只靠 `public/sandbox.js` 里那层可被绕过的 JS 白名单。
pub fn invoke_guard<R: tauri::Runtime>(
    invoke: tauri::ipc::Invoke<R>,
    handler: impl Fn(tauri::ipc::Invoke<R>) -> bool,
) -> bool {
    if invoke.message.webview_ref().label() == SANDBOX_LABEL
        && !is_sandbox_command(invoke.message.command())
    {
        let command = invoke.message.command().to_owned();
        invoke
            .resolver
            .reject(format!("Parink 沙箱：命令 {command} 被拒绝"));
        return true;
    }
    handler(invoke)
}

/// The JavaScript runtime is kept in a hidden, local-only webview. It uses the same
/// lodash/ejs/runtime.js bundle as the Android client, but has no Tauri bridge exposed
/// after startup and no network access through CSP. One render is one fresh JS job.
pub struct SandboxState {
    pub ready: AtomicBool,
    pub ready_notify: Notify,
    pub pending: Mutex<HashMap<String, oneshot::Sender<Result<Value, String>>>>,
    pub plugin_pending: Mutex<HashMap<String, oneshot::Sender<Result<Value, String>>>>,
}

impl Default for SandboxState {
    fn default() -> Self {
        Self {
            ready: AtomicBool::new(false),
            ready_notify: Notify::new(),
            pending: Mutex::new(HashMap::new()),
            plugin_pending: Mutex::new(HashMap::new()),
        }
    }
}

#[cfg(desktop)]
pub fn create(app: &AppHandle) -> Result<(), String> {
    if app.get_webview_window(SANDBOX_LABEL).is_some() {
        return Ok(());
    }
    WebviewWindowBuilder::new(app, SANDBOX_LABEL, WebviewUrl::App("sandbox.html".into()))
        .title("Parink Template Sandbox")
        .visible(false)
        .focused(false)
        .skip_taskbar(true)
        .inner_size(2.0, 2.0)
        .build()
        .map(|_| ())
        .map_err(|error| error.to_string())
}

#[cfg(mobile)]
pub fn create(_app: &AppHandle) -> Result<(), String> {
    Ok(())
}

#[cfg(desktop)]
async fn wait_ready(state: &AppState) -> Result<(), String> {
    tokio::time::timeout(Duration::from_secs(20), async {
        while !state.sandbox.ready.load(Ordering::Acquire) {
            state.sandbox.ready_notify.notified().await;
        }
    })
    .await
    .map_err(|_| "模板沙箱启动超时，请重启 Parink".to_owned())
}

#[cfg(desktop)]
pub async fn render(app: &AppHandle, state: &AppState, job: Value) -> Result<Value, String> {
    wait_ready(state).await?;
    let window = app
        .get_webview_window(SANDBOX_LABEL)
        .ok_or_else(|| "模板沙箱窗口不可用".to_owned())?;
    let id = uuid::Uuid::new_v4().to_string();
    let (sender, receiver) = oneshot::channel();
    state
        .sandbox
        .pending
        .lock()
        .map_err(|_| "模板沙箱状态锁失效".to_owned())?
        .insert(id.clone(), sender);

    let input = serde_json::to_string(&job).map_err(|error| error.to_string())?;
    let script = format!(
        "window.__parinkRender({}, {});",
        serde_json::to_string(&id).map_err(|error| error.to_string())?,
        serde_json::to_string(&input).map_err(|error| error.to_string())?
    );
    if let Err(error) = window.eval(&script) {
        if let Ok(mut pending) = state.sandbox.pending.lock() {
            pending.remove(&id);
        }
        return Err(format!("无法把模板交给沙箱：{error}"));
    }

    let span = state
        .logger
        .span(
            crate::logger::RuntimeLogger::new_trace_id("ejs"),
            "script",
            "script.ejs_render",
        )
        .input(
            serde_json::to_string(&job)
                .unwrap_or_default()
                .chars()
                .take(4096)
                .collect::<String>(),
        );
    let outcome = match tokio::time::timeout(Duration::from_secs(35), receiver).await {
        Ok(Ok(result)) => result,
        Ok(Err(_)) => Err("模板沙箱没有返回结果".to_owned()),
        Err(_) => {
            if let Ok(mut pending) = state.sandbox.pending.lock() {
                pending.remove(&id);
            }
            Err("卡里的脚本运行超时（30 秒）".to_owned())
        }
    };
    match &outcome {
        Ok(val) => {
            span.finish_ok("EJS 模板渲染完成", serde_json::to_string(val).ok());
        }
        Err(err) => {
            span.finish_err("EJS 模板渲染失败", err, None);
        }
    }
    outcome
}

#[cfg(mobile)]
pub async fn render(_app: &AppHandle, _state: &AppState, _job: Value) -> Result<Value, String> {
    Err("移动端暂不支持隐藏 JS 模板沙箱，已自动回退原生渲染".to_owned())
}

struct PluginRunGuard<'a> {
    state: &'a AppState,
    id: String,
}

impl Drop for PluginRunGuard<'_> {
    fn drop(&mut self) {
        if let Ok(mut pending) = self.state.sandbox.plugin_pending.lock() {
            pending.remove(&self.id);
        }
        if let Ok(mut budgets) = self.state.plugin_budget.lock() {
            budgets.remove(&self.id);
        }
    }
}

#[cfg(desktop)]
#[allow(clippy::too_many_arguments)]
pub async fn run_plugin(
    app: &AppHandle,
    state: &AppState,
    source: &str,
    event: &str,
    payload: &Value,
    storage: &str,
    policy: &Value,
    profile_id: &str,
    plugin_id: &str,
) -> Result<Value, String> {
    wait_ready(state).await?;
    let window = app
        .get_webview_window(SANDBOX_LABEL)
        .ok_or_else(|| "模板沙箱窗口不可用".to_owned())?;
    let id = uuid::Uuid::new_v4().to_string();
    let (sender, receiver) = oneshot::channel();
    let _run_guard = PluginRunGuard {
        state,
        id: id.clone(),
    };
    state
        .sandbox
        .plugin_pending
        .lock()
        .map_err(|_| "插件沙箱状态锁失效".to_owned())?
        .insert(id.clone(), sender);

    let mut policy = policy.clone();
    if let Some(object) = policy.as_object_mut() {
        object.insert("profileId".into(), Value::String(profile_id.to_owned()));
    }
    let script = format!(
        "window.__parinkPluginRun({}, {}, {}, {}, {}, {});",
        serde_json::to_string(&id).map_err(|error| error.to_string())?,
        serde_json::to_string(source).map_err(|error| error.to_string())?,
        serde_json::to_string(event).map_err(|error| error.to_string())?,
        payload,
        serde_json::to_string(storage).map_err(|error| error.to_string())?,
        serde_json::to_string(&policy.to_string()).map_err(|error| error.to_string())?
    );
    let _ = plugin_id;
    if let Err(error) = window.eval(&script) {
        return Err(format!("无法把插件交给沙箱：{error}"));
    }

    match tokio::time::timeout(Duration::from_secs(60), receiver).await {
        Ok(Ok(result)) => result,
        Ok(Err(_)) => Err("插件沙箱没有返回结果".to_owned()),
        Err(_) => Err("插件运行超时（60 秒）".to_owned()),
    }
}

#[cfg(mobile)]
#[allow(clippy::too_many_arguments)]
pub async fn run_plugin(
    app: &AppHandle,
    state: &AppState,
    source: &str,
    event: &str,
    payload: &Value,
    storage: &str,
    policy: &Value,
    profile_id: &str,
    plugin_id: &str,
) -> Result<Value, String> {
    let id = uuid::Uuid::new_v4().to_string();
    let (sender, receiver) = oneshot::channel();
    let _run_guard = PluginRunGuard {
        state,
        id: id.clone(),
    };
    state
        .sandbox
        .plugin_pending
        .lock()
        .map_err(|_| "插件沙箱状态锁失效".to_owned())?
        .insert(id.clone(), sender);

    let mut policy = policy.clone();
    if let Some(object) = policy.as_object_mut() {
        object.insert("profileId".into(), Value::String(profile_id.to_owned()));
    }
    let job = serde_json::json!({
        "id": id,
        "pluginId": plugin_id,
        "source": source,
        "event": event,
        "payload": payload,
        "storage": storage,
        "policy": policy,
    });
    if let Err(error) = app.emit("parink-mobile-plugin-run", job) {
        return Err(format!("移动端插件通道派发失败：{error}"));
    }
    match tokio::time::timeout(Duration::from_secs(60), receiver).await {
        Ok(Ok(result)) => result,
        Ok(Err(_)) => Err("移动端插件沙箱没有返回结果".to_owned()),
        Err(_) => Err("插件运行超时（60 秒）".to_owned()),
    }
}

#[tauri::command]
pub fn plugin_result(
    id: String,
    result: Option<String>,
    error: Option<String>,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let sender = state
        .sandbox
        .plugin_pending
        .lock()
        .map_err(|_| "插件沙箱状态锁失效".to_owned())?
        .remove(&id);
    let Some(sender) = sender else { return Ok(()) };
    let value = match (result, error) {
        (_, Some(error)) => Err(error),
        (Some(result), None) => serde_json::from_str::<Value>(&result)
            .map_err(|error| format!("插件返回的不是有效 JSON：{error}")),
        (None, None) => Err("插件沙箱返回为空".to_owned()),
    };
    let _ = sender.send(value);
    Ok(())
}

#[tauri::command]
pub fn sandbox_debug(text: String) {
    use std::io::Write as _;
    if let Ok(mut file) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(std::env::temp_dir().join("parink-sandbox-debug.log"))
    {
        let _ = writeln!(file, "{text}");
    }
}

#[tauri::command]
pub fn sandbox_ready(state: State<'_, AppState>) {
    state.sandbox.ready.store(true, Ordering::Release);
    state.sandbox.ready_notify.notify_waiters();
}

#[tauri::command]
pub fn template_result(
    id: String,
    result: Option<String>,
    error: Option<String>,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let sender = state
        .sandbox
        .pending
        .lock()
        .map_err(|_| "模板沙箱状态锁失效".to_owned())?
        .remove(&id);
    let Some(sender) = sender else {
        return Ok(());
    };
    let value = match (result, error) {
        (_, Some(error)) => Err(error),
        (Some(result), None) => serde_json::from_str::<Value>(&result)
            .map_err(|error| format!("模板返回的不是有效 JSON：{error}")),
        (None, None) => Err("模板沙箱返回为空".to_owned()),
    };
    let _ = sender.send(value);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sandbox_allow_list_covers_only_the_bridge_commands() {
        for command in [
            "sandbox_ready",
            "sandbox_debug",
            "template_result",
            "plugin_result",
            "plugin_requests",
        ] {
            assert!(is_sandbox_command(command), "{command} 应放行");
        }
    }

    #[test]
    fn sandbox_denies_host_capabilities() {
        // 插件若能触达这些命令，就等于拿到文件系统、数据库与用户的 API Key。
        for command in [
            "import_card_file",
            "run_table_sql",
            "generate",
            "setting_set",
            "restore_backup",
            "inspect_plugin_url",
            "plugin_run",
            "",
            "template_result ",
        ] {
            assert!(!is_sandbox_command(command), "{command} 必须被拒绝");
        }
    }

    #[test]
    fn sandbox_label_is_stable() {
        // 与 capabilities/sandbox.json 的 windows 标签、public/sandbox.js 的宿主约定保持一致。
        assert_eq!(SANDBOX_LABEL, "parink-template-sandbox");
    }

    #[test]
    fn plugin_run_guard_cleans_pending_and_budget_on_drop() {
        let dir = std::env::temp_dir().join(format!("parink-sbx-{}", uuid::Uuid::new_v4()));
        let store = std::sync::Arc::new(parink_core::Store::open(&dir).unwrap());
        let logger = std::sync::Arc::new(crate::logger::RuntimeLogger::new(store.clone()));
        let state = AppState {
            store,
            cancellations: std::sync::Arc::new(Mutex::new(HashMap::new())),
            sandbox: SandboxState::default(),
            plugin_budget: std::sync::Arc::new(Mutex::new(HashMap::new())),
            dice: std::sync::Arc::new(parink_core::acu_dice::DiceService::new()),
            logger,
        };
        let (tx, _rx) = oneshot::channel();
        {
            let _guard = PluginRunGuard {
                state: &state,
                id: "run-1".into(),
            };
            state
                .sandbox
                .plugin_pending
                .lock()
                .unwrap()
                .insert("run-1".into(), tx);
            state
                .plugin_budget
                .lock()
                .unwrap()
                .insert("run-1".into(), (2, 1));
            assert!(state
                .sandbox
                .plugin_pending
                .lock()
                .unwrap()
                .contains_key("run-1"));
            assert!(state.plugin_budget.lock().unwrap().contains_key("run-1"));
        }
        assert!(!state
            .sandbox
            .plugin_pending
            .lock()
            .unwrap()
            .contains_key("run-1"));
        assert!(!state.plugin_budget.lock().unwrap().contains_key("run-1"));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
