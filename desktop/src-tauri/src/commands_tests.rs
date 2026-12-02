use super::{saved_turn_input, GENERATION_STAGES};
use super::{Arc, Mutex, Value};
use parink_core::memory::ChatMemory;
use parink_core::model::{CharacterBook, CharacterCard, Message, WorldEntry};
use parink_core::sheets::{self, empty_sheet, TableData};
use parink_core::toolbudget::{ToolBudget, ToolFlags, LOCAL_CALLS};
use std::collections::HashMap;

fn temp_store(tag: &str) -> parink_core::Store {
    let dir = std::env::temp_dir().join(format!("parink-cmd-{tag}-{}", uuid::Uuid::new_v4()));
    parink_core::Store::open(dir).expect("临时 Store 打开失败")
}

fn test_state(store: parink_core::Store) -> super::AppState {
    let store = Arc::new(store);
    let logger = Arc::new(crate::logger::RuntimeLogger::new(Arc::clone(&store)));
    super::AppState {
        store,
        cancellations: Arc::new(Mutex::new(HashMap::new())),
        sandbox: crate::sandbox::SandboxState::default(),
        plugin_budget: Arc::new(Mutex::new(HashMap::new())),
        dice: Arc::new(parink_core::acu_dice::DiceService::new()),
        logger,
    }
}

fn set_web_search_enabled(store: &parink_core::Store, enabled: bool) {
    let raw = store
        .doc_get(
            crate::features::PLUGIN_KIND,
            crate::plugin::WEB_SEARCH_PLUGIN_ID,
        )
        .expect("读取失败")
        .expect("联网插件文档应存在");
    let mut value: Value = serde_json::from_str(&raw).expect("文档应是合法 JSON");
    value["enabled"] = Value::Bool(enabled);
    store
        .doc_put(
            crate::features::PLUGIN_KIND,
            crate::plugin::WEB_SEARCH_PLUGIN_ID,
            crate::plugin::WEB_SEARCH_PLUGIN_ID,
            &serde_json::to_string(&value).expect("序列化失败"),
        )
        .expect("写入失败");
}

fn position_of(stage: &str) -> usize {
    GENERATION_STAGES
        .iter()
        .position(|item| *item == stage)
        .expect("阶段应存在")
}

fn test_message(id: i64, seq: i32) -> Message {
    Message {
        id,
        chat_id: "c1".into(),
        seq,
        role: "assistant".into(),
        content: "正文".into(),
        created_at: 0,
        variables: None,
        swipes: None,
        swipe_id: 0,
    }
}

/// 阶段顺序对齐 Kotlin `ChatEngine`：构思 → 正文 → 评审 → 填表 → 插图。
#[test]
fn generation_stages_order_matches_kotlin() {
    assert_eq!(
        GENERATION_STAGES,
        ["plan", "write", "review", "update", "image"]
    );
    assert!(position_of("write") < position_of("update"));
    assert!(position_of("update") < position_of("image"));
}

/// 纪要（周期表）只随填表阶段写出：阶段序列里没有独立总结阶段，到期判定走填表调度。
#[test]
fn summary_written_within_fill_stage_no_standalone_summary() {
    assert!(GENERATION_STAGES
        .iter()
        .all(|stage| { !stage.contains("summary") && !stage.contains("summarize") }));
    let mut recap = empty_sheet("chronicle", "纪要表");
    recap.periodic = true;
    assert_eq!(sheets::resolved_frequency(&recap, None, 5, 1), 5);
    assert!(!sheets::due(&recap, 4, None, 5, 1));
    assert!(sheets::due(&recap, 5, None, 5, 1));
    // 填表阶段在阶段序列中的位置。
    assert_eq!(GENERATION_STAGES[position_of("update")], "update");
}

/// 全局下限 `fill_every=2` 时，非周期表也要每 2 层才填（对齐 Kotlin `fillEvery`）。
#[test]
fn fill_every_floor_raises_non_periodic_sheet() {
    let free = empty_sheet("actors", "角色表");
    assert!(!sheets::due(&free, 1, None, 5, 2));
    assert!(sheets::due(&free, 2, None, 5, 2));
}

/// 「层」按回合算：消息 seq 每回合 +2，所以第 5 回合（seq 10）才对上「每 5 层」。
/// 直接拿 seq 相减会把 5 层缩成 2.5 回合，纪要表就会每 3 回合写一次。
#[test]
fn periodic_due_counts_turns_not_message_seq() {
    let mut recap = empty_sheet("chronicle", "纪要表");
    recap.periodic = true;
    recap.frequency = 5;
    let settings = parink_core::CardSettings::default();
    let memory = ChatMemory::default();
    let messages = (1..=6)
        .map(|turn| test_message(turn as i64 * 10, turn * 2))
        .collect::<Vec<_>>();
    // 第 4 回合（seq 8）距上次填表只过了 4 层：不到期。
    assert!(!super::due_sheet(
        &recap, &memory, &messages, 8, &settings, 1
    ));
    // 第 5 回合（seq 10）正好满 5 层：到期。
    assert!(super::due_sheet(
        &recap, &memory, &messages, 10, &settings, 1
    ));
}

/// `filled` 清单优先：命中清单即取该快照楼层；清单为空（旧数据）退回相邻快照对比，
/// 未变化而沿用的旧表不会把 `last_filled_floor` 误推进到后面楼层。
#[test]
fn last_filled_floor_prefers_filled_list_then_data_fallback() {
    let messages = vec![test_message(100, 14), test_message(200, 18)];
    let recap = empty_sheet("chronicle", "纪要");
    let actor = empty_sheet("actors", "角色");
    let mut recap_row = std::collections::BTreeMap::new();
    recap_row.insert("row_id".to_owned(), "1".to_owned());
    recap_row.insert("内容".to_owned(), "第7楼纪要".to_owned());
    let mut actor_row = std::collections::BTreeMap::new();
    actor_row.insert("row_id".to_owned(), "1".to_owned());
    actor_row.insert("内容".to_owned(), "新角色".to_owned());

    let mut memory = ChatMemory::default();
    // 第一轮：清单记了纪要表（Kotlin `Tables.filled` 存的是表名）；data 里有纪要表行，无角色表。
    let mut first_data = TableData::new();
    first_data.insert("chronicle".to_owned(), vec![recap_row.clone()]);
    memory.put_tables_with_filled(100, first_data, vec![recap.name.clone()]);

    // 清单命中：取到第 7 层。
    assert_eq!(super::last_filled_floor(&memory, &messages, &recap), 14);

    // 第二轮：旧形态空清单，沿用第 7 层的纪要表行、新增了角色表行。
    let mut second_data = TableData::new();
    second_data.insert("chronicle".to_owned(), vec![recap_row]);
    second_data.insert("actors".to_owned(), vec![actor_row]);
    memory.put_tables_with_filled(200, second_data, Vec::new());

    // 纪要表：第二轮清单空且内容与第一轮一致，不得误判成第 9 层，回扫到第一轮清单命中 → 7。
    assert_eq!(super::last_filled_floor(&memory, &messages, &recap), 14);
    // 角色表：第二轮兜底对比相邻快照发现新增行 → 9。
    assert_eq!(super::last_filled_floor(&memory, &messages, &actor), 18);
}

#[test]
fn legacy_empty_filled_snapshots_do_not_advance_unchanged_periodic_sheet() {
    let messages = vec![
        test_message(50, 10),
        test_message(60, 12),
        test_message(70, 14),
        test_message(80, 16),
        test_message(100, 20),
    ];
    let mut recap = empty_sheet("chronicle", "纪要表");
    recap.periodic = true;
    recap.frequency = 5;
    let actor = empty_sheet("actors", "角色表");

    let row = |text: &str| {
        let mut m = std::collections::BTreeMap::new();
        m.insert("row_id".to_owned(), "1".to_owned());
        m.insert("内容".to_owned(), text.to_owned());
        vec![m]
    };

    // 模拟旧数据：全部快照均缺 `filled` 字段（反序列化为 []）。
    // 第 5 层写入纪要表；第 6-8 层仅更新角色表，但快照照例携带第 5 层的纪要表行。
    let legacy_json = serde_json::json!({
        "summaries": [{"from": 1, "to": 4, "text": "已有长期记忆"}],
        "tables": [
            { "at": 50, "data": { "actors": row("A5"), "chronicle": row("R5") } },
            { "at": 60, "data": { "actors": row("A6"), "chronicle": row("R5") } },
            { "at": 70, "data": { "actors": row("A7"), "chronicle": row("R5") } },
            { "at": 80, "data": { "actors": row("A8"), "chronicle": row("R5") } }
        ],
        "options": null,
        "script": []
    })
    .to_string();
    let memory = ChatMemory::from_json_str(&legacy_json).unwrap();
    assert_eq!(memory.summaries[0].code, "S0001");
    assert!(memory.tables.iter().all(|s| s.filled.is_empty()));

    assert_eq!(super::last_filled_floor(&memory, &messages, &recap), 10);
    assert_eq!(super::last_filled_floor(&memory, &messages, &actor), 16);

    let settings = parink_core::CardSettings::default();
    // 第 8 层：距第 5 层只过 3 层，纪要表未到期；角色表（每层）到期。
    assert!(!super::due_sheet(
        &recap, &memory, &messages, 16, &settings, 1
    ));
    assert!(super::due_sheet(
        &actor, &memory, &messages, 16, &settings, 1
    ));
    // 第 10 回合：距第 5 回合已过 5 层，纪要表必须到期！
    assert!(super::due_sheet(
        &recap, &memory, &messages, 20, &settings, 1
    ));
}

#[test]
fn import_keeps_long_unbreakable_scenario_in_scenario_field() {
    // 场景里出现 base64 / JWT 这类无空格长串时，先确认是不是导入映射串位了：
    // 导入链把原始 JSON 原样落盘（cards/<id>/card.json），parse_card 按同名键逐一映射，
    // 这里用真实 Store 走一遍导入与读回，验证 raw 与存后值的字段归属一致。
    let store = temp_store("import-long-scenario");
    let jwt = "[((/316:933aba4ee58:eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwInQiOjE1MTYyMzkwMjJ9.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U))]";
    let raw = serde_json::json!({
        "spec": "chara_card_v2",
        "data": {
            "name": "灯塔守夜人",
            "description": "描述正文",
            "personality": "性格正文",
            "scenario": jwt,
            "first_mes": "开场白正文",
            "mes_example": "",
            "system_prompt": "",
            "post_history_instructions": "",
            "tags": []
        }
    });
    let summary = store.import_card(raw.clone()).expect("导入失败");
    let card = store.read_card(&summary.id).expect("读取失败");
    assert_eq!(card.scenario, jwt);
    assert_eq!(card.description, "描述正文");
    assert_eq!(card.personality, "性格正文");
    assert_eq!(card.first_mes, "开场白正文");
    // 存储侧仍是原值：场景长串是卡数据本身带来的，不是导入搬错了字段。
    assert_eq!(card.raw["data"]["scenario"], serde_json::json!(jwt));
    assert_eq!(
        card.raw["data"]["description"],
        serde_json::json!("描述正文")
    );
}

#[test]
fn finish_turn_inline_table_edit_only_marks_changed_sheets_and_preserves_summaries() {
    let store = temp_store("finish-turn-inline");
    let card = store
        .import_card(serde_json::json!({
            "spec": "chara_card_v2",
            "data": {"name": "艾琳", "first_mes": "开场"}
        }))
        .unwrap();
    let chat = store.create_chat(&card.id, None).unwrap();

    let actor = empty_sheet("actors", "角色表");
    let mut recap = empty_sheet("chronicle", "纪要表");
    recap.periodic = true;
    recap.frequency = 5;
    store
        .doc_put(
            crate::features::SHEET_KIND,
            "测试表",
            "测试表",
            &serde_json::to_string(&vec![actor.clone(), recap.clone()]).unwrap(),
        )
        .unwrap();
    store.set_setting("active_sheet", Some("测试表")).unwrap();

    // 预先落库长期记忆 summary 与第 1 轮两张表内容。
    let m1 = store.append_user(&chat.id, "一").unwrap();
    let a1 = store.commit_assistant(&chat.id, "第一楼", None).unwrap();
    let _ = m1;
    let mut row1 = std::collections::BTreeMap::new();
    row1.insert("row_id".to_owned(), "1".to_owned());
    row1.insert("内容".to_owned(), "旧纪要".to_owned());
    let mut init_data = TableData::new();
    init_data.insert("chronicle".to_owned(), vec![row1]);
    let mut memory = ChatMemory::default();
    memory.put_summary(1, 2, "手动长期摘要".into());
    memory.put_tables_with_filled(a1.id, init_data, vec!["纪要表".into()]);
    crate::features::save_memory(&store, &chat.id, &memory).unwrap();

    // 第 2 轮：正文行内 <tableEdit> 只改了角色表，未动纪要表。
    let _m2 = store.append_user(&chat.id, "二").unwrap();
    let history = store.all_messages(&chat.id).unwrap();
    let card_loaded = store.read_card(&card.id).unwrap();
    let feature =
        super::load_generation_features(&store, &card_loaded, &card.id, &chat.id, &history, None)
            .unwrap();
    let reply = "<content>正文。</content><tableEdit>INSERT INTO actors (row_id, 内容) VALUES (1, '艾琳在场');</tableEdit>".to_owned();
    let a2 = super::finish_turn(&store, &chat.id, reply, None, &feature, None).unwrap();

    let after = crate::features::load_memory(&store, &chat.id).unwrap();
    let messages = store.all_messages(&chat.id).unwrap();
    // 行内改表只记录实际变化的「角色表」，不把「纪要表」误记为这一轮已填。
    assert_eq!(after.tables.last().unwrap().at, a2.id);
    assert_eq!(after.tables.last().unwrap().filled, vec!["角色表"]);
    assert_eq!(super::last_filled_floor(&after, &messages, &recap), a1.seq);
    assert_eq!(super::last_filled_floor(&after, &messages, &actor), a2.seq);
    // 既有纪要表内容与长期记忆 summaries 均完整保留。
    assert_eq!(after.latest_tables()["chronicle"][0]["内容"], "旧纪要");
    assert_eq!(after.summaries.len(), 1);
    assert_eq!(after.summaries[0].text, "手动长期摘要");

    // 第 3 轮：空 <tableEdit></tableEdit> 不写多余快照。
    let _m3 = store.append_user(&chat.id, "三").unwrap();
    let history3 = store.all_messages(&chat.id).unwrap();
    let feature3 =
        super::load_generation_features(&store, &card_loaded, &card.id, &chat.id, &history3, None)
            .unwrap();
    let snapshots_before = feature3.memory.tables.len();
    super::finish_turn(
        &store,
        &chat.id,
        "<content>纯正文</content><tableEdit></tableEdit>".into(),
        None,
        &feature3,
        None,
    )
    .unwrap();
    let after3 = crate::features::load_memory(&store, &chat.id).unwrap();
    assert_eq!(after3.tables.len(), snapshots_before);
}

#[test]
fn regenerate_clears_replaced_floor_snapshot_so_due_fill_runs_again() {
    let store = temp_store("regen-clear");
    let card = store
        .import_card(serde_json::json!({
            "spec": "chara_card_v2",
            "data": {"name": "艾琳", "first_mes": "开场"}
        }))
        .unwrap();
    let chat = store.create_chat(&card.id, None).unwrap();
    let mut recap = empty_sheet("chronicle", "纪要表");
    recap.periodic = true;
    recap.frequency = 5;
    store
        .doc_put(
            crate::features::SHEET_KIND,
            "测试表",
            "测试表",
            &serde_json::to_string(&vec![recap.clone()]).unwrap(),
        )
        .unwrap();
    store.set_setting("active_sheet", Some("测试表")).unwrap();

    for idx in 1..=5 {
        store.append_user(&chat.id, &format!("u{idx}")).unwrap();
        store
            .commit_assistant(&chat.id, &format!("a{idx}"), None)
            .unwrap();
    }
    let messages = store.all_messages(&chat.id).unwrap();
    let target = messages.last().unwrap().clone(); // seq = 10（第 5 回合）
    let mut row = std::collections::BTreeMap::new();
    row.insert("row_id".to_owned(), "1".to_owned());
    row.insert("内容".to_owned(), "旧swipe纪要".to_owned());
    let mut data = TableData::new();
    data.insert("chronicle".to_owned(), vec![row]);
    let mut memory = ChatMemory::default();
    memory.put_tables_with_filled(target.id, data, vec!["纪要表".into()]);
    crate::features::save_memory(&store, &chat.id, &memory).unwrap();

    // 重生成最后一楼（replace_message_id = Some(target.id)）：
    // 生成上下文先看不到旧 swipe 的快照，finish_turn 后快照被清掉，run_due_fill 重新判定到期。
    let history_without_target: Vec<Message> = messages
        .iter()
        .filter(|m| m.id != target.id)
        .cloned()
        .collect();
    let card_loaded = store.read_card(&card.id).unwrap();
    let feature = super::load_generation_features(
        &store,
        &card_loaded,
        &card.id,
        &chat.id,
        &history_without_target,
        Some(target.id),
    )
    .unwrap();
    assert!(feature.cleared_replaced_snapshot);
    assert!(feature.tables.is_empty());

    super::finish_turn(
        &store,
        &chat.id,
        "重生成的新正文".into(),
        Some(target.id),
        &feature,
        None,
    )
    .unwrap();
    let settings = parink_core::CardSettings::default();
    let due =
        super::due_sheets_for_turn(&store, &card.id, &chat.id, target.seq, &settings).unwrap();
    assert_eq!(due.len(), 1);
    assert_eq!(due[0].name, "纪要表");
}

/// 端到端异步测试（本地假 OpenAI HTTP）：验证自动填表调度、同一请求写出定期表纪要、
/// 非到期表不被提前更新、卡级频率覆盖、卡级工作台表优先、失败不推进状态、既有纪要/摘要不丢失。
#[tokio::test]
async fn run_due_fill_produces_recap_in_same_request_and_honors_frequencies_and_overrides() {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    let store = temp_store("due-fill-e2e");
    let card = store
        .import_card(serde_json::json!({
            "spec": "chara_card_v2",
            "data": {"name": "艾琳", "first_mes": "开场"}
        }))
        .unwrap();
    let chat = store.create_chat(&card.id, None).unwrap();

    // 两张表写入卡级工作台（验证 run_due_fill 也会优先读卡级 profile.sheets，而不是只读全局 active_sheet）：
    // 1. 角色表（非周期，每层填）
    // 2. 纪要表（周期 5 层）
    let actor = empty_sheet("actors", "角色表");
    let mut recap = empty_sheet("chronicle", "纪要表");
    recap.periodic = true;
    recap.frequency = 5;
    let mut profile = crate::workbench::load_profile(&store, &card.id).unwrap();
    profile.sheets = Some(vec![actor.clone(), recap.clone()]);
    store
        .doc_put(
            crate::workbench::PROFILE_KIND,
            &card.id,
            &card.id,
            &serde_json::to_string(&profile).unwrap(),
        )
        .unwrap();

    // 长期记忆 summaries 另有一条手动摘要，验证填表过程绝不混用或删改它。
    let mut init_mem = ChatMemory::default();
    init_mem.put_summary(1, 2, "手动长期摘要不能丢".into());
    crate::features::save_memory(&store, &chat.id, &init_mem).unwrap();

    // 假 HTTP 模型服务：记录收到的每个请求，按请求里是否含「纪要表」返回对应 SQL（或模拟失败）。
    let requests: Arc<Mutex<Vec<String>>> = Arc::new(Mutex::new(Vec::new()));
    let fail_next = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let bad_reply = Arc::new(Mutex::new(None::<&str>));
    let scripted_reply = bad_reply.clone();
    let recorded = requests.clone();
    let fail_flag = fail_next.clone();
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    listener.set_nonblocking(true).unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        let listener = tokio::net::TcpListener::from_std(listener).unwrap();
        let mut turn = 0usize;
        loop {
            let Ok((mut socket, _)) = listener.accept().await else {
                break;
            };
            let mut buf = Vec::new();
            let mut chunk = [0u8; 8192];
            loop {
                if let Some(end) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
                    let head = String::from_utf8_lossy(&buf[..end]).into_owned();
                    let len = head
                        .lines()
                        .find_map(|line| {
                            let (k, v) = line.split_once(':')?;
                            k.eq_ignore_ascii_case("content-length")
                                .then(|| v.trim().parse::<usize>().ok())
                                .flatten()
                        })
                        .unwrap_or(0);
                    while buf.len() < end + 4 + len {
                        let n = socket.read(&mut chunk).await.unwrap_or(0);
                        if n == 0 {
                            break;
                        }
                        buf.extend_from_slice(&chunk[..n]);
                    }
                    let body_start = end + 4;
                    let body_end = (body_start + len).min(buf.len());
                    let body: Value =
                        serde_json::from_slice(&buf[body_start..body_end]).unwrap_or(Value::Null);
                    let user_prompt = body["messages"][0]["content"]
                        .as_str()
                        .unwrap_or_default()
                        .to_owned();
                    recorded.lock().unwrap().push(user_prompt.clone());
                    turn += 1;

                    let (status, content_type, resp) = if fail_flag
                        .swap(false, std::sync::atomic::Ordering::SeqCst)
                    {
                        (
                            "400 Bad Request",
                            "application/json",
                            r#"{"error":{"message":"boom"}}"#.to_owned(),
                        )
                    } else {
                        let scripted = *scripted_reply.lock().unwrap();
                        let sql = if let Some(reply) = scripted {
                            reply.to_owned()
                        } else if user_prompt.contains("【定期更新的表】纪要表") {
                            format!(
                                    "<tableEdit>INSERT OR REPLACE INTO actors (row_id, 内容) VALUES (1, '角色第{turn}轮'); INSERT INTO chronicle (row_id, 内容) VALUES ({turn}, '纪要第{turn}轮');</tableEdit>"
                                )
                        } else {
                            format!(
                                    "<tableEdit>INSERT OR REPLACE INTO actors (row_id, 内容) VALUES (1, '角色第{turn}轮');</tableEdit>"
                                )
                        };
                        let sse = format!(
                            "data: {}\n\ndata: [DONE]\n\n",
                            serde_json::json!({"choices":[{"delta":{"content":sql}}]})
                        );
                        ("200 OK", "text/event-stream", sse)
                    };
                    let http = format!(
                        "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                        resp.len(),
                        resp
                    );
                    let _ = socket.write_all(http.as_bytes()).await;
                    break;
                }
                let n = socket.read(&mut chunk).await.unwrap_or(0);
                if n == 0 {
                    break;
                }
                buf.extend_from_slice(&chunk[..n]);
            }
        }
    });

    let config = parink_core::model::ModelConfig {
        kind: "openai".into(),
        endpoint: format!("http://{addr}/v1"),
        model: "fake-fill".into(),
        api_key: String::new(),
        temperature: 0.1,
        max_tokens: 400,
        ..Default::default()
    };
    let mut settings = parink_core::CardSettings::default();

    // 第 1–4 回合：纪要表(5 层)未到期，每次仅发 1 个填表请求（仅角色表）。
    for turn_idx in 1..=4 {
        store
            .append_user(&chat.id, &format!("玩家{turn_idx}"))
            .unwrap();
        let msg = store
            .commit_assistant(&chat.id, &format!("正文{turn_idx}"), None)
            .unwrap();
        let res = super::run_due_fill_with_config(&store, &chat, &msg, &settings, &config)
            .await
            .unwrap();
        assert!(res.is_some());
        let mem = crate::features::load_memory(&store, &chat.id).unwrap();
        let all = store.all_messages(&chat.id).unwrap();
        assert_eq!(mem.tables.last().unwrap().filled, vec!["角色表"]);
        assert_eq!(
            super::last_filled_floor(&mem, &all, &recap),
            0,
            "未到期的纪要表不得提前记 last_filled"
        );
        assert!(!mem.latest_tables().contains_key("chronicle"));
    }
    {
        let reqs = requests.lock().unwrap();
        assert_eq!(reqs.len(), 4);
        for prompt in reqs.iter() {
            assert!(prompt.contains("角色表"));
            assert!(!prompt.contains("【定期更新的表】"));
            assert!(!prompt.contains("【这一段剧情"));
        }
    }

    // 第 5 回合 (seq=10)：距 0 已过 5 层（回合计），纪要表与角色表在「同一次」请求里一起填！
    store.append_user(&chat.id, "玩家5").unwrap();
    let msg3 = store.commit_assistant(&chat.id, "正文5", None).unwrap();
    super::run_due_fill_with_config(&store, &chat, &msg3, &settings, &config)
        .await
        .unwrap()
        .expect("第3轮应触发一次合并填表");
    {
        let reqs = requests.lock().unwrap();
        assert_eq!(
            reqs.len(),
            5,
            "只应发 1 次请求（总共第 5 次），不能另发总结请求"
        );
        let prompt3 = &reqs[4];
        assert!(prompt3.contains("角色表"));
        assert!(prompt3.contains("纪要表"));
        assert!(prompt3.contains("【定期更新的表】纪要表"));
        assert!(prompt3.contains("【这一段剧情（定期更新的表依据它写）】"));
        assert!(prompt3.contains("玩家1"));
    }
    let mem3 = crate::features::load_memory(&store, &chat.id).unwrap();
    let all3 = store.all_messages(&chat.id).unwrap();
    assert_eq!(mem3.tables.last().unwrap().filled, vec!["角色表", "纪要表"]);
    assert_eq!(super::last_filled_floor(&mem3, &all3, &recap), msg3.seq);
    assert_eq!(mem3.latest_tables()["chronicle"].len(), 1);
    assert_eq!(mem3.latest_tables()["chronicle"][0]["内容"], "纪要第5轮");
    assert_eq!(mem3.summaries.len(), 1);
    assert_eq!(mem3.summaries[0].text, "手动长期摘要不能丢");

    // 第 6 回合 (seq=12)：距第 5 回合仅 1 层 → 纪要表不到期，只填角色表，且既有纪要不丢失！
    store.append_user(&chat.id, "玩家6").unwrap();
    let msg4 = store.commit_assistant(&chat.id, "正文6", None).unwrap();
    super::run_due_fill_with_config(&store, &chat, &msg4, &settings, &config)
        .await
        .unwrap();
    {
        let reqs = requests.lock().unwrap();
        assert_eq!(reqs.len(), 6);
        assert!(!reqs[5].contains("【定期更新的表】"));
    }
    let mem4 = crate::features::load_memory(&store, &chat.id).unwrap();
    let all4 = store.all_messages(&chat.id).unwrap();
    assert_eq!(mem4.tables.last().unwrap().filled, vec!["角色表"]);
    assert_eq!(
        super::last_filled_floor(&mem4, &all4, &recap),
        msg3.seq,
        "未触发的纪要表 last_filled 保持在 msg3"
    );
    assert_eq!(
        mem4.latest_tables()["chronicle"][0]["内容"],
        "纪要第5轮",
        "后续非周期填表不能丢掉已有纪要"
    );

    // 覆盖测试：给该卡把「纪要表」覆写成每 2 层更新（frequencies["纪要表"]=2）；
    // 在第 5 轮 (seq=10) 前先重设 msg4 为第 4 轮刚填完后的状态，到第 5 轮 seq=10 时距 msg3(seq=6) 过 4 >= 2；
    // 更精准地：在 seq=8 如果有覆盖 2，since = 8 - 6 = 2 >= 2 就会立即到期！
    // 先测失败不推进状态：把覆盖改为 2 并模拟一次不可重试的 400 错误（5xx 会按 Kotlin Retry 语义自动退避重发），验证 last_filled 仍停在 msg3。
    settings.frequencies.insert("纪要表".into(), 2);
    fail_next.store(true, std::sync::atomic::Ordering::SeqCst);
    store.append_user(&chat.id, "玩家7").unwrap();
    let msg5 = store.commit_assistant(&chat.id, "正文7", None).unwrap();
    let err = super::run_due_fill_with_config(&store, &chat, &msg5, &settings, &config)
        .await
        .unwrap_err();
    assert!(!err.is_empty());
    let mem5_err = crate::features::load_memory(&store, &chat.id).unwrap();
    let all5 = store.all_messages(&chat.id).unwrap();
    assert_eq!(
        super::last_filled_floor(&mem5_err, &all5, &recap),
        msg3.seq,
        "失败不得推进 last_filled"
    );
    assert_eq!(mem5_err.latest_tables()["chronicle"].len(), 1);

    for (reply, expected) in [
        ("<tableEdit>INSERT INTO actors (row_id, missing_column) VALUES (77, 'bad');</tableEdit>", "missing_column"),
        ("<tableEdit>INSERT INTO actors (row_id, 内容) VALUES (77, 'valid');", "语句不完整"),
    ] {
        *bad_reply.lock().unwrap() = Some(reply);
        let requests_before = requests.lock().unwrap().len();
        let result = super::run_due_fill_with_config(&store, &chat, &msg5, &settings, &config).await;
        assert_eq!(requests.lock().unwrap().len() - requests_before, 2);
        let memory = crate::features::load_memory(&store, &chat.id).unwrap();
        assert_eq!(memory.latest_tables(), mem5_err.latest_tables());
        assert_eq!(memory.tables.last().unwrap().at, mem5_err.tables.last().unwrap().at);
        assert!(result.unwrap_err().contains(expected));
    }
    *bad_reply.lock().unwrap() = None;

    // 重试成功：覆盖 2 生效，同一请求写出第 2 条纪要；旧纪要与长期摘要都还在。
    super::run_due_fill_with_config(&store, &chat, &msg5, &settings, &config)
        .await
        .unwrap();
    let mem5_ok = crate::features::load_memory(&store, &chat.id).unwrap();
    assert_eq!(
        mem5_ok.tables.last().unwrap().filled,
        vec!["角色表", "纪要表"]
    );
    assert_eq!(super::last_filled_floor(&mem5_ok, &all5, &recap), msg5.seq);
    assert_eq!(mem5_ok.latest_tables()["chronicle"].len(), 2);
    assert_eq!(mem5_ok.summaries.len(), 1);

    // 无任何表到期时（fill_every=10）：0 次 HTTP 请求。
    let before_count = requests.lock().unwrap().len();
    store.set_setting("fill_every", Some("10")).unwrap();
    store.append_user(&chat.id, "玩家6").unwrap();
    let msg6 = store.commit_assistant(&chat.id, "正文6", None).unwrap();
    let skipped = super::run_due_fill_with_config(&store, &chat, &msg6, &settings, &config)
        .await
        .unwrap();
    assert!(skipped.is_none());
    assert_eq!(requests.lock().unwrap().len(), before_count);
}

/// 联网插件禁用时：工具表里不出现 web_search / fetch_url。
#[test]
fn web_search_tools_absent_when_plugin_disabled() {
    let store = temp_store("tools-off");
    crate::plugin::seed_builtin_plugin(&store).expect("播种失败");
    let state = test_state(store);
    let tools = super::build_write_tools(&state.store, &state, None, None, &[]);
    assert!(!tools.iter().any(|tool| tool.spec.name == "web_search"));
    assert!(!tools.iter().any(|tool| tool.spec.name == "fetch_url"));
}

/// 联网插件启用后：web_search / fetch_url 进入工具表，挂 `other` 标记（不占本地额度）。
#[test]
fn web_search_tools_present_when_plugin_enabled() {
    let store = temp_store("tools-on");
    crate::plugin::seed_builtin_plugin(&store).expect("播种失败");
    set_web_search_enabled(&store, true);
    let state = test_state(store);
    let tools = super::build_write_tools(&state.store, &state, None, None, &[]);
    for name in ["web_search", "fetch_url"] {
        let tool = tools
            .iter()
            .find(|tool| tool.spec.name == name)
            .unwrap_or_else(|| panic!("应开放 {name}"));
        assert_eq!(tool.flags, ToolFlags::other());
        assert!(!tool.flags.local);
        assert!(!tool.flags.book);
    }
}

fn test_card_with_entry() -> CharacterCard {
    CharacterCard {
        raw: Value::Null,
        spec: "chara_card_v2".into(),
        name: "艾琳".into(),
        description: String::new(),
        personality: String::new(),
        scenario: String::new(),
        first_mes: String::new(),
        mes_example: String::new(),
        system_prompt: String::new(),
        post_history_instructions: String::new(),
        creator_notes: String::new(),
        creator: String::new(),
        character_version: String::new(),
        tags: Vec::new(),
        alternate_greetings: Vec::new(),
        book: Some(CharacterBook {
            name: String::new(),
            entries: vec![WorldEntry {
                id: Some(3),
                comment: "码头".into(),
                keys: vec!["港口".into()],
                secondary_keys: Vec::new(),
                content: "红砖站台".into(),
                enabled: true,
                constant: false,
                selective: true,
                insertion_order: 0,
                position: "before_char".into(),
                raw: Value::Null,
            }],
            scan_depth: 2,
            token_budget: 1000,
            recursive: false,
        }),
        extensions: Value::Null,
    }
}

/// 卡上有可见条目时：查书三件进入工具表，挂查书标记（不占本地额度）。
#[test]
fn native_book_tools_present_and_flagged_book() {
    let store = temp_store("book-tools");
    let state = test_state(store);
    let card = test_card_with_entry();
    let tools = super::build_write_tools(&state.store, &state, Some(&card), None, &[]);
    let book: Vec<&str> = tools
        .iter()
        .filter(|tool| tool.flags.book)
        .map(|tool| tool.spec.name.as_str())
        .collect();
    assert_eq!(book, vec!["list_book", "read_entries", "search_book"]);
    assert!(tools
        .iter()
        .filter(|tool| tool.flags.book)
        .all(|tool| !tool.flags.local));
}

/// 有变量快照与历史楼层时：read_variables / recall_history 进入工具表，挂本地标记。
#[test]
fn native_local_tools_present_with_stat_and_history_flagged_local() {
    let store = temp_store("local-tools");
    let state = test_state(store);
    let stat = serde_json::json!({ "好感": 80 });
    let history = vec![test_message(1, 1)];
    let tools = super::build_write_tools(&state.store, &state, None, Some(&stat), &history);
    let local: Vec<&str> = tools
        .iter()
        .filter(|tool| tool.flags.local)
        .map(|tool| tool.spec.name.as_str())
        .collect();
    assert!(local.contains(&"read_variables"));
    assert!(local.contains(&"recall_history"));
    assert!(tools
        .iter()
        .filter(|tool| tool.flags.local)
        .all(|tool| !tool.flags.book));
}

/// 缺变量快照或历史楼层时：本地工具不进工具表。
#[test]
fn native_local_tools_absent_without_stat_or_history() {
    let store = temp_store("local-absent");
    let state = test_state(store);
    let tools = super::build_write_tools(&state.store, &state, None, None, &[]);
    assert!(!tools.iter().any(|tool| tool.spec.name == "read_variables"));
    assert!(!tools.iter().any(|tool| tool.spec.name == "recall_history"));
}

/// 本地额度用尽后：本地工具从开放列表剔除（查书 / 联网仍保留），第 21 次命中 local_blocked。
#[test]
fn local_quota_exhaustion_filters_local_tools_from_offer() {
    let store = temp_store("local-quota");
    let state = test_state(store);
    let stat = serde_json::json!({});
    let history = vec![test_message(1, 1)];
    let tools = super::build_write_tools(&state.store, &state, None, Some(&stat), &history);
    let mut budget = ToolBudget::write();
    for _ in 0..LOCAL_CALLS {
        budget.record(ToolFlags::local());
    }
    let offered: Vec<&str> = budget
        .open_tools(&tools, |tool| tool.flags)
        .iter()
        .map(|tool| tool.spec.name.as_str())
        .collect();
    assert!(!offered.contains(&"read_variables"));
    assert!(!offered.contains(&"recall_history"));
    assert!(budget.local_blocked(ToolFlags::local()));
}

#[cfg(target_os = "linux")]
mod isolated_keyring_ab {
    use super::super::{
        media_key_present, profile_key_present, read_secret, save_image_service_key, save_profile,
        save_tts_service_key, SaveProfileRequest,
    };
    use super::test_state;
    use parink_core::model::ModelProfile;
    use std::collections::HashMap;
    use std::fs;
    use std::io::Write;
    use std::os::unix::fs::PermissionsExt;
    use std::path::{Path, PathBuf};
    use std::process::{Command, Stdio};
    use std::time::{Duration, Instant};
    use tauri::Manager;

    const TEST_FILTER_NAME: &str =
        "commands::tests::isolated_keyring_ab::model_settings_persist_across_isolated_dbus_sessions";

    const SESSION_SCRIPT: &str = r#"
set -euo pipefail
eval "$(gnome-keyring-daemon --daemonize --login --components=secrets)"
gnome-keyring-daemon --start --components=secrets >/dev/null 2>&1 || true
gkd_pid="$(busctl --user call org.freedesktop.DBus /org/freedesktop/DBus org.freedesktop.DBus GetConnectionUnixProcessID s org.freedesktop.secrets | awk '{print $2}')"
dbus_run_pid="$(ps -o ppid= -p $$ | tr -d ' ')"
dbus_daemon_pid="$(pgrep -P "$dbus_run_pid" dbus-daemon | head -n1)"
locked="$(busctl --user get-property org.freedesktop.secrets /org/freedesktop/secrets/aliases/default org.freedesktop.Secret.Collection Locked | awk '{print $2}')"
cleanup() {
  if [ -n "${gkd_pid:-}" ] && kill -0 "$gkd_pid" 2>/dev/null; then
kill -TERM "$gkd_pid" 2>/dev/null || true
for _ in $(seq 1 40); do
  kill -0 "$gkd_pid" 2>/dev/null || break
  sleep 0.05
done
  fi
}
trap cleanup EXIT
if [ "$locked" != "false" ]; then
  echo "expected unlocked default collection, got Locked=$locked" >&2
  exit 1
fi
{
  echo "bus=$DBUS_SESSION_BUS_ADDRESS"
  echo "dbus_run_pid=$dbus_run_pid"
  echo "dbus_daemon_pid=$dbus_daemon_pid"
  echo "gkd_pid=$gkd_pid"
  echo "shell_pid=$$"
  echo "locked=$locked"
} > "$PARINK_ISOL_META_FILE"
"$PARINK_ISOL_TEST_BIN" "$PARINK_ISOL_TEST_FILTER" --exact --ignored --nocapture
"#;

    struct SessionMeta {
        bus: String,
        dbus_run_pid: u32,
        dbus_daemon_pid: u32,
        gkd_pid: u32,
        shell_pid: u32,
        locked: String,
    }

    fn isolated_dirs(
        root: &Path,
    ) -> (
        PathBuf,
        PathBuf,
        PathBuf,
        PathBuf,
        PathBuf,
        PathBuf,
        PathBuf,
    ) {
        (
            root.join("home"),
            root.join("config"),
            root.join("data"),
            root.join("cache"),
            root.join("runtime"),
            root.join("store"),
            root.join("meta"),
        )
    }

    fn validate_isolated_root(root: &Path) {
        let text = root
            .to_str()
            .expect("isolated root path must be valid UTF-8");
        assert!(
            text.starts_with("/tmp/"),
            "isolated root must reside under /tmp/: {text}"
        );
        for forbidden in [
            "/tmp/agy-parink-15-persist-isol",
            "/tmp/agy-parink-rust-isolated",
            "/tmp/parink-wt13-verify-target",
        ] {
            assert!(
                !text.starts_with(forbidden),
                "isolated root must not reuse forbidden path {forbidden}"
            );
        }
    }

    fn prepare_isolated_root() -> (PathBuf, bool) {
        if let Ok(explicit) = std::env::var("PARINK_ISOL_ROOT") {
            let path = PathBuf::from(explicit);
            validate_isolated_root(&path);
            let _ = fs::remove_dir_all(&path);
            create_isolated_subdirs(&path);
            (path, true)
        } else {
            let path = PathBuf::from(format!(
                "/tmp/agy-parink-15-prodtcmd-isol-{}",
                std::process::id()
            ));
            validate_isolated_root(&path);
            let _ = fs::remove_dir_all(&path);
            create_isolated_subdirs(&path);
            (path, std::env::var_os("PARINK_ISOL_KEEP").is_some())
        }
    }

    fn create_isolated_subdirs(root: &Path) {
        let (home, config, data, cache, runtime, store, meta) = isolated_dirs(root);
        for dir in [&home, &config, &data, &cache, &runtime, &store, &meta] {
            fs::create_dir_all(dir).expect("create isolated subdir");
        }
        fs::set_permissions(&runtime, fs::Permissions::from_mode(0o700))
            .expect("chmod 700 isolated XDG_RUNTIME_DIR");
    }

    fn run_isolated_dbus_session(
        phase: &str,
        root: &Path,
        run_id: &str,
        secret_seed: &str,
        unlock_pw: &str,
        test_bin: &Path,
    ) -> SessionMeta {
        let (home, config, data, cache, runtime, _store, meta) = isolated_dirs(root);
        let meta_file = meta.join(format!("{phase}.meta"));
        let path_env = std::env::var("PATH").unwrap_or_else(|_| "/usr/bin:/bin".into());

        let mut child = Command::new("dbus-run-session")
            .args(["--", "bash", "-c", SESSION_SCRIPT])
            .env_clear()
            .env("PATH", path_env)
            .env("HOME", &home)
            .env("XDG_CONFIG_HOME", &config)
            .env("XDG_DATA_HOME", &data)
            .env("XDG_CACHE_HOME", &cache)
            .env("XDG_RUNTIME_DIR", &runtime)
            .env("PARINK_ISOL_PHASE", phase)
            .env("PARINK_ISOL_ROOT", root)
            .env("PARINK_ISOL_RUN_ID", run_id)
            .env("PARINK_ISOL_SECRET_SEED", secret_seed)
            .env("PARINK_ISOL_TEST_BIN", test_bin)
            .env("PARINK_ISOL_TEST_FILTER", TEST_FILTER_NAME)
            .env("PARINK_ISOL_META_FILE", &meta_file)
            .stdin(Stdio::piped())
            .spawn()
            .expect("spawn isolated dbus-run-session");

        if let Some(mut stdin) = child.stdin.take() {
            stdin
                .write_all(unlock_pw.as_bytes())
                .expect("write ephemeral unlock token to stdin");
        }

        let status = child.wait().expect("wait on dbus-run-session");
        assert!(
            status.success(),
            "{phase} dbus-run-session failed with status {status}"
        );
        parse_session_meta(&meta_file)
    }

    fn parse_session_meta(path: &Path) -> SessionMeta {
        let raw = fs::read_to_string(path).expect("read session meta file");
        let mut map = HashMap::new();
        for line in raw.lines() {
            if let Some((key, value)) = line.split_once('=') {
                map.insert(key.trim().to_owned(), value.trim().to_owned());
            }
        }
        let parse_pid = |key: &str| -> u32 {
            map.get(key)
                .unwrap_or_else(|| panic!("missing {key} in session meta"))
                .parse::<u32>()
                .unwrap_or_else(|err| panic!("invalid {key} pid: {err}"))
        };
        SessionMeta {
            bus: map
                .get("bus")
                .cloned()
                .expect("missing bus in session meta"),
            dbus_run_pid: parse_pid("dbus_run_pid"),
            dbus_daemon_pid: parse_pid("dbus_daemon_pid"),
            gkd_pid: parse_pid("gkd_pid"),
            shell_pid: parse_pid("shell_pid"),
            locked: map
                .get("locked")
                .cloned()
                .expect("missing locked in session meta"),
        }
    }

    fn pid_alive(pid: u32) -> bool {
        let proc_path = format!("/proc/{pid}");
        if !Path::new(&proc_path).exists() {
            return false;
        }
        if let Ok(stat) = fs::read_to_string(format!("{proc_path}/stat")) {
            if let Some((_, rest)) = stat.rsplit_once(") ") {
                if rest.starts_with('Z') {
                    return false;
                }
            }
        }
        Command::new("kill")
            .args(["-0", &pid.to_string()])
            .stderr(Stdio::null())
            .status()
            .map(|status| status.success())
            .unwrap_or(false)
    }

    fn assert_session_processes_exited(label: &str, meta: &SessionMeta) {
        let pids = [
            ("dbus_run_pid", meta.dbus_run_pid),
            ("dbus_daemon_pid", meta.dbus_daemon_pid),
            ("gkd_pid", meta.gkd_pid),
            ("shell_pid", meta.shell_pid),
        ];
        let deadline = Instant::now() + Duration::from_secs(3);
        loop {
            let alive: Vec<&str> = pids
                .iter()
                .filter(|(_, pid)| pid_alive(*pid))
                .map(|(name, _)| *name)
                .collect();
            if alive.is_empty() {
                return;
            }
            if Instant::now() >= deadline {
                panic!("{label} processes still alive after exit: {alive:?}");
            }
            std::thread::sleep(Duration::from_millis(50));
        }
    }

    fn assert_isolated_child_env() -> (PathBuf, String, String) {
        assert!(
            std::env::var_os("DISPLAY").is_none(),
            "DISPLAY must be unset in isolated session"
        );
        assert!(
            std::env::var_os("WAYLAND_DISPLAY").is_none(),
            "WAYLAND_DISPLAY must be unset in isolated session"
        );
        let home = std::env::var("HOME").expect("HOME must be set");
        let xdg_data = std::env::var("XDG_DATA_HOME").expect("XDG_DATA_HOME must be set");
        assert!(
            home.starts_with("/tmp/"),
            "HOME must be isolated under /tmp/"
        );
        assert!(
            xdg_data.starts_with("/tmp/"),
            "XDG_DATA_HOME must be isolated under /tmp/"
        );
        let root = PathBuf::from(std::env::var("PARINK_ISOL_ROOT").expect("PARINK_ISOL_ROOT"));
        let run_id = std::env::var("PARINK_ISOL_RUN_ID").expect("PARINK_ISOL_RUN_ID");
        let seed = std::env::var("PARINK_ISOL_SECRET_SEED").expect("PARINK_ISOL_SECRET_SEED");
        (root, run_id, seed)
    }

    fn entry_ids(run_id: &str) -> (String, String, String, String) {
        (
            format!("prodtcmd-text-prof-{run_id}"),
            format!("prodtcmd-text-svc-{run_id}"),
            format!("prodtcmd-img-svc-{run_id}"),
            format!("prodtcmd-tts-svc-{run_id}"),
        )
    }

    fn placeholder_keys(seed: &str) -> (String, String, String) {
        (
            format!("placeholder-text-{seed}"),
            format!("placeholder-img-{seed}"),
            format!("placeholder-tts-{seed}"),
        )
    }

    fn run_session_a() {
        let (root, run_id, seed) = assert_isolated_child_env();
        let (text_prof_id, text_svc_id, img_svc_id, tts_svc_id) = entry_ids(&run_id);
        let (text_key, img_key, tts_key) = placeholder_keys(&seed);

        let store_dir = root.join("store");
        let store = parink_core::Store::open(&store_dir).expect("open session_a store");
        let img_services = serde_json::json!([{
            "id": img_svc_id,
            "name": "Isolated Image Service",
            "api": "openai",
            "endpoint": "https://example.invalid/v1",
            "model": "gpt-image-1"
        }]);
        let tts_services = serde_json::json!([{
            "id": tts_svc_id,
            "name": "Isolated TTS Service",
            "vendor": "openai",
            "endpoint": "https://example.invalid/v1",
            "model": "gpt-4o-mini-tts",
            "voice": "alloy"
        }]);
        store
            .set_setting("image_services", Some(&img_services.to_string()))
            .expect("save image_services setting");
        store
            .set_setting("image_service_id", Some(&img_svc_id))
            .expect("save image_service_id setting");
        store
            .set_setting("tts_services", Some(&tts_services.to_string()))
            .expect("save tts_services setting");
        store
            .set_setting("tts_service_id", Some(&tts_svc_id))
            .expect("save tts_service_id setting");

        let app = tauri::test::mock_app();
        app.manage(test_state(store));

        let saved_profile = save_profile(
            SaveProfileRequest {
                profile: ModelProfile {
                    id: text_prof_id.clone(),
                    name: "Isolated Text Profile".into(),
                    kind: "openai".into(),
                    endpoint: "https://example.invalid/v1".into(),
                    model: "gpt-4o-mini".into(),
                    temperature: 0.7,
                    max_tokens: 1024,
                    updated_at: 0,
                    service_id: text_svc_id.clone(),
                    service_name: "Isolated Text Service".into(),
                    size: "1024x1024".into(),
                    style: String::new(),
                    voice: String::new(),
                    ..Default::default()
                },
                api_key: Some(text_key),
            },
            app.state::<super::super::AppState>(),
        )
        .expect("save_profile failed");
        assert_eq!(saved_profile.id, text_prof_id);

        save_image_service_key(img_svc_id.clone(), img_key).expect("save_image_service_key failed");
        save_tts_service_key(tts_svc_id.clone(), tts_key).expect("save_tts_service_key failed");

        println!(
            "[session_a] text_saved=true image_saved=true tts_saved=true text_profile_id={text_prof_id} text_service_id={text_svc_id} img_service_id={img_svc_id} tts_service_id={tts_svc_id}"
        );
    }

    fn run_session_b() {
        let (root, run_id, seed) = assert_isolated_child_env();
        let (text_prof_id, _text_svc_id, img_svc_id, tts_svc_id) = entry_ids(&run_id);
        let (expected_text_key, expected_img_key, expected_tts_key) = placeholder_keys(&seed);

        let store_dir = root.join("store");
        let store = parink_core::Store::open(&store_dir).expect("reopen session_b store");
        let app = tauri::test::mock_app();
        app.manage(test_state(store));
        let state = app.state::<super::super::AppState>();

        let text_key_present = profile_key_present(text_prof_id.clone(), state.clone())
            .expect("profile_key_present failed");
        let missing_profile_present =
            profile_key_present(format!("prodtcmd-missing-prof-{run_id}"), state.clone())
                .expect("missing profile_key_present failed");
        let image_key_present = media_key_present("image".into(), img_svc_id.clone())
            .expect("media_key_present image failed");
        let tts_key_present = media_key_present("tts".into(), tts_svc_id.clone())
            .expect("media_key_present tts failed");
        let missing_media_present =
            media_key_present("image".into(), format!("prodtcmd-missing-img-{run_id}"))
                .expect("missing media_key_present failed");

        let text_key_match =
            read_secret(&text_prof_id).expect("read_secret failed") == expected_text_key;
        let image_key_match = crate::media::image_config(&state.store)
            .expect("image_config failed")
            .api_key
            == expected_img_key;
        let tts_key_match = crate::media::tts_config(&state.store)
            .expect("tts_config failed")
            .api_key
            == expected_tts_key;

        println!(
            "[session_b] text_key_present={text_key_present} text_key_match={text_key_match} image_key_present={image_key_present} image_key_match={image_key_match} tts_key_present={tts_key_present} tts_key_match={tts_key_match} missing_profile_present={missing_profile_present} missing_media_present={missing_media_present}"
        );

        assert!(text_key_present, "profile_key_present returned false");
        assert!(
            !missing_profile_present,
            "missing profile unexpectedly present"
        );
        assert!(image_key_present, "media_key_present(image) returned false");
        assert!(tts_key_present, "media_key_present(tts) returned false");
        assert!(
            !missing_media_present,
            "missing media service unexpectedly present"
        );
        assert!(text_key_match, "text secret mismatch (redacted)");
        assert!(image_key_match, "image secret mismatch (redacted)");
        assert!(tts_key_match, "tts secret mismatch (redacted)");
    }

    /// Issue #15 跨 D-Bus 会话凭据持久化回归（opt-in，隔离 HOME/XDG + 磁盘 login.keyring）。
    #[test]
    #[ignore = "requires isolated dbus-run-session + gnome-keyring-daemon; run explicitly with --ignored"]
    fn model_settings_persist_across_isolated_dbus_sessions() {
        match std::env::var("PARINK_ISOL_PHASE").as_deref() {
            Ok("session_a") => {
                run_session_a();
                return;
            }
            Ok("session_b") => {
                run_session_b();
                return;
            }
            Ok(other) => panic!("unknown PARINK_ISOL_PHASE: {other}"),
            Err(_) => {}
        }

        let (root, keep_root) = prepare_isolated_root();
        let run_id = uuid::Uuid::new_v4().simple().to_string()[..12].to_owned();
        let secret_seed = uuid::Uuid::new_v4().simple().to_string();
        let unlock_pw = format!("isol-pass-{}", uuid::Uuid::new_v4().simple());
        let test_bin = std::env::current_exe().expect("resolve current test executable");

        let meta_a = run_isolated_dbus_session(
            "session_a",
            &root,
            &run_id,
            &secret_seed,
            &unlock_pw,
            &test_bin,
        );
        assert_eq!(meta_a.locked, "false");
        assert_session_processes_exited("session_a", &meta_a);

        let keyring_file = root.join("data").join("keyrings").join("login.keyring");
        let keyring_meta = fs::metadata(&keyring_file).unwrap_or_else(|err| {
            panic!(
                "expected disk-backed login.keyring at {}: {err}",
                keyring_file.display()
            )
        });
        assert!(
            keyring_meta.len() > 0,
            "login.keyring should be non-empty on disk"
        );

        let meta_b = run_isolated_dbus_session(
            "session_b",
            &root,
            &run_id,
            &secret_seed,
            &unlock_pw,
            &test_bin,
        );
        assert_eq!(meta_b.locked, "false");
        assert_session_processes_exited("session_b", &meta_b);

        assert_ne!(
            meta_a.bus, meta_b.bus,
            "D-Bus address must differ across sessions"
        );
        assert_ne!(
            meta_a.dbus_run_pid, meta_b.dbus_run_pid,
            "dbus-run-session PID must differ across sessions"
        );
        assert_ne!(
            meta_a.dbus_daemon_pid, meta_b.dbus_daemon_pid,
            "dbus-daemon PID must differ across sessions"
        );
        assert_ne!(
            meta_a.gkd_pid, meta_b.gkd_pid,
            "gnome-keyring-daemon PID must differ across sessions"
        );

        println!(
            "[orchestrator] isolated_root={} login_keyring={} login_keyring_bytes={} session_a_dbus_daemon_pid={} session_a_gkd_pid={} session_a_exited=true session_b_dbus_daemon_pid={} session_b_gkd_pid={} session_b_exited=true distinct_sessions=true",
            root.display(),
            keyring_file.display(),
            keyring_meta.len(),
            meta_a.dbus_daemon_pid,
            meta_a.gkd_pid,
            meta_b.dbus_daemon_pid,
            meta_b.gkd_pid,
        );

        if !keep_root {
            let _ = fs::remove_dir_all(&root);
        }
    }
}

#[test]
fn write_stage_skills_prompt_excludes_image_and_review_skills() {
    let prompt = super::write_stage_skills_prompt(&super::writing::builtins())
        .expect("write stage should still include default write skills");
    assert!(prompt.contains("文风·克制"));
    assert!(!prompt.contains("挑镜头"));
    assert!(!prompt.contains("NAI V5 提示词"));
    assert!(!prompt.contains("NAI V4.5 提示词"));
    assert!(!prompt.contains("评审只改硬伤"));
}

#[test]
fn fork_export_and_import_jsonl_round_trip_full_chat_state() {
    let store = temp_store("state-bundle");
    let card = store
        .import_card(serde_json::json!({
            "spec": "chara_card_v2",
            "data": {"name": "主角", "first_mes": "开场白"}
        }))
        .unwrap();
    let chat = store.create_chat(&card.id, None).unwrap();
    let u1 = store.append_user(&chat.id, "一").unwrap();
    let a1 = store
        .commit_assistant_with_variables(
            &chat.id,
            "回复一",
            Some(r#"{"stat_data":{"hp":10}}"#),
            None,
        )
        .unwrap();
    let _u2 = store.append_user(&chat.id, "二").unwrap();
    let a2 = store.commit_assistant(&chat.id, "回复二", None).unwrap();

    let messages = store.all_messages(&chat.id).unwrap();
    let opening_id = messages[0].id;

    let mut memory = ChatMemory::default();
    memory.put_summary(opening_id, a1.id, "前半段纪要".into());
    memory.put_summary(a1.id, a2.id, "后半段纪要".into());
    let mut t1 = TableData::new();
    let mut r1 = std::collections::BTreeMap::new();
    r1.insert("row_id".into(), "1".into());
    r1.insert("内容".into(), "在码头".into());
    t1.insert("actors".into(), vec![r1]);
    memory.put_tables_with_filled(a1.id, t1.clone(), vec!["角色表".into()]);
    let mut t2 = t1.clone();
    t2.get_mut("actors").unwrap()[0].insert("内容".into(), "到酒馆".into());
    memory.put_tables_with_filled(a2.id, t2, vec!["角色表".into()]);
    memory.put_options(a2.id, vec!["继续追问".into()]);
    memory.put_script(a1.id, 120);
    crate::features::save_memory(&store, &chat.id, &memory).unwrap();

    let story = parink_core::story::StoryState {
        threads: vec![parink_core::story::Thread {
            id: "t1".into(),
            title: "追踪线索".into(),
            status: "进行中".into(),
            note: "码头夜雨".into(),
            next: "问话".into(),
        }],
        ..Default::default()
    };
    store
        .doc_put(
            crate::extras::STORY_KIND,
            &chat.id,
            &chat.id,
            &serde_json::to_string(&story).unwrap(),
        )
        .unwrap();

    store
        .doc_put(
            crate::extras::REVIEW_KIND,
            &format!("{}:{}", chat.id, a1.id),
            &format!("#{}", a1.seq),
            &serde_json::json!({
                "messageId": a1.id,
                "chatId": chat.id,
                "original": "回复一",
                "revised": "回复一",
                "score": 85,
                "issues": [],
                "fixes": [],
                "applied": 0,
                "at": 100,
                "model": "m1",
            })
            .to_string(),
        )
        .unwrap();
    store
        .doc_put(
            crate::extras::REVIEW_KIND,
            &format!("{}:{}", chat.id, a2.id),
            &format!("#{}", a2.seq),
            &serde_json::json!({
                "messageId": a2.id,
                "chatId": chat.id,
                "original": "回复二",
                "revised": "回复二",
                "score": 92,
                "issues": [],
                "fixes": [],
                "applied": 0,
                "at": 200,
                "model": "m1",
            })
            .to_string(),
        )
        .unwrap();

    let src_ill_dir = store.root().join("illustrations").join(&chat.id);
    std::fs::create_dir_all(&src_ill_dir).unwrap();
    std::fs::write(src_ill_dir.join("ill-a1.png"), b"PNG-A1").unwrap();
    std::fs::write(src_ill_dir.join("ill-a2.png"), b"PNG-A2").unwrap();
    std::fs::write(
        src_ill_dir.join("index.json"),
        serde_json::to_vec_pretty(&serde_json::json!([
            {"id": "ill-a1", "messageId": a1.id, "prompt": "p1"},
            {"id": "ill-a2", "messageId": a2.id, "prompt": "p2"}
        ]))
        .unwrap(),
    )
    .unwrap();

    // 1. 分支至 a1：丢掉 a2 的纪要/记录表/选项/评审与 ill-a2，保留并重映射 a1 状态和 ill-a1。
    let forked = super::fork_chat_with_state(&store, &chat.id, Some(a1.seq)).unwrap();
    let forked_msgs = store.all_messages(&forked.id).unwrap();
    assert_eq!(forked_msgs.len(), 3);
    let new_opening_id = forked_msgs[0].id;
    let new_a1_id = forked_msgs[2].id;
    assert_eq!(forked_msgs[1].content, u1.content);

    let forked_mem = crate::features::load_memory(&store, &forked.id).unwrap();
    assert_eq!(forked_mem.summaries.len(), 1);
    assert_eq!(forked_mem.summaries[0].from, new_opening_id);
    assert_eq!(forked_mem.summaries[0].to, new_a1_id);
    assert_eq!(forked_mem.tables.len(), 1);
    assert_eq!(forked_mem.tables[0].at, new_a1_id);
    assert!(forked_mem.options.is_none());
    assert_eq!(forked_mem.script.len(), 1);
    assert_eq!(forked_mem.script[0].at, new_a1_id);

    let forked_story: parink_core::story::StoryState = serde_json::from_str(
        &store
            .doc_get(crate::extras::STORY_KIND, &forked.id)
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert_eq!(forked_story.threads[0].title, "追踪线索");

    let rev_a1: Value = serde_json::from_str(
        &store
            .doc_get(
                crate::extras::REVIEW_KIND,
                &format!("{}:{}", forked.id, new_a1_id),
            )
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert_eq!(rev_a1["messageId"], new_a1_id);
    assert_eq!(rev_a1["chatId"], forked.id);

    let forked_ill_dir = store.root().join("illustrations").join(&forked.id);
    assert!(forked_ill_dir.join("ill-a1.png").is_file());
    assert!(!forked_ill_dir.join("ill-a2.png").exists());
    let forked_ills: Vec<Value> =
        serde_json::from_slice(&std::fs::read(forked_ill_dir.join("index.json")).unwrap()).unwrap();
    assert_eq!(forked_ills.len(), 1);
    assert_eq!(forked_ills[0]["messageId"], new_a1_id);

    // 2. 导出原对话 JSONL + 导入为全新对话：恢复全部记忆/剧情/评审，绝不制造幽灵插图。
    let jsonl = super::export_chat_jsonl(&store, &chat.id).unwrap();
    let imported = super::import_chat_jsonl(&store, &card.id, "导入副本", &jsonl).unwrap();
    let imported_msgs = store.all_messages(&imported.id).unwrap();
    assert_eq!(imported_msgs.len(), 5);
    let imp_a1_id = imported_msgs[2].id;
    let imp_a2_id = imported_msgs[4].id;

    let imported_mem = crate::features::load_memory(&store, &imported.id).unwrap();
    assert_eq!(imported_mem.summaries.len(), 2);
    assert_eq!(imported_mem.tables.len(), 2);
    assert_eq!(imported_mem.tables[1].at, imp_a2_id);
    assert_eq!(imported_mem.options.as_ref().unwrap().at, imp_a2_id);
    assert_eq!(imported_mem.script[0].at, imp_a1_id);

    let imported_review: Value = serde_json::from_str(
        &store
            .doc_get(
                crate::extras::REVIEW_KIND,
                &format!("{}:{}", imported.id, imp_a2_id),
            )
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert_eq!(imported_review["messageId"], imp_a2_id);
    assert_eq!(imported_review["chatId"], imported.id);
    assert!(!store
        .root()
        .join("illustrations")
        .join(&imported.id)
        .exists());
}

#[test]
fn threads_and_read_table_persist_and_rewind_on_fork_and_delete() {
    let store = temp_store("threads-table");
    let card = store
        .import_card(serde_json::json!({
            "spec": "chara_card_v2",
            "data": {"name": "艾拉", "first_mes": "开场"}
        }))
        .unwrap();
    let sheet = parink_core::sheets::empty_sheet("actors", "角色表");
    store
        .doc_put(
            crate::features::SHEET_KIND,
            "测试表",
            "测试表",
            &serde_json::to_string(&vec![sheet.clone()]).unwrap(),
        )
        .unwrap();
    store.set_setting("active_sheet", Some("测试表")).unwrap();

    let chat = store.create_chat(&card.id, None).unwrap();
    let u1 = store.append_user(&chat.id, "一").unwrap();
    let a1 = store.commit_assistant(&chat.id, "答一", None).unwrap();
    let _u2 = store.append_user(&chat.id, "二").unwrap();
    let _a2 = store.commit_assistant(&chat.id, "答二", None).unwrap();

    let mut row = std::collections::BTreeMap::new();
    row.insert("row_id".into(), "1".into());
    row.insert("内容".into(), "艾拉在港口观察船只".into());
    let mut tables = TableData::new();
    tables.insert("actors".into(), vec![row.clone()]);
    let mut memory = ChatMemory::default();
    memory.put_tables_with_filled(a1.id, tables, vec!["角色表".into()]);
    crate::features::save_memory(&store, &chat.id, &memory).unwrap();

    let rendered_row = parink_core::sheets::rows_text(&sheet, &[row]).unwrap();
    assert!(rendered_row.contains("港口观察船只"));

    let mut book = parink_core::threads::ThreadBook::default();
    let id1 = book
        .open_thread(a1.seq, "码头货箱异常", "第4章查明")
        .unwrap();
    let _id2 = book
        .open_thread(a1.seq + 2, "神秘怀表", "教堂揭晓")
        .unwrap();
    book.close_thread(a1.seq + 2, id1).unwrap();
    super::save_threads(&store, &chat.id, &book).unwrap();

    let forked = super::fork_chat_with_state(&store, &chat.id, Some(a1.seq)).unwrap();
    let forked_threads = super::load_threads(&store, &forked.id).unwrap();
    assert_eq!(forked_threads.items.len(), 1);
    assert_eq!(forked_threads.items[0].id, id1);
    assert_eq!(forked_threads.items[0].closed, None);

    store.delete_messages_after(&chat.id, u1.seq + 1).unwrap();
    super::rewind_threads(&store, &chat.id, a1.seq).unwrap();
    let rewound = super::load_threads(&store, &chat.id).unwrap();
    assert_eq!(rewound.items.len(), 1);
    assert_eq!(rewound.items[0].id, id1);
    assert_eq!(rewound.items[0].closed, None);

    let state = test_state(store);
    let loaded_card = state.store.read_card(&card.id).unwrap();
    let history = state.store.all_messages(&chat.id).unwrap();
    let tools = super::build_agent_tools(
        &state.store,
        &state,
        Some(&loaded_card),
        Some(&card.id),
        None,
        &history,
        true,
    );
    let names: Vec<&str> = tools.iter().map(|t| t.spec.name.as_str()).collect();
    assert!(names.contains(&"read_table"));
    assert!(names.contains(&"thread_open"));
    assert!(names.contains(&"thread_close"));
}

#[test]
fn acu_dice_prompt_note_injects_once_and_card_stage_skills_override_global() {
    let store = temp_store("acudice-skills");
    let card = store
        .import_card(serde_json::json!({
            "spec": "chara_card_v2",
            "data": {"name": "艾拉", "first_mes": "开场"}
        }))
        .unwrap();
    let chat = store.create_chat(&card.id, None).unwrap();

    // 1. AcuDice prompt note + consume + plugin_dice == "false" guard
    let state = test_state(store);
    assert!(super::dice_prompt_note(&state.store, &state.dice, &chat.id).is_none());
    let world = crate::extras::build_dice_world(&state.store, &chat.id).unwrap();
    let rolled = parink_core::acu_dice::call_method(
        &state.dice,
        &chat.id,
        "AcuDice.roll",
        serde_json::json!({ "formula": "1d100" })
            .as_object()
            .unwrap(),
        &world,
    )
    .unwrap();
    assert!(rolled["total"].as_i64().is_some());

    let dice_state =
        crate::extras::acu_dice_state_value(&state.store, &state.dice, &chat.id).unwrap();
    assert_eq!(dice_state["pendingCount"], serde_json::json!(1));

    let note = super::dice_prompt_note(&state.store, &state.dice, &chat.id)
        .expect("有 pending 骰子应注入提示词");
    assert!(note.contains("【本轮掷骰】"));

    state
        .store
        .set_setting("plugin_dice", Some("false"))
        .unwrap();
    assert!(super::dice_prompt_note(&state.store, &state.dice, &chat.id).is_none());
    state.store.set_setting("plugin_dice", None).unwrap();

    state.dice.consume(&chat.id);
    assert!(super::dice_prompt_note(&state.store, &state.dice, &chat.id).is_none());

    // 2. 卡级 StageSkills 覆盖全局同阶段 Skill（None 跟随全局 / Some([]) 显式清空 / Some(["收尾留钩"]) 覆盖）
    state
        .store
        .set_setting(
            "writing_skills_enabled",
            Some(r#"["文风·克制","动作描写"]"#),
        )
        .unwrap();
    let mut card_settings = parink_core::CardSettings::default();
    let inherited = crate::extras::skills_for_card_stage(&state.store, &card_settings, "write");
    assert!(inherited.iter().any(|s| s.name == "文风·克制"));
    assert!(!inherited.iter().any(|s| s.name == "收尾留钩"));

    card_settings.stage_skills.write = Some(vec!["收尾留钩".into()]);
    let overridden = crate::extras::skills_for_card_stage(&state.store, &card_settings, "write");
    assert_eq!(overridden.len(), 1);
    assert_eq!(overridden[0].name, "收尾留钩");

    card_settings.stage_skills.write = Some(Vec::new());
    let cleared = crate::extras::skills_for_card_stage(&state.store, &card_settings, "write");
    assert!(cleared.is_empty());
}

#[test]
fn summarize_prompt_worldbook_tracks_chars_and_activation_states() {
    let entry_on = parink_core::model::WorldEntry {
        id: Some(1),
        comment: "常驻".into(),
        keys: vec![],
        secondary_keys: vec![],
        content: "世界背景".into(),
        enabled: true,
        constant: true,
        selective: false,
        insertion_order: 100,
        position: "before_char".into(),
        raw: Value::Null,
    };
    let mut entry_wait = entry_on.clone();
    entry_wait.id = Some(2);
    entry_wait.comment = "未激活关键词".into();
    entry_wait.constant = false;
    entry_wait.keys = vec!["龙".into()];
    let mut entry_off = entry_on.clone();
    entry_off.id = Some(3);
    entry_off.comment = "关闭条目".into();
    entry_off.enabled = false;
    let card = CharacterCard {
        raw: Value::Null,
        spec: "chara_card_v2".into(),
        name: "测试".into(),
        description: String::new(),
        personality: String::new(),
        scenario: String::new(),
        first_mes: String::new(),
        mes_example: String::new(),
        system_prompt: String::new(),
        post_history_instructions: String::new(),
        creator_notes: String::new(),
        character_version: String::new(),
        creator: String::new(),
        tags: vec![],
        alternate_greetings: vec![],
        extensions: Value::Null,
        book: Some(parink_core::model::CharacterBook {
            name: "默认".into(),
            entries: vec![entry_on.clone(), entry_wait, entry_off],
            scan_depth: 2,
            token_budget: 0,
            recursive: false,
        }),
    };
    let history = vec![
        Message {
            id: 1,
            chat_id: "c1".into(),
            seq: 0,
            role: "assistant".into(),
            content: "你好 世界".into(),
            swipes: None,
            swipe_id: 0,
            variables: None,
            created_at: 0,
        },
        Message {
            id: 2,
            chat_id: "c1".into(),
            seq: 1,
            role: "user".into(),
            content: "早 安!".into(),
            swipes: None,
            swipe_id: 0,
            variables: None,
            created_at: 0,
        },
    ];
    let (u, a, entries) = super::summarize_prompt_worldbook(&card, &history, &[entry_on]);
    assert_eq!(u, 3);
    assert_eq!(a, 4);
    assert_eq!(entries.len(), 3);
    assert!(entries[0].activated && entries[0].enabled);
    assert!(!entries[1].activated && entries[1].enabled);
    assert!(!entries[2].activated && !entries[2].enabled);
}
#[test]
fn saved_turn_retry_reads_the_original_input_without_appending_it() {
    let directory = tempfile::tempdir().unwrap();
    let store = parink_core::Store::open(directory.path()).unwrap();
    let card = store
        .import_card(
            serde_json::json!({"spec":"chara_card_v2","data":{"name":"Retry","first_mes":"Hello"}}),
        )
        .unwrap();
    let chat = store.create_chat(&card.id, None).unwrap();
    let user = store.append_user(&chat.id, "Continue").unwrap();
    let history = store.all_messages(&chat.id).unwrap();
    for _ in 0..2 {
        assert_eq!(
            saved_turn_input(&history, Some(user.id), None).unwrap(),
            "Continue"
        );
    }
    assert!(saved_turn_input(&history, Some(user.id), Some(1)).is_err());
    assert_eq!(store.all_messages(&chat.id).unwrap().len(), history.len());
    store.commit_assistant(&chat.id, "Reply", None).unwrap();
    assert!(saved_turn_input(&store.all_messages(&chat.id).unwrap(), Some(user.id), None).is_err());
}

#[test]
fn acquire_generation_slot_blocks_duplicate_and_releases_on_drop() {
    let cancellations =
        std::sync::Arc::new(std::sync::Mutex::new(std::collections::HashMap::new()));
    let token1 = tokio_util::sync::CancellationToken::new();
    let guard = super::acquire_generation_slot(&cancellations, "chat-1", token1.clone()).unwrap();

    // 持锁期间同一对话不能启动第二次生成，且已写入的令牌可被取消。
    let dup = super::acquire_generation_slot(
        &cancellations,
        "chat-1",
        tokio_util::sync::CancellationToken::new(),
    );
    assert!(dup.is_err());
    assert!(cancellations.lock().unwrap().contains_key("chat-1"));
    cancellations
        .lock()
        .unwrap()
        .get("chat-1")
        .unwrap()
        .cancel();
    assert!(token1.is_cancelled());

    // 另一对话互不影响。
    let other = super::acquire_generation_slot(
        &cancellations,
        "chat-2",
        tokio_util::sync::CancellationToken::new(),
    );
    assert!(other.is_ok());

    drop(guard);
    assert!(!cancellations.lock().unwrap().contains_key("chat-1"));
    assert!(super::acquire_generation_slot(
        &cancellations,
        "chat-1",
        tokio_util::sync::CancellationToken::new(),
    )
    .is_ok());
}

#[test]
fn select_review_plan_prefers_backend_plan_and_falls_back() {
    assert_eq!(
        super::select_review_plan(Some("后端构思"), Some("前端构思")),
        Some("后端构思")
    );
    assert_eq!(
        super::select_review_plan(Some("   "), Some("前端构思")),
        Some("前端构思")
    );
    assert_eq!(
        super::select_review_plan(None, Some("前端构思")),
        Some("前端构思")
    );
    assert_eq!(super::select_review_plan(None, Some("")), None);
}

#[tokio::test]
async fn auto_review_propagates_real_usage_and_plan_context() {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let seen_body = std::sync::Arc::new(std::sync::Mutex::new(String::new()));
    let seen_clone = seen_body.clone();
    tokio::spawn(async move {
        if let Ok((mut socket, _)) = listener.accept().await {
            let mut buf = vec![0u8; 16384];
            let n = socket.read(&mut buf).await.unwrap_or(0);
            *seen_clone.lock().unwrap() = String::from_utf8_lossy(&buf[..n]).into_owned();
            let sse = concat!(
                "data: {\"choices\":[{\"delta\":{\"content\":\"{\\\"score\\\":9,\\\"issues\\\":[],\\\"fixes\\\":[]}\"}}]}\n\n",
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":123,\"completion_tokens\":45,\"prompt_tokens_details\":{\"cached_tokens\":12}}}\n\n",
                "data: [DONE]\n\n"
            );
            let resp = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{sse}",
                sse.len()
            );
            let _ = socket.write_all(resp.as_bytes()).await;
        }
    });

    let card = parink_core::card::parse_card(serde_json::json!({
        "spec": "chara_card_v2",
        "data": { "name": "角色" }
    }))
    .unwrap();
    let config = parink_core::model::ModelConfig {
        kind: "openai".into(),
        endpoint: format!("http://{addr}/v1"),
        model: "review-model-x".into(),
        temperature: 0.2,
        max_tokens: 1024,
        ..Default::default()
    };
    let run = super::auto_review(
        &card,
        "一段待审正文",
        &[],
        Some("本轮后端构思内容"),
        "规则",
        &[],
        &config,
    )
    .await
    .expect("auto_review should succeed");

    assert_eq!(run.usage.input, 123);
    assert_eq!(run.usage.output, 45);
    assert_eq!(run.usage.cached, 12);
    assert_eq!(run.outcome.verdict.as_ref().and_then(|v| v.score), Some(9));
    assert!(seen_body.lock().unwrap().contains("本轮后端构思内容"));
}
