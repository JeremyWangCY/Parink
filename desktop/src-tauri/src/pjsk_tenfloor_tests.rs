//! 真实库十楼实测：pjsk 卡 + Ny 预设，每层从记录表的候选行动里挑一条当下一步路线，跑完导出 EPUB/TXT。
//!
//! 与界面「生成」用的是同一批后端零件（`apply_profile_to_card` / `apply_preset_profile` /
//! `build_prompt` / `stream_model` / `commit_assistant` / `run_due_fill_with_config`），
//! 只是省掉了 Tauri 命令层的 AppHandle 与流式事件。导出走 `parink_core::novel` 的
//! `export_novel` 同款参数（含按楼层表格快照回溯的候选行动）。
//!
//! 需要 `PARINK_TEST_STORE`（eval3 数据目录）；产物目录用 `PARINK_TENFLOOR_OUT`，
//! 卡 / 预设 / 主模型 profile 可用 `PARINK_TEST_CARD` / `PARINK_TEST_PRESET` /
//! `PARINK_TEST_PROFILE` 覆盖。密钥只从系统凭据库读，不打印、不落盘。

use super::*;

use parink_core::preset::{build_prompt, BuildOptions, Preset};
use tokio_util::sync::CancellationToken;

/// 环境变量指向的数据目录；未设置时打印并跳过（与其它 live 用例同一口径，不静默变绿）。
fn require_env_path(name: &str) -> Option<std::path::PathBuf> {
    let raw = std::env::var(name)
        .ok()
        .filter(|value| !value.trim().is_empty());
    let Some(raw) = raw else {
        println!("SKIP: {name} not set");
        return None;
    };
    let path = std::path::PathBuf::from(raw.trim());
    assert!(
        path.is_dir(),
        "{name} must be an existing directory: {}",
        path.display()
    );
    Some(path)
}

fn copy_dir(source: &std::path::Path, target: &std::path::Path) {
    std::fs::create_dir_all(target).expect("create target dir");
    for entry in std::fs::read_dir(source).expect("read source dir") {
        let entry = entry.expect("dir entry");
        let name = entry.file_name();
        // WAL/SHM 是运行期副产物，复制过去反而可能和库版本错位。
        if name.to_string_lossy().ends_with("-wal") || name.to_string_lossy().ends_with("-shm") {
            continue;
        }
        let path = entry.path();
        let destination = target.join(&name);
        if path.is_dir() {
            copy_dir(&path, &destination);
        } else {
            std::fs::copy(&path, &destination).expect("copy file");
        }
    }
}

fn repo_exports_dir(name: &str) -> std::path::PathBuf {
    std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("..")
        .join("..")
        .join("exports")
        .join(name)
}

/// 落一行 `usage_log`（与产品 `record_stage_usage` 同口径：无用量时标 `{stage}:nousage`）。
#[allow(clippy::too_many_arguments)]
fn record_stage_usage(
    store: &Store,
    chat_id: &str,
    _card_id: &str,
    stage: &str,
    profile_id: &str,
    usage: &parink_core::usage::Usage,
    millis: f64,
    message_id: Option<i64>,
) {
    let _ = message_id;
    let stage = if usage.is_zero() {
        format!("{stage}:nousage")
    } else {
        stage.to_owned()
    };
    let record = parink_core::usage::UsageRecord {
        at: parink_core::now_millis(),
        chat_id: chat_id.to_owned(),
        stage,
        model: profile_id.to_owned(),
        input_tokens: usage.input,
        cached_tokens: usage.cached,
        output_tokens: usage.output,
        millis: millis.round().max(0.0) as u64,
        first_token_millis: 0,
        tool_calls: 0,
        cost_usd: None,
    };
    let _ = store.record_usage(&record);
}

/// 落一行 `runtime_logs`，让模拟实战在界面的运行日志里也能查到。
#[allow(clippy::too_many_arguments)]
fn record_runtime_log(
    store: &Store,
    chat_id: &str,
    card_id: &str,
    category: &str,
    action: &str,
    summary: &str,
    model: Option<String>,
    millis: f64,
    usage: &parink_core::usage::Usage,
    input: Option<&str>,
    output: Option<&str>,
) {
    let entry = parink_core::runtime_log::NewRuntimeLog {
        trace_id: format!("{action}-{}", uuid::Uuid::new_v4().simple()),
        parent_id: None,
        category: category.to_owned(),
        level: "info".to_owned(),
        action: action.to_owned(),
        status: "ok".to_owned(),
        summary: summary.to_owned(),
        chat_id: Some(chat_id.to_owned()),
        card_id: Some(card_id.to_owned()),
        message_id: None,
        model,
        duration_ms: millis.round().max(0.0) as i64,
        ttft_ms: None,
        tokens_in: Some(usage.input as i64),
        tokens_out: Some(usage.output as i64),
        http_status: None,
        input_text: input.map(|text| text.chars().take(2000).collect()),
        output_text: output.map(|text| text.chars().take(4000).collect()),
        error_code: None,
        error_message: None,
        error_analysis: None,
        meta_json: None,
        created_at: None,
    };
    let _ = store.insert_runtime_log(&entry, 5000);
}

/// 掷骰并按界面 `roll_dice` 命令的字段写回 `dice` 文档，运行日志与骰子记录都留痕。
fn persist_dice_roll(
    store: &Store,
    chat_id: &str,
    expression: &str,
    roll: &parink_core::dice::DiceRoll,
) {
    let id = uuid::Uuid::new_v4().to_string();
    let data = serde_json::json!({
        "chatId": chat_id,
        "expression": roll.expression,
        "total": roll.total,
        "rolls": roll.rolls,
        "kept": roll.kept,
        "modifier": roll.modifier,
        "at": parink_core::now_millis(),
    });
    let _ = store.doc_put("dice", &id, expression, &data.to_string());
}

/// 选中的候选行动若带检定命令，就按 COC 1d100 真掷一次，把结果像界面那样拼进玩家输入。
/// 属性值取记录表「主角信息」的 base_attributes（没有则按 50）。
fn roll_candidate_action(
    store: &Store,
    chat_id: &str,
    display: &str,
    dice_command: &str,
    tables: &parink_core::sheets::TableData,
) -> (String, Option<String>) {
    let command = dice_command.trim();
    let Some(rest) = command.strip_prefix("检定") else {
        return (display.to_owned(), None);
    };
    let mut parts = rest.split_whitespace();
    let attribute = parts.next().unwrap_or_default().trim().to_owned();
    let mut difficulty = "普通".to_owned();
    for part in parts {
        if let Some(level) = part.strip_prefix("难度=") {
            difficulty = level.to_owned();
        }
    }
    if attribute.is_empty() {
        return (display.to_owned(), None);
    }
    let target = tables
        .get("protagonist_info")
        .and_then(|rows| rows.first())
        .and_then(|row| row.get("base_attributes"))
        .and_then(|text| {
            text.split([',', ';', '，', '；']).find_map(|item| {
                let mut pair = item.split([':', '：']);
                let key = pair.next()?.trim();
                if key == attribute {
                    pair.next()?.trim().parse::<i64>().ok()
                } else {
                    None
                }
            })
        })
        .unwrap_or(50);
    let roll = match parink_core::dice::roll("1d100") {
        Ok(roll) => roll,
        Err(error) => return (display.to_owned(), Some(format!("掷骰失败：{error}"))),
    };
    persist_dice_roll(store, chat_id, "1d100", &roll);
    match parink_core::dice::check_outcome(&attribute, roll.total, 0, target, &difficulty) {
        Ok(outcome) => (
            format!("【检定结果】{} {}", outcome.text, display),
            Some(outcome.text),
        ),
        Err(error) => (display.to_owned(), Some(format!("检定计算失败：{error}"))),
    }
}

#[tokio::test]
#[ignore = "needs PARINK_TEST_STORE; plays 10 live floors with the pjsk card and the Ny preset, then exports EPUB/TXT"]
async fn live_pjsk_ten_floors_and_export() {
    use std::collections::HashMap;
    use std::time::Instant;

    let Some(root) = require_env_path("PARINK_TEST_STORE") else {
        return;
    };
    let card_id = std::env::var("PARINK_TEST_CARD")
        .unwrap_or_else(|_| "8107224c-b7f1-442e-95a0-fa4c93d2172f".to_owned());
    let preset_name = std::env::var("PARINK_TEST_PRESET")
        .unwrap_or_else(|_| "Ny-Gemini-1.4.5_SogonSigon_1".to_owned());
    // 正文默认走 Ody（文笔更好）；只有它报错（额度用完/审核拦截/限流）才在本轮内换后备端点。
    let primary_id = std::env::var("PARINK_TEST_PROFILE")
        .unwrap_or_else(|_| "9f1c2a44-0d5e-4d21-9c3b-7f5b2c1d".to_owned());
    let fallback_id = std::env::var("PARINK_TEST_FALLBACK_PROFILE")
        .unwrap_or_else(|_| "997a34f2-f820-4f63-86dd-c2090cc7ee2d".to_owned());
    let out_dir = std::env::var("PARINK_TENFLOOR_OUT")
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|_| repo_exports_dir("pjsk-十楼"));
    // 先跑 1 层做冒烟（`PARINK_TENFLOOR_FLOORS=1`），确认提示词、填表、导出都通再打满十层。
    let floors: usize = std::env::var("PARINK_TENFLOOR_FLOORS")
        .ok()
        .and_then(|value| value.trim().parse().ok())
        .unwrap_or(10);
    std::fs::create_dir_all(&out_dir).expect("create output dir");

    // 卡存在 `cards/<id>/card.json` 上、库里的只是一行索引，且测试进程开不了 %APPDATA% 下的库，
    // 所以整份数据目录复制到临时目录里跑。
    let scratch = std::env::temp_dir().join(format!("parink-tenfloor-{}", uuid::Uuid::new_v4()));
    copy_dir(&root, &scratch);
    println!("TENFLOOR scratch={}", scratch.display());
    let store = Store::open(&scratch).expect("open store copy");
    // 与桌面端启动一致：老库的默认模板可能缺周期字段（纪要表会被当成每层都填）。
    if let Err(error) = store.refresh_default_sheet_schedule() {
        eprintln!("TENFLOOR sheet schedule refresh failed: {error}");
    }

    let settings = store.card_settings(&card_id).unwrap_or_default();
    let profile = crate::workbench::load_profile(&store, &card_id).expect("load card profile");
    let raw_card = store.read_card(&card_id).expect("read card");
    let card = crate::workbench::apply_profile_to_card(&store, &card_id, raw_card);
    let raw_preset: Value = serde_json::from_str(
        &store
            .doc_get(PRESET_KIND, &preset_name)
            .expect("read preset")
            .expect("preset exists"),
    )
    .expect("parse preset json");
    let effective_preset_raw = apply_preset_profile(&store, &preset_name, raw_preset);
    let preset = Some(Preset::parse(&preset_name, effective_preset_raw).expect("parse preset"));
    let sheets = crate::features::active_sheets(&store).expect("active sheets");
    let user_name = store
        .setting("user_name")
        .ok()
        .flatten()
        .filter(|value| !value.trim().is_empty())
        .unwrap_or_else(|| "玩家".into());

    // `PARINK_TENFLOOR_SKIP_FLOORS=1` 时不跑模型，直接对数据目录里已有的那局重新导出，
    // 改导出器时不用再烧一遍 token。
    let skip_floors =
        std::env::var("PARINK_TENFLOOR_SKIP_FLOORS").is_ok_and(|value| !value.trim().is_empty());
    let chat = if skip_floors {
        let existing = store.list_chats(&card_id).expect("list chats");
        existing
            .into_iter()
            .filter(|item| item.floors > 2)
            .max_by_key(|item| item.updated_at)
            .expect("no existing multi-floor chat in PARINK_TEST_STORE")
    } else {
        store
            .create_chat(&card_id, Some("alternate:0"))
            .expect("create chat")
    };
    println!(
        "TENFLOOR chat={} card={} preset={} sheets={} user={user_name}",
        chat.id,
        card.name,
        preset_name,
        sheets.len()
    );

    let primary = store
        .profile(&primary_id)
        .expect("read profile")
        .expect("primary profile missing");
    let fallback = store.profile(&fallback_id).expect("read fallback profile");
    let mut active = primary.clone();
    let mut switch_note = String::from("未发生（主端点全程可用）");
    // 填表比正文更吃结构化输出：主端点的 SQL 容易断句/漏引号，允许用单独的 profile 填表。
    let fill_profile = std::env::var("PARINK_TENFLOOR_FILL_PROFILE")
        .ok()
        .filter(|id| !id.trim().is_empty())
        .and_then(|id| store.profile(id.trim()).ok().flatten());
    if let Some(fill) = fill_profile.as_ref() {
        println!("TENFLOOR fill_profile={} · {}", fill.name, fill.model);
    }

    let (words_min, words_max) = settings.words();
    let preset_maps = |macro_name: &str| {
        preset
            .as_ref()
            .is_some_and(|parsed| parsed.uses_macro(macro_name))
    };

    let mut reports: Vec<Value> = Vec::new();
    let mut last_candidates: Vec<(String, String)> = Vec::new();
    let mut routes: Vec<(usize, String)> = Vec::new();

    let floor_range = if skip_floors { 1..1 } else { 1..floors + 1 };
    for floor in floor_range {
        // 第 1 层用一句自己的开场动作；之后每层都从上一层的表格候选行动里挑一条（路线选择）。
        let (user_input, route_from_table) = if floor == 1 {
            (
                "我在长椅上直起身，先报上自己的名字，问她手里那台电脑是不是出了什么状况。"
                    .to_owned(),
                false,
            )
        } else if last_candidates.is_empty() {
            ("我顺着她刚才的话往下接，等她继续说下去。".to_owned(), false)
        } else {
            let (display, dice_command) =
                last_candidates[(floor - 1) % last_candidates.len()].clone();
            let memory_now = crate::features::load_memory(&store, &chat.id).expect("memory");
            let (pick, dice_text) = roll_candidate_action(
                &store,
                &chat.id,
                &display,
                &dice_command,
                &memory_now.latest_tables(),
            );
            if let Some(text) = dice_text.as_deref() {
                println!("TENFLOOR F{floor:02} dice: {text} (cmd={dice_command})");
            }
            (pick, true)
        };
        routes.push((floor, user_input.clone()));

        let user_msg = store
            .append_user(&chat.id, &user_input)
            .expect("append user");
        let history = store.all_messages(&chat.id).expect("history");
        let memory = crate::features::load_memory(&store, &chat.id).expect("memory");
        let table_data = memory.latest_tables();
        let recent_for_tables: String = history
            .iter()
            .rev()
            .take(6)
            .map(|message| message.content.as_str())
            .collect::<Vec<_>>()
            .join("\n");
        let table_context = if sheets.is_empty() {
            None
        } else {
            parink_core::sheets::for_story(&sheets, &table_data, &recent_for_tables)
        };

        let mut extra_macros: HashMap<String, String> = HashMap::new();
        extra_macros.insert(
            "gorp_person".into(),
            match settings.person.as_deref().unwrap_or("third") {
                "first" => "第一人称".to_owned(),
                _ => "第三人称".to_owned(),
            },
        );
        extra_macros.insert("gorp_words".into(), format!("{words_min}–{words_max} 字"));
        extra_macros.insert("gorp_hijack".into(), settings.hijack_macro().to_owned());
        extra_macros.insert(
            "gorp_paraphrase".into(),
            settings.paraphrase_macro().to_owned(),
        );
        extra_macros.insert("gorp_style".into(), String::new());

        let mut note = String::new();
        if !preset_maps("gorp_person") {
            if let Some(text) = settings.person_note() {
                note.push_str(&text);
                note.push_str("\n\n");
            }
        }
        if !preset_maps("gorp_words") {
            note.push_str(&format!(
                "【正文篇幅】本轮 <contents> 正文字数控制在 {words_min}–{words_max} 字之间。\n\n"
            ));
        }
        if !preset_maps("gorp_hijack") {
            note.push_str(&settings.hijack_note());
            note.push_str("\n\n");
        }
        if !preset_maps("gorp_paraphrase") {
            note.push_str(&settings.paraphrase_note());
            note.push_str("\n\n");
        }
        if !profile.guidance.write.trim().is_empty() {
            note.push_str("【本卡正文要求】\n");
            note.push_str(profile.guidance.write.trim());
            note.push_str("\n\n");
        }
        // 与界面生成链一致：开启检定时把检定规范一并注入正文提示词。
        if settings.checks() {
            note.push_str(&crate::commands::check_note(&sheets));
            note.push_str("\n\n");
        }

        let built = build_prompt(
            &card,
            &history,
            &BuildOptions {
                user_name: user_name.clone(),
                person: settings.person.clone(),
                override_words: true,
                override_hijack: true,
                note: Some(note),
                table_context: table_context.clone(),
                extra_macros,
                ..Default::default()
            },
            preset.as_ref(),
        );
        let prompt_chars: usize = built
            .messages
            .iter()
            .map(|m| m.content.chars().count())
            .sum();

        let started = Instant::now();
        let config = crate::commands::config_for_profile(&active);
        let mut outcome = match parink_core::llm::stream_with_tools(
            &config,
            &built.messages,
            &[],
            CancellationToken::new(),
            |_| {},
        )
        .await
        {
            Ok(outcome) => outcome,
            Err(error) => {
                let message = error.to_string();
                // 主端点额度用完、被审核拦、限流或直接不可用，都在本轮内换成后备端点继续跑。
                let Some(fallback_profile) = fallback.as_ref().filter(|_| active.id == primary_id)
                else {
                    panic!("write failed at floor {floor}: {message}");
                };
                switch_note = format!(
                    "第 {floor} 层主端点报错（{message}），切到 {} · {}",
                    fallback_profile.name, fallback_profile.model
                );
                println!("TENFLOOR fallback {switch_note}");
                active = fallback_profile.clone();
                let config = crate::commands::config_for_profile(&active);
                parink_core::llm::stream_with_tools(
                    &config,
                    &built.messages,
                    &[],
                    CancellationToken::new(),
                    |_| {},
                )
                .await
                .unwrap_or_else(|error| panic!("fallback write failed at floor {floor}: {error}"))
            }
        };
        // 端点偶尔回空正文（限流/空流），重试两次再判失败，别让整轮实测断在一层。
        let mut retries = 0;
        while outcome.text.trim().is_empty() && retries < 2 {
            retries += 1;
            println!("TENFLOOR F{floor:02} 空正文，重试第 {retries} 次");
            tokio::time::sleep(std::time::Duration::from_secs(2)).await;
            let retry_config = crate::commands::config_for_profile(&active);
            outcome = parink_core::llm::stream_with_tools(
                &retry_config,
                &built.messages,
                &[],
                CancellationToken::new(),
                |_| {},
            )
            .await
            .unwrap_or_else(|error| panic!("retry write failed at floor {floor}: {error}"));
        }
        assert!(
            !outcome.text.trim().is_empty(),
            "第 {floor} 层连续 {retries} 次拿到空正文"
        );
        let elapsed = started.elapsed().as_secs_f64();
        let reply = std::mem::take(&mut outcome.text);

        // 与产品同口径落 usage_log 与 runtime_logs，模拟实战才算有「日志」可查。
        record_stage_usage(
            &store,
            &chat.id,
            &card_id,
            "write",
            &active.id,
            &outcome.usage,
            elapsed * 1000.0,
            None,
        );
        record_runtime_log(
            &store,
            &chat.id,
            &card_id,
            "llm",
            "generate.write",
            &format!("第 {floor} 层正文生成完成（{} 字）", reply.chars().count()),
            Some(active.id.clone()),
            elapsed * 1000.0,
            &outcome.usage,
            Some(&user_input),
            Some(&reply),
        );

        let assistant = store
            .commit_assistant(&chat.id, &reply, None)
            .expect("commit assistant");
        let fill_config =
            crate::commands::config_for_profile(fill_profile.as_ref().unwrap_or(&active));
        // 直接调 `update_tables_with_config`：失败时还能拿到模型吐出的原始 SQL，便于定位是
        // 「模型写坏了」还是「我们解析/落库坏了」。
        let memory_now = crate::features::load_memory(&store, &chat.id).expect("memory pre-fill");
        let all_messages = store.all_messages(&chat.id).expect("messages pre-fill");
        let due = crate::commands::due_sheets_for_turn_with_memory(
            &store,
            &card_id,
            assistant.seq.max(0),
            &settings,
            &memory_now,
            &all_messages,
        )
        .expect("due sheets");
        let fill_profile_id = fill_profile
            .as_ref()
            .map(|item| item.id.clone())
            .unwrap_or_else(|| active.id.clone());
        let fill_started = Instant::now();
        let fill = if due.is_empty() {
            None
        } else {
            Some(
                crate::extras::update_tables_with_config(
                    &store,
                    &chat.id,
                    &card_id,
                    &fill_config,
                    Some(assistant.id),
                    &due,
                    &settings,
                )
                .await,
            )
        };
        let fill_elapsed_ms = fill_started.elapsed().as_secs_f64() * 1000.0;
        let fill_ok = match &fill {
            None => true,
            Some(Ok(_)) => true,
            Some(Err(_)) => false,
        } && match &fill {
            // `Ok` 也可能带着 failures（部分表没写进去），那不算填表成功。
            Some(Ok((payload, _))) => payload["failures"]
                .as_array()
                .is_none_or(|items| items.is_empty()),
            _ => true,
        };
        let fill_failures: Vec<String> = match &fill {
            Some(Ok((payload, _))) => payload["failures"]
                .as_array()
                .map(|items| {
                    items
                        .iter()
                        .filter_map(|item| item.as_str().map(str::to_owned))
                        .collect()
                })
                .unwrap_or_default(),
            Some(Err(error)) => vec![error.clone()],
            None => Vec::new(),
        };
        let fill_sql = match &fill {
            Some(Ok((payload, _))) if !fill_failures.is_empty() => {
                payload["sql"].as_str().unwrap_or_default().to_owned()
            }
            _ => String::new(),
        };
        if !fill_sql.is_empty() {
            let _ = std::fs::write(
                out_dir.join(format!("floor-{:02}-fill-raw.sql", floor)),
                &fill_sql,
            );
        }
        // 填表也落 usage 与运行日志；填表返回的 usage 现在是真的 token 数。
        if let Some(Ok((_, fill_usage))) = &fill {
            record_stage_usage(
                &store,
                &chat.id,
                &card_id,
                "update",
                &fill_profile_id,
                fill_usage,
                fill_elapsed_ms,
                Some(assistant.id),
            );
            record_runtime_log(
                &store,
                &chat.id,
                &card_id,
                "table",
                "table.auto_fill",
                &format!(
                    "第 {floor} 层自动填表（{} 张表，{}）",
                    due.len(),
                    if fill_ok { "成功" } else { "部分失败" }
                ),
                Some(fill_profile_id.clone()),
                fill_elapsed_ms,
                fill_usage,
                None,
                Some(&fill_sql),
            );
        }

        let after_memory = crate::features::load_memory(&store, &chat.id).expect("memory after");
        let latest_tables = after_memory.latest_tables();
        let table_counts: HashMap<String, usize> = latest_tables
            .iter()
            .map(|(name, rows)| (name.clone(), rows.len()))
            .collect();
        let chips = parink_core::acu_dice::table_chips(&sheets, &latest_tables, 4);
        // 下一层可选的行动要带检定命令，才能像界面那样先掷骰再发。
        let candidates_for_next: Vec<(String, String)> = latest_tables
            .get("check_suggestions")
            .map(|rows| {
                rows.iter()
                    .filter_map(|row| {
                        let display = row.get("display_text")?.clone();
                        let dice = row.get("dice_command").cloned().unwrap_or_default();
                        Some((display, dice))
                    })
                    .collect()
            })
            .unwrap_or_default();

        let prose = reply
            .replace("<contents>", "")
            .replace("</contents>", "")
            .trim()
            .to_owned();
        let chars = prose.chars().count();

        let floor_report = json!({
            "floor": floor,
            "assistant_seq": assistant.seq,
            "elapsed_s": elapsed,
            "prompt_chars": prompt_chars,
            "reply_chars": chars,
            "user_input": user_input,
            "route_from_table": route_from_table,
            "chips_for_next": chips,
            "fill_ok": fill_ok,
            "fill_failures": fill_failures,
            "table_counts": table_counts,
            "model": format!("{} · {}", active.name, active.model),
        });
        reports.push(floor_report);

        let _ = std::fs::write(
            out_dir.join(format!("floor-{:02}.md", floor)),
            format!(
                "# 第 {floor} 层\n\n- 模型：{} · {}\n- 耗时：{elapsed:.1}s\n- 官方提示词字符数：{prompt_chars}\n- 正文字数：{chars}\n- 填表：{}\n\n## 用户输入（路线）\n{}\n\n## 原始回复\n{}\n",
                active.name,
                active.model,
                if fill_ok {
                    "成功".to_owned()
                } else {
                    format!("失败：{}", fill_failures.join("；"))
                },
                user_input,
                reply
            ),
        );

        println!(
            "TENFLOOR F{floor:02} seq={} chars={} {elapsed:.1}s chips={} fill_ok={} route_from_table={route_from_table}",
            assistant.seq,
            chars,
            chips.len(),
            fill_ok
        );
        last_candidates = if candidates_for_next.is_empty() {
            chips
                .into_iter()
                .map(|chip| (chip, String::new()))
                .collect()
        } else {
            candidates_for_next
        };
        let _ = user_msg;
    }

    // ---- 导出：与 `export_novel` 同参数，候选行动按楼层表格快照回溯 ----
    let messages = store.all_messages(&chat.id).expect("messages");
    let memory = crate::features::load_memory(&store, &chat.id).expect("memory");
    let latest_tables = memory.latest_tables();
    let table_choices: HashMap<i64, Vec<String>> = memory
        .tables
        .iter()
        .filter_map(|snapshot| {
            let chips = parink_core::acu_dice::choice_labels(&sheets, &snapshot.data, 4);
            (!chips.is_empty()).then_some((snapshot.at, chips))
        })
        .collect();
    // 诊断用：只针对「主角信息」一张表发一次填表请求，确认空表建档是模型不肯写还是我们写不进去。
    if std::env::var("PARINK_TENFLOOR_HERO_ONLY").is_ok_and(|value| !value.trim().is_empty()) {
        let hero: Vec<parink_core::sheets::Sheet> = sheets
            .iter()
            .filter(|sheet| sheet.name.contains("主角"))
            .cloned()
            .collect();
        let last_assistant = messages
            .iter()
            .rev()
            .find(|message| message.role == "assistant")
            .expect("no assistant message");
        let result = crate::extras::update_tables_with_config(
            &store,
            &chat.id,
            &card_id,
            &crate::commands::config_for_profile(&active),
            Some(last_assistant.id),
            &hero,
            &settings,
        )
        .await;
        match result {
            Ok((payload, _)) => {
                let sql = payload["sql"].as_str().unwrap_or_default().to_owned();
                let _ = std::fs::write(out_dir.join("hero-only-fill-raw.sql"), &sql);
                let rows = crate::features::load_memory(&store, &chat.id)
                    .expect("memory")
                    .latest_tables()
                    .get("protagonist_info")
                    .cloned()
                    .unwrap_or_default();
                println!(
                    "HERO_ONLY sql_bytes={} failures={:?} rows={}",
                    sql.len(),
                    payload["failures"],
                    rows.len()
                );
                for row in &rows {
                    println!("HERO_ONLY row: {row:?}");
                }
            }
            Err(error) => println!("HERO_ONLY error: {error}"),
        }
    }

    let chronicle_chapters = crate::extras::chronicle_chapters_of(&memory);

    let export_options = parink_core::novel::ExportOptions {
        mode: parink_core::novel::NovelMode::PureNovel,
        target_chapter_chars: 4500,
        chronicle_chapters,
        cover_png: None,
        author: Some(&user_name),
        illustrations: HashMap::new(),
        compress_images: true,
        keep_choices: true,
        table_choices,
    };
    let title = format!("{} · 十楼实测", card.name);
    let epub_path = out_dir.join("pjsk-十楼.epub");
    let txt_path = out_dir.join("pjsk-十楼.txt");
    let chapters = parink_core::novel::write_epub_with_options(
        &epub_path,
        &title,
        &user_name,
        &messages,
        &export_options,
    )
    .expect("write epub");
    parink_core::novel::write_txt_with_options(
        &txt_path,
        &title,
        &user_name,
        &messages,
        &export_options,
    )
    .expect("write txt");
    std::fs::write(
        out_dir.join("tables.json"),
        serde_json::to_string_pretty(&latest_tables).expect("serialize tables"),
    )
    .expect("write tables");
    std::fs::write(out_dir.join("tables.md"), tables_markdown(&latest_tables))
        .expect("write tables md");

    let model_label = format!("{} · {}", active.name, active.model);
    // 表格调度：说明哪张表是每层填、哪张是按层数周期填，免得报告看起来像「丢行」。
    let schedule_rows = sheets
        .iter()
        .map(|sheet| {
            let frequency = parink_core::sheets::resolved_frequency(
                sheet,
                None,
                settings.summary_every(),
                crate::commands::fill_every(&store),
            );
            format!(
                "| {} | {} | {} |",
                sheet.name,
                if sheet.periodic { "定期" } else { "每层" },
                frequency
            )
        })
        .collect::<Vec<_>>()
        .join("\n");
    let report = format!(
        "# pjsk 十楼实测报告\n\n- 卡：{}（`{}`）\n- 预设：`{}`（已应用改造叠加）\n- 对话：`{}`\n- 层数：{} 条消息 / {} 层\n- 模型：{}\n- 主端点回退：{}\n- 导出：`{}`（{} 章）、`{}`\n\n## 表格调度\n\n| 表 | 节奏 | 频率（层） |\n|---|---|---|\n{}\n\n## 逐层\n\n| 层 | 耗时(s) | 提示词字符 | 正文字数 | 候选行动 | 来自表格的路线 | 填表 |\n|---|---|---|---|---|---|---|\n{}\n",
        card.name,
        card_id,
        preset_name,
        chat.id,
        messages.len(),
        messages.iter().filter(|m| m.role == "assistant").count(),
        model_label,
        switch_note,
        report_path(&epub_path),
        chapters,
        report_path(&txt_path),
        schedule_rows,
        reports
            .iter()
            .map(|item| format!(
                "| {} | {} | {} | {} | {} | {} | {} |",
                item["floor"],
                item["elapsed_s"].as_f64().unwrap_or_default().round(),
                item["prompt_chars"],
                item["reply_chars"],
                item["chips_for_next"].as_array().map_or(0, Vec::len),
                item["route_from_table"],
                item["fill_ok"]
            ))
            .collect::<Vec<_>>()
            .join("\n")
    );
    // 只导出模式（`PARINK_TENFLOOR_SKIP_FLOORS`）没有逐层数据，别用它覆盖真跑留下的报告。
    let report_name = if skip_floors {
        "report-export"
    } else {
        "report"
    };
    std::fs::write(out_dir.join(format!("{report_name}.md")), &report).expect("write report");
    std::fs::write(
        out_dir.join(format!("{report_name}.json")),
        serde_json::to_string_pretty(&json!({
            "chat": chat.id,
            "card": card_id,
            "preset": preset_name,
            "model": format!("{} · {}", active.name, active.model),
            "fallback": switch_note,
            "floors": reports,
            "routes": routes,
            "chapters": chapters,
        }))
        .expect("serialize report"),
    )
    .expect("write report json");

    println!(
        "TENFLOOR_OK messages={} chapters={chapters} out={}",
        messages.len(),
        out_dir.display()
    );
}

/// 报告里不留本机绝对路径：落在仓库内就写相对仓库根的路径，其余只留文件名。
fn report_path(path: &std::path::Path) -> String {
    let repo_root = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .and_then(std::path::Path::parent)
        .map(std::path::Path::to_path_buf);
    if let Some(root) = repo_root {
        if let Ok(rest) = path.strip_prefix(&root) {
            return rest.to_string_lossy().replace('\\', "/");
        }
    }
    path.file_name()
        .map(|name| name.to_string_lossy().into_owned())
        .unwrap_or_else(|| path.to_string_lossy().into_owned())
}

/// 记录表的 Markdown 快照，与 `tables.json` 同源，方便直接翻看。
fn tables_markdown(tables: &parink_core::sheets::TableData) -> String {
    let mut out = String::from("# 记录表\n");
    for (name, rows) in tables {
        out.push_str(&format!("\n## {name}（{} 行）\n\n", rows.len()));
        let mut columns: Vec<&String> = Vec::new();
        for row in rows {
            for key in row.keys() {
                if !columns.contains(&key) {
                    columns.push(key);
                }
            }
        }
        if columns.is_empty() {
            out.push_str("（空表）\n");
            continue;
        }
        let header = columns
            .iter()
            .map(|column| column.as_str())
            .collect::<Vec<_>>()
            .join(" | ");
        out.push_str(&format!("| {header} |\n"));
        out.push_str(&format!("|{}|\n", vec!["---"; columns.len()].join("|")));
        for row in rows {
            let cells = columns
                .iter()
                .map(|column| {
                    row.get(*column)
                        .map(|value| value.replace('|', "\\|").replace('\n', " "))
                        .unwrap_or_default()
                })
                .collect::<Vec<_>>()
                .join(" | ");
            out.push_str(&format!("| {cells} |\n"));
        }
    }
    out
}
