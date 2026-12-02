use super::*;

#[test]
fn fixed_checklist_present_and_immutable() {
    let fixed = fixed_accept_items();
    assert!(!fixed.is_empty());
    assert!(fixed.iter().all(|item| !item.title.trim().is_empty()));
    assert!(fixed.iter().all(|item| !item.id.is_empty()));
    // 模型追加项不会混入固定清单：固定项身份由代码给出，与输入无关。
    let verdict = classify_accept_items(&["随便写点什么".to_string()]);
    assert!(!verdict
        .accepted
        .iter()
        .any(|accepted| fixed.iter().any(|item| item.title == *accepted)));
}

#[test]
fn ninth_appended_item_is_rejected() {
    let proposed = (1..=9)
        .map(|index| format!("记录表「人物」要记下第 {index} 位主要角色的好感度"))
        .collect::<Vec<_>>();
    let verdict = classify_accept_items(&proposed);
    assert_eq!(verdict.accepted.len(), MAX_APPENDED_ACCEPT);
    assert_eq!(verdict.rejected.len(), 1);
    assert!(verdict.rejected[0].reason.contains("上限"));
}

#[test]
fn zero_appended_items_is_a_valid_boundary() {
    // 追加 0 条：程序固定清单兑底，不报错、不产生被拒项。
    let verdict = classify_accept_items(&[]);
    assert!(verdict.accepted.is_empty());
    assert!(verdict.rejected.is_empty());
    let mut profile = CardProfile::default();
    profile.analysis = "结构分析".into();
    lock_accept_checklist(&mut profile);
    assert!(profile.accept_added.is_empty());
    assert!(profile.accept_rejected.is_empty());
    let accept = profile
        .contract
        .get("accept")
        .and_then(Value::as_array)
        .unwrap();
    assert_eq!(accept.len(), fixed_accept_titles().len());
    assert!(validate_step(STEP_READ_ANALYZE, &profile).is_ok());
}

#[test]
fn eight_appended_items_are_all_accepted() {
    let proposed = (1..=MAX_APPENDED_ACCEPT)
        .map(|index| format!("记录表「人物」要记下第 {index} 位主要角色的好感度"))
        .collect::<Vec<_>>();
    let verdict = classify_accept_items(&proposed);
    assert_eq!(verdict.accepted.len(), MAX_APPENDED_ACCEPT);
    assert!(verdict.rejected.is_empty());
}

#[test]
fn lock_restores_fixed_items_removed_from_contract() {
    // 模拟模型/前端把固定项从 contract.accept 里删掉、只剩一条自定义项。
    let mut profile = CardProfile::default();
    profile.contract = json!({ "goal": "改造", "keep": [], "accept": ["只留这一条"] });
    lock_accept_checklist(&mut profile);
    let accept: Vec<String> = profile
        .contract
        .get("accept")
        .and_then(Value::as_array)
        .unwrap()
        .iter()
        .filter_map(|item| item.as_str().map(str::to_owned))
        .collect();
    // 固定项全部回归且排在最前，顺序与程序清单一致。
    let fixed = fixed_accept_titles();
    assert_eq!(&accept[..fixed.len()], fixed.as_slice());
    // 模型塞的模糊条目进不了清单，被拒并带原因。
    assert!(!accept.iter().any(|item| item == "只留这一条"));
    assert_eq!(profile.accept_rejected.len(), 1);
    assert!(!profile.accept_rejected[0].reason.is_empty());
}

#[test]
fn lock_rejects_model_forged_fixed_titles_and_caps_added() {
    let mut profile = CardProfile::default();
    // 模型把固定项标题当追加项提上来：不会变成两条，只当重复拒收。
    profile.accept_added = vec![fixed_accept_titles()[0].clone()];
    lock_accept_checklist(&mut profile);
    let accept = profile
        .contract
        .get("accept")
        .and_then(Value::as_array)
        .unwrap();
    assert_eq!(accept.len(), fixed_accept_titles().len());
    assert!(profile.accept_added.is_empty());
    assert!(profile
        .accept_rejected
        .iter()
        .any(|item| item.reason.contains("重复")));

    // 追加超过 8 条：锁定后只留 8 条，其余进被拒项。
    let mut profile = CardProfile::default();
    profile.accept_added = (1..=10)
        .map(|index| format!("记录表「人物」要记下第 {index} 位主要角色的好感度"))
        .collect();
    lock_accept_checklist(&mut profile);
    assert_eq!(profile.accept_added.len(), MAX_APPENDED_ACCEPT);
    assert_eq!(profile.accept_rejected.len(), 2);
    let accept = profile
        .contract
        .get("accept")
        .and_then(Value::as_array)
        .unwrap();
    assert_eq!(
        accept.len(),
        fixed_accept_titles().len() + MAX_APPENDED_ACCEPT
    );
}

#[test]
fn lock_is_idempotent_and_dedupes_repeated_items() {
    let mut profile = CardProfile::default();
    profile.accept_added = vec![
        "人物表能记下主要角色的好感度，一行一个角色".to_owned(),
        "人物表能记下主要角色的好感度，一行一个角色".to_owned(),
    ];
    lock_accept_checklist(&mut profile);
    let first = profile.contract.clone();
    assert_eq!(profile.accept_added.len(), 1);
    assert!(profile
        .accept_rejected
        .iter()
        .any(|item| item.reason.contains("重复")));
    // 再锁一次结果不变，被拒原因也不会重复累积。
    lock_accept_checklist(&mut profile);
    assert_eq!(profile.contract, first);
    assert_eq!(profile.accept_added.len(), 1);
    assert_eq!(profile.accept_rejected.len(), 1);
}

#[test]
fn save_profile_locks_checklist_on_disk() {
    // 端到端：模型/前端把固定项删光后落盘，重新读回的清单仍然完整。
    let dir = tempfile::tempdir().unwrap();
    let store = parink_core::Store::open(dir.path()).unwrap();
    let mut profile = CardProfile::default();
    profile.contract = json!({ "goal": "改造", "keep": [], "accept": ["模型自己写的一条"] });
    profile.accept_added = vec!["记录表「人物」要记下主要角色的好感度".to_owned()];
    save_profile(&store, "card-1", &profile).unwrap();

    let loaded = load_profile(&store, "card-1").unwrap();
    let accept: Vec<String> = loaded
        .contract
        .get("accept")
        .and_then(Value::as_array)
        .unwrap()
        .iter()
        .filter_map(|item| item.as_str().map(str::to_owned))
        .collect();
    let fixed = fixed_accept_titles();
    assert_eq!(&accept[..fixed.len()], fixed.as_slice());
    assert_eq!(accept.len(), fixed.len() + 1);
    assert!(accept
        .iter()
        .any(|item| item == "记录表「人物」要记下主要角色的好感度"));
    assert!(!accept.iter().any(|item| item == "模型自己写的一条"));
}

#[test]
fn save_profile_preserves_existing_summary_on_disk() {
    let dir = tempfile::tempdir().unwrap();
    let store = parink_core::Store::open(dir.path()).unwrap();
    let mut profile = CardProfile::default();
    filled_guidance(&mut profile);
    profile.guidance.summary = "保留会忘的前情".into();
    save_profile(&store, "card-summary", &profile).unwrap();

    let loaded = load_profile(&store, "card-summary").unwrap();
    assert_eq!(loaded.guidance.summary, "保留会忘的前情");
    assert!(validate_step(STEP_SHEETS_GUIDE, &loaded).is_ok());
    let stage = evaluate_fixed(&loaded)
        .into_iter()
        .find(|item| item.id == "f_stage_complete")
        .unwrap();
    assert!(stage.pass);
}

#[test]
fn vague_and_out_of_scope_items_rejected_with_reason() {
    let verdict = classify_accept_items(&[
        "写得更好一点".to_owned(),
        "给开场白补一段初遇剧情".to_owned(),
        "改一下聊天预设的条目".to_owned(),
        "优化一下整体文风".to_owned(),
    ]);
    assert!(verdict.accepted.is_empty());
    assert_eq!(verdict.rejected.len(), 4);
    assert!(verdict
        .rejected
        .iter()
        .any(|item| item.reason.contains("模糊") || item.reason.contains("简短")));
    assert!(verdict
        .rejected
        .iter()
        .any(|item| item.reason.contains("开场白剧情")));
    assert!(verdict
        .rejected
        .iter()
        .any(|item| item.reason.contains("预设")));
}

#[test]
fn repair_cannot_trade_a_passing_fixed_check_for_another() {
    let mut original = CardProfile::default();
    filled_guidance(&mut original);
    original.guidance.write = "正文用 <contents>…</contents>".into();
    original.book = json!([{"action":"edit","index":0,"content":"正文用 <content>"}]);
    let mut repaired = original.clone();
    repaired.book = json!([{"action":"edit","index":0,"content":"正文用 <contents>…</contents>"}]);
    assert!(!regressed_fixed_checks(
        &evaluate_fixed(&original),
        &evaluate_fixed(&repaired)
    ));
    repaired.guidance.write = "正文用 <contents>".into();
    let before = evaluate_fixed(&original);
    let after = evaluate_fixed(&repaired);
    assert_eq!(
        before.iter().filter(|check| !check.pass).count(),
        after.iter().filter(|check| !check.pass).count()
    );
    assert!(regressed_fixed_checks(&before, &after));
}

#[test]
fn valid_appended_item_is_accepted() {
    let verdict = classify_accept_items(&["人物表能记下主要角色的好感度，一行一个角色".to_owned()]);
    assert_eq!(verdict.accepted.len(), 1);
    assert!(verdict.rejected.is_empty());
}

#[test]
fn merge_model_review_rejects_items_outside_locked_checklist() {
    let mut profile = CardProfile::default();
    filled_guidance(&mut profile);
    profile.accept_added = vec!["人物表能记下主要角色的好感度，一行一个角色".to_owned()];
    lock_accept_checklist(&mut profile);
    let review = merge_model_review(
        &profile,
        &[
            json!({ "item": "阶段要求齐全", "pass": false, "note": "模型说不过" }),
            json!({ "item": "人物表能记下主要角色的好感度，一行一个角色", "pass": true }),
            // 模型自己临时加一条，想撑大验收范围。
            json!({ "item": "额外要求：文风要像原作", "pass": true }),
        ],
    );
    // 固定项以程序检查为准：阶段要求已填，所以是 pass。
    let stage = review
        .iter()
        .find(|item| item.item == "阶段要求齐全")
        .unwrap();
    assert!(stage.pass);
    assert_eq!(stage.source, "fixed");
    // 锁定清单内的追加项保留。
    assert!(review.iter().any(
        |item| item.item == "人物表能记下主要角色的好感度，一行一个角色" && item.source == "added"
    ));
    // 清单外的条目被拒收并带原因，不会变成 added。
    assert!(!review
        .iter()
        .any(|item| item.item == "额外要求：文风要像原作" && item.source == "added"));
    let rejected = review
        .iter()
        .find(|item| item.item == "额外要求：文风要像原作")
        .unwrap();
    assert_eq!(rejected.source, "rejected");
    assert!(rejected.note.contains("不在锁定验收清单内"));
}

#[test]
fn evaluate_fixed_flags_missing_guidance_and_tag() {
    let profile = CardProfile::default();
    let review = evaluate_fixed(&profile);
    let stage = review
        .iter()
        .find(|item| item.id == "f_stage_complete")
        .unwrap();
    assert!(!stage.pass);
    assert_eq!(stage.note, "缺：构思、正文、填表");
    let content = review
        .iter()
        .find(|item| item.id == "f_content_tag")
        .unwrap();
    assert!(!content.pass);
    assert!(review.iter().all(|item| item.source == "fixed"));
}

#[test]
fn evaluate_fixed_passes_filled_guidance() {
    let mut profile = CardProfile::default();
    profile.guidance.plan = "关注主线伏笔".into();
    profile.guidance.write = "正文包在 <contents>…</contents> 里，视角第三人称".into();
    profile.guidance.update = "记录好感度变化".into();
    // 即使开场白保留原卡 <content> 旧标签，固定项也不应判败（兼容由正则兜底）。
    profile.openings.insert(
        "alternate:0".into(),
        "<content>原卡开场正文</content>".into(),
    );
    let review = evaluate_fixed(&profile);
    assert_eq!(review.len(), 4);
    assert!(review.iter().all(|item| item.pass));
    assert!(!review
        .iter()
        .any(|item| item.id == "f_sheet_rules" || item.id == "f_sheet_index"));
    let stage = review
        .iter()
        .find(|item| item.id == "f_stage_complete")
        .unwrap();
    assert!(stage.pass);
    let content = review
        .iter()
        .find(|item| item.id == "f_content_tag")
        .unwrap();
    assert!(content.pass);
}

#[test]
fn classify_accept_items_rejects_dual_content_tags_demand() {
    let verdict = classify_accept_items(&[
        "阶段要求与正则都要兼容 <content> 与 <contents> 双标签".to_owned(),
        "阶段要求不得残留旧 <content> 标签".to_owned(),
    ]);
    assert_eq!(verdict.accepted, vec!["阶段要求不得残留旧 <content> 标签"]);
    assert_eq!(verdict.rejected.len(), 1);
    assert!(verdict.rejected[0].reason.contains("双兼容"));
}

// ---- 每步校验器 ----

fn filled_guidance(profile: &mut CardProfile) {
    profile.guidance.plan = "关注主线伏笔".into();
    profile.guidance.write = "正文包在 <contents>…</contents> 里".into();
    profile.guidance.update = "记录好感度变化".into();
}

#[test]
fn guidance_from_value_preserves_existing_summary_when_omitted_or_empty() {
    let existing = Guidance {
        plan: "旧构思".into(),
        write: "旧正文".into(),
        update: "旧填表".into(),
        summary: "保留会忘的前情".into(),
    };
    let omitted = guidance_from_value(
        &json!({ "plan": "新构思", "write": "新正文", "update": "新填表" }),
        &existing,
    );
    assert_eq!(omitted.summary, "保留会忘的前情");
    assert_eq!(omitted.plan, "新构思");

    let emptied = guidance_from_value(
        &json!({ "plan": "新构思", "write": "新正文", "update": "新填表", "summary": "   " }),
        &existing,
    );
    assert_eq!(emptied.summary, "保留会忘的前情");

    let fresh = guidance_from_value(
        &json!({ "plan": "新构思", "write": "新正文", "update": "新填表" }),
        &Guidance::default(),
    );
    assert_eq!(fresh.summary, "");
}

#[test]
fn read_analyze_validator_requires_analysis_and_accept_items() {
    let mut profile = CardProfile::default();
    assert!(validate_step(STEP_READ_ANALYZE, &profile).is_err());
    profile.analysis = "结构分析".into();
    // 契约里没有验收项也算不成立。
    assert!(validate_step(STEP_READ_ANALYZE, &profile).is_err());
    profile.contract = json!({ "accept": ["阶段要求齐全"] });
    assert!(validate_step(STEP_READ_ANALYZE, &profile).is_ok());
}

#[test]
fn sheets_guide_validator_catches_missing_stage_and_bad_ddl() {
    let mut profile = CardProfile::default();
    let err = validate_step(STEP_SHEETS_GUIDE, &profile).unwrap_err();
    assert_eq!(err, "阶段要求缺：构思、正文、填表");
    filled_guidance(&mut profile);
    assert!(validate_step(STEP_SHEETS_GUIDE, &profile).is_ok());
    // 建表语句解析不了就当失败，进入重试/降级。
    profile.sheets = Some(vec![Sheet {
        name: "人物".into(),
        ddl: "NOT A CREATE TABLE".into(),
        note: "一行一个角色".into(),
        examples: String::new(),
        periodic: false,
        frequency: 0,
        keyed: false,
        index: Vec::new(),
        export: None,
        schema: None,
    }]);
    assert!(validate_step(STEP_SHEETS_GUIDE, &profile).is_err());
    // 缺填表规则同样不成立。
    profile.sheets = Some(vec![Sheet {
        name: "人物".into(),
        ddl: "CREATE TABLE people (row_id INTEGER PRIMARY KEY, name TEXT -- 姓名)".into(),
        note: "  ".into(),
        examples: String::new(),
        periodic: false,
        frequency: 0,
        keyed: false,
        index: Vec::new(),
        export: None,
        schema: None,
    }]);
    assert!(validate_step(STEP_SHEETS_GUIDE, &profile).is_err());
}

#[test]
fn book_validator_rejects_unknown_action_and_empty_content() {
    let mut profile = CardProfile::default();
    profile.book = json!([{ "index": 1, "action": "edit", "content": "新正文" }]);
    assert!(validate_step(STEP_BOOK, &profile).is_ok());
    profile.book = json!([{ "index": 1, "action": "rewrite", "content": "新正文" }]);
    assert!(validate_step(STEP_BOOK, &profile).is_err());
    profile.book = json!([{ "index": 1, "action": "edit", "content": "   " }]);
    assert!(validate_step(STEP_BOOK, &profile).is_err());
    // 没有要改的条目时空数组也是合格产出。
    profile.book = json!([]);
    assert!(validate_step(STEP_BOOK, &profile).is_ok());
}

#[test]
fn regex_opening_validator_keeps_openings_as_is() {
    let mut profile = CardProfile::default();
    // 开场白必须有产出。
    assert!(validate_step(STEP_REGEX_OPENING, &profile).is_err());
    // 开场白一律原样保留：无标签、旧 <content>、已包 <contents> 都算通过——
    // 卡内旧标签的兼容由正则兜底承担，工作台不再改写开场白。
    profile
        .openings
        .insert("primary".into(), "【可选功能：开场白】".into());
    assert!(validate_step(STEP_REGEX_OPENING, &profile).is_ok());
    profile
        .openings
        .insert("alternate:0".into(), "<content>旧标签正文</content>".into());
    assert!(validate_step(STEP_REGEX_OPENING, &profile).is_ok());
    profile.openings.insert(
        "alternate:1".into(),
        "<contents>新标签正文</contents>".into(),
    );
    assert!(validate_step(STEP_REGEX_OPENING, &profile).is_ok());
}

#[test]
fn review_fix_validator_requires_passing_checks() {
    let mut profile = CardProfile::default();
    assert!(validate_step(STEP_REVIEW_FIX, &profile).is_err());
    profile.review = evaluate_fixed(&profile);
    assert!(validate_step(STEP_REVIEW_FIX, &profile).is_err());
    for item in &mut profile.review {
        item.pass = true;
    }
    assert!(validate_step(STEP_REVIEW_FIX, &profile).is_ok());
}

#[test]
fn pipeline_covers_every_model_step_and_excludes_inventory_and_save() {
    let ids = PIPELINE.to_vec();
    assert_eq!(
        ids,
        vec![
            STEP_READ_ANALYZE,
            STEP_SHEETS_GUIDE,
            STEP_BOOK,
            STEP_REGEX_OPENING,
            STEP_REVIEW_FIX
        ]
    );
    assert!(!ids.contains(&STEP_INVENTORY));
    assert!(!ids.contains(&STEP_SAVE));
    // 开场白所在的步骤必须在验收修正之前。
    let opening = ids.iter().position(|id| *id == STEP_REGEX_OPENING).unwrap();
    let review = ids.iter().position(|id| *id == STEP_REVIEW_FIX).unwrap();
    assert!(opening < review);
}

#[test]
fn resume_skips_successful_steps_but_keeps_degraded_ones() {
    let mut profile = CardProfile::default();
    set_status(&mut profile, STEP_INVENTORY, "盘点", "success", None, 0);
    set_status(
        &mut profile,
        STEP_READ_ANALYZE,
        "读卡分析",
        "success",
        None,
        2,
    );
    set_status(
        &mut profile,
        STEP_SHEETS_GUIDE,
        "阶段要求",
        "degraded",
        Some("阶段要求缺：填表".into()),
        2,
    );
    let done: Vec<String> = profile
        .step_statuses
        .iter()
        .filter(|status| status.state == "success")
        .map(|status| status.id.clone())
        .collect();
    assert_eq!(done, vec![STEP_INVENTORY, STEP_READ_ANALYZE]);
    let pending: Vec<&str> = std::iter::once(STEP_INVENTORY)
        .chain(PIPELINE)
        .filter(|id| !done.iter().any(|done| done == id))
        .collect();
    assert_eq!(
        pending,
        vec![
            STEP_SHEETS_GUIDE,
            STEP_BOOK,
            STEP_REGEX_OPENING,
            STEP_REVIEW_FIX
        ]
    );
}

#[test]
fn apply_profile_to_card_overlays_book_and_regex_without_mutating_card() {
    let dir = tempfile::tempdir().unwrap();
    let store = parink_core::Store::open(dir.path()).unwrap();
    let imported = store
        .import_card(json!({
            "spec": "chara_card_v2",
            "data": {
                "name": "艾拉",
                "first_mes": "开场",
                "character_book": {
                    "name": "主书",
                    "entries": [
                        { "id": 1, "comment": "背景", "keys": ["港城"], "content": "旧背景", "enabled": true }
                    ]
                },
                "extensions": {
                    "regex_scripts": [
                        { "scriptName": "状态栏", "findRegex": "/old/g", "replaceString": "new", "disabled": false }
                    ]
                }
            }
        }))
        .unwrap();

    let mut profile = CardProfile::default();
    profile.book = json!([
        { "index": 0, "action": "edit", "content": "改造后背景", "reason": "精简" },
        { "action": "add", "comment": "酒馆", "content": "夜里很热闹", "keys": ["酒馆"] }
    ]);
    profile.regex = json!([
        { "index": 0, "action": "edit", "replaceString": "patched" },
        { "action": "add", "scriptName": "去噪声", "findRegex": "/noise/g", "replaceString": "" }
    ]);
    save_profile(&store, &imported.id, &profile).unwrap();

    let raw_card = store.read_card(&imported.id).unwrap();
    let effective = super::apply_profile_to_card(&store, &imported.id, raw_card.clone());
    let book = effective.book.as_ref().unwrap();
    assert_eq!(book.entries.len(), 2);
    assert_eq!(book.entries[0].content, "改造后背景");
    assert_eq!(book.entries[1].comment, "酒馆");
    let scripts = effective.extensions["regex_scripts"].as_array().unwrap();
    assert_eq!(scripts.len(), 2);
    assert_eq!(scripts[0]["replaceString"], "patched");
    assert_eq!(scripts[1]["scriptName"], "去噪声");

    // 原卡未被改动；关掉 Setup.profile 后恢复原卡效果。
    let persisted_raw = store.read_card(&imported.id).unwrap();
    assert_eq!(persisted_raw.book.as_ref().unwrap().entries.len(), 1);
    assert_eq!(
        persisted_raw.book.as_ref().unwrap().entries[0].content,
        "旧背景"
    );

    let mut settings = store.card_settings(&imported.id).unwrap();
    settings.profile = Some(false);
    store.save_card_settings(&imported.id, &settings).unwrap();
    let disabled = super::apply_profile_to_card(&store, &imported.id, raw_card);
    assert_eq!(disabled.book.as_ref().unwrap().entries.len(), 1);
    assert_eq!(
        disabled.extensions["regex_scripts"].as_array().unwrap()[0]["replaceString"],
        "new"
    );
}

fn require_env_path(name: &str) -> Option<std::path::PathBuf> {
    match std::env::var(name) {
        Ok(val) if !val.trim().is_empty() => {
            let path = std::path::PathBuf::from(val.trim());
            assert!(
                path.exists(),
                "{name} points to a nonexistent path: {}",
                path.display()
            );
            assert!(
                path.is_dir(),
                "{name} must point to a directory, got: {}",
                path.display()
            );
            Some(path)
        }
        _ => {
            println!("SKIP: {name} not set");
            None
        }
    }
}

#[test]
#[ignore = "needs PARINK_TEST_FIXTURES; uses local user fixture directory in an isolated temp store"]
fn audit_real_test_fixtures() {
    use std::time::Instant;
    let Some(dir) = require_env_path("PARINK_TEST_FIXTURES") else {
        return;
    };
    let temp_root = std::env::temp_dir().join(format!(
        "parink-real-fixture-audit-{}",
        uuid::Uuid::new_v4()
    ));
    let store = parink_core::Store::open(temp_root.clone()).expect("open temp store");

    let mut presets: Vec<parink_core::preset::Preset> = Vec::new();
    let mut cards: Vec<(String, String, parink_core::CharacterCard)> = Vec::new();

    let mut entries: Vec<_> = std::fs::read_dir(&dir)
        .unwrap()
        .filter_map(|e| e.ok())
        .collect();
    entries.sort_by_key(|e| e.file_name());

    for entry in entries {
        let path = entry.path();
        let name = entry.file_name().to_string_lossy().to_string();
        let ext = path
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        if ext == "xlsx" {
            println!("SKIP (sensitive): {name}");
            continue;
        }
        let bytes = std::fs::read(&path).expect("read fixture");
        let t0 = Instant::now();
        if ext == "png" {
            match parink_core::card_file::decode_card_bytes(&bytes) {
                Ok(raw) => match parink_core::card::parse_card(raw.clone()) {
                    Ok(card) => {
                        let summary = store.import_card(raw).expect("import card");
                        let inv = super::inventory(&card);
                        let scripts =
                            parink_core::regex_scripts::from_extensions(Some(&card.extensions));
                        let layer =
                            parink_core::card_frames::parse_script_layer(&card.extensions, false);
                        let mvu_init =
                            parink_core::mvu::initial(card.book.as_ref(), &card.first_mes);
                        let mvu_rules = parink_core::mvu::rules(card.book.as_ref());
                        let rendered_open = parink_core::regex_scripts::apply(
                            &card.first_mes,
                            &scripts,
                            2,
                            0,
                            false,
                        );
                        let initvar_entries: Vec<String> = card
                            .book
                            .as_ref()
                            .map(|b| {
                                b.entries
                                    .iter()
                                    .filter(|e| e.comment.to_lowercase().contains("initvar"))
                                    .map(|e| {
                                        let err = serde_json::from_str::<Value>(e.content.trim())
                                            .err()
                                            .map(|er| er.to_string())
                                            .unwrap_or_else(|| "JSON OK".into());
                                        format!("comment='{}' err='{}'", e.comment, err)
                                    })
                                    .collect()
                            })
                            .unwrap_or_default();
                        println!(
                            "PNG CARD OK [{name}] ({:.1} MB, {}ms) -> name='{}', spec={}, entries={}, openings={}, regex={}, script_layer={}, mvu_init={}, mvu_rules={}, markers={:?}, opening_rendered_len={}, initvar_entries={:?}",
                            bytes.len() as f64 / 1_048_576.0,
                            t0.elapsed().as_millis(),
                            card.name,
                            card.spec,
                            inv.entries,
                            inv.openings,
                            scripts.len(),
                            layer.len(),
                            mvu_init.is_some(),
                            mvu_rules.len(),
                            inv.markers,
                            rendered_open.chars().count(),
                            initvar_entries,
                        );
                        cards.push((name, summary.id, card));
                    }
                    Err(e) => println!("PNG CARD PARSE ERR [{name}]: {e}"),
                },
                Err(e) => println!("PNG DECODE ERR [{name}]: {e}"),
            }
        } else if ext == "json" {
            let text = String::from_utf8_lossy(&bytes).into_owned();
            let parsed: Value = match serde_json::from_str(&text) {
                Ok(v) => v,
                Err(e) => {
                    println!("JSON SYNTAX ERR [{name}]: {e}");
                    continue;
                }
            };
            if parsed.get("prompts").and_then(Value::as_array).is_some() {
                match parink_core::preset::Preset::parse(&name, parsed.clone()) {
                    Ok(p) => {
                        println!(
                            "PRESET OK [{name}] ({}ms) -> enabled_items={}, total_items={}, temp={:?}, max_tokens={:?}, regex_in_preset={}",
                            t0.elapsed().as_millis(),
                            p.enabled().len(),
                            p.prompts.len(),
                            p.sampling.temperature,
                            p.sampling.max_tokens,
                            parsed
                                .get("extensions")
                                .and_then(|e| e.get("regex_scripts"))
                                .and_then(Value::as_array)
                                .map(Vec::len)
                                .unwrap_or(0),
                        );
                        presets.push(p);
                    }
                    Err(e) => println!("PRESET PARSE ERR [{name}]: {e}"),
                }
            } else if parsed.get("spec").is_some()
                || parsed.get("first_mes").is_some()
                || parsed.get("data").is_some()
            {
                match parink_core::card::parse_card(parsed.clone()) {
                    Ok(card) => {
                        let summary = store.import_card(parsed).expect("import json card");
                        let inv = super::inventory(&card);
                        println!(
                            "JSON CARD OK [{name}] ({}ms) -> name='{}', entries={}, openings={}, regex={}, markers={:?}",
                            t0.elapsed().as_millis(),
                            card.name,
                            inv.entries,
                            inv.openings,
                            inv.regex,
                            inv.markers,
                        );
                        cards.push((name, summary.id, card));
                    }
                    Err(e) => println!("JSON CARD PARSE ERR [{name}]: {e}"),
                }
            } else if let Ok(sheets) = parink_core::sheets::import_template(&text) {
                println!(
                    "SHEETS TEMPLATE OK [{name}] ({}ms) -> sheets={}",
                    t0.elapsed().as_millis(),
                    sheets.len()
                );
            } else {
                let keys: Vec<_> = parsed
                    .as_object()
                    .map(|o| o.keys().take(12).cloned().collect())
                    .unwrap_or_default();
                println!("JSON OTHER [{name}] -> top keys={keys:?}");
            }
        }
    }

    // Cross-test every card x every preset + prompt build + workbench fixed eval
    for (cname, cid, card) in &cards {
        let chat = store.create_chat(cid, None).expect("create chat");
        let history = store.all_messages(&chat.id).expect("messages");
        let prof = load_profile(&store, cid).expect("load_profile");
        let fixed = evaluate_fixed(&prof);
        println!(
            "WORKBENCH [{cname}] ('{}') -> fixed_items={}, pass={}, fail={}",
            card.name,
            fixed.len(),
            fixed.iter().filter(|r| r.pass).count(),
            fixed.iter().filter(|r| !r.pass).count()
        );
        for preset in &presets {
            let options = parink_core::preset::BuildOptions {
                user_name: "测试玩家".into(),
                ..Default::default()
            };
            let t0 = Instant::now();
            let built = parink_core::preset::build_prompt(card, &history, &options, Some(preset));
            let total_chars: usize = built
                .messages
                .iter()
                .map(|m| m.content.chars().count())
                .sum();
            let has_ejs = built.messages.iter().any(|m| m.content.contains("<%"));
            let unresolved_macros = built
                .messages
                .iter()
                .filter(|m| m.content.contains("{{char}}") || m.content.contains("{{user}}"))
                .count();
            println!(
                "  PROMPT [{} x {}] ({}ms) -> msgs={}, chars={}, activated_wb={}, trimmed={}, has_ejs={}, unresolved_basic_macros={}",
                card.name,
                preset.name,
                t0.elapsed().as_millis(),
                built.messages.len(),
                total_chars,
                built.activated.len(),
                built.trimmed_chars,
                has_ejs,
                unresolved_macros,
            );
        }
    }

    drop(store);
    let _ = std::fs::remove_dir_all(temp_root);
}

#[tokio::test]
#[ignore = "needs PARINK_TEST_FIXTURES; live LLM test using local api key.xlsx env vars in an isolated temp store"]
async fn live_workbench_init_with_deepseek() {
    use std::time::Instant;
    let Ok(url) = std::env::var("PARINK_LIVE_TEST_URL") else {
        println!("SKIP: PARINK_LIVE_TEST_URL not set");
        return;
    };
    let Ok(model) = std::env::var("PARINK_LIVE_TEST_MODEL") else {
        println!("SKIP: PARINK_LIVE_TEST_MODEL not set");
        return;
    };
    if std::env::var("PARINK_LIVE_TEST_KEY")
        .unwrap_or_default()
        .trim()
        .is_empty()
    {
        println!("SKIP: PARINK_LIVE_TEST_KEY not set");
        return;
    }
    let Some(fixture_dir) = require_env_path("PARINK_TEST_FIXTURES") else {
        return;
    };
    let card_path = fixture_dir.join("微信图片_20261104084728_180_7.png");
    let bytes = std::fs::read(&card_path).expect("read 怪谈社 png");
    let raw = parink_core::card_file::decode_card_bytes(&bytes).expect("decode png");

    let temp_root = std::env::temp_dir().join(format!("parink-live-wb-{}", uuid::Uuid::new_v4()));
    let store = parink_core::Store::open(temp_root.clone()).expect("open temp store");
    let imported = store.import_card(raw).expect("import card");
    let profile = parink_core::ModelProfile {
        id: "live-deepseek".into(),
        name: "基元律动 DeepSeek".into(),
        kind: "openai".into(),
        endpoint: url,
        model: model.clone(),
        temperature: 0.35,
        max_tokens: 8192,
        updated_at: now(),
        service_id: "live-svc".into(),
        service_name: "基元律动".into(),
        size: String::new(),
        style: String::new(),
        voice: String::new(),
        reasoning: None,
        context_size: 65536,
    };
    store.save_profile(&profile).expect("save profile");

    println!(
        "=== LIVE WORKBENCH INIT START: card='{}' model='{}' ===",
        imported.name, model
    );
    let t0 = Instant::now();
    let res = super::workbench_init_inner(&store, &imported.id, &profile.id, None, true)
        .await
        .expect("workbench_init_inner");
    println!(
        "=== FINISHED in {:.1}s | ran={:?} | degraded={:?} ===",
        t0.elapsed().as_secs_f64(),
        res.ran,
        res.degraded
    );
    for st in &res.profile.step_statuses {
        println!(
            "  STEP {:<14} ({:<6}) -> state={:<8} attempts={} reason={:?}",
            st.id, st.label, st.state, st.attempts, st.reason
        );
    }
    println!(
        "  GUIDANCE: plan={}字, write={}字(has <content>={}), update={}字, summary={}字",
        res.profile.guidance.plan.chars().count(),
        res.profile.guidance.write.chars().count(),
        res.profile.guidance.write.contains("<content>"),
        res.profile.guidance.update.chars().count(),
        res.profile.guidance.summary.chars().count(),
    );
    println!(
        "  OUTPUTS: analysis={}字, sheets={}, book_edits={}, regex_edits={}, openings={}",
        res.profile.analysis.chars().count(),
        res.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
        res.profile.book.as_array().map(Vec::len).unwrap_or(0),
        res.profile.regex.as_array().map(Vec::len).unwrap_or(0),
        res.profile.openings.len(),
    );
    println!(
        "  ACCEPTANCE: total={}, pass={}, fail={}, rejected={}",
        res.profile.review.len(),
        res.profile.review.iter().filter(|r| r.pass).count(),
        res.profile.review.iter().filter(|r| !r.pass).count(),
        res.profile.accept_rejected.len(),
    );
    for item in &res.profile.review {
        println!(
            "    [{}][{}] {} -> {}",
            if item.pass { "PASS" } else { "FAIL" },
            item.source,
            item.item,
            item.note
        );
    }
    // 验证 Profile 叠加到原卡不崩且保留原卡不动
    let effective =
        super::apply_profile_to_card(&store, &imported.id, store.read_card(&imported.id).unwrap());
    println!(
        "  EFFECTIVE CARD: entries={}, regex={}",
        effective
            .book
            .as_ref()
            .map(|b| b.entries.len())
            .unwrap_or(0),
        effective
            .extensions
            .get("regex_scripts")
            .and_then(Value::as_array)
            .map(Vec::len)
            .unwrap_or(0),
    );

    drop(store);
    let _ = std::fs::remove_dir_all(temp_root);
}

#[tokio::test]
#[ignore = "needs PARINK_TEST_FIXTURES; live LLM batch workbench init across remaining fixture cards in isolated temp store"]
async fn live_workbench_init_all_cards() {
    use std::time::Instant;
    let Ok(url) = std::env::var("PARINK_LIVE_TEST_URL") else {
        println!("SKIP: PARINK_LIVE_TEST_URL not set");
        return;
    };
    let Ok(model) = std::env::var("PARINK_LIVE_TEST_MODEL") else {
        println!("SKIP: PARINK_LIVE_TEST_MODEL not set");
        return;
    };
    if std::env::var("PARINK_LIVE_TEST_KEY")
        .unwrap_or_default()
        .trim()
        .is_empty()
    {
        println!("SKIP: PARINK_LIVE_TEST_KEY not set");
        return;
    }
    let Some(fixture_dir) = require_env_path("PARINK_TEST_FIXTURES") else {
        return;
    };
    let default_cards = [
        "微信图片_20261104084113_179_7.png", // 芙芙
        "微信图片_20261103144420_176_7.png", // 学园偶像大师
        "微信图片_20261102113226_169_7.png", // 龙族remake
    ];
    let cards: Vec<String> = match std::env::var("PARINK_LIVE_TEST_CARDS") {
        Ok(list) if !list.trim().is_empty() => list
            .split(',')
            .map(|s| s.trim().to_owned())
            .filter(|s| !s.is_empty())
            .collect(),
        _ => default_cards.iter().map(|s| (*s).to_owned()).collect(),
    };

    let temp_root =
        std::env::temp_dir().join(format!("parink-live-wb-all-{}", uuid::Uuid::new_v4()));
    let store = parink_core::Store::open(temp_root.clone()).expect("open temp store");
    let profile = parink_core::ModelProfile {
        id: "live-deepseek".into(),
        name: "基元律动 DeepSeek".into(),
        kind: "openai".into(),
        endpoint: url,
        model: model.clone(),
        temperature: 0.35,
        max_tokens: 8192,
        updated_at: now(),
        service_id: "live-svc".into(),
        service_name: "基元律动".into(),
        size: String::new(),
        style: String::new(),
        voice: String::new(),
        reasoning: None,
        context_size: 131072,
    };
    store.save_profile(&profile).expect("save profile");

    for filename in &cards {
        let card_path = fixture_dir.join(filename);
        let bytes = std::fs::read(&card_path).unwrap_or_else(|e| panic!("read {filename}: {e}"));
        let raw = parink_core::card_file::decode_card_bytes(&bytes)
            .unwrap_or_else(|e| panic!("decode {filename}: {e}"));
        let imported = store
            .import_card(raw)
            .unwrap_or_else(|e| panic!("import {filename}: {e}"));
        let card = store
            .read_card(&imported.id)
            .unwrap_or_else(|e| panic!("read_card {filename}: {e}"));
        let sheets = crate::features::active_sheets(&store).unwrap_or_default();
        let ctx = super::card_context(&card, &sheets);
        println!(
            "\n================ CARD '{}' ({}) | context={}字, entries={}, openings={} ================",
            card.name,
            filename,
            ctx.chars().count(),
            card.book.as_ref().map(|b| b.entries.len()).unwrap_or(0),
            card.alternate_greetings.len() + usize::from(!card.first_mes.trim().is_empty()),
        );
        let t0 = Instant::now();
        match super::workbench_init_inner(&store, &imported.id, &profile.id, None, true).await {
            Ok(res) => {
                println!(
                    "FINISHED '{}' in {:.1}s | degraded={:?}",
                    imported.name,
                    t0.elapsed().as_secs_f64(),
                    res.degraded
                );
                for st in &res.profile.step_statuses {
                    println!(
                        "  STEP {:<14} ({:<6}) -> state={:<8} attempts={} reason={:?}",
                        st.id, st.label, st.state, st.attempts, st.reason
                    );
                }
                let fixed_pass = res
                    .profile
                    .review
                    .iter()
                    .filter(|r| r.source == "fixed" && r.pass)
                    .count();
                let fixed_total = res
                    .profile
                    .review
                    .iter()
                    .filter(|r| r.source == "fixed")
                    .count();
                println!(
                    "  GUIDANCE: plan={}字, write={}字(has <content>={}), update={}字, summary={}字",
                    res.profile.guidance.plan.chars().count(),
                    res.profile.guidance.write.chars().count(),
                    res.profile.guidance.write.contains("<content>"),
                    res.profile.guidance.update.chars().count(),
                    res.profile.guidance.summary.chars().count(),
                );
                println!(
                    "  OUTPUTS: analysis={}字, sheets={}, book_edits={}, regex_edits={}, openings={} | FIXED_ACCEPT={}/{} | READ_COVERAGE={:?}",
                    res.profile.analysis.chars().count(),
                    res.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
                    res.profile.book.as_array().map(Vec::len).unwrap_or(0),
                    res.profile.regex.as_array().map(Vec::len).unwrap_or(0),
                    res.profile.openings.len(),
                    fixed_pass,
                    fixed_total,
                    res.profile.read_coverage,
                );
                for item in &res.profile.review {
                    if !item.pass {
                        println!("    [FAIL][{}] {} -> {}", item.source, item.item, item.note);
                    }
                }
                let effective = super::apply_profile_to_card(
                    &store,
                    &imported.id,
                    store.read_card(&imported.id).unwrap(),
                );
                println!(
                    "  EFFECTIVE CARD: entries={}, regex={}",
                    effective
                        .book
                        .as_ref()
                        .map(|b| b.entries.len())
                        .unwrap_or(0),
                    effective
                        .extensions
                        .get("regex_scripts")
                        .and_then(Value::as_array)
                        .map(Vec::len)
                        .unwrap_or(0),
                );
            }
            Err(err) => {
                println!(
                    "ERROR '{}' in {:.1}s: {}",
                    imported.name,
                    t0.elapsed().as_secs_f64(),
                    err
                );
            }
        }
    }

    drop(store);
    let _ = std::fs::remove_dir_all(temp_root);
}

#[tokio::test]
#[ignore = "needs PARINK_TEST_FIXTURES; live LLM 4 cards x 3 presets chat turn matrix in isolated temp store"]
async fn live_card_preset_matrix() {
    use std::time::Instant;
    let Ok(url) = std::env::var("PARINK_LIVE_TEST_URL") else {
        println!("SKIP: PARINK_LIVE_TEST_URL not set");
        return;
    };
    let Ok(model) = std::env::var("PARINK_LIVE_TEST_MODEL") else {
        println!("SKIP: PARINK_LIVE_TEST_MODEL not set");
        return;
    };
    let api_key = std::env::var("PARINK_LIVE_TEST_KEY").unwrap_or_default();
    if api_key.trim().is_empty() {
        println!("SKIP: PARINK_LIVE_TEST_KEY not set");
        return;
    }
    let Some(fixture_dir) = require_env_path("PARINK_TEST_FIXTURES") else {
        return;
    };
    let card_files = [
        "微信图片_20261104084113_179_7.png", // 芙芙
        "微信图片_20261104084728_180_7.png", // 怪谈社
        "微信图片_20261103144420_176_7.png", // 学园偶像大师
        "微信图片_20261102113226_169_7.png", // 龙族remake
    ];
    let preset_files = [
        "【DIE】Cosmo 3.7 0821.json",
        "Reborn2.3.json",
        "Izumi_0914.json",
    ];

    let temp_root =
        std::env::temp_dir().join(format!("parink-live-matrix-{}", uuid::Uuid::new_v4()));
    let store = parink_core::Store::open(temp_root.clone()).expect("open temp store");
    let mut cards = Vec::new();
    for f in card_files {
        let bytes = std::fs::read(fixture_dir.join(f)).expect("read card");
        let raw = parink_core::card_file::decode_card_bytes(&bytes).expect("decode card");
        let summary = store.import_card(raw).expect("import card");
        let card = store.read_card(&summary.id).expect("read card");
        cards.push((summary.id, card));
    }
    let mut presets = Vec::new();
    for f in preset_files {
        let raw = std::fs::read_to_string(fixture_dir.join(f)).expect("read preset");
        let parsed: Value = serde_json::from_str(&raw).expect("parse preset json");
        let preset_rx = parink_core::regex_scripts::from_extensions(parsed.get("extensions"));
        let preset = parink_core::preset::Preset::parse(f, parsed).expect("parse preset");
        presets.push((preset, preset_rx));
    }

    let config = parink_core::ModelConfig {
        kind: "openai".into(),
        endpoint: url,
        model,
        api_key,
        temperature: 0.7,
        max_tokens: 8192,
        reasoning: None,
        context_size: 131072,
    };

    let mut ok_count = 0usize;
    let mut fail_count = 0usize;
    for (cid, card) in &cards {
        let chat = store.create_chat(cid, None).expect("create chat");
        store
            .append_user(&chat.id, "你好，请简短推进开场剧情（200字以内）。")
            .expect("append user msg");
        let history = store.all_messages(&chat.id).expect("all_messages");
        for (preset, preset_rx) in &presets {
            let options = parink_core::preset::BuildOptions {
                user_name: "测试玩家".into(),
                ..Default::default()
            };
            let built = parink_core::preset::build_prompt(card, &history, &options, Some(preset));
            let total_chars: usize = built
                .messages
                .iter()
                .map(|m| m.content.chars().count())
                .sum();
            let t0 = Instant::now();
            let res = parink_core::llm::stream_model(
                &config,
                &built.messages,
                tokio_util::sync::CancellationToken::new(),
                |_| {},
            )
            .await;
            match res {
                Ok(reply) => {
                    let card_rx =
                        parink_core::regex_scripts::from_extensions(Some(&card.extensions));
                    let mut all_rx = preset_rx.clone();
                    all_rx.extend(card_rx);
                    let displayed = parink_core::regex_scripts::apply(&reply, &all_rx, 2, 0, false);
                    ok_count += 1;
                    println!(
                        "  [OK]   [{:<16} x {:<26}] ({:>4.1}s) prompt={}字/{}条 -> reply={}字, rendered={}字",
                        card.name,
                        preset.name,
                        t0.elapsed().as_secs_f64(),
                        total_chars,
                        built.messages.len(),
                        reply.chars().count(),
                        displayed.chars().count(),
                    );
                }
                Err(err) => {
                    fail_count += 1;
                    println!(
                        "  [FAIL] [{:<16} x {:<26}] ({:>4.1}s) prompt={}字/{}条 -> err={}",
                        card.name,
                        preset.name,
                        t0.elapsed().as_secs_f64(),
                        total_chars,
                        built.messages.len(),
                        err,
                    );
                }
            }
        }
    }
    println!("=== MATRIX SUMMARY: ok={ok_count}/12, fail={fail_count}/12 ===");

    drop(store);
    let _ = std::fs::remove_dir_all(temp_root);
}

#[test]
fn parse_json_reply_handles_fences_trailing_commas_and_raw_newlines() {
    let fenced = "说明含 {{char}} 花括号\n```json\n{\n  \"analysis\": \"第一行\n第二行\",\n  \"keep\": [\"规则一\",],\n}\n```\n附注 {}";
    let v = super::parse_json_reply(fenced);
    assert_eq!(v["analysis"], "第一行\n第二行");
    assert_eq!(v["keep"][0], "规则一");

    let arr = super::parse_json_array("结果：\n```json\n[\n  {\"index\": 0, \"action\": \"drop\", \"reason\": \"旧协议\",},\n]\n```").unwrap();
    assert_eq!(arr.len(), 1);
    assert_eq!(arr[0]["action"], "drop");
}

#[test]
fn opening_needs_content_tag_skips_pure_component_covers() {
    assert!(!super::opening_needs_content_tag("<KaidanCoverImpl/>"));
    assert!(!super::opening_needs_content_tag(
        "<style>.a{color:red}</style><div class=\"cover\"></div>"
    ));
    assert!(super::opening_needs_content_tag("清晨的社团活动室很安静。"));
    assert!(super::opening_needs_content_tag(
        "<content>清晨的社团活动室很安静。</content>"
    ));
}

#[test]
fn strip_base64_data_uris_replaces_large_payloads_and_keeps_text() {
    let payload = "A".repeat(120);
    let raw = format!("<img src=\"data:image/png;base64,{payload}\"> 正文保留");
    let cleaned = super::strip_base64_data_uris(&raw);
    assert!(cleaned.contains("[base64媒体已省略]"));
    assert!(cleaned.contains("正文保留"));
    assert!(!cleaned.contains(&payload));
}

#[test]
fn build_full_card_chunks_covers_every_entry_and_splits_oversized_entries() {
    let mut entries = Vec::new();
    for i in 0..10 {
        let content = if i == 4 {
            "超长设定行。\n".repeat(400) // ~2400 chars > 1024 limit
        } else {
            format!("条目 {i} 的设定内容，共若干字。")
        };
        entries.push(json!({
            "id": i,
            "keys": [format!("k{i}")],
            "content": content,
            "comment": format!("条目{i}"),
            "constant": i == 0,
            "enabled": true,
        }));
    }
    let card = parink_core::card::parse_card(json!({
        "spec": "chara_card_v2",
        "data": {
            "name": "测试大卡",
            "description": "核心背景",
            "character_book": {
                "name": "测试书",
                "entries": entries,
            }
        }
    }))
    .expect("parse_card");
    let (chunks, total_entries, total_chars) = super::build_full_card_chunks(&card, &[], 1024);
    assert_eq!(total_entries, 10);
    assert!(total_chars > 2400);
    assert!(chunks.len() >= 3);
    let covered: std::collections::HashSet<usize> = chunks
        .iter()
        .flat_map(|c| c.entry_indices.iter().copied())
        .collect();
    assert_eq!(covered.len(), 10);
    for i in 0..10 {
        assert!(covered.contains(&i), "missing entry #{i}");
    }
}

#[test]
fn workbench_catalog_and_agent_tools_cover_entries_and_preset() {
    let card = parink_core::card::parse_card(json!({
        "spec": "chara_card_v2",
        "data": {
            "name": "分型测试卡",
            "description": "核心描述",
            "first_mes": "<KaidanCoverImpl/>",
            "character_book": {
                "name": "书",
                "entries": [
                    { "id": 0, "keys": ["格式"], "content": "输出使用 <content> 和 <UpdateVariable>", "comment": "输出格式", "constant": true, "enabled": true },
                    { "id": 1, "keys": [], "content": "{\"hp\": 100}", "comment": "[InitVar]初始变量", "constant": false, "enabled": false },
                    { "id": 2, "keys": ["第一幕"], "content": "冰海王座第一幕纯剧情正文。", "comment": "冰海王座·第一幕", "constant": false, "enabled": true }
                ]
            }
        }
    }))
    .expect("parse_card");
    let preset = parink_core::preset::Preset::parse(
        "Reborn.json",
        json!({
            "prompts": [
                { "identifier": "game_tag", "name": "📏<game>标签", "role": "system", "content": "请用 <game> 包裹正文", "enabled": true }
            ],
            "prompt_order": [{ "character_id": 100001, "order": [{ "identifier": "game_tag", "enabled": true }] }]
        }),
    )
    .expect("parse preset");

    let (catalog, total_entries, _) = super::build_workbench_catalog(&card, Some(&preset), &[]);
    assert_eq!(total_entries, 3);
    assert!(catalog.contains("#0 [C/on"));
    assert!(catalog.contains("#1 [K/off"));
    assert!(catalog.contains("[InitVar]初始变量"));
    assert!(catalog.contains("#2 [K/on"));
    assert!(catalog.contains("当前绑定预设目录：「Reborn.json」"));
    assert!(catalog.contains("game_tag"));

    let mut read_indices = std::collections::HashSet::new();
    let read_call = parink_core::model::ToolCall {
        id: "c1".into(),
        name: "read_entries".into(),
        arguments: json!({ "indices": [0, 1] }),
        raw: String::new(),
    };
    let out = super::execute_workbench_tool(&read_call, &card, Some(&preset), &mut read_indices);
    assert!(out.contains("<UpdateVariable>"));
    assert!(out.contains("{\"hp\": 100}"));
    assert!(read_indices.contains(&0));
    assert!(read_indices.contains(&1));

    let preset_call = parink_core::model::ToolCall {
        id: "c2".into(),
        name: "read_preset_entry".into(),
        arguments: json!({ "identifier": "game_tag" }),
        raw: String::new(),
    };
    let pout = super::execute_workbench_tool(&preset_call, &card, Some(&preset), &mut read_indices);
    assert!(pout.contains("<game>"));
}

#[tokio::test]
#[ignore = "needs PARINK_TEST_FIXTURES; live end-to-end playtest of refactored cards (workbench -> chat -> MVU -> regex -> rendering)"]
async fn live_playtest_refactored_cards() {
    use std::time::Instant;
    let Ok(url) = std::env::var("PARINK_LIVE_TEST_URL") else {
        println!("SKIP: PARINK_LIVE_TEST_URL not set");
        return;
    };
    let Ok(model) = std::env::var("PARINK_LIVE_TEST_MODEL") else {
        println!("SKIP: PARINK_LIVE_TEST_MODEL not set");
        return;
    };
    let api_key = std::env::var("PARINK_LIVE_TEST_KEY").unwrap_or_default();
    if api_key.trim().is_empty() {
        println!("SKIP: PARINK_LIVE_TEST_KEY not set");
        return;
    }
    let Some(fixture_dir) = require_env_path("PARINK_TEST_FIXTURES") else {
        return;
    };
    let preset_raw =
        std::fs::read_to_string(fixture_dir.join("Reborn2.3.json")).expect("read preset");
    let preset_val: Value = serde_json::from_str(&preset_raw).expect("parse preset json");
    let preset_rx = parink_core::regex_scripts::from_extensions(preset_val.get("extensions"));
    let preset =
        parink_core::preset::Preset::parse("Reborn2.3.json", preset_val).expect("parse preset");

    let scenarios: [(&str, &str, [&str; 2]); 2] = [
        (
            "微信图片_20261104084728_180_7.png",
            "怪谈社",
            [
                "我推开旧校舍三楼怪谈社活动室的门，向白川绮罗香打招呼，问她今天准备讲什么怪谈。",
                "我坐下来答应参加今天的白物语仪式，请她点亮青行灯开始吧。",
            ],
        ),
        (
            "微信图片_20261103144420_176_7.png",
            "学园偶像大师",
            [
                "你好琴音，我是今天刚报到的制作人科新生，听说你正在准备初星学园的选拔，能聊聊你的目标吗？",
                "那我们今天就从声乐和体力基础开始排练吧，我先看看你现在的练习笔记。",
            ],
        ),
    ];

    let temp_root =
        std::env::temp_dir().join(format!("parink-live-playtest-{}", uuid::Uuid::new_v4()));
    let store = parink_core::Store::open(temp_root.clone()).expect("open temp store");
    let model_profile = parink_core::ModelProfile {
        id: "live-deepseek".into(),
        name: "基元律动 DeepSeek".into(),
        kind: "openai".into(),
        endpoint: url.clone(),
        model: model.clone(),
        temperature: 0.7,
        max_tokens: 8192,
        updated_at: now(),
        service_id: "live-svc".into(),
        service_name: "基元律动".into(),
        size: String::new(),
        style: String::new(),
        voice: String::new(),
        reasoning: None,
        context_size: 131072,
    };
    store.save_profile(&model_profile).expect("save profile");
    let chat_cfg = parink_core::ModelConfig {
        kind: "openai".into(),
        endpoint: url,
        model,
        api_key,
        temperature: 0.7,
        max_tokens: 8192,
        reasoning: None,
        context_size: 131072,
    };

    for (filename, label, turns) in scenarios {
        println!("\n================ PLAYTEST: {label} ({filename}) ================");
        let bytes = std::fs::read(fixture_dir.join(filename)).expect("read card");
        let raw = parink_core::card_file::decode_card_bytes(&bytes).expect("decode card");
        let imported = store.import_card(raw).expect("import card");

        // 1) 运行工作台改造
        let t_wb = Instant::now();
        let wb = super::workbench_init_inner(&store, &imported.id, &model_profile.id, None, true)
            .await
            .expect("workbench_init");
        println!(
            "  [WORKBENCH] {:.1}s | degraded={:?} | sheets={} | book_edits={} | regex_edits={} | openings={}",
            t_wb.elapsed().as_secs_f64(),
            wb.degraded,
            wb.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
            wb.profile.book.as_array().map(Vec::len).unwrap_or(0),
            wb.profile.regex.as_array().map(Vec::len).unwrap_or(0),
            wb.profile.openings.len(),
        );

        // 2) 应用改造后的卡片 & 模拟开局
        let raw_card = store.read_card(&imported.id).expect("read_card");
        let eff_card = super::apply_profile_to_card(&store, &imported.id, raw_card);
        let card_rx = parink_core::regex_scripts::from_extensions(Some(&eff_card.extensions));
        let mut combined_rx = card_rx.clone();
        combined_rx.extend(preset_rx.clone());

        let chat = store.create_chat(&imported.id, None).expect("create_chat");
        let opening_rendered_card_only =
            parink_core::regex_scripts::apply(&eff_card.first_mes, &card_rx, 2, 0, false);
        let opening_rendered_both =
            parink_core::regex_scripts::apply(&eff_card.first_mes, &combined_rx, 2, 0, false);
        println!(
            "  [OPENING] raw={}字 | card_rx={}字(has_html={}) | card+preset_rx={}字",
            eff_card.first_mes.chars().count(),
            opening_rendered_card_only.chars().count(),
            opening_rendered_card_only.contains("<html")
                || opening_rendered_card_only.contains("<div")
                || opening_rendered_card_only.contains("<style"),
            opening_rendered_both.chars().count(),
        );

        let mut stat = parink_core::mvu::initial(eff_card.book.as_ref(), &eff_card.first_mes);
        println!("  [MVU INIT] present={}", stat.is_some());

        // 3) 连续玩 2 轮真实对话
        for (turn_idx, user_msg) in turns.iter().enumerate() {
            store.append_user(&chat.id, user_msg).expect("append_user");
            let history = store.all_messages(&chat.id).expect("all_messages");
            let extra_macros: HashMap<String, String> =
                parink_core::mvu::macro_values(stat.as_ref())
                    .into_iter()
                    .collect();
            let options = parink_core::preset::BuildOptions {
                user_name: "测试玩家".into(),
                extra_macros,
                ..Default::default()
            };
            let mut built =
                parink_core::preset::build_prompt(&eff_card, &history, &options, Some(&preset));
            // 注入改造后的正文阶段要求（模拟真实正文阶段）
            if !wb.profile.guidance.write.trim().is_empty() {
                built
                    .messages
                    .push(parink_core::PromptMessage::system(format!(
                        "【正文阶段要求】\n{}",
                        wb.profile.guidance.write
                    )));
            }
            let t_turn = Instant::now();
            let raw_reply = parink_core::llm::stream_model(
                &chat_cfg,
                &built.messages,
                tokio_util::sync::CancellationToken::new(),
                |_| {},
            )
            .await
            .expect("stream_model turn");

            // MVU 内联更新检查
            let mvu_ops = parink_core::mvu::inline_operations(&raw_reply);
            let mut mvu_changes = 0usize;
            let mut mvu_failures = 0usize;
            if let (Some(ops), Some(cur)) = (mvu_ops.as_ref(), stat.as_ref()) {
                let applied = parink_core::mvu::apply(cur, ops);
                mvu_changes = parink_core::mvu::changes(Some(cur), Some(&applied.stat))
                    .map(|s| s.lines().count())
                    .unwrap_or(0);
                mvu_failures = applied.failures.len();
                stat = Some(applied.stat);
            }

            // 模拟 Parink 落盘剥离 + 正则显示渲染
            let stripped =
                parink_core::sheets::strip_table_edits(&parink_core::mvu::strip(&raw_reply));
            let disp_card_only =
                parink_core::regex_scripts::apply(&stripped, &card_rx, 2, 0, false);
            let disp_both = parink_core::regex_scripts::apply(&stripped, &combined_rx, 2, 0, false);

            // 检查是否泄漏后台标签或未闭合标签
            let leaked_update_var = disp_both.contains("<UpdateVariable")
                || disp_both.contains("<JSONPatch")
                || disp_both.contains("<Analysis>");
            let has_content_tag = stripped.contains("<content>");
            let has_html_panel = disp_both.contains("<style")
                || disp_both.contains("<div")
                || disp_both.contains("<html");
            let head_preview: String = stripped
                .chars()
                .map(|c| if c == '\n' || c == '\r' { ' ' } else { c })
                .take(160)
                .collect();
            println!(
                "  [TURN {}] ({:.1}s) raw={}字 | stripped={}字 | has_<content>={} | mvu_ops={}(chg={},fail={}) | card_rx={}字 | both_rx={}字 | html_panel={} | leaked_backend={}",
                turn_idx + 1,
                t_turn.elapsed().as_secs_f64(),
                raw_reply.chars().count(),
                stripped.chars().count(),
                has_content_tag,
                mvu_ops.as_ref().map(Vec::len).unwrap_or(0),
                mvu_changes,
                mvu_failures,
                disp_card_only.chars().count(),
                disp_both.chars().count(),
                has_html_panel,
                leaked_update_var,
            );
            println!("    PREVIEW: {head_preview}");

            store
                .commit_assistant(&chat.id, &stripped, None)
                .expect("commit_assistant");
        }
    }

    drop(store);
    let _ = std::fs::remove_dir_all(temp_root);
}
