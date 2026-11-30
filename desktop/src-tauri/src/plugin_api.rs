//! 插件宿主数据 API 分发器（SDK v2）：
//! 统一处理沙箱通过 `plugin_requests` 发来的宿主读写请求，
//! 按插件清单声明的 `permissions` 严格门控，绝不泄露 API Key 或越权数据。

use std::collections::{BTreeMap, HashSet};

use parink_core::model::WorldEntry;
use parink_core::story::StoryState;
use serde_json::{json, Value};

use crate::AppState;

/// 插件按对话隔离的 KV 存储键：`plugin_chat_storage:<plugin_id>:<chat_id>`。
pub fn chat_storage_key(plugin_id: &str, chat_id: &str) -> String {
    format!("plugin_chat_storage:{plugin_id}:{chat_id}")
}

fn require_perm(permissions: &HashSet<String>, perm: &str) -> Result<(), String> {
    if permissions.contains(perm) {
        Ok(())
    } else {
        Err(format!("插件未声明 {perm} 权限"))
    }
}

fn req_str<'a>(request: &'a Value, key: &str) -> Option<&'a str> {
    request
        .get(key)
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
}

fn resolve_chat_id<'a>(
    request: &'a Value,
    default_chat_id: Option<&'a str>,
) -> Result<&'a str, String> {
    req_str(request, "chatId")
        .or(default_chat_id.filter(|s| !s.trim().is_empty()))
        .ok_or_else(|| "缺少 chatId（当前不在对话中）".to_owned())
}

fn resolve_card_id(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<String, String> {
    if let Some(cid) = req_str(request, "cardId") {
        return Ok(cid.to_owned());
    }
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let chat = store
        .get_chat(chat_id)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "对话不存在".to_owned())?;
    Ok(chat.card_id)
}

/// 分发一条非 fetch / 非 ask 的宿主 API 请求。
/// 返回 `Some(result)` 表示已认领；`None` 表示未知请求类型。
pub fn handle_request(
    kind: &str,
    request: &Value,
    plugin_id: &str,
    default_chat_id: Option<&str>,
    permissions: &HashSet<String>,
    state: &AppState,
) -> Option<Result<Value, String>> {
    let store = &state.store;
    Some(match kind {
        // ---- 对话与消息 ----
        "chat.info" => {
            if let Err(e) = require_perm(permissions, "chat") {
                return Some(Err(e));
            }
            handle_chat_info(store, request, default_chat_id)
        }
        "chat.messages" => {
            if let Err(e) = require_perm(permissions, "chat") {
                return Some(Err(e));
            }
            handle_chat_messages(store, request, default_chat_id)
        }
        "chat.search" => {
            if let Err(e) = require_perm(permissions, "chat") {
                return Some(Err(e));
            }
            handle_chat_search(store, request, default_chat_id)
        }
        "chat.editMessage" => {
            if let Err(e) = require_perm(permissions, "chat:write") {
                return Some(Err(e));
            }
            handle_chat_edit_message(store, request)
        }
        "chat.appendMessage" => {
            if let Err(e) = require_perm(permissions, "chat:write") {
                return Some(Err(e));
            }
            handle_chat_append_message(store, request, default_chat_id)
        }

        // ---- 角色卡与人设 ----
        "card.get" => {
            if let Err(e) = require_perm(permissions, "card") {
                return Some(Err(e));
            }
            handle_card_get(store, request, default_chat_id)
        }
        "persona.get" => {
            if !permissions.contains("card") && !permissions.contains("chat") {
                return Some(Err("插件未声明 card 或 chat 权限".to_owned()));
            }
            handle_persona_get(store)
        }

        // ---- 世界书 ----
        "worldbook.list" => {
            if let Err(e) = require_perm(permissions, "worldbook") {
                return Some(Err(e));
            }
            handle_worldbook_list(store, request, default_chat_id)
        }
        "worldbook.search" => {
            if let Err(e) = require_perm(permissions, "worldbook") {
                return Some(Err(e));
            }
            handle_worldbook_search(store, request, default_chat_id)
        }
        "worldbook.get" => {
            if let Err(e) = require_perm(permissions, "worldbook") {
                return Some(Err(e));
            }
            handle_worldbook_get(store, request, default_chat_id)
        }
        "worldbook.upsert" => {
            if let Err(e) = require_perm(permissions, "worldbook") {
                return Some(Err(e));
            }
            handle_worldbook_upsert(store, request, default_chat_id)
        }

        // ---- 记忆表格 ----
        "sheets.list" => {
            if let Err(e) = require_perm(permissions, "sheets") {
                return Some(Err(e));
            }
            handle_sheets_list(store, request, default_chat_id)
        }
        "sheets.read" => {
            if let Err(e) = require_perm(permissions, "sheets") {
                return Some(Err(e));
            }
            handle_sheets_read(store, request, default_chat_id)
        }
        "sheets.write" => {
            if let Err(e) = require_perm(permissions, "sheets") {
                return Some(Err(e));
            }
            handle_sheets_write(store, request, default_chat_id)
        }

        // ---- 楼层变量 (MVU) ----
        "variables.get" => {
            if let Err(e) = require_perm(permissions, "variables") {
                return Some(Err(e));
            }
            handle_variables_get(store, request, default_chat_id)
        }
        "variables.set" => {
            if let Err(e) = require_perm(permissions, "variables") {
                return Some(Err(e));
            }
            handle_variables_set(store, request, default_chat_id)
        }

        // ---- 剧情工具 ----
        "story.get" => {
            if let Err(e) = require_perm(permissions, "story") {
                return Some(Err(e));
            }
            handle_story_get(store, request, default_chat_id)
        }
        "story.save" => {
            if let Err(e) = require_perm(permissions, "story") {
                return Some(Err(e));
            }
            handle_story_save(store, request, default_chat_id)
        }

        // ---- 骰子引擎 ----
        "dice.roll" => {
            if let Err(e) = require_perm(permissions, "dice") {
                return Some(Err(e));
            }
            handle_dice_roll(request)
        }
        "dice.check" => {
            if let Err(e) = require_perm(permissions, "dice") {
                return Some(Err(e));
            }
            handle_dice_check(request)
        }

        // ---- 模型列表（不含密钥） ----
        "models.list" => {
            if let Err(e) = require_perm(permissions, "model") {
                return Some(Err(e));
            }
            handle_models_list(store)
        }

        // ---- 按对话隔离的插件存储 ----
        "chatStorage.get" => {
            if let Err(e) = require_perm(permissions, "storage") {
                return Some(Err(e));
            }
            handle_chat_storage_get(store, plugin_id, request, default_chat_id)
        }
        "chatStorage.set" => {
            if let Err(e) = require_perm(permissions, "storage") {
                return Some(Err(e));
            }
            handle_chat_storage_set(store, plugin_id, request, default_chat_id)
        }

        _ => return None,
    })
}

fn handle_chat_info(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let chat = store
        .get_chat(chat_id)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let count = store.all_messages(chat_id).map(|m| m.len()).unwrap_or(0);
    Ok(json!({
        "chatId": chat.id,
        "cardId": chat.card_id,
        "title": chat.title,
        "messageCount": count,
        "updatedAt": chat.updated_at,
    }))
}

fn handle_chat_messages(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let limit = request
        .get("limit")
        .and_then(Value::as_u64)
        .unwrap_or(30)
        .clamp(1, 200) as usize;
    let offset = request.get("offset").and_then(Value::as_u64).unwrap_or(0) as usize;
    let role_filter = req_str(request, "role");
    let history = store.all_messages(chat_id).map_err(|e| e.to_string())?;
    let filtered: Vec<&parink_core::Message> = history
        .iter()
        .filter(|m| role_filter.is_none_or(|r| m.role == r))
        .collect();
    let total = filtered.len();
    let end = total.saturating_sub(offset);
    let start = end.saturating_sub(limit);
    let items: Vec<Value> = filtered[start..end]
        .iter()
        .map(|m| {
            json!({
                "id": m.id,
                "seq": m.seq,
                "role": m.role,
                "content": m.content,
                "createdAt": m.created_at,
                "variables": m.variables.as_deref().and_then(|raw| serde_json::from_str::<Value>(raw).ok()),
            })
        })
        .collect();
    Ok(json!({ "total": total, "messages": items }))
}

fn handle_chat_search(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let query = req_str(request, "query").ok_or_else(|| "缺少搜索关键词 query".to_owned())?;
    let limit = request
        .get("limit")
        .and_then(Value::as_u64)
        .unwrap_or(20)
        .clamp(1, 100) as u32;
    let hits = store
        .search_messages(chat_id, query, limit)
        .map_err(|e| e.to_string())?;
    let items: Vec<Value> = hits
        .into_iter()
        .map(|m| {
            json!({
                "id": m.id,
                "seq": m.seq,
                "role": m.role,
                "content": m.content,
            })
        })
        .collect();
    Ok(Value::Array(items))
}

fn handle_chat_edit_message(store: &parink_core::Store, request: &Value) -> Result<Value, String> {
    let message_id = request
        .get("messageId")
        .and_then(Value::as_i64)
        .ok_or_else(|| "缺少 messageId".to_owned())?;
    let content = request
        .get("content")
        .and_then(Value::as_str)
        .ok_or_else(|| "缺少 content".to_owned())?;
    let updated = store
        .update_message(message_id, Some(content), None)
        .map_err(|e| e.to_string())?;
    Ok(json!({ "id": updated.id, "seq": updated.seq, "content": updated.content }))
}

fn handle_chat_append_message(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let role = req_str(request, "role").unwrap_or("assistant");
    let content = request
        .get("content")
        .and_then(Value::as_str)
        .ok_or_else(|| "缺少 content".to_owned())?;
    let message = if role == "user" {
        store.append_user(chat_id, content)
    } else {
        store.commit_assistant(chat_id, content, None)
    }
    .map_err(|e| e.to_string())?;
    Ok(json!({
        "id": message.id,
        "seq": message.seq,
        "role": message.role,
        "content": message.content,
    }))
}

fn handle_card_get(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let card_id = resolve_card_id(store, request, default_chat_id)?;
    let card = store.read_card(&card_id).map_err(|e| e.to_string())?;
    let settings = store.card_settings(&card_id).unwrap_or_default();
    Ok(json!({
        "id": card_id,
        "name": card.name,
        "description": card.description,
        "personality": card.personality,
        "scenario": card.scenario,
        "firstMes": card.first_mes,
        "mesExample": card.mes_example,
        "tags": card.tags,
        "settings": settings,
    }))
}

fn handle_persona_get(store: &parink_core::Store) -> Result<Value, String> {
    let name = store
        .setting("user_name")
        .ok()
        .flatten()
        .unwrap_or_default();
    let description = store.setting("persona").ok().flatten().unwrap_or_default();
    Ok(json!({ "name": name, "description": description }))
}

fn collect_bound_entries(
    store: &parink_core::Store,
    card_id: &str,
) -> Result<Vec<WorldEntry>, String> {
    let card = store.read_card(card_id).map_err(|e| e.to_string())?;
    let mut entries: Vec<WorldEntry> = card.book.map(|b| b.entries).unwrap_or_default();
    let wb = parink_core::worldbooks::Worldbooks::new(store.root().join("worldbooks"));
    let binding = wb.binding(card_id).unwrap_or_default();
    let mut book_names: Vec<String> = Vec::new();
    if let Some(p) = binding.primary.filter(|s| !s.trim().is_empty()) {
        book_names.push(p);
    }
    for extra in binding.additional {
        if !extra.trim().is_empty() && !book_names.contains(&extra) {
            book_names.push(extra);
        }
    }
    for name in book_names {
        if let Ok(Some(raw_entries)) = wb.read(&name) {
            for val in raw_entries {
                if let Ok(parsed) = serde_json::from_value::<WorldEntry>(val) {
                    entries.push(parsed);
                }
            }
        }
    }
    Ok(entries)
}

fn handle_worldbook_list(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let card_id = resolve_card_id(store, request, default_chat_id)?;
    let entries = collect_bound_entries(store, &card_id)?;
    let items: Vec<Value> = entries
        .into_iter()
        .enumerate()
        .map(|(idx, e)| {
            json!({
                "uid": e.id.unwrap_or(idx as i64),
                "comment": e.comment,
                "keys": e.keys,
                "enabled": e.enabled,
                "constant": e.constant,
                "order": e.insertion_order,
                "chars": e.content.chars().count(),
            })
        })
        .collect();
    Ok(Value::Array(items))
}

fn handle_worldbook_search(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let card_id = resolve_card_id(store, request, default_chat_id)?;
    let query = req_str(request, "query").unwrap_or_default().to_lowercase();
    let limit = request
        .get("limit")
        .and_then(Value::as_u64)
        .unwrap_or(15)
        .clamp(1, 50) as usize;
    let entries = collect_bound_entries(store, &card_id)?;
    let items: Vec<Value> = entries
        .into_iter()
        .enumerate()
        .filter(|(_, e)| {
            if query.is_empty() {
                return true;
            }
            e.comment.to_lowercase().contains(&query)
                || e.content.to_lowercase().contains(&query)
                || e.keys.iter().any(|k| k.to_lowercase().contains(&query))
        })
        .take(limit)
        .map(|(idx, e)| {
            json!({
                "uid": e.id.unwrap_or(idx as i64),
                "comment": e.comment,
                "keys": e.keys,
                "enabled": e.enabled,
                "constant": e.constant,
                "content": e.content,
            })
        })
        .collect();
    Ok(Value::Array(items))
}

fn handle_worldbook_get(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let card_id = resolve_card_id(store, request, default_chat_id)?;
    let uid = request
        .get("uid")
        .and_then(Value::as_i64)
        .ok_or_else(|| "缺少 uid".to_owned())?;
    let entries = collect_bound_entries(store, &card_id)?;
    let entry = entries
        .into_iter()
        .enumerate()
        .find(|(idx, e)| e.id.unwrap_or(*idx as i64) == uid)
        .map(|(_, e)| e)
        .ok_or_else(|| format!("未找到 uid={uid} 的世界书条目"))?;
    serde_json::to_value(entry).map_err(|e| e.to_string())
}

fn handle_worldbook_upsert(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let card_id = resolve_card_id(store, request, default_chat_id)?;
    let entry_val = request
        .get("entry")
        .ok_or_else(|| "缺少 entry 对象".to_owned())?;
    let mut entry: Value = entry_val.clone();
    if !entry.is_object() {
        return Err("entry 必须是对象".into());
    }

    let wb = parink_core::worldbooks::Worldbooks::new(store.root().join("worldbooks"));
    let binding = wb.binding(&card_id).unwrap_or_default();
    let target_book = req_str(request, "book")
        .map(str::to_owned)
        .or(binding.primary.filter(|s| !s.trim().is_empty()))
        .ok_or_else(|| "当前角色卡未绑定独立世界书，请在请求中指定 book 名称".to_owned())?;

    let mut entries = wb
        .read(&target_book)
        .map_err(|e| e.to_string())?
        .unwrap_or_default();
    let uid = entry
        .get("id")
        .or_else(|| entry.get("uid"))
        .and_then(Value::as_i64)
        .unwrap_or_else(|| {
            entries
                .iter()
                .filter_map(|e| e.get("id").or_else(|| e.get("uid")).and_then(Value::as_i64))
                .max()
                .unwrap_or(0)
                + 1
        });
    if let Some(obj) = entry.as_object_mut() {
        obj.insert("id".into(), Value::from(uid));
        obj.insert("uid".into(), Value::from(uid));
    }
    if let Some(slot) = entries
        .iter_mut()
        .find(|e| e.get("id").or_else(|| e.get("uid")).and_then(Value::as_i64) == Some(uid))
    {
        *slot = entry;
    } else {
        entries.push(entry);
    }
    wb.write(&target_book, &entries)
        .map_err(|e| e.to_string())?;
    Ok(json!({ "book": target_book, "uid": uid }))
}

fn handle_sheets_list(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let sheets = if let Ok(card_id) = resolve_card_id(store, request, default_chat_id) {
        crate::features::resolve_card_sheets(store, &card_id)?
    } else {
        crate::features::active_sheets(store)?
    };
    let items: Vec<Value> = sheets
        .into_iter()
        .map(|s| {
            let columns: Vec<String> = parink_core::sheets::Schema::parse(&s.ddl)
                .map(|schema| schema.columns.into_iter().map(|c| c.name).collect())
                .unwrap_or_default();
            json!({
                "name": s.name,
                "columns": columns,
                "frequency": s.frequency,
                "export": s.export,
            })
        })
        .collect();
    Ok(Value::Array(items))
}

fn handle_sheets_read(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let memory = crate::features::load_memory(store, chat_id)?;
    let data = memory.latest_tables();
    if let Some(table) = req_str(request, "table") {
        let rows = data.get(table).cloned().unwrap_or_default();
        return serde_json::to_value(rows).map_err(|e| e.to_string());
    }
    serde_json::to_value(data).map_err(|e| e.to_string())
}

fn handle_sheets_write(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let table = req_str(request, "table").ok_or_else(|| "缺少 table 名称".to_owned())?;
    let rows_val = request
        .get("rows")
        .ok_or_else(|| "缺少 rows 数组".to_owned())?;
    let rows: Vec<BTreeMap<String, String>> =
        serde_json::from_value(rows_val.clone()).map_err(|e| format!("rows 格式无效：{e}"))?;
    let mut memory = crate::features::load_memory(store, chat_id)?;
    let mut data = memory.latest_tables();
    data.insert(table.to_owned(), rows);
    let last_id = store
        .all_messages(chat_id)
        .ok()
        .and_then(|list| list.last().map(|m| m.id))
        .unwrap_or(0);
    memory.put_tables_with_filled(last_id, data, vec![table.to_owned()]);
    crate::features::save_memory(store, chat_id, &memory)?;
    Ok(json!({ "ok": true, "table": table }))
}

fn get_json_path(root: &Value, path: &str) -> Value {
    let mut cur = root;
    for seg in path.split('.').filter(|s| !s.is_empty()) {
        match cur.get(seg) {
            Some(next) => cur = next,
            None => return Value::Null,
        }
    }
    cur.clone()
}

fn set_json_path(root: &mut Value, path: &str, value: Value) {
    let segments: Vec<&str> = path.split('.').filter(|s| !s.is_empty()).collect();
    if segments.is_empty() {
        *root = value;
        return;
    }
    if !root.is_object() {
        *root = json!({});
    }
    let mut cur = root;
    for seg in &segments[..segments.len() - 1] {
        let obj = cur.as_object_mut().unwrap();
        let next = obj.entry((*seg).to_owned()).or_insert_with(|| json!({}));
        if !next.is_object() {
            *next = json!({});
        }
        cur = next;
    }
    if let Some(obj) = cur.as_object_mut() {
        obj.insert((*segments.last().unwrap()).to_owned(), value);
    }
}

fn handle_variables_get(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let history = store.all_messages(chat_id).map_err(|e| e.to_string())?;
    let vars = history
        .iter()
        .rev()
        .find_map(|m| {
            m.variables
                .as_deref()
                .and_then(|raw| serde_json::from_str::<Value>(raw).ok())
        })
        .unwrap_or_else(|| json!({}));
    if let Some(path) = req_str(request, "path") {
        return Ok(get_json_path(&vars, path));
    }
    Ok(vars)
}

fn handle_variables_set(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let path = req_str(request, "path").unwrap_or_default();
    let val = request.get("value").cloned().unwrap_or(Value::Null);
    let history = store.all_messages(chat_id).map_err(|e| e.to_string())?;
    let target = history
        .last()
        .ok_or_else(|| "当前对话没有楼层可写变量".to_owned())?;
    let mut vars = history
        .iter()
        .rev()
        .find_map(|m| {
            m.variables
                .as_deref()
                .and_then(|raw| serde_json::from_str::<Value>(raw).ok())
        })
        .unwrap_or_else(|| json!({}));
    set_json_path(&mut vars, path, val);
    let encoded = serde_json::to_string(&vars).map_err(|e| e.to_string())?;
    store
        .update_variables(target.id, Some(&encoded))
        .map_err(|e| e.to_string())?;
    Ok(vars)
}

fn handle_story_get(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let story = store
        .doc_get(crate::extras::STORY_KIND, chat_id)
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<StoryState>(&raw).ok())
        .unwrap_or_default();
    let plot_threads = crate::commands::load_threads(store, chat_id).unwrap_or_default();
    Ok(json!({
        "threads": story.threads,
        "clues": story.clues,
        "options": story.options,
        "plotThreads": plot_threads.items,
    }))
}

fn handle_story_save(
    store: &parink_core::Store,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let mut story = store
        .doc_get(crate::extras::STORY_KIND, chat_id)
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<StoryState>(&raw).ok())
        .unwrap_or_default();
    if let Some(threads) = request.get("threads") {
        story.threads =
            serde_json::from_value(threads.clone()).map_err(|e| format!("threads 无效：{e}"))?;
    }
    if let Some(clues) = request.get("clues") {
        story.clues =
            serde_json::from_value(clues.clone()).map_err(|e| format!("clues 无效：{e}"))?;
    }
    if let Some(options) = request.get("options") {
        story.options =
            serde_json::from_value(options.clone()).map_err(|e| format!("options 无效：{e}"))?;
    }
    let encoded = serde_json::to_string(&story).map_err(|e| e.to_string())?;
    store
        .doc_put(crate::extras::STORY_KIND, chat_id, chat_id, &encoded)
        .map_err(|e| e.to_string())?;
    serde_json::to_value(story).map_err(|e| e.to_string())
}

fn handle_dice_roll(request: &Value) -> Result<Value, String> {
    let expr = req_str(request, "expression").unwrap_or("1d20");
    let result = parink_core::dice::roll(expr).map_err(|e| e.to_string())?;
    serde_json::to_value(result).map_err(|e| e.to_string())
}

fn handle_dice_check(request: &Value) -> Result<Value, String> {
    let expr = req_str(request, "expression").unwrap_or("1d20");
    let dc = request.get("dc").and_then(Value::as_i64).unwrap_or(10);
    let mode = req_str(request, "mode").unwrap_or("normal");
    let result = parink_core::dice::check(expr, dc, mode).map_err(|e| e.to_string())?;
    serde_json::to_value(result).map_err(|e| e.to_string())
}

fn handle_models_list(store: &parink_core::Store) -> Result<Value, String> {
    let profiles = store.profiles().map_err(|e| e.to_string())?;
    let items: Vec<Value> = profiles
        .into_iter()
        .map(|p| {
            json!({
                "id": p.id,
                "name": p.name,
                "kind": p.kind,
                "model": p.model,
                "contextSize": p.context_size,
            })
        })
        .collect();
    Ok(Value::Array(items))
}

fn handle_chat_storage_get(
    store: &parink_core::Store,
    plugin_id: &str,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let raw = store
        .setting(&chat_storage_key(plugin_id, chat_id))
        .ok()
        .flatten()
        .unwrap_or_else(|| "{}".into());
    let obj: Value = serde_json::from_str(&raw).unwrap_or_else(|_| json!({}));
    if let Some(key) = req_str(request, "key") {
        return Ok(obj.get(key).cloned().unwrap_or(Value::Null));
    }
    Ok(obj)
}

fn handle_chat_storage_set(
    store: &parink_core::Store,
    plugin_id: &str,
    request: &Value,
    default_chat_id: Option<&str>,
) -> Result<Value, String> {
    let chat_id = resolve_chat_id(request, default_chat_id)?;
    let storage_k = chat_storage_key(plugin_id, chat_id);
    let raw = store
        .setting(&storage_k)
        .ok()
        .flatten()
        .unwrap_or_else(|| "{}".into());
    let mut obj: Value = serde_json::from_str(&raw).unwrap_or_else(|_| json!({}));
    if !obj.is_object() {
        obj = json!({});
    }
    if let Some(data) = request.get("data").and_then(Value::as_object) {
        obj = Value::Object(data.clone());
    } else if let Some(key) = req_str(request, "key") {
        let val = request.get("value").cloned().unwrap_or(Value::Null);
        if val.is_null() {
            obj.as_object_mut().unwrap().remove(key);
        } else {
            obj.as_object_mut().unwrap().insert(key.to_owned(), val);
        }
    } else {
        return Err("chatStorage.set 需要提供 key 或 data".to_owned());
    }
    let encoded = serde_json::to_string(&obj).map_err(|e| e.to_string())?;
    store
        .set_setting(&storage_k, Some(&encoded))
        .map_err(|e| e.to_string())?;
    Ok(obj)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_state(tag: &str) -> AppState {
        let dir = std::env::temp_dir().join(format!("parink-papi-{tag}-{}", uuid::Uuid::new_v4()));
        let store = std::sync::Arc::new(parink_core::Store::open(dir).expect("open store"));
        let logger = std::sync::Arc::new(crate::logger::RuntimeLogger::new(store.clone()));
        AppState {
            store,
            cancellations: std::sync::Arc::new(std::sync::Mutex::new(
                std::collections::HashMap::new(),
            )),
            sandbox: crate::sandbox::SandboxState::default(),
            plugin_budget: std::sync::Arc::new(std::sync::Mutex::new(
                std::collections::HashMap::new(),
            )),
            dice: std::sync::Arc::new(parink_core::acu_dice::DiceService::new()),
            logger,
        }
    }

    #[test]
    fn dice_and_chat_storage_and_variables_work_with_permission_guards() {
        let state = test_state("basic");
        let card = state
            .store
            .import_card(json!({ "name": "艾琳", "first_mes": "你好" }))
            .expect("import card");
        let chat = state
            .store
            .create_chat(&card.id, None)
            .expect("create chat");
        state.store.append_user(&chat.id, "探查房间").expect("user");
        state
            .store
            .commit_assistant(&chat.id, "你发现一把钥匙。", None)
            .expect("ai");

        // 无权限被拒绝
        let empty = HashSet::new();
        assert!(handle_request(
            "dice.roll",
            &json!({ "expression": "2d6+1" }),
            "demo",
            Some(&chat.id),
            &empty,
            &state
        )
        .unwrap()
        .is_err());

        // 有权限放行
        let perms: HashSet<String> = [
            "dice",
            "chat",
            "card",
            "storage",
            "variables",
            "story",
            "sheets",
            "model",
        ]
        .into_iter()
        .map(str::to_owned)
        .collect();

        let rolled = handle_request(
            "dice.roll",
            &json!({ "expression": "2d6+1" }),
            "demo",
            Some(&chat.id),
            &perms,
            &state,
        )
        .unwrap()
        .expect("dice");
        assert!(rolled["total"].as_i64().unwrap() >= 3);

        let msgs = handle_request(
            "chat.messages",
            &json!({ "limit": 10 }),
            "demo",
            Some(&chat.id),
            &perms,
            &state,
        )
        .unwrap()
        .expect("msgs");
        assert!(msgs["total"].as_u64().unwrap() >= 2);

        let card_info = handle_request(
            "card.get",
            &json!({}),
            "demo",
            Some(&chat.id),
            &perms,
            &state,
        )
        .unwrap()
        .expect("card");
        assert_eq!(card_info["name"], "艾琳");

        handle_request(
            "chatStorage.set",
            &json!({ "key": "chapter", "value": 3 }),
            "demo",
            Some(&chat.id),
            &perms,
            &state,
        )
        .unwrap()
        .expect("set chat storage");
        let got = handle_request(
            "chatStorage.get",
            &json!({ "key": "chapter" }),
            "demo",
            Some(&chat.id),
            &perms,
            &state,
        )
        .unwrap()
        .expect("get chat storage");
        assert_eq!(got, json!(3));

        handle_request(
            "variables.set",
            &json!({ "path": "hp.current", "value": 85 }),
            "demo",
            Some(&chat.id),
            &perms,
            &state,
        )
        .unwrap()
        .expect("set var");
        let hp = handle_request(
            "variables.get",
            &json!({ "path": "hp.current" }),
            "demo",
            Some(&chat.id),
            &perms,
            &state,
        )
        .unwrap()
        .expect("get var");
        assert_eq!(hp, json!(85));
    }
}
