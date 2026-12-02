//! 由 `scripts/gen_web_dispatch.py` 生成，**不要手改**。
//!
//! 逐条对应 `lib.rs` 的 `generate_handler!` 清单；新增命令后重跑生成脚本。

use serde_json::Value;
use tauri::Manager;

/// 按 tauri 的口径取参数：先 camelCase，再 snake_case；缺省给 null（Option 参数即 None）。
fn arg<T: serde::de::DeserializeOwned>(
    args: &Value,
    camel_case: &str,
    snake_case: &str,
) -> Result<T, String> {
    let value = args
        .get(camel_case)
        .or_else(|| args.get(snake_case))
        .cloned()
        .unwrap_or(Value::Null);
    serde_json::from_value(value).map_err(|error| format!("参数 {camel_case} 解析失败：{error}"))
}

fn to_value<T: serde::Serialize>(value: T) -> Result<Value, String> {
    serde_json::to_value(value).map_err(|error| error.to_string())
}

/// 调用一条桌面命令；未接入的命令返回可读错误，前端据此提示。
pub async fn dispatch(app: &tauri::AppHandle, cmd: &str, args: &Value) -> Result<Value, String> {
    match cmd {
        "list_cards" => {
            let state = app.state::<crate::AppState>();
            let out =
                crate::commands::chat::list_cards(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_card" => {
            let state = app.state::<crate::AppState>();
            let p_raw = arg(args, "raw", "raw")?;
            let out = crate::commands::chat::import_card(p_raw, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_card_file" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let out = crate::commands::chat::import_card_file(p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "card_cover" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let out = crate::commands::chat::card_cover(p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "test_profile" => {
            let state = app.state::<crate::AppState>();
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::commands::profile::test_profile(p_profile_id, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_profile_models" => {
            let state = app.state::<crate::AppState>();
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_endpoint = arg(args, "endpoint", "endpoint")?;
            let p_kind = arg(args, "kind", "kind")?;
            let p_api_key = arg(args, "apiKey", "api_key")?;
            let out = crate::commands::profile::list_profile_models(
                p_profile_id,
                p_endpoint,
                p_kind,
                p_api_key,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_image_key" => {
            let p_key = arg(args, "key", "key")?;
            crate::commands::media::save_image_key(p_key).map_err(|error| error.to_string())?;
            to_value(())
        }
        "save_image_service_key" => {
            let p_service_id = arg(args, "serviceId", "service_id")?;
            let p_key = arg(args, "key", "key")?;
            crate::commands::media::save_image_service_key(p_service_id, p_key)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "save_tts_service_key" => {
            let p_service_id = arg(args, "serviceId", "service_id")?;
            let p_key = arg(args, "key", "key")?;
            crate::commands::media::save_tts_service_key(p_service_id, p_key)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "media_key_present" => {
            let p_kind = arg(args, "kind", "kind")?;
            let p_service_id = arg(args, "serviceId", "service_id")?;
            let out = crate::commands::media::media_key_present(p_kind, p_service_id)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "speak_text" => {
            let state = app.state::<crate::AppState>();
            let p_text = arg(args, "text", "text")?;
            let out = crate::commands::media::speak_text(p_text, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "test_media_service" => {
            let state = app.state::<crate::AppState>();
            let p_kind = arg(args, "kind", "kind")?;
            let p_service_id = arg(args, "serviceId", "service_id")?;
            let out = crate::commands::media::test_media_service(p_kind, p_service_id, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "profile_key_present" => {
            let state = app.state::<crate::AppState>();
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::commands::media::profile_key_present(p_profile_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_key_file" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let p_password = arg(args, "password", "password")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out =
                crate::commands::media::import_key_file(p_path, p_password, p_profile_id, state)
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "generate_image" => {
            let state = app.state::<crate::AppState>();
            let p_prompt = arg(args, "prompt", "prompt")?;
            let out = crate::commands::media::generate_image(p_prompt, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "image_data" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let out = crate::commands::media::image_data(p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_image" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            crate::commands::media::delete_image(p_id, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "read_card" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let out =
                crate::commands::chat::read_card(p_id, state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_card" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            crate::commands::chat::delete_card(p_id, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "list_chats" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let out = crate::commands::chat::list_chats(p_card_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "recent_chats" => {
            let state = app.state::<crate::AppState>();
            let out =
                crate::commands::chat::recent_chats(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "create_chat" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_opening_id = arg(args, "openingId", "opening_id")?;
            let out = crate::commands::chat::create_chat(p_card_id, p_opening_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "rename_chat" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let p_title = arg(args, "title", "title")?;
            crate::commands::chat::rename_chat(p_id, p_title, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "delete_chat" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            crate::commands::chat::delete_chat(p_id, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "list_messages" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_before = arg(args, "before", "before")?;
            let p_limit = arg(args, "limit", "limit")?;
            let p_from = arg(args, "from", "from")?;
            let out =
                crate::commands::chat::list_messages(p_chat_id, p_before, p_limit, p_from, state)
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "search_messages" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_query = arg(args, "query", "query")?;
            let out = crate::commands::chat::search_messages(p_chat_id, p_query, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "generate" => {
            let state = app.state::<crate::AppState>();
            let p_request = arg(args, "request", "request")?;
            let out = crate::commands::generate::generate(p_request, app.clone(), state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_user_message" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_text = arg(args, "text", "text")?;
            let out = crate::commands::chat::save_user_message(p_chat_id, p_text, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "roll_dice" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_expression = arg(args, "expression", "expression")?;
            let out = crate::commands::dice::roll_dice(p_chat_id, p_expression, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "dice_log" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::commands::dice::dice_log(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "settle_variables" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::commands::generate::settle_variables(p_chat_id, p_profile_id, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "stop_generation" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::commands::chat::stop_generation(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "select_swipe" => {
            let state = app.state::<crate::AppState>();
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_index = arg(args, "index", "index")?;
            let out = crate::commands::chat::select_swipe(p_message_id, p_index, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "update_variables" => {
            let state = app.state::<crate::AppState>();
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_variables = arg(args, "variables", "variables")?;
            crate::commands::chat::update_variables(p_message_id, p_variables, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "fork_chat" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_through_seq = arg(args, "throughSeq", "through_seq")?;
            let out = crate::commands::chat::fork_chat(p_chat_id, p_through_seq, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "export_chat" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_path = arg(args, "path", "path")?;
            crate::commands::chat::export_chat(p_chat_id, p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "import_chat" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_path = arg(args, "path", "path")?;
            let out = crate::commands::chat::import_chat(p_card_id, p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_plot_threads" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::commands::chat::list_plot_threads(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_plot_threads" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_items = arg(args, "items", "items")?;
            let out = crate::commands::chat::save_plot_threads(p_chat_id, p_items, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "embed_texts" => {
            let state = app.state::<crate::AppState>();
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_texts = arg(args, "texts", "texts")?;
            let out = crate::commands::profile::embed_texts(p_profile_id, p_texts, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "rerank_documents" => {
            let state = app.state::<crate::AppState>();
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_query = arg(args, "query", "query")?;
            let p_documents = arg(args, "documents", "documents")?;
            let p_top = arg(args, "top", "top")?;
            let out = crate::commands::profile::rerank_documents(
                p_profile_id,
                p_query,
                p_documents,
                p_top,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_profiles" => {
            let state = app.state::<crate::AppState>();
            let out = crate::commands::profile::list_profiles(state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_profile" => {
            let state = app.state::<crate::AppState>();
            let p_request = arg(args, "request", "request")?;
            let out = crate::commands::profile::save_profile(p_request, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_profile" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let out = crate::commands::profile::delete_profile(p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "preview_prompt" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::commands::chat::preview_prompt(p_chat_id, app.clone(), state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "render_floors" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message_ids = arg(args, "messageIds", "message_ids")?;
            let out =
                crate::commands::chat::render_floors(p_chat_id, p_message_ids, app.clone(), state)
                    .await
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "settings_bundle" => {
            let state = app.state::<crate::AppState>();
            let out = crate::features::settings_bundle(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "setting_set" => {
            let state = app.state::<crate::AppState>();
            let p_key = arg(args, "key", "key")?;
            let p_value = arg(args, "value", "value")?;
            crate::features::setting_set(p_key, p_value, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "list_presets" => {
            let state = app.state::<crate::AppState>();
            let out = crate::features::list_presets(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_preset_file" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let out = crate::features::import_preset_file(p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "preset_detail" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out =
                crate::features::preset_detail(p_name, state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "select_preset" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            crate::features::select_preset(p_name, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "delete_preset" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            crate::features::delete_preset(p_name, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "toggle_preset_item" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_identifier = arg(args, "identifier", "identifier")?;
            let p_enabled = arg(args, "enabled", "enabled")?;
            let out = crate::features::toggle_preset_item(p_name, p_identifier, p_enabled, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "move_preset_item" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_identifier = arg(args, "identifier", "identifier")?;
            let p_delta = arg(args, "delta", "delta")?;
            let out = crate::features::move_preset_item(p_name, p_identifier, p_delta, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_preset_sampling" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_sampling = arg(args, "sampling", "sampling")?;
            let out = crate::features::save_preset_sampling(p_name, p_sampling, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_preset_raw" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_raw = arg(args, "raw", "raw")?;
            let out = crate::features::save_preset_raw(p_name, p_raw, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_preset_profile" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out = crate::workbench_assets::workbench_preset_profile(p_name, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_preset_run" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_request = arg(args, "request", "request")?;
            let p_web_search = arg(args, "webSearch", "web_search")?;
            let out = crate::workbench_assets::workbench_preset_run(
                p_name,
                p_profile_id,
                p_request,
                p_web_search,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_preset_save" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_profile = arg(args, "profile", "profile")?;
            let out = crate::workbench_assets::workbench_preset_save(p_name, p_profile, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_book_profile" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out = crate::workbench_assets::workbench_book_profile(p_name, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_book_run" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_request = arg(args, "request", "request")?;
            let p_web_search = arg(args, "webSearch", "web_search")?;
            let out = crate::workbench_assets::workbench_book_run(
                p_name,
                p_profile_id,
                p_request,
                p_web_search,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_book_save" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_profile = arg(args, "profile", "profile")?;
            let out = crate::workbench_assets::workbench_book_save(p_name, p_profile, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_create_from_source" => {
            let state = app.state::<crate::AppState>();
            let p_kind = arg(args, "kind", "kind")?;
            let p_name = arg(args, "name", "name")?;
            let p_source_text = arg(args, "sourceText", "source_text")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_request = arg(args, "request", "request")?;
            let p_web_search = arg(args, "webSearch", "web_search")?;
            let out = crate::workbench_assets::workbench_create_from_source(
                p_kind,
                p_name,
                p_source_text,
                p_profile_id,
                p_request,
                p_web_search,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_trial_run" => {
            let state = app.state::<crate::AppState>();
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_card_raw = arg(args, "cardRaw", "card_raw")?;
            let p_user_input = arg(args, "userInput", "user_input")?;
            let out = crate::workbench_assets::workbench_trial_run(
                p_profile_id,
                p_card_id,
                p_card_raw,
                p_user_input,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "update_card_book" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_entries = arg(args, "entries", "entries")?;
            let p_name = arg(args, "name", "name")?;
            let p_scan_depth = arg(args, "scanDepth", "scan_depth")?;
            let p_token_budget = arg(args, "tokenBudget", "token_budget")?;
            let p_recursive = arg(args, "recursive", "recursive")?;
            let out = crate::features::update_card_book(
                p_card_id,
                p_entries,
                p_name,
                p_scan_depth,
                p_token_budget,
                p_recursive,
                state,
            )
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_worldbooks" => {
            let state = app.state::<crate::AppState>();
            let out =
                crate::worldbooks::list_worldbooks(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "read_worldbook" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out = crate::worldbooks::read_worldbook(p_name, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "write_worldbook" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_entries = arg(args, "entries", "entries")?;
            let out = crate::worldbooks::write_worldbook(p_name, p_entries, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_worldbook" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out = crate::worldbooks::delete_worldbook(p_name, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "get_worldbook_binding" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let out = crate::worldbooks::get_worldbook_binding(p_card_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "set_worldbook_binding" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_binding = arg(args, "binding", "binding")?;
            let out = crate::worldbooks::set_worldbook_binding(p_card_id, p_binding, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "worldbook_usage" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out = crate::worldbooks::worldbook_usage(p_name, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "update_card_fields" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_fields = arg(args, "fields", "fields")?;
            let out = crate::features::update_card_fields(p_card_id, p_fields, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "update_card_extensions" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_extensions = arg(args, "extensions", "extensions")?;
            let out = crate::features::update_card_extensions(p_card_id, p_extensions, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_sheets" => {
            let state = app.state::<crate::AppState>();
            let out = crate::features::list_sheets(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_sheets_file" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let out = crate::features::import_sheets_file(p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "sheet_detail" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out =
                crate::features::sheet_detail(p_name, state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "update_sheet_export" => {
            let state = app.state::<crate::AppState>();
            let p_template = arg(args, "template", "template")?;
            let p_sheet = arg(args, "sheet", "sheet")?;
            let p_export = arg(args, "export", "export")?;
            let out = crate::features::update_sheet_export(p_template, p_sheet, p_export, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "update_sheet_frequency" => {
            let state = app.state::<crate::AppState>();
            let p_template = arg(args, "template", "template")?;
            let p_sheet = arg(args, "sheet", "sheet")?;
            let p_frequency = arg(args, "frequency", "frequency")?;
            let out =
                crate::features::update_sheet_frequency(p_template, p_sheet, p_frequency, state)
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "select_sheets" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            crate::features::select_sheets(p_name, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "delete_sheets" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            crate::features::delete_sheets(p_name, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "get_memory" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out =
                crate::features::get_memory(p_chat_id, state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_memory_options" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_items = arg(args, "items", "items")?;
            let out = crate::features::save_memory_options(p_chat_id, p_items, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_memory_summary" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_from = arg(args, "from", "from")?;
            let p_to = arg(args, "to", "to")?;
            let p_text = arg(args, "text", "text")?;
            let out = crate::features::save_memory_summary(p_chat_id, p_from, p_to, p_text, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_memory_summary" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_from = arg(args, "from", "from")?;
            let out = crate::features::delete_memory_summary(p_chat_id, p_from, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "get_table_data" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::features::get_table_data(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_table_data" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_data = arg(args, "data", "data")?;
            let out = crate::features::save_table_data(p_chat_id, p_data, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "run_table_sql" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_sql = arg(args, "sql", "sql")?;
            let out = crate::features::run_table_sql(p_chat_id, p_sql, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_styles" => {
            let state = app.state::<crate::AppState>();
            let out = crate::features::list_styles(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_image_styles" => {
            let state = app.state::<crate::AppState>();
            let out =
                crate::features::list_image_styles(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_style" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_data = arg(args, "data", "data")?;
            crate::features::save_style(p_name, p_data, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "delete_style" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            crate::features::delete_style(p_name, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "list_plugins" => {
            let state = app.state::<crate::AppState>();
            let out = crate::features::list_plugins(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_plugin" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_data = arg(args, "data", "data")?;
            crate::features::save_plugin(p_name, p_data, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "read_plugin" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let out =
                crate::features::read_plugin(p_name, state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_plugin" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            crate::features::delete_plugin(p_name, state).map_err(|error| error.to_string())?;
            to_value(())
        }
        "list_gallery" => {
            let state = app.state::<crate::AppState>();
            let out = crate::features::list_gallery(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "export_backup" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let out = crate::features::export_backup(p_path, app.clone(), state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "restore_backup" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            crate::features::restore_backup(p_path, app.clone(), state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "inspect_backup" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let out = crate::features::inspect_backup(p_path, app.clone(), state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "export_api_bundle" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let p_profile_ids = arg(args, "profileIds", "profile_ids")?;
            let out = crate::api_transfer::export_api_bundle(p_path, p_profile_ids, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_api_bundle" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let p_password = arg(args, "password", "password")?;
            let out =
                crate::api_transfer::import_api_bundle(p_path, p_password, app.clone(), state)
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "export_selected_bundle" => {
            let state = app.state::<crate::AppState>();
            let p_selection = arg(args, "selection", "selection")?;
            let p_path = arg(args, "path", "path")?;
            let out =
                crate::extras::export_selected_bundle(p_selection, p_path, app.clone(), state)
                    .await
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "data_directory" => {
            let state = app.state::<crate::AppState>();
            let out = crate::features::data_directory(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_writing_skills" => {
            let state = app.state::<crate::AppState>();
            let out =
                crate::extras::list_writing_skills(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_writing_skills" => {
            let state = app.state::<crate::AppState>();
            let p_custom = arg(args, "custom", "custom")?;
            let p_enabled = arg(args, "enabled", "enabled")?;
            crate::extras::save_writing_skills(p_custom, p_enabled, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "distill_writing_skill" => {
            let state = app.state::<crate::AppState>();
            let p_sample = arg(args, "sample", "sample")?;
            let p_request = arg(args, "request", "request")?;
            let p_stage = arg(args, "stage", "stage")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::extras::distill_writing_skill(
                p_sample,
                p_request,
                p_stage,
                p_profile_id,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "story_get" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out =
                crate::extras::story_get(p_chat_id, state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "story_save" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_story = arg(args, "story", "story")?;
            let out = crate::extras::story_save(p_chat_id, p_story, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "plan_turn" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_input = arg(args, "input", "input")?;
            let out =
                crate::extras::plan_turn(p_chat_id, p_profile_id, p_input, app.clone(), state)
                    .await
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "get_review" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let out = crate::extras::get_review(p_chat_id, p_message_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "review_message" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_apply_edits = arg(args, "applyEdits", "apply_edits")?;
            let out = crate::extras::review_message(
                p_chat_id,
                p_message_id,
                p_profile_id,
                p_apply_edits,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "restore_review" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let out = crate::extras::restore_review(p_chat_id, p_message_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "update_tables" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let out = crate::extras::update_tables(p_chat_id, p_profile_id, p_message_id, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "refill_sheet" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_sheet = arg(args, "sheet", "sheet")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_guidance = arg(args, "guidance", "guidance")?;
            let out = crate::extras::refill_sheet(
                p_chat_id,
                p_sheet,
                p_profile_id,
                p_message_id,
                p_guidance,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "export_novel" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_path = arg(args, "path", "path")?;
            let p_title = arg(args, "title", "title")?;
            let out = crate::extras::export_novel(p_chat_id, p_path, p_title, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "export_card" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_path = arg(args, "path", "path")?;
            crate::extras::export_card(p_card_id, p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "update_message_content" => {
            let state = app.state::<crate::AppState>();
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_content = arg(args, "content", "content")?;
            let out = crate::extras::update_message_content(p_message_id, p_content, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "edit_message_and_recompute" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_content = arg(args, "content", "content")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::extras::edit_message_and_recompute(
                p_chat_id,
                p_message_id,
                p_content,
                p_profile_id,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_after" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_keep_through_seq = arg(args, "keepThroughSeq", "keep_through_seq")?;
            let out = crate::extras::delete_after(p_chat_id, p_keep_through_seq, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_rollback_snapshots" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::extras::list_rollback_snapshots(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "restore_rollback_snapshot" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_snapshot_id = arg(args, "snapshotId", "snapshot_id")?;
            let out = crate::extras::restore_rollback_snapshot(p_chat_id, p_snapshot_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "get_log_config" => {
            let state = app.state::<crate::AppState>();
            let out = crate::logger::get_log_config(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_log_config" => {
            let state = app.state::<crate::AppState>();
            let p_config = arg(args, "config", "config")?;
            let out = crate::logger::save_log_config(p_config, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "query_runtime_logs" => {
            let state = app.state::<crate::AppState>();
            let p_query = arg(args, "query", "query")?;
            let out = crate::logger::query_runtime_logs(p_query, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "get_runtime_log_detail" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let out = crate::logger::get_runtime_log_detail(p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "get_trace_logs" => {
            let state = app.state::<crate::AppState>();
            let p_trace_id = arg(args, "traceId", "trace_id")?;
            let out = crate::logger::get_trace_logs(p_trace_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "clear_runtime_logs" => {
            let state = app.state::<crate::AppState>();
            let p_category = arg(args, "category", "category")?;
            let out = crate::logger::clear_runtime_logs(p_category, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "export_runtime_logs" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let p_query = arg(args, "query", "query")?;
            let out = crate::logger::export_runtime_logs(p_path, p_query, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "report_frontend_log" => {
            let state = app.state::<crate::AppState>();
            let p_payload = arg(args, "payload", "payload")?;
            crate::logger::report_frontend_log(p_payload, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "dice_check" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_expression = arg(args, "expression", "expression")?;
            let p_dc = arg(args, "dc", "dc")?;
            let p_mode = arg(args, "mode", "mode")?;
            let out = crate::extras::dice_check(p_chat_id, p_expression, p_dc, p_mode, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "dice_opposed" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_left = arg(args, "left", "left")?;
            let p_right = arg(args, "right", "right")?;
            let p_dc = arg(args, "dc", "dc")?;
            let p_mode = arg(args, "mode", "mode")?;
            let out = crate::extras::dice_opposed(p_chat_id, p_left, p_right, p_dc, p_mode, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "dice_stats" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out =
                crate::extras::dice_stats(p_chat_id, state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "acu_dice_state" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::extras::acu_dice_state(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "acu_dice_call" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_method = arg(args, "method", "method")?;
            let p_args = arg(args, "args", "args")?;
            let out = crate::extras::acu_dice_call(p_chat_id, p_method, p_args, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "frame_runtime" => {
            let out = crate::frames::frame_runtime();
            to_value(out)
        }
        "frame_context" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::frames::frame_context(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "frame_call" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_method = arg(args, "method", "method")?;
            let p_args = arg(args, "args", "args")?;
            let out = crate::frames::frame_call(
                p_chat_id,
                p_profile_id,
                p_method,
                p_args,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "frame_set_message" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_index = arg(args, "index", "index")?;
            let p_content = arg(args, "content", "content")?;
            let p_swipe = arg(args, "swipe", "swipe")?;
            let out =
                crate::frames::frame_set_message(p_chat_id, p_index, p_content, p_swipe, state)
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_android_backup" => {
            let state = app.state::<crate::AppState>();
            let p_path = arg(args, "path", "path")?;
            let out = crate::extras::import_android_backup(p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "android_backup_probe" => {
            let p_path = arg(args, "path", "path")?;
            let out =
                crate::extras::android_backup_probe(p_path).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "set_card_cover" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_image_id = arg(args, "imageId", "image_id")?;
            crate::extras::set_card_cover(p_card_id, p_image_id, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "text_diff" => {
            let p_before = arg(args, "before", "before")?;
            let p_after = arg(args, "after", "after")?;
            let out = crate::extras::text_diff(p_before, p_after);
            to_value(out)
        }
        "workbench_profile" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let out = crate::workbench::profile::workbench_profile(p_card_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_save" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_profile = arg(args, "profile", "profile")?;
            let out = crate::workbench::profile::workbench_save(p_card_id, p_profile, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_inventory" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let out = crate::workbench::profile::workbench_inventory(p_card_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_run" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_step = arg(args, "step", "step")?;
            let p_request = arg(args, "request", "request")?;
            let p_web_search = arg(args, "webSearch", "web_search")?;
            let out = crate::workbench::runner::workbench_run(
                p_card_id,
                p_profile_id,
                p_step,
                p_request,
                p_web_search,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_init" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_request = arg(args, "request", "request")?;
            let p_force = arg(args, "force", "force")?;
            let p_web_search = arg(args, "webSearch", "web_search")?;
            let out = crate::workbench::runner::workbench_init(
                p_card_id,
                p_profile_id,
                p_request,
                p_force,
                p_web_search,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_sheet_run" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let p_ref_card_id = arg(args, "refCardId", "ref_card_id")?;
            let p_ref_book_name = arg(args, "refBookName", "ref_book_name")?;
            let p_request = arg(args, "request", "request")?;
            let out = crate::workbench_assets::workbench_sheet_run(
                p_name,
                p_profile_id,
                p_ref_card_id,
                p_ref_book_name,
                p_request,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "workbench_sheet_apply" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_sheets = arg(args, "sheets", "sheets")?;
            let p_activate = arg(args, "activate", "activate")?;
            let out =
                crate::workbench_assets::workbench_sheet_apply(p_name, p_sheets, p_activate, state)
                    .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "run_debugger" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_problem = arg(args, "problem", "problem")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::debugger::run_debugger(
                p_chat_id,
                p_message_id,
                p_problem,
                p_profile_id,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "apply_debugger_regex" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_regex = arg(args, "regex", "regex")?;
            crate::debugger::apply_debugger_regex(p_chat_id, p_regex, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "sandbox_ready" => {
            let state = app.state::<crate::AppState>();
            crate::sandbox::sandbox_ready(state);
            to_value(())
        }
        "sandbox_debug" => {
            let p_text = arg(args, "text", "text")?;
            crate::sandbox::sandbox_debug(p_text);
            to_value(())
        }
        "template_result" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let p_result = arg(args, "result", "result")?;
            let p_error = arg(args, "error", "error")?;
            crate::sandbox::template_result(p_id, p_result, p_error, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "plugin_result" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let p_result = arg(args, "result", "result")?;
            let p_error = arg(args, "error", "error")?;
            crate::sandbox::plugin_result(p_id, p_result, p_error, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "plugin_run" => {
            let state = app.state::<crate::AppState>();
            let p_plugin_id = arg(args, "pluginId", "plugin_id")?;
            let p_event = arg(args, "event", "event")?;
            let p_payload = arg(args, "payload", "payload")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::plugin::host::plugin_run(
                p_plugin_id,
                p_event,
                p_payload,
                p_profile_id,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "plugin_requests" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let p_requests = arg(args, "requests", "requests")?;
            let p_policy = arg(args, "policy", "policy")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::plugin::host::plugin_requests(
                p_id,
                p_requests,
                p_policy,
                p_profile_id,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "plugin_set_enabled" => {
            let state = app.state::<crate::AppState>();
            let p_name = arg(args, "name", "name")?;
            let p_enabled = arg(args, "enabled", "enabled")?;
            let out = crate::plugin::host::plugin_set_enabled(p_name, p_enabled, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_ui_plugins" => {
            let state = app.state::<crate::AppState>();
            let out =
                crate::plugin::host::list_ui_plugins(state).map_err(|error| error.to_string())?;
            to_value(out)
        }
        "run_plugin_panel" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_action = arg(args, "action", "action")?;
            let p_values = arg(args, "values", "values")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::plugin::host::run_plugin_panel(
                p_id,
                p_chat_id,
                p_action,
                p_values,
                p_profile_id,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "inspect_plugin_file" => {
            let p_path = arg(args, "path", "path")?;
            let out = crate::plugin::host::inspect_plugin_file(p_path)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "inspect_plugin_url" => {
            let p_url = arg(args, "url", "url")?;
            let out = crate::plugin::host::inspect_plugin_url(p_url)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "read_plugin_config" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let out = crate::plugin::host::read_plugin_config(p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "save_plugin_config" => {
            let state = app.state::<crate::AppState>();
            let p_id = arg(args, "id", "id")?;
            let p_values = arg(args, "values", "values")?;
            let out = crate::plugin::host::save_plugin_config(p_id, p_values, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_plugin_commands" => {
            let state = app.state::<crate::AppState>();
            let out = crate::plugin::hooks::list_plugin_commands(state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "run_plugin_command" => {
            let state = app.state::<crate::AppState>();
            let p_command = arg(args, "command", "command")?;
            let p_args = arg(args, "args", "args")?;
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::plugin::hooks::run_plugin_command(
                p_command,
                p_args,
                p_chat_id,
                p_profile_id,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "plugin_before_send" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_text = arg(args, "text", "text")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::plugin::hooks::plugin_before_send(
                p_chat_id,
                p_text,
                p_profile_id,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "plugin_notify_chat_open" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            crate::plugin::hooks::plugin_notify_chat_open(
                p_chat_id,
                p_profile_id,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(())
        }
        "list_plugin_contributions" => {
            let state = app.state::<crate::AppState>();
            let out = crate::plugin::hooks::list_plugin_contributions(state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "set_plugin_slot_enabled" => {
            let state = app.state::<crate::AppState>();
            let p_plugin_id = arg(args, "pluginId", "plugin_id")?;
            let p_slot = arg(args, "slot", "slot")?;
            let p_enabled = arg(args, "enabled", "enabled")?;
            let out = crate::plugin::hooks::set_plugin_slot_enabled(
                p_plugin_id,
                p_slot,
                p_enabled,
                state,
            )
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "run_plugin_action" => {
            let state = app.state::<crate::AppState>();
            let p_plugin_id = arg(args, "pluginId", "plugin_id")?;
            let p_action_id = arg(args, "actionId", "action_id")?;
            let p_surface = arg(args, "surface", "surface")?;
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message = arg(args, "message", "message")?;
            let p_draft = arg(args, "draft", "draft")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::plugin::hooks::run_plugin_action(
                p_plugin_id,
                p_action_id,
                p_surface,
                p_chat_id,
                p_message,
                p_draft,
                p_profile_id,
                app.clone(),
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "web_search_config" => {
            let state = app.state::<crate::AppState>();
            let out = crate::plugin::builtin::web_search_config(state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "web_search_save_config" => {
            let state = app.state::<crate::AppState>();
            let p_request = arg(args, "request", "request")?;
            let out = crate::plugin::builtin::web_search_save_config(p_request, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "web_search_test" => {
            let state = app.state::<crate::AppState>();
            let out = crate::plugin::builtin::web_search_test(state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "import_card_cover" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_path = arg(args, "path", "path")?;
            crate::extras::import_card_cover(p_card_id, p_path, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "card_settings_get" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let out = crate::features::card_settings_get(p_card_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "card_settings_save" => {
            let state = app.state::<crate::AppState>();
            let p_card_id = arg(args, "cardId", "card_id")?;
            let p_settings = arg(args, "settings", "settings")?;
            let out = crate::features::card_settings_save(p_card_id, p_settings, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "usage_stats" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::features::usage_stats(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_illustrations" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let out = crate::illustrations::list_illustrations(p_chat_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "list_all_illustrations" => {
            let state = app.state::<crate::AppState>();
            let out = crate::illustrations::list_all_illustrations(state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "illustration_data" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_id = arg(args, "id", "id")?;
            let out = crate::illustrations::illustration_data(p_chat_id, p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "generate_illustration" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_message_id = arg(args, "messageId", "message_id")?;
            let p_prompt = arg(args, "prompt", "prompt")?;
            let p_profile_id = arg(args, "profileId", "profile_id")?;
            let out = crate::illustrations::generate_illustration(
                p_chat_id,
                p_message_id,
                p_prompt,
                p_profile_id,
                state,
            )
            .await
            .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "redraw_illustration" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_id = arg(args, "id", "id")?;
            let p_prompt = arg(args, "prompt", "prompt")?;
            let out = crate::illustrations::redraw_illustration(p_chat_id, p_id, p_prompt, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "reroll_illustration" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_id = arg(args, "id", "id")?;
            let out = crate::illustrations::reroll_illustration(p_chat_id, p_id, state)
                .await
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        "delete_illustration" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_id = arg(args, "id", "id")?;
            crate::illustrations::delete_illustration(p_chat_id, p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(())
        }
        "select_illustration" => {
            let state = app.state::<crate::AppState>();
            let p_chat_id = arg(args, "chatId", "chat_id")?;
            let p_id = arg(args, "id", "id")?;
            let out = crate::illustrations::select_illustration(p_chat_id, p_id, state)
                .map_err(|error| error.to_string())?;
            to_value(out)
        }
        other => Err(format!("该命令尚未接入 web 桥：{other}")),
    }
}
