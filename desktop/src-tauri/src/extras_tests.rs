#[cfg(test)]
mod round_d_tests {
    use super::*;
    use std::collections::BTreeMap;

    fn memory_with_summary(from: i64, to: i64, text: &str) -> ChatMemory {
        let mut memory = ChatMemory::default();
        memory.put_summary(from, to, text.to_owned());
        memory
    }

    // ---------- 检定 <check> ----------

    #[test]
    fn parses_check_tag_target_and_difficulty() {
        let text = "他猛地扑过去。<check 属性=力量 DC=60 难度=困难 模式=advantage> 门被撞开。";
        let tags = parse_check_tags(text);
        assert_eq!(tags.len(), 1);
        let tag = &tags[0];
        assert_eq!(tag.attribute, "力量");
        assert_eq!(tag.target, Some(60));
        assert_eq!(tag.difficulty, "困难");
        assert_eq!(tag.mode, "advantage");
        assert!(tag.error.is_none());
    }

    #[test]
    fn strip_check_tags_removes_open_close_and_unclosed() {
        let text = "开场。<check 属性=敏捷 DC=50> 中间。</check> 尾巴。还有一条没闭合 <check 属性=力量 DC=70";
        let stripped = strip_check_tags(text);
        assert!(!stripped.contains("<check"));
        assert!(!stripped.contains("</check>"));
        assert!(stripped.contains("开场"));
        assert!(stripped.contains("中间"));
        assert!(stripped.contains("尾巴"));
    }

    #[test]
    fn dirty_check_tag_missing_target_is_stripped_without_panic() {
        let text = "行动。<check 属性=敏捷> 结果。";
        let tags = parse_check_tags(text);
        assert_eq!(tags.len(), 1);
        assert!(tags[0].error.is_some());
        let stripped = strip_check_tags(text);
        assert!(!stripped.contains("<check"));
        assert!(stripped.contains("行动"));
        assert!(stripped.contains("结果"));
    }

    #[test]
    fn check_outcome_text_coc_tiers() {
        // 自然 1 大成功；30/60 困难成功；90/60 失败。
        let critical = parink_core::dice::check_outcome("力量", 1, 0, 60, "普通").unwrap();
        assert!(critical.text.contains("大成功"));
        let hard = parink_core::dice::check_outcome("敏捷", 30, 0, 60, "困难").unwrap();
        assert!(hard.text.contains("困难成功"));
        let failure = parink_core::dice::check_outcome("体质", 90, 0, 60, "普通").unwrap();
        assert!(failure.text.contains("失败"));
    }

    // ---------- 构思 <recall> ----------

    #[test]
    fn recall_parse_splits_respecting_parens() {
        let raw = "AM0003（档案室的线索）, 沈知遥；档案室、无";
        let picks = recall_parse(raw);
        assert_eq!(picks.len(), 3);
        assert_eq!(picks[0].key, "AM0003");
        assert_eq!(picks[0].why, "档案室的线索");
        assert_eq!(picks[1].key, "沈知遥");
        assert_eq!(picks[2].key, "档案室");
    }

    #[test]
    fn recall_strip_removes_tag_block() {
        let plan = "走向：调查档案室。\n<recall>AM0003, 沈知遥</recall>\n收尾：离开。";
        let stripped = recall_strip(plan);
        assert!(!stripped.contains("<recall>"));
        assert!(stripped.contains("调查档案室"));
        assert!(stripped.contains("离开"));
    }

    #[test]
    fn resolve_recall_matches_row_by_id() {
        let mut tables: TableData = BTreeMap::new();
        let mut row = BTreeMap::new();
        row.insert(parink_core::sheets::ROW_ID.to_owned(), "AM0003".to_owned());
        row.insert("名字".to_owned(), "沈知遥".to_owned());
        tables.insert("人物表".to_owned(), vec![row]);
        let memory = ChatMemory::default();

        let plan = "<recall>AM0003（理由）</recall>";
        let (summaries, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert!(summaries.is_empty());
        assert_eq!(lines.len(), 1);
        assert!(lines[0].contains("人物表"));
        assert!(unknown.is_empty());
    }

    #[test]
    fn resolve_recall_matches_title_alias_ignore_case() {
        let mut tables: TableData = BTreeMap::new();
        let mut row = BTreeMap::new();
        row.insert(parink_core::sheets::ROW_ID.to_owned(), "AM0003".to_owned());
        row.insert("别名".to_owned(), "Shen".to_owned());
        tables.insert("人物表".to_owned(), vec![row]);
        let memory = ChatMemory::default();

        let plan = "<recall>shen</recall>";
        let (_, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert_eq!(lines.len(), 1);
        assert!(unknown.is_empty());
    }

    #[test]
    fn resolve_recall_fuzzy_unique_hit_vs_ambiguous_rejected() {
        let mut tables: TableData = BTreeMap::new();
        let mut one = BTreeMap::new();
        one.insert(parink_core::sheets::ROW_ID.to_owned(), "R1".to_owned());
        one.insert("名字".to_owned(), "散落的招新传单".to_owned());
        let mut two = BTreeMap::new();
        two.insert(parink_core::sheets::ROW_ID.to_owned(), "R2".to_owned());
        two.insert("名字".to_owned(), "旧招新海报".to_owned());
        let mut three = BTreeMap::new();
        three.insert(parink_core::sheets::ROW_ID.to_owned(), "R3".to_owned());
        three.insert("名字".to_owned(), "另一张招新简章".to_owned());
        tables.insert("物品表".to_owned(), vec![one, two, three]);
        let memory = ChatMemory::default();

        // 唯一沾边：传单 只命中 R1。
        let (_, unique, _) = resolve_recall("<recall>传单</recall>", &tables, &memory);
        assert_eq!(unique.len(), 1);
        assert!(unique[0].contains("散落的招新传单"));
        // 多行都沾边：招新 命中 R1/R2/R3，判不出。
        let (_, _, ambiguous) = resolve_recall("<recall>招新</recall>", &tables, &memory);
        assert_eq!(ambiguous, vec!["招新".to_owned()]);
    }

    #[test]
    fn resolve_recall_matches_summary_by_code() {
        let memory = memory_with_summary(12, 30, "档案室里发现了一封没署名的信。");
        let tables: TableData = BTreeMap::new();
        let plan = "<recall>S0012（前情）</recall>";
        let (summaries, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert_eq!(summaries.len(), 1);
        assert!(summaries[0].contains("第 12–30 楼纪要"));
        assert!(summaries[0].contains("没署名的信"));
        assert!(lines.is_empty());
        assert!(unknown.is_empty());
    }

    #[test]
    fn resolve_recall_unknown_not_fabricated() {
        let mut tables: TableData = BTreeMap::new();
        let mut row = BTreeMap::new();
        row.insert(parink_core::sheets::ROW_ID.to_owned(), "AM0003".to_owned());
        row.insert("名字".to_owned(), "沈知遥".to_owned());
        tables.insert("人物表".to_owned(), vec![row]);
        let memory = ChatMemory::default();

        let plan = "<recall>不存在的人, AM0003</recall>";
        let (summaries, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert!(summaries.is_empty());
        assert_eq!(lines.len(), 1);
        assert_eq!(unknown, vec!["不存在的人".to_owned()]);
    }

    // ---------- 填表 recap 提示词段（对齐 Kotlin Stages.kt:126/:137） ----------

    use parink_core::sheets::empty_sheet;

    fn fill_message(id: i64, role: &str, content: &str, seq: i32) -> Message {
        Message {
            id,
            chat_id: "c1".into(),
            seq,
            role: role.into(),
            content: content.into(),
            created_at: 0,
            variables: None,
            swipes: None,
            swipe_id: 0,
        }
    }

    #[test]
    fn recap_prompt_adds_note_and_span_for_periodic_sheet() {
        let mut recap = empty_sheet("chronicle", "纪要表");
        recap.periodic = true;
        let free = empty_sheet("actors", "角色表");
        let sheets = vec![recap.clone(), free.clone()];
        let settings = CardSettings::default();
        let recap_list = recap_sheets(&sheets, &settings, settings.summary_every(), 1);
        assert_eq!(recap_list.len(), 1);
        assert_eq!(recap_list[0].name, "纪要表");

        let messages = vec![
            fill_message(1, "user", "玩家推门进来。", 0),
            fill_message(2, "assistant", "角色回应了一句。", 1),
        ];
        let span = recap_span(&messages, 1, settings.window()).expect("应有剧情跨度");
        let prompt = fill_prompt(
            "",
            &sheets,
            &TableData::new(),
            None,
            "角色回应了一句。",
            &recap_list,
            Some(&span),
            None,
            true,
        );
        assert!(prompt.contains("【定期更新的表】纪要表"));
        assert!(prompt.contains("这一轮攒够了层数"));
        assert!(prompt.contains("【这一段剧情（定期更新的表依据它写）】"));
        assert!(prompt.contains("玩家推门进来"));
    }

    #[test]
    fn non_periodic_prompt_has_no_recap_note_or_span() {
        let free = empty_sheet("actors", "角色表");
        let settings = CardSettings::default();
        let binding = [free.clone()];
        let recap_list = recap_sheets(&binding, &settings, settings.summary_every(), 1);
        assert!(recap_list.is_empty());
        let messages = vec![fill_message(2, "assistant", "正文。", 1)];
        let span = recap_span(&messages, 0, settings.window());
        let prompt = fill_prompt(
            "",
            &[free],
            &TableData::new(),
            None,
            "正文。",
            &recap_list,
            span.as_deref(),
            None,
            true,
        );
        assert!(!prompt.contains("【定期更新的表】"));
        assert!(!prompt.contains("【这一段剧情"));
    }

    /// 十楼实测：常规填表只列「当前表格」，模型就当空表没事可做，主角信息从第 1 层空到第 10 层。
    /// 常规路径必须明确要求空表建档，已有数据的表不再点名。
    #[test]
    fn fill_prompt_demands_first_row_for_empty_tables() {
        let hero = empty_sheet("protagonist_info", "主角信息");
        let npc = empty_sheet("important_npc", "重要角色表");
        let chronicle = empty_sheet("chronicle", "纪要表");
        let sheets = vec![hero, npc, chronicle];
        let mut data = TableData::new();
        data.insert(
            "chronicle".into(),
            vec![std::collections::BTreeMap::from([(
                "summary".to_string(),
                "旧纪要".to_string(),
            )])],
        );
        let prompt = fill_prompt(
            "",
            &sheets,
            &data,
            None,
            "正文。",
            &[],
            None,
            None,
            true,
        );
        assert!(prompt.contains("【空表建档】"), "缺少空表建档要求：{prompt}");
        assert!(prompt.contains("主角信息"));
        assert!(prompt.contains("重要角色表"));
        let block = prompt
            .split("【空表建档】")
            .nth(1)
            .and_then(|rest| rest.split("\n\n").next())
            .unwrap_or_default();
        assert!(
            !block.contains("纪要表"),
            "已有数据的表不该被点名：{block}"
        );
    }

    #[test]
    fn recap_sheets_honors_card_frequency_overrides() {
        let mut recap = empty_sheet("chronicle", "纪要表");
        recap.periodic = true;
        recap.frequency = 5;
        let actors = empty_sheet("actors", "角色表");
        let sheets = [recap, actors];

        let mut settings = CardSettings::default();
        // 卡级覆写把纪要表改成每层(1)，把角色表改成每 3 层(3)。
        settings.frequencies.insert("纪要表".into(), 1);
        settings.frequencies.insert("角色表".into(), 3);
        let list = recap_sheets(&sheets, &settings, settings.summary_every(), 1);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].name, "角色表");
    }
}

#[cfg(test)]
mod refill_tests {
    use super::*;
    use parink_core::sheets::{apply_sql, empty_sheet, Row, TableData};
    use parink_core::Store;
    use std::collections::BTreeMap;

    fn row(value: &str) -> Vec<Row> {
        let mut row = BTreeMap::new();
        row.insert("row_id".into(), "1".into());
        row.insert("内容".into(), value.into());
        vec![row]
    }

    fn table_data(actors: &str, items: &str) -> TableData {
        let mut data = TableData::new();
        data.insert("actors".into(), row(actors));
        data.insert("items".into(), row(items));
        data
    }

    fn setup() -> (tempfile::TempDir, Store, String, i64, i64, Sheet, Sheet) {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {"name": "测试", "first_mes": "你好，{{user}}"}
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "第一轮").unwrap();
        let first = store.commit_assistant(&chat.id, "第一楼", None).unwrap();
        store.append_user(&chat.id, "第二轮").unwrap();
        let second = store.commit_assistant(&chat.id, "第二楼", None).unwrap();
        let mut memory = ChatMemory::default();
        memory.put_tables_with_filled(
            first.id,
            table_data("旧角色", "旧物品"),
            vec!["角色表".into(), "物品表".into()],
        );
        memory.put_tables_with_filled(
            second.id,
            table_data("填错角色", "新物品"),
            vec!["角色表".into(), "物品表".into()],
        );
        features::save_memory(&store, &chat.id, &memory).unwrap();
        (
            directory,
            store,
            chat.id,
            first.id,
            second.id,
            empty_sheet("actors", "角色表"),
            empty_sheet("items", "物品表"),
        )
    }

    /// 回归：删楼/回退后表格快照必须随存活楼层一起回退。
    ///
    /// 社区同类插件（龙血玄黄数据库）踩过的坑：把"已归纳行"记在**全局 chatMetadata** 里，
    /// 删掉触发总结的楼层后总结消失、但隐藏名单残留，导致前序剧情断代、表格被当成 0 行空表
    /// 从 AM0001 重编而撞唯一键。我们把表格状态按 `floor -> snapshot` 存（`ChatMemory.tables`），
    /// 删楼时由 `ChatMemory::alive` 裁掉已删楼层的快照，因此不会残留。
    #[test]
    fn delete_after_prunes_table_snapshots_and_reverts_to_surviving_floor() {
        let (_directory, store, chat_id, first, second, _actors, _items) = setup();
        let before = features::load_memory(&store, &chat_id).unwrap();
        assert_eq!(
            before
                .latest_tables()
                .get("actors")
                .and_then(|rows| rows.first())
                .and_then(|row| row.get("内容"))
                .map(String::as_str),
            Some("填错角色"),
            "删除前最新状态应来自第二楼"
        );

        // setup 的楼层：seq0 开场白、seq1 用户、seq2 第一楼、seq3 用户、seq4 第二楼
        delete_after_inner(&store, &chat_id, 2).expect("删楼应成功");

        let after = features::load_memory(&store, &chat_id).unwrap();
        assert!(
            after.tables.iter().all(|snapshot| snapshot.at != second),
            "已删楼层的表格快照必须被裁掉，不能残留"
        );
        assert_eq!(
            after
                .latest_tables()
                .get("actors")
                .and_then(|rows| rows.first())
                .and_then(|row| row.get("内容"))
                .map(String::as_str),
            Some("旧角色"),
            "删楼后表格状态必须回退到存活楼层（第一楼）"
        );
        assert!(
            after.tables.iter().any(|snapshot| snapshot.at == first),
            "存活楼层的快照必须保留"
        );
    }

    #[test]
    fn refill_writes_only_selected_sheet_and_survives_reopen() {
        let (directory, store, chat_id, _first, second, actors, items) = setup();
        let memory = features::load_memory(&store, &chat_id).unwrap();
        let base = parink_core::memory::sheet_refill_base(&memory, second);
        let sql = "UPDATE actors SET 内容 = '重填角色' WHERE row_id = 1;";
        let applied = apply_sql(std::slice::from_ref(&actors), &base, sql);
        assert!(applied.failures.is_empty(), "{:?}", applied.failures);
        assert_eq!(applied.changed, 1);

        let result =
            commit_sheet_refill(&store, &chat_id, second, &actors, &applied, sql.into()).unwrap();
        assert_eq!(result.before[0]["内容"], "填错角色");
        assert_eq!(result.after[0]["内容"], "重填角色");
        assert_eq!(
            result.data["items"],
            table_data("重填角色", "新物品")["items"]
        );

        drop(store);
        let reopened = Store::open(directory.path()).unwrap();
        let persisted = features::load_memory(&reopened, &chat_id).unwrap();
        let latest = persisted.latest_tables();
        assert_eq!(latest["actors"][0]["内容"], "重填角色");
        assert_eq!(latest["items"][0]["内容"], "新物品", "其他表不能被覆盖");
        let snapshot = persisted.tables.last().unwrap();
        assert_eq!(snapshot.at, second);
        assert_eq!(snapshot.filled, vec!["角色表", "物品表"]);
        let _ = items;
    }

    #[test]
    fn failed_refill_keeps_last_success_then_retry_writes() {
        let (directory, store, chat_id, _first, second, actors, _items) = setup();
        let memory = features::load_memory(&store, &chat_id).unwrap();
        let base = parink_core::memory::sheet_refill_base(&memory, second);
        let bad_sql = "UPDATE actors SET 内容 = '坏结果' WHERE row_id = 999;";
        let bad = apply_sql(std::slice::from_ref(&actors), &base, bad_sql);
        assert!(!bad.failures.is_empty());
        let failed =
            commit_sheet_refill(&store, &chat_id, second, &actors, &bad, bad_sql.into()).unwrap();
        assert!(!failed.failures.is_empty());
        assert_eq!(failed.before[0]["内容"], "填错角色");
        assert_eq!(failed.after[0]["内容"], "填错角色");

        // 重开数据库确认失败没有写盘，仍是上一次成功结果。
        drop(store);
        let reopened = Store::open(directory.path()).unwrap();
        let persisted = features::load_memory(&reopened, &chat_id).unwrap();
        assert_eq!(persisted.latest_tables()["actors"][0]["内容"], "填错角色");
        assert_eq!(persisted.latest_tables()["items"][0]["内容"], "新物品");

        // 同一张表重试成功。
        let base = parink_core::memory::sheet_refill_base(&persisted, second);
        let good_sql = "UPDATE actors SET 内容 = '重试成功' WHERE row_id = 1;";
        let good = apply_sql(std::slice::from_ref(&actors), &base, good_sql);
        assert!(good.failures.is_empty(), "{:?}", good.failures);
        let success =
            commit_sheet_refill(&reopened, &chat_id, second, &actors, &good, good_sql.into())
                .unwrap();
        assert!(success.failures.is_empty());
        assert_eq!(success.after[0]["内容"], "重试成功");

        drop(reopened);
        let again = Store::open(directory.path()).unwrap();
        let persisted = features::load_memory(&again, &chat_id).unwrap();
        assert_eq!(persisted.latest_tables()["actors"][0]["内容"], "重试成功");
        assert_eq!(persisted.latest_tables()["items"][0]["内容"], "新物品");
    }
}

#[cfg(test)]
mod ejs_aux_tests {
    use super::*;

    #[test]
    fn card_context_renders_card_template_before_auxiliary_input() {
        // 辅助阶段路径：人物卡字段与世界书条目在进构思/评审上下文前先跑模板渲染。
        let card = parink_core::card::parse_card(json!({
            "name": "艾琳",
            "description": "<%= charName %> 是一名游侠",
            "character_book": {
                "entries": [{"keys": [], "constant": true, "content": "据点：<%= charName %> 的小屋"}]
            }
        }))
        .unwrap();
        let context = card_context(&card);
        assert!(context.contains("艾琳 是一名游侠"));
        assert!(context.contains("据点：艾琳 的小屋"));
        assert!(!context.contains("<%"));
    }
}

/// 构思 / 正文工具预算的端到端回归：用本地假 HTTP 模型（OpenAI SSE）驱动真实的
/// [`crate::agent::run`] 工具循环，验证本地 20 次上限、超额回灌 LOCAL_SPENT、
/// 构思与正文独立计数，以及联网调用不占本地额度。
#[cfg(test)]
mod budget_loop_tests {
    use super::*;
    use crate::agent::{self, AgentTool, ToolDispatcher, ToolKind};
    use crate::webtools::WebSearchRuntime;
    use parink_core::model::{ModelConfig, ToolSpec};
    use parink_core::toolbudget::{ToolBudget, ToolFlags, LOCAL_CALLS, LOCAL_SPENT};
    use serde_json::{json, Value};
    use std::future::Future;
    use std::pin::Pin;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::{Arc, Mutex};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    type Handler = Arc<dyn Fn(&str, &Value) -> String + Send + Sync>;
    type RecordedRequests = Arc<Mutex<Vec<(String, Value)>>>;

    /// 起一个本地假 HTTP 服务：`/v1/chat/completions` 回模型 SSE，其余路径回检索 JSON。
    /// 返回基础地址和已收到的请求（路径 + body），用来断言模型每轮看到的工具。
    fn spawn_server(handler: Handler) -> (String, RecordedRequests) {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let address = listener.local_addr().unwrap();
        let requests = Arc::new(Mutex::new(Vec::new()));
        let recorded = requests.clone();
        tokio::spawn(async move {
            let listener = tokio::net::TcpListener::from_std(listener).unwrap();
            loop {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let (path, body) = read_request(&mut socket).await;
                recorded.lock().unwrap().push((path.clone(), body.clone()));
                let response = handler(&path, &body);
                let content_type = if path.starts_with("/v1") {
                    "text/event-stream"
                } else {
                    "application/json"
                };
                let http = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{response}",
                    response.len()
                );
                let _ = socket.write_all(http.as_bytes()).await;
            }
        });
        (format!("http://{address}"), requests)
    }

    async fn read_request(socket: &mut tokio::net::TcpStream) -> (String, Value) {
        let mut buffer: Vec<u8> = Vec::new();
        let mut chunk = [0u8; 8192];
        loop {
            if let Some(end) = buffer.windows(4).position(|window| window == b"\r\n\r\n") {
                let head = String::from_utf8_lossy(&buffer[..end]).into_owned();
                let length = head
                    .lines()
                    .find_map(|line| {
                        let (key, value) = line.split_once(':')?;
                        key.eq_ignore_ascii_case("content-length")
                            .then(|| value.trim().parse::<usize>().ok())
                            .flatten()
                    })
                    .unwrap_or(0);
                while buffer.len() < end + 4 + length {
                    let read = socket.read(&mut chunk).await.unwrap_or(0);
                    if read == 0 {
                        break;
                    }
                    buffer.extend_from_slice(&chunk[..read]);
                }
                let body_start = end + 4;
                let body_end = (body_start + length).min(buffer.len());
                let path = head
                    .lines()
                    .next()
                    .and_then(|line| line.split_whitespace().nth(1))
                    .unwrap_or("/")
                    .to_owned();
                let body = if body_end > body_start {
                    serde_json::from_slice(&buffer[body_start..body_end]).unwrap_or(Value::Null)
                } else {
                    Value::Null
                };
                return (path, body);
            }
            let read = socket.read(&mut chunk).await.unwrap_or(0);
            if read == 0 {
                break;
            }
            buffer.extend_from_slice(&chunk[..read]);
        }
        (String::new(), Value::Null)
    }

    fn sse(events: &[Value]) -> String {
        let mut out = String::new();
        for event in events {
            out.push_str("data: ");
            out.push_str(&event.to_string());
            out.push_str("\n\n");
        }
        out.push_str("data: [DONE]\n\n");
        out
    }

    fn text_reply(text: &str) -> String {
        sse(&[json!({"choices":[{"delta":{"content":text}}]})])
    }

    fn calls_reply(calls: &[(&str, Value)]) -> String {
        let tool_calls: Vec<Value> = calls
            .iter()
            .enumerate()
            .map(|(index, (name, arguments))| {
                json!({
                    "index": index,
                    "id": format!("call_{index}"),
                    "function": {"name": name, "arguments": arguments.to_string()},
                })
            })
            .collect();
        sse(&[json!({"choices":[{"delta":{"tool_calls":tool_calls}}]})])
    }

    fn config(base: &str) -> ModelConfig {
        ModelConfig {
            kind: "openai".into(),
            endpoint: format!("{base}/v1"),
            model: "fake".into(),
            api_key: String::new(),
            temperature: 0.4,
            max_tokens: 200,
            ..Default::default()
        }
    }

    fn tool(name: &str, kind: ToolKind, flags: ToolFlags) -> AgentTool {
        AgentTool {
            spec: ToolSpec {
                name: name.into(),
                description: name.into(),
                parameters: json!({"type": "object", "properties": {}}),
            },
            kind,
            flags,
        }
    }

    struct FakeDispatcher {
        local_hits: Arc<AtomicUsize>,
        web_endpoint: String,
    }

    impl FakeDispatcher {
        fn new(web_endpoint: impl Into<String>) -> (Self, Arc<AtomicUsize>) {
            let hits = Arc::new(AtomicUsize::new(0));
            (
                Self {
                    local_hits: hits.clone(),
                    web_endpoint: web_endpoint.into(),
                },
                hits,
            )
        }
    }

    impl ToolDispatcher for FakeDispatcher {
        fn plugin_tool<'a>(
            &'a self,
            _plugin_id: &str,
            _tool_name: &str,
            _args: &Value,
            _chat_id: &str,
        ) -> Pin<Box<dyn Future<Output = String> + Send + 'a>> {
            Box::pin(async { "插件结果".to_owned() })
        }

        fn roll_dice(&self, _expression: &str) -> String {
            "1d20=12".to_owned()
        }

        fn list_book(&self, _args: &Value) -> String {
            "目录".to_owned()
        }

        fn read_entries(&self, _args: &Value) -> String {
            "条目".to_owned()
        }

        fn search_book(&self, _args: &Value) -> String {
            "命中".to_owned()
        }

        fn read_variables(&self, _args: &Value) -> String {
            self.local_hits.fetch_add(1, Ordering::SeqCst);
            "变量".to_owned()
        }

        fn recall_history(&self, _args: &Value) -> String {
            self.local_hits.fetch_add(1, Ordering::SeqCst);
            "历史".to_owned()
        }

        fn web_search_runtime(&self) -> WebSearchRuntime {
            WebSearchRuntime {
                endpoint: self.web_endpoint.clone(),
                ..Default::default()
            }
        }
    }

    fn tool_names(body: &Value) -> Vec<String> {
        body.get("tools")
            .and_then(Value::as_array)
            .map(|tools| {
                tools
                    .iter()
                    .filter_map(|tool| tool.pointer("/function/name").and_then(Value::as_str))
                    .map(str::to_owned)
                    .collect()
            })
            .unwrap_or_default()
    }

    fn tool_results(body: &Value) -> Vec<String> {
        body.get("messages")
            .and_then(Value::as_array)
            .map(|messages| {
                messages
                    .iter()
                    .filter(|message| message.get("role").and_then(Value::as_str) == Some("tool"))
                    .filter_map(|message| message.get("content").and_then(Value::as_str))
                    .map(str::to_owned)
                    .collect()
            })
            .unwrap_or_default()
    }

    /// 正文路径：ToolBudget::write() 下第 21 次本地调用回灌 LOCAL_SPENT，额度用尽后工具从 offer 剔除。
    #[tokio::test]
    async fn write_path_caps_local_calls_at_twenty() {
        let round = Arc::new(AtomicUsize::new(0));
        let counter = round.clone();
        let (base, requests) = spawn_server(Arc::new(move |path, _body| {
            if !path.starts_with("/v1") {
                return String::new();
            }
            if counter.fetch_add(1, Ordering::SeqCst) == 0 {
                let pairs: Vec<(&str, Value)> = (0..=LOCAL_CALLS as usize)
                    .map(|index| ("read_variables", json!({"path": format!("v{index}")})))
                    .collect();
                calls_reply(&pairs)
            } else {
                text_reply("构思完成")
            }
        }));
        let (dispatcher, _hits) = FakeDispatcher::new("");
        let tools = vec![
            tool(
                "read_variables",
                ToolKind::ReadVariables,
                ToolFlags::local(),
            ),
            tool("roll_dice", ToolKind::RollDice, ToolFlags::other()),
        ];
        let outcome = agent::run(
            &config(&base),
            &[PromptMessage::user("写正文")],
            &tools,
            ToolBudget::write(),
            CancellationToken::new(),
            &dispatcher,
            "chat-write",
            |_| {},
        )
        .await
        .unwrap();

        let requests = requests.lock().unwrap();
        let model_requests: Vec<&Value> = requests
            .iter()
            .filter(|(path, _)| path.starts_with("/v1"))
            .map(|(_, body)| body)
            .collect();
        assert_eq!(model_requests.len(), 2);
        assert!(tool_names(model_requests[0]).contains(&"read_variables".to_owned()));
        assert!(!tool_names(model_requests[1]).contains(&"read_variables".to_owned()));
        assert_eq!(outcome.tool_calls, LOCAL_CALLS + 1);
        let results = tool_results(model_requests[1]);
        assert_eq!(results.len(), (LOCAL_CALLS + 1) as usize);
        assert!(results[..LOCAL_CALLS as usize]
            .iter()
            .all(|text| text == "变量"));
        assert_eq!(results[LOCAL_CALLS as usize], LOCAL_SPENT);
    }

    /// 构思路径：run_plan_agent 用独立的 ToolBudget::plan()，同样 20 次上限与明确文案；
    /// 构思用尽后正文的新预算仍能调用本地工具。
    #[tokio::test]
    async fn plan_path_caps_local_calls_at_twenty_and_write_stays_independent() {
        let round = Arc::new(AtomicUsize::new(0));
        let counter = round.clone();
        let (base, requests) = spawn_server(Arc::new(move |path, _body| {
            if !path.starts_with("/v1") {
                return String::new();
            }
            if counter.fetch_add(1, Ordering::SeqCst) == 0 {
                let pairs: Vec<(&str, Value)> = (0..=LOCAL_CALLS as usize)
                    .map(|index| ("read_variables", json!({"path": format!("v{index}")})))
                    .collect();
                calls_reply(&pairs)
            } else {
                text_reply("构思完成")
            }
        }));
        let (dispatcher, hits) = FakeDispatcher::new("");
        let tools = vec![
            tool(
                "read_variables",
                ToolKind::ReadVariables,
                ToolFlags::local(),
            ),
            tool("roll_dice", ToolKind::RollDice, ToolFlags::other()),
        ];
        let outcome = run_plan_agent(
            &config(&base),
            &[PromptMessage::user("构思下一段")],
            &tools,
            &dispatcher,
            "chat-plan",
        )
        .await
        .unwrap();

        let requests = requests.lock().unwrap();
        let model_requests: Vec<&Value> = requests
            .iter()
            .filter(|(path, _)| path.starts_with("/v1"))
            .map(|(_, body)| body)
            .collect();
        assert_eq!(model_requests.len(), 2);
        assert!(tool_names(model_requests[0]).contains(&"read_variables".to_owned()));
        assert!(!tool_names(model_requests[1]).contains(&"read_variables".to_owned()));
        assert_eq!(outcome.tool_calls, LOCAL_CALLS + 1);
        let results = tool_results(model_requests[1]);
        assert_eq!(results[LOCAL_CALLS as usize], LOCAL_SPENT);
        assert_eq!(hits.load(Ordering::SeqCst), LOCAL_CALLS as usize);

        // 构思预算用尽不影响正文预算：新实例 locals 从 0 起算。
        let write = ToolBudget::write();
        assert!(write.open(ToolFlags::local()));
        assert_eq!(write.locals, 0);
        assert!(ToolBudget::plan().local_calls == Some(LOCAL_CALLS));
    }

    /// 联网路径：web_search 计入 other，不占本地额度；连打 25 次后本地工具仍开放且可执行。
    #[tokio::test]
    async fn web_path_does_not_consume_local_quota() {
        let round = Arc::new(AtomicUsize::new(0));
        let counter = round.clone();
        let search_hits = Arc::new(AtomicUsize::new(0));
        let hits = search_hits.clone();
        let (base, requests) = spawn_server(Arc::new(move |path, _body| {
            if !path.starts_with("/v1") {
                hits.fetch_add(1, Ordering::SeqCst);
                return json!({"results": [{"title": "资料", "url": "https://example.com/a", "snippet": "摘要"}]})
                    .to_string();
            }
            match counter.fetch_add(1, Ordering::SeqCst) {
                0 => {
                    let pairs: Vec<(&str, Value)> = (0..25)
                        .map(|index| ("web_search", json!({"query": format!("问题{index}")})))
                        .collect();
                    calls_reply(&pairs)
                }
                1 => calls_reply(&[("read_variables", json!({"path": ""}))]),
                _ => text_reply("构思完成"),
            }
        }));
        let (dispatcher, local_hits) = FakeDispatcher::new(format!("{base}/search"));
        let tools = vec![
            tool("web_search", ToolKind::WebSearch, ToolFlags::other()),
            tool(
                "read_variables",
                ToolKind::ReadVariables,
                ToolFlags::local(),
            ),
        ];
        let outcome = run_plan_agent(
            &config(&base),
            &[PromptMessage::user("构思下一段")],
            &tools,
            &dispatcher,
            "chat-web",
        )
        .await
        .unwrap();

        assert_eq!(search_hits.load(Ordering::SeqCst), 25);
        assert_eq!(local_hits.load(Ordering::SeqCst), 1);
        assert_eq!(outcome.tool_calls, 26);
        let requests = requests.lock().unwrap();
        let model_requests: Vec<&Value> = requests
            .iter()
            .filter(|(path, _)| path.starts_with("/v1"))
            .map(|(_, body)| body)
            .collect();
        assert_eq!(model_requests.len(), 3);
        // 25 次联网后，本地工具仍在本轮 offer 里（未被联网消耗）。
        assert!(tool_names(model_requests[1]).contains(&"read_variables".to_owned()));
        assert!(tool_names(model_requests[2]).contains(&"read_variables".to_owned()));
    }

    #[tokio::test]
    async fn edit_message_and_recompute_rejects_non_last_floor() {
        let dir = tempfile::tempdir().unwrap();
        let store = parink_core::Store::open(dir.path()).unwrap();
        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {"name": "艾琳", "first_mes": "开场"}
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "一").unwrap();
        let a1 = store.commit_assistant(&chat.id, "初版一", None).unwrap();
        store.append_user(&chat.id, "二").unwrap();
        let _a2 = store.commit_assistant(&chat.id, "初版二", None).unwrap();

        let err = super::edit_message_and_recompute_with_configs(
            &store, &chat.id, a1.id, "改一", None, None,
        )
        .await
        .unwrap_err();
        assert!(err.contains("最后一楼"));
        let msgs = store.all_messages(&chat.id).unwrap();
        assert_eq!(msgs[2].content, "初版一");
    }

    #[tokio::test]
    async fn edit_message_and_recompute_inline_resets_previous_state_without_compounding() {
        let dir = tempfile::tempdir().unwrap();
        let store = parink_core::Store::open(dir.path()).unwrap();
        let sheet = parink_core::sheets::empty_sheet("actors", "角色表");
        store
            .doc_put(
                crate::features::SHEET_KIND,
                "测试表",
                "测试表",
                &serde_json::to_string(&vec![sheet]).unwrap(),
            )
            .unwrap();
        store.set_setting("active_sheet", Some("测试表")).unwrap();

        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {
                    "name": "艾琳",
                    "first_mes": "开场<initvar>{\"hp\": 100}</initvar>"
                }
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "回合一").unwrap();
        let a1 = store
            .commit_assistant_with_variables(
                &chat.id,
                "一楼正文",
                Some(r#"{"stat_data":{"hp":100}}"#),
                None,
            )
            .unwrap();

        let mut base_row = std::collections::BTreeMap::new();
        base_row.insert("row_id".into(), "1".into());
        base_row.insert("内容".into(), "正常".into());
        let mut base_tables = TableData::new();
        base_tables.insert("actors".into(), vec![base_row]);

        store.append_user(&chat.id, "回合二").unwrap();
        // 先写入一条带旧累加错误状态的第2轮（hp=110，表被改成「旧错表」）
        let a2 = store
            .commit_assistant_with_variables(
                &chat.id,
                "二楼旧版",
                Some(r#"{"stat_data":{"hp":110}}"#),
                None,
            )
            .unwrap();

        let mut stale_row = std::collections::BTreeMap::new();
        stale_row.insert("row_id".into(), "1".into());
        stale_row.insert("内容".into(), "旧错状态".into());
        let mut stale_tables = TableData::new();
        stale_tables.insert("actors".into(), vec![stale_row]);

        let mut mem = crate::features::load_memory(&store, &chat.id).unwrap();
        mem.put_tables_with_filled(a1.id, base_tables, vec!["角色表".into()]);
        mem.put_tables_with_filled(a2.id, stale_tables, vec!["角色表".into()]);
        crate::features::save_memory(&store, &chat.id, &mem).unwrap();

        let edited = concat!(
            "二楼修订版。\n",
            "<UpdateVariable><JSONPatch>[{\"op\":\"delta\",\"path\":\"/hp\",\"value\":-15}]</JSONPatch></UpdateVariable>\n",
            "<tableEdit>UPDATE actors SET 内容='受伤' WHERE row_id=1;</tableEdit>"
        );
        let updated = super::edit_message_and_recompute_with_configs(
            &store, &chat.id, a2.id, edited, None, None,
        )
        .await
        .unwrap();

        assert_eq!(updated.content, "二楼修订版。");
        let vars: Value = serde_json::from_str(updated.variables.as_deref().unwrap()).unwrap();
        // 必须从上一楼 base_stat (100) 起算 100 + (-15) = 85，而非拿本楼旧的 110 起算！
        assert_eq!(vars["stat_data"]["hp"], 85);

        let after_mem = crate::features::load_memory(&store, &chat.id).unwrap();
        assert_eq!(after_mem.latest_tables()["actors"][0]["内容"], "受伤");
        assert_eq!(after_mem.tables.last().unwrap().at, a2.id);
    }

    #[tokio::test]
    async fn edit_message_and_recompute_uses_llm_when_no_inline_blocks() {
        let dir = tempfile::tempdir().unwrap();
        let store = parink_core::Store::open(dir.path()).unwrap();
        let sheet = parink_core::sheets::empty_sheet("actors", "角色表");
        store
            .doc_put(
                crate::features::SHEET_KIND,
                "心情表",
                "心情表",
                &serde_json::to_string(&vec![sheet]).unwrap(),
            )
            .unwrap();
        store.set_setting("active_sheet", Some("心情表")).unwrap();

        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {
                    "name": "艾琳",
                    "first_mes": "开场<initvar>{\"hp\": 50}</initvar>",
                    "character_book": {
                        "entries": [{
                            "id": 1,
                            "comment": "[mvu_update] 更新规则",
                            "content": "受伤扣血",
                            "enabled": true
                        }]
                    }
                }
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "一").unwrap();
        let a1 = store
            .commit_assistant_with_variables(
                &chat.id,
                "一楼",
                Some(r#"{"stat_data":{"hp":50}}"#),
                None,
            )
            .unwrap();
        let mut row1 = std::collections::BTreeMap::new();
        row1.insert("row_id".into(), "1".into());
        row1.insert("内容".into(), "平静".into());
        let mut t1 = TableData::new();
        t1.insert("actors".into(), vec![row1]);
        let mut mem = crate::features::load_memory(&store, &chat.id).unwrap();
        mem.put_tables_with_filled(a1.id, t1, vec!["角色表".into()]);
        crate::features::save_memory(&store, &chat.id, &mem).unwrap();

        store.append_user(&chat.id, "二").unwrap();
        let a2 = store
            .commit_assistant_with_variables(
                &chat.id,
                "旧二楼",
                Some(r#"{"stat_data":{"hp":20}}"#),
                None,
            )
            .unwrap();
        let mut stale = std::collections::BTreeMap::new();
        stale.insert("row_id".into(), "1".into());
        stale.insert("内容".into(), "旧错心情".into());
        let mut t2 = TableData::new();
        t2.insert("actors".into(), vec![stale]);
        mem.put_tables_with_filled(a2.id, t2, vec!["角色表".into()]);
        crate::features::save_memory(&store, &chat.id, &mem).unwrap();

        let (base, requests) = spawn_server(Arc::new(move |_path, body| {
            let text = body.to_string();
            if text.contains("JSONPatch") || text.contains("人物卡变量更新规则") {
                text_reply(r#"[{"op":"delta","path":"/hp","value":-5}]"#)
            } else {
                text_reply("UPDATE actors SET 内容='欣喜' WHERE row_id=1;")
            }
        }));
        let cfg = config(&base);
        let updated = super::edit_message_and_recompute_with_configs(
            &store,
            &chat.id,
            a2.id,
            "新二楼：艾琳露出了微笑。",
            Some(&cfg),
            Some(&cfg),
        )
        .await
        .unwrap();

        assert_eq!(updated.content, "新二楼：艾琳露出了微笑。");
        let vars: Value = serde_json::from_str(updated.variables.as_deref().unwrap()).unwrap();
        assert_eq!(vars["stat_data"]["hp"], 45);
        let after_mem = crate::features::load_memory(&store, &chat.id).unwrap();
        assert_eq!(after_mem.latest_tables()["actors"][0]["内容"], "欣喜");
        // 检查送去填表的基线确实是上一楼「平静」，而不是旧错「旧错心情」。
        let reqs = requests.lock().unwrap();
        assert_eq!(reqs.len(), 2);
        assert!(reqs[1].1.to_string().contains("平静"));
        assert!(!reqs[1].1.to_string().contains("旧错心情"));
    }

    #[tokio::test]
    async fn distill_writing_skill_with_config_parses_distilled_json() {
        let (base, requests) = spawn_server(Arc::new(|_path, _body| {
            text_reply(
                r#"```json
{"name":"雨夜白描","description":"用于潮湿孤寂的开场与独白；不用于多人快节奏打斗。","body":"- 多用短句与环境声效\n- 情绪藏在动作里"}
```"#,
            )
        }));
        let cfg = config(&base);
        let skill = super::distill_writing_skill_with_config(
            &cfg,
            "雨敲着铁皮屋檐，他把火机按灭。",
            Some("突出节制"),
            "write",
        )
        .await
        .unwrap();
        assert_eq!(skill.name, "雨夜白描");
        assert_eq!(skill.stage, "write");
        assert!(!skill.builtin);
        assert!(skill.body.contains("环境声效"));
        let reqs = requests.lock().unwrap();
        assert_eq!(reqs.len(), 1);
        assert!(reqs[0].1.to_string().contains("突出节制"));
    }

}
