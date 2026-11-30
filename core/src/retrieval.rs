use std::sync::OnceLock;
use std::time::Duration;

use regex::Regex;
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::{CoreError, Result};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RetrievalConfig {
    /// `"openai"` / `"gemini"` / `"cohere"` / `"voyage"`
    #[serde(default = "default_vendor")]
    pub vendor: String,
    pub base_url: String,
    pub model: String,
    #[serde(default)]
    pub api_key: String,
}

fn default_vendor() -> String {
    "openai".into()
}

/// 从配置字段或 URL 推断向量/重排服务商（对齐 Kotlin `RetrievalWire`）。
#[must_use]
pub fn infer_vendor(kind: &str, endpoint: &str, style_hint: &str) -> String {
    let hint = style_hint.trim().to_ascii_lowercase();
    if matches!(hint.as_str(), "gemini" | "cohere" | "voyage" | "openai") {
        return hint;
    }
    let url = endpoint.trim().to_ascii_lowercase();
    if kind.eq_ignore_ascii_case("gemini")
        || url.contains("generativelanguage.googleapis.com")
        || url.contains("aiplatform.googleapis.com")
    {
        return "gemini".into();
    }
    if url.contains("cohere") {
        return "cohere".into();
    }
    if url.contains("voyage") {
        return "voyage".into();
    }
    "openai".into()
}

#[must_use]
pub fn embed_endpoint_and_body(
    config: &RetrievalConfig,
    texts: &[String],
) -> (String, Value, Option<(&'static str, String)>) {
    let base = config.base_url.trim().trim_end_matches('/');
    match config.vendor.as_str() {
        "gemini" => {
            static VERSION_RE: OnceLock<Regex> = OnceLock::new();
            let version_re = VERSION_RE
                .get_or_init(|| Regex::new(r"/v\d+(?:beta|alpha)?$").expect("valid regex"));
            let root = if version_re.is_match(base) {
                base.to_owned()
            } else {
                format!("{base}/v1beta")
            };
            let url = format!("{root}/models/{}:batchEmbedContents", config.model.trim());
            let requests: Vec<Value> = texts
                .iter()
                .map(|text| {
                    json!({
                        "model": format!("models/{}", config.model.trim()),
                        "content": { "parts": [{ "text": text }] },
                    })
                })
                .collect();
            let header = (!config.api_key.trim().is_empty())
                .then(|| ("x-goog-api-key", config.api_key.trim().to_owned()));
            (url, json!({ "requests": requests }), header)
        }
        "cohere" => {
            let url = format!("{base}/embed");
            let body = json!({
                "model": config.model,
                "input_type": "search_document",
                "embedding_types": ["float"],
                "texts": texts,
            });
            (url, body, None)
        }
        _ => {
            let url = format!("{base}/embeddings");
            let body = json!({
                "model": config.model,
                "input": texts,
            });
            (url, body, None)
        }
    }
}

pub fn parse_embeddings(vendor: &str, raw: &str) -> Result<Vec<Vec<f32>>> {
    let root: Value = serde_json::from_str(raw)?;
    if !root.is_object() {
        return Err(CoreError::Invalid("返回的不是 JSON 对象".into()));
    }
    let to_vec = |value: Option<&Value>| -> Option<Vec<f32>> {
        let items = value?.as_array()?;
        let mut out = Vec::with_capacity(items.len());
        for item in items {
            out.push(item.as_f64()? as f32);
        }
        Some(out)
    };
    match vendor {
        "gemini" => Ok(root
            .get("embeddings")
            .and_then(Value::as_array)
            .map(|items| {
                items
                    .iter()
                    .filter_map(|item| to_vec(item.get("values")))
                    .collect()
            })
            .unwrap_or_default()),
        "cohere" => Ok(root
            .get("embeddings")
            .and_then(|e| e.get("float"))
            .and_then(Value::as_array)
            .map(|items| items.iter().filter_map(|item| to_vec(Some(item))).collect())
            .unwrap_or_default()),
        _ => {
            let mut entries: Vec<&serde_json::Map<String, Value>> = root
                .get("data")
                .and_then(Value::as_array)
                .map(|items| items.iter().filter_map(Value::as_object).collect())
                .unwrap_or_default();
            entries.sort_by_key(|item| item.get("index").and_then(Value::as_i64).unwrap_or(0));
            Ok(entries
                .into_iter()
                .filter_map(|item| to_vec(item.get("embedding")))
                .collect())
        }
    }
}

#[must_use]
pub fn rerank_endpoint_and_body(
    config: &RetrievalConfig,
    query: &str,
    documents: &[String],
    top: usize,
) -> (String, Value) {
    let base = config.base_url.trim().trim_end_matches('/');
    let top_key = if config.vendor == "voyage" {
        "top_k"
    } else {
        "top_n"
    };
    let mut body = json!({
        "model": config.model,
        "query": query,
        "documents": documents,
    });
    if let Some(obj) = body.as_object_mut() {
        obj.insert(top_key.into(), json!(top));
    }
    (format!("{base}/rerank"), body)
}

pub fn parse_rerank(raw: &str) -> Result<Vec<(usize, f64)>> {
    let root: Value = serde_json::from_str(raw)?;
    let items = root
        .get("results")
        .or_else(|| root.get("data"))
        .and_then(Value::as_array)
        .ok_or_else(|| CoreError::Invalid("返回里没有排序结果".into()))?;
    let mut out: Vec<(usize, f64)> = items
        .iter()
        .filter_map(|item| {
            let obj = item.as_object()?;
            let index = usize::try_from(obj.get("index")?.as_i64()?).ok()?;
            let score = obj
                .get("relevance_score")
                .or_else(|| obj.get("score"))
                .and_then(Value::as_f64)
                .unwrap_or(0.0);
            Some((index, score))
        })
        .collect();
    out.sort_by(|a, b| b.1.total_cmp(&a.1));
    Ok(out)
}

#[must_use]
pub fn cosine_similarity(a: &[f32], b: &[f32]) -> f32 {
    if a.is_empty() || a.len() != b.len() {
        return 0.0;
    }
    let mut dot = 0.0f64;
    let mut norm_a = 0.0f64;
    let mut norm_b = 0.0f64;
    for (&x, &y) in a.iter().zip(b.iter()) {
        let xf = f64::from(x);
        let yf = f64::from(y);
        dot += xf * yf;
        norm_a += xf * xf;
        norm_b += yf * yf;
    }
    let denom = norm_a.sqrt() * norm_b.sqrt();
    if denom == 0.0 {
        0.0
    } else {
        (dot / denom) as f32
    }
}

fn retrieval_client() -> Result<&'static Client> {
    static CLIENT: OnceLock<Client> = OnceLock::new();
    if let Some(existing) = CLIENT.get() {
        return Ok(existing);
    }
    crate::ensure_rustls_provider();
    let built = Client::builder().timeout(Duration::from_secs(60)).build()?;
    Ok(CLIENT.get_or_init(|| built))
}

pub async fn embed(config: &RetrievalConfig, texts: &[String]) -> Result<Vec<Vec<f32>>> {
    if texts.is_empty() {
        return Ok(Vec::new());
    }
    if config.base_url.trim().is_empty() || config.model.trim().is_empty() {
        return Err(CoreError::Invalid("向量接口地址与模型名不能为空".into()));
    }
    let (url, body, api_header) = embed_endpoint_and_body(config, texts);
    let client = retrieval_client()?;
    let mut req = client.post(url).json(&body);
    if let Some((name, val)) = api_header {
        req = req.header(name, val);
    } else if !config.api_key.trim().is_empty() {
        req = req.bearer_auth(config.api_key.trim());
    }
    let resp = req.send().await?;
    let status = resp.status();
    let text = resp.text().await?;
    if !status.is_success() {
        let snippet: String = text.chars().take(200).collect();
        return Err(CoreError::Invalid(format!(
            "HTTP {}：{snippet}",
            status.as_u16()
        )));
    }
    parse_embeddings(&config.vendor, &text)
}

pub async fn rerank(
    config: &RetrievalConfig,
    query: &str,
    documents: &[String],
    top: usize,
) -> Result<Vec<(usize, f64)>> {
    if documents.is_empty() {
        return Ok(Vec::new());
    }
    if config.base_url.trim().is_empty() || config.model.trim().is_empty() {
        return Err(CoreError::Invalid("重排接口地址与模型名不能为空".into()));
    }
    let (url, body) = rerank_endpoint_and_body(config, query, documents, top);
    let client = retrieval_client()?;
    let mut req = client.post(url).json(&body);
    if !config.api_key.trim().is_empty() {
        req = req.bearer_auth(config.api_key.trim());
    }
    let resp = req.send().await?;
    let status = resp.status();
    let text = resp.text().await?;
    if !status.is_success() {
        let snippet: String = text.chars().take(200).collect();
        return Err(CoreError::Invalid(format!(
            "HTTP {}：{snippet}",
            status.as_u16()
        )));
    }
    parse_rerank(&text)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    #[test]
    fn builds_and_parses_openai_gemini_cohere_and_voyage() {
        let texts = vec!["你好".into(), "世界".into()];
        let openai = RetrievalConfig {
            vendor: "openai".into(),
            base_url: "https://api.openai.com/v1/".into(),
            model: "text-embedding-3-small".into(),
            api_key: "sk-1".into(),
        };
        let (url, body, header) = embed_endpoint_and_body(&openai, &texts);
        assert_eq!(url, "https://api.openai.com/v1/embeddings");
        assert!(header.is_none());
        assert_eq!(body["input"], json!(["你好", "世界"]));
        let parsed = parse_embeddings(
            "openai",
            r#"{"data":[{"index":1,"embedding":[0.0,1.0]},{"index":0,"embedding":[1.0,0.0]}]}"#,
        )
        .unwrap();
        assert_eq!(parsed, vec![vec![1.0, 0.0], vec![0.0, 1.0]]);
        assert!((cosine_similarity(&parsed[0], &parsed[1]) - 0.0).abs() < 1e-6);

        let gemini = RetrievalConfig {
            vendor: "gemini".into(),
            base_url: "https://generativelanguage.googleapis.com".into(),
            model: "text-embedding-004".into(),
            api_key: "gm-key".into(),
        };
        let (gurl, gbody, gheader) = embed_endpoint_and_body(&gemini, &texts);
        assert_eq!(
            gurl,
            "https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"
        );
        assert_eq!(gheader, Some(("x-goog-api-key", "gm-key".into())));
        assert_eq!(gbody["requests"].as_array().unwrap().len(), 2);
        assert_eq!(
            parse_embeddings("gemini", r#"{"embeddings":[{"values":[0.2,0.8]}]}"#).unwrap(),
            vec![vec![0.2, 0.8]]
        );

        let cohere = RetrievalConfig {
            vendor: "cohere".into(),
            base_url: "https://api.cohere.ai/v2".into(),
            model: "embed-v3".into(),
            api_key: "co-key".into(),
        };
        let (curl, cbody, _) = embed_endpoint_and_body(&cohere, &texts);
        assert_eq!(curl, "https://api.cohere.ai/v2/embed");
        assert_eq!(cbody["input_type"], "search_document");
        assert_eq!(
            parse_embeddings("cohere", r#"{"embeddings":{"float":[[0.5,0.5]]}}"#).unwrap(),
            vec![vec![0.5, 0.5]]
        );

        let voyage = RetrievalConfig {
            vendor: "voyage".into(),
            base_url: "https://api.voyageai.com/v1".into(),
            model: "rerank-2".into(),
            api_key: "vo-key".into(),
        };
        let (rurl, rbody) = rerank_endpoint_and_body(&voyage, "酒馆", &texts, 1);
        assert_eq!(rurl, "https://api.voyageai.com/v1/rerank");
        assert_eq!(rbody["top_k"], 1);
        let ranked =
            parse_rerank(r#"{"data":[{"index":0,"score":0.2},{"index":1,"relevance_score":0.9}]}"#)
                .unwrap();
        assert_eq!(ranked, vec![(1, 0.9), (0, 0.2)]);
    }

    #[tokio::test]
    async fn embed_and_rerank_round_trip_over_http() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            for _ in 0..2 {
                let (mut socket, _) = listener.accept().await.unwrap();
                let mut buf = vec![0u8; 4096];
                let n = socket.read(&mut buf).await.unwrap();
                let req = String::from_utf8_lossy(&buf[..n]);
                let body = if req.contains("POST /v1/embeddings") {
                    r#"{"data":[{"index":0,"embedding":[0.3,0.4,0.5]}]}"#
                } else {
                    r#"{"results":[{"index":1,"relevance_score":0.95},{"index":0,"relevance_score":0.1}]}"#
                };
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                socket.write_all(resp.as_bytes()).await.unwrap();
            }
        });

        let cfg = RetrievalConfig {
            vendor: "openai".into(),
            base_url: format!("http://{addr}/v1"),
            model: "m1".into(),
            api_key: "k".into(),
        };
        let vecs = embed(&cfg, &["hi".into()]).await.unwrap();
        assert_eq!(vecs, vec![vec![0.3, 0.4, 0.5]]);

        let ranked = rerank(&cfg, "hi", &["a".into(), "b".into()], 2)
            .await
            .unwrap();
        assert_eq!(ranked, vec![(1, 0.95), (0, 0.1)]);
    }
}
