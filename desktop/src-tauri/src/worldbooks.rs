use parink_core::card::parse_world_entries;
use parink_core::model::WorldEntry;
use parink_core::worldbooks::{entry_to_raw, Binding, WorldbookSummary, WorldbookUsage};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use tauri::State;

use crate::AppState;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldbookDetail {
    pub name: String,
    pub entries: Vec<WorldEntry>,
}

#[tauri::command]
pub fn list_worldbooks(state: State<'_, AppState>) -> Result<Vec<WorldbookSummary>, String> {
    state.store.worldbook_summaries().map_err(text)
}

#[tauri::command]
pub fn read_worldbook(
    name: String,
    state: State<'_, AppState>,
) -> Result<Option<WorldbookDetail>, String> {
    let Some(entries) = state.store.worldbook_read(&name).map_err(text)? else {
        return Ok(None);
    };
    Ok(Some(WorldbookDetail {
        name,
        entries: parse_world_entries(&entries),
    }))
}

#[tauri::command]
pub fn write_worldbook(
    name: String,
    entries: Vec<WorldEntry>,
    state: State<'_, AppState>,
) -> Result<WorldbookDetail, String> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err("世界书名字不能为空".to_owned());
    }
    let raw: Vec<Value> = entries.iter().map(entry_to_raw).collect();
    state.store.worldbook_write(trimmed, &raw).map_err(text)?;
    let stored = state.store.worldbook_read(trimmed).map_err(text)?;
    Ok(WorldbookDetail {
        name: trimmed.to_owned(),
        entries: parse_world_entries(&stored.unwrap_or_default()),
    })
}

#[tauri::command]
pub fn delete_worldbook(name: String, state: State<'_, AppState>) -> Result<bool, String> {
    state.store.worldbook_delete(&name).map_err(text)
}

#[tauri::command]
pub fn get_worldbook_binding(
    card_id: String,
    state: State<'_, AppState>,
) -> Result<Binding, String> {
    state.store.worldbook_binding(&card_id).map_err(text)
}

#[tauri::command]
pub fn set_worldbook_binding(
    card_id: String,
    binding: Binding,
    state: State<'_, AppState>,
) -> Result<Binding, String> {
    state
        .store
        .worldbook_set_binding(&card_id, &binding)
        .map_err(text)?;
    state.store.worldbook_binding(&card_id).map_err(text)
}

#[tauri::command]
pub fn worldbook_usage(name: String, state: State<'_, AppState>) -> Result<WorldbookUsage, String> {
    state.store.worldbook_usage(&name).map_err(text)
}

fn text(error: impl std::fmt::Display) -> String {
    error.to_string()
}
