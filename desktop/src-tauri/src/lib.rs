mod agent;
mod api_transfer;
mod commands;
mod debugger;
mod ejs;
mod extras;
mod features;
mod frames;
mod http;
mod illustrations;
mod logger;
mod media;
mod migrate;
mod plugin;
mod plugin_api;
mod sandbox;
mod secrets;
// 托盘与本机 web 桥只在桌面端存在：tauri 的 menu / tray 模块在移动端被 #[cfg(desktop)] 关掉，
// webserve::start 也只在 #[cfg(desktop)] 调用，统一门控避免 Android 目标编译死代码。
#[cfg(desktop)]
mod tray;
#[cfg(desktop)]
mod webserve;
#[cfg(desktop)]
mod webserve_dispatch;
mod webtools;
mod workbench;
mod workbench_assets;
mod worldbooks;

// tauri-build 只把 Common Controls v6 清单链接进 bin；lib 单元测试同样依赖 TaskDialogIndirect。
#[cfg(all(windows, test))]
#[link(name = "resource", kind = "static")]
extern "C" {}

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use parink_core::Store;
use tauri::Manager;
use tokio_util::sync::CancellationToken;

pub struct AppState {
    pub store: Arc<Store>,
    pub cancellations: Arc<Mutex<HashMap<String, CancellationToken>>>,
    pub sandbox: sandbox::SandboxState,
    pub plugin_budget: Arc<Mutex<HashMap<String, (usize, usize)>>>,
    pub dice: Arc<parink_core::acu_dice::DiceService>,
    pub logger: Arc<logger::RuntimeLogger>,
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let builder = tauri::Builder::default();
    #[cfg(target_os = "android")]
    let builder = builder.plugin(tauri_plugin_fs::init());
    builder
        .plugin(tauri_plugin_dialog::init())
        .setup(|app| {
            #[cfg(target_os = "android")]
            {
                let cache = app.path().app_cache_dir()?;
                std::fs::create_dir_all(&cache)?;
                let _ = tempfile::env::override_temp_dir(&cache);
            }
            let root = app
                .path()
                .app_data_dir()
                .expect("application data directory");
            // 改 bundle identifier 等于换数据目录：先把旧目录搬到新路径，再让 Store 打开它。
            if let Some(legacy) = migrate::legacy_root_for(&root) {
                match migrate::run(&root, &legacy) {
                    Ok(outcome) => {
                        if !matches!(outcome, migrate::Outcome::NoLegacy) {
                            eprintln!("[migrate] {}", outcome.summary());
                        }
                    }
                    // 搬不动也不阻断启动：旧目录原样留着，日志里能直接看到原因。
                    Err(error) => eprintln!("[migrate] 数据目录迁移失败：{error}"),
                }
            }
            secrets::init_data_root(root.clone());
            let store = Store::open(root.clone()).map_err(|error| error.to_string())?;
            if let Err(error) = store.ensure_default_sheets() {
                eprintln!("default sheets seed failed: {error}");
            }
            match store.refresh_default_sheet_schedule() {
                Ok(true) => eprintln!("[sheets] 已按内置模板补齐默认表格的更新频率"),
                Ok(false) => {}
                Err(error) => eprintln!("default sheet schedule refresh failed: {error}"),
            }
            if let Err(error) = crate::plugin::seed_builtin_plugin(&store) {
                eprintln!("builtin illustration plugin seed failed: {error}");
            }
            let store = Arc::new(store);
            let runtime_logger = Arc::new(logger::RuntimeLogger::new(Arc::clone(&store)));
            runtime_logger.attach_app(app.handle().clone());
            #[cfg(not(target_os = "android"))]
            {
                // 钥匙串单独一段：Store 打开后才知道要搬哪些 account。
                let accounts = migrate::keychain::accounts(&store);
                let report = migrate::keychain::run(&migrate::keychain::KeyringStore, &accounts, &root);
                if !accounts.is_empty() {
                    eprintln!("[migrate] {}", report.summary());
                    runtime_logger.record(parink_core::runtime_log::NewRuntimeLog {
                        trace_id: logger::RuntimeLogger::new_trace_id("migrate"),
                        category: "ipc".into(),
                        level: if report.failed.is_empty() { "info" } else { "warn" }.into(),
                        action: "app.keychain_migrate".into(),
                        status: if report.failed.is_empty() { "ok" } else { "degraded" }.into(),
                        summary: report.summary(),
                        ..Default::default()
                    });
                }
            }
            runtime_logger.record(parink_core::runtime_log::NewRuntimeLog {
                trace_id: logger::RuntimeLogger::new_trace_id("boot"),
                category: "ipc".into(),
                level: "info".into(),
                action: "app.startup".into(),
                status: "ok".into(),
                summary: format!("Parink {} 启动完成", env!("CARGO_PKG_VERSION")),
                ..Default::default()
            });
            app.manage(AppState {
                store,
                cancellations: Arc::new(Mutex::new(HashMap::new())),
                sandbox: sandbox::SandboxState::default(),
                plugin_budget: Arc::new(Mutex::new(HashMap::new())),
                dice: Arc::new(parink_core::acu_dice::DiceService::new()),
                logger: runtime_logger,
            });
            if let Err(error) = sandbox::create(app.handle()) {
                eprintln!("template sandbox unavailable: {error}");
            }
            // 本机 web 桥：设了 PARINK_WEB_ADDR 才启动，浏览器里的前端因此能跑真后端。
            #[cfg(desktop)]
            webserve::start(app.handle().clone());
            #[cfg(desktop)]
            {
                // 仅在托盘创建成功时才拦截关窗缩到托盘；托盘不可用时保持正常关窗退出，避免进程孤立。
                match tray::setup(app.handle()) {
                    Ok(()) => {
                        if let Some(window) = app.get_webview_window("main") {
                            tray::hide_on_close(&window);
                        }
                    }
                    Err(error) => {
                        eprintln!("tray unavailable: {error}");
                    }
                }
            }
            #[cfg(desktop)]
            {
                if std::env::var_os("PARINK_SANDBOX_SELFTEST").is_none() {
                    if let Some(window) = app.get_webview_window("main") {
                        let _ = window.set_theme(Some(tauri::Theme::Dark));
                        let _ = window.center();
                        let _ = window.show();
                    }
                }
                if std::env::var_os("PARINK_SANDBOX_SELFTEST").is_some() {
                    if let Some(window) = app.get_webview_window("main") {
                        let _ = window.hide();
                    }
                    let handle = app.handle().clone();
                    tauri::async_runtime::spawn(async move {
                        tokio::time::sleep(std::time::Duration::from_secs(3)).await;
                        let state = handle.state::<AppState>();
                        let job = serde_json::json!({
                            "userName": "玩家",
                            "charName": "角色",
                            "card": {"name": "角色"},
                            "entries": [],
                            "messages": [],
                            "variables": {"global": {}, "local": {}, "message": {}},
                            "templates": [{"id": "selftest", "text": "<% if (userName === \"玩家\") { %>EJS OK <%= charName %><% } %>"}],
                            "world": "",
                            "chatId": "",
                            "model": "",
                            "runType": "generate",
                            "messageId": null
                        });
                        let result = sandbox::render(&handle, &state, job).await;
                        let mut diagnostics = serde_json::Map::new();
                        if let Some(window) = handle.get_webview_window(sandbox::SANDBOX_LABEL) {
                            let _ = window.eval(
                                "document.title = 'PARINKDBG ' + typeof window.__TAURI_INTERNALS__ + ' ' + typeof window.ParinkTemplate + ' ' + document.readyState + ' ' + document.body.innerHTML.length;",
                            );
                            tokio::time::sleep(std::time::Duration::from_millis(800)).await;
                            diagnostics.insert("title".into(), serde_json::json!(window.title().unwrap_or_default()));
                            diagnostics.insert("url".into(), serde_json::json!(window.url().map(|url| url.to_string()).unwrap_or_default()));
                        }
                        let payload = match result {
                            Ok(value) => serde_json::json!({"ok": true, "value": value, "diag": diagnostics}),
                            Err(error) => serde_json::json!({"ok": false, "error": error, "diag": diagnostics}),
                        };
                        let _ = std::fs::write(
                            std::env::temp_dir().join("parink-sandbox-selftest.json"),
                            serde_json::to_vec_pretty(&payload).unwrap_or_default(),
                        );
                        handle.exit(0);
                    });
                }
            }
            Ok(())
        })
        // 沙箱窗口默认拒绝：Tauri 2 只对 core/plugin 命令做 ACL，应用自定义命令不受保护，
        // 所以由 `sandbox::invoke_guard` 在宿主侧兜底，只放行桥命令。
        .invoke_handler(|invoke: tauri::ipc::Invoke<tauri::Wry>| {
            sandbox::invoke_guard(
                invoke,
                tauri::generate_handler![
                    commands::chat::list_cards,
                    commands::chat::import_card,
                    commands::chat::import_card_file,
                    commands::chat::card_cover,
                    commands::profile::test_profile,
                    commands::profile::list_profile_models,
                    commands::media::save_image_key,
                    commands::media::save_image_service_key,
                    commands::media::save_tts_service_key,
                    commands::media::media_key_present,
                    commands::media::speak_text,
                    commands::media::test_media_service,
                    commands::media::profile_key_present,
                    commands::media::import_key_file,
                    commands::media::generate_image,
                    commands::media::image_data,
                    commands::media::delete_image,
                    commands::chat::read_card,
                    commands::chat::delete_card,
                    commands::chat::list_chats,
                    commands::chat::recent_chats,
                    commands::chat::create_chat,
                    commands::chat::rename_chat,
                    commands::chat::delete_chat,
                    commands::chat::list_messages,
                    commands::chat::search_messages,
                    commands::generate::generate,
                    commands::chat::save_user_message,
                    commands::dice::roll_dice,
                    commands::dice::dice_log,
                    commands::generate::settle_variables,
                    commands::chat::stop_generation,
                    commands::chat::select_swipe,
                    commands::chat::update_variables,
                    commands::chat::fork_chat,
                    commands::chat::export_chat,
                    commands::chat::import_chat,
                    commands::chat::list_plot_threads,
                    commands::chat::save_plot_threads,
                    commands::profile::embed_texts,
                    commands::profile::rerank_documents,
                    commands::profile::list_profiles,
                    commands::profile::save_profile,
                    commands::profile::delete_profile,
                    commands::chat::preview_prompt,
                    commands::chat::render_floors,
                    features::settings_bundle,
                    features::setting_set,
                    features::list_presets,
                    features::import_preset_file,
                    features::preset_detail,
                    features::select_preset,
                    features::delete_preset,
                    features::toggle_preset_item,
                    features::move_preset_item,
                    features::save_preset_sampling,
                    features::save_preset_raw,
                    workbench_assets::workbench_preset_profile,
                    workbench_assets::workbench_preset_run,
                    workbench_assets::workbench_preset_save,
                    workbench_assets::workbench_book_profile,
                    workbench_assets::workbench_book_run,
                    workbench_assets::workbench_book_save,
                    workbench_assets::workbench_create_from_source,
                    workbench_assets::workbench_trial_run,
                    features::update_card_book,
                    worldbooks::list_worldbooks,
                    worldbooks::read_worldbook,
                    worldbooks::write_worldbook,
                    worldbooks::delete_worldbook,
                    worldbooks::get_worldbook_binding,
                    worldbooks::set_worldbook_binding,
                    worldbooks::worldbook_usage,
                    features::update_card_fields,
                    features::update_card_extensions,
                    features::list_sheets,
                    features::import_sheets_file,
                    features::sheet_detail,
                    features::update_sheet_export,
                    features::update_sheet_frequency,
                    features::select_sheets,
                    features::delete_sheets,
                    features::get_memory,
                    features::save_memory_options,
                    features::save_memory_summary,
                    features::delete_memory_summary,
                    features::get_table_data,
                    features::save_table_data,
                    features::run_table_sql,
                    features::list_styles,
                    features::list_image_styles,
                    features::save_style,
                    features::delete_style,
                    features::list_plugins,
                    features::save_plugin,
                    features::read_plugin,
                    features::delete_plugin,
                    features::list_gallery,
                    features::export_backup,
                    features::restore_backup,
                    features::inspect_backup,
                    api_transfer::export_api_bundle,
                    api_transfer::import_api_bundle,
                    extras::export_selected_bundle,
                    features::data_directory,
                    extras::list_writing_skills,
                    extras::save_writing_skills,
                    extras::distill_writing_skill,
                    extras::story_get,
                    extras::story_save,
                    extras::plan_turn,
                    extras::get_review,
                    extras::review_message,
                    extras::restore_review,
                    extras::update_tables,
                    extras::refill_sheet,
                    extras::export_novel,
                    extras::export_card,
                    extras::update_message_content,
                    extras::edit_message_and_recompute,
                    extras::delete_after,
                    extras::list_rollback_snapshots,
                    extras::restore_rollback_snapshot,
                    logger::get_log_config,
                    logger::save_log_config,
                    logger::query_runtime_logs,
                    logger::get_runtime_log_detail,
                    logger::get_trace_logs,
                    logger::clear_runtime_logs,
                    logger::export_runtime_logs,
                    logger::report_frontend_log,
                    extras::dice_check,
                    extras::dice_opposed,
                    extras::dice_stats,
                    extras::acu_dice_state,
                    extras::acu_dice_call,
                    frames::frame_runtime,
                    frames::frame_context,
                    frames::frame_call,
                    frames::frame_set_message,
                    extras::import_android_backup,
                    extras::android_backup_probe,
                    extras::set_card_cover,
                    extras::text_diff,
                    workbench::profile::workbench_profile,
                    workbench::profile::workbench_save,
                    workbench::profile::workbench_inventory,
                    workbench::runner::workbench_run,
                    workbench::runner::workbench_init,
                    workbench_assets::workbench_sheet_run,
                    workbench_assets::workbench_sheet_apply,
                    debugger::run_debugger,
                    debugger::apply_debugger_regex,
                    sandbox::sandbox_ready,
                    sandbox::sandbox_debug,
                    sandbox::template_result,
                    sandbox::plugin_result,
                    plugin::host::plugin_run,
                    plugin::host::plugin_requests,
                    plugin::host::plugin_set_enabled,
                    plugin::host::list_ui_plugins,
                    plugin::host::run_plugin_panel,
                    plugin::host::inspect_plugin_file,
                    plugin::host::inspect_plugin_url,
                    plugin::host::read_plugin_config,
                    plugin::host::save_plugin_config,
                    plugin::hooks::list_plugin_commands,
                    plugin::hooks::run_plugin_command,
                    plugin::hooks::plugin_before_send,
                    plugin::hooks::plugin_notify_chat_open,
                    plugin::hooks::list_plugin_contributions,
                    plugin::hooks::set_plugin_slot_enabled,
                    plugin::hooks::run_plugin_action,
                    plugin::builtin::web_search_config,
                    plugin::builtin::web_search_save_config,
                    plugin::builtin::web_search_test,
                    extras::import_card_cover,
                    features::card_settings_get,
                    features::card_settings_save,
                    features::usage_stats,
                    illustrations::list_illustrations,
                    illustrations::list_all_illustrations,
                    illustrations::illustration_data,
                    illustrations::generate_illustration,
                    illustrations::redraw_illustration,
                    illustrations::reroll_illustration,
                    illustrations::delete_illustration,
                    illustrations::select_illustration,
                ],
            )
        })
        .run(tauri::generate_context!())
        .expect("error while running Parink");
}
