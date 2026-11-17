//! 内置联网工具：`web_search`（DuckDuckGo HTML/lite 端，可被 web-search 内置插件配置覆盖）与 `fetch_url`（公网正文提取）。
//!
//! 对齐 Kotlin `data/web/Web.kt` 与 `chat/WebTools.kt`：只发 GET；网络/解析失败把 reqwest 错误原文回给模型，
//! 不 panic；拒绝内网、回环与非 http(s) 地址。检索配置来自 `plugin_storage:web-search`，Key 来自凭据库。

use std::time::Duration;

use serde::Serialize;
use serde_json::{json, Value};
use url::Url;

const PAGE_LIMIT: usize = 2_000;
const SNIPPET_LIMIT: usize = 300;
const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";

const DEFAULT_MAX_RESULTS: usize = 8;
const DEFAULT_REGION: &str = "zh-CN";
const DEFAULT_TIMEOUT_SECS: u64 = 20;
const MIN_MAX_RESULTS: u64 = 1;
const MAX_MAX_RESULTS: u64 = 10;
const MIN_TIMEOUT_SECS: u64 = 3;
const MAX_TIMEOUT_SECS: u64 = 60;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchHit {
    pub title: String,
    pub url: String,
    pub snippet: String,
}

/// 联网插件运行时配置：非密项在 `plugin_storage:web-search`，Key 在凭据库；缺字段回落默认值。
#[derive(Debug, Clone)]
pub struct WebSearchRuntime {
    /// 自定义检索服务地址；空串表示回落内置 DuckDuckGo。
    pub endpoint: String,
    /// 结果条数上限（clamp 1–10）。
    pub max_results: usize,
    /// 语言/区域，如 `zh-CN`。
    pub region: String,
    /// 请求超时秒数（clamp 3–60）。
    pub timeout_secs: u64,
    /// 凭据库里的 API Key；空串表示未配置。
    pub api_key: String,
}

impl Default for WebSearchRuntime {
    fn default() -> Self {
        Self {
            endpoint: String::new(),
            max_results: DEFAULT_MAX_RESULTS,
            region: DEFAULT_REGION.to_owned(),
            timeout_secs: DEFAULT_TIMEOUT_SECS,
            api_key: String::new(),
        }
    }
}

impl WebSearchRuntime {
    /// 从设置库 + 凭据库读取联网插件运行时配置；读取失败一律回落默认值，不阻断工具循环。
    pub fn load(store: &gorp_core::Store) -> Self {
        let raw = store
            .setting(&crate::plugin::web_search_storage_key())
            .ok()
            .flatten()
            .unwrap_or_default();
        let api_key = crate::plugin::web_search_secret().unwrap_or_default();
        parse_runtime(&raw, &api_key)
    }
}

/// 纯解析：把设置库里的配置 JSON 解析成运行时配置并做 clamp；不碰 Store/凭据库，便于单测。
fn parse_runtime(raw: &str, api_key: &str) -> WebSearchRuntime {
    let value: Value = serde_json::from_str(raw).unwrap_or_else(|_| json!({}));
    let endpoint = value
        .get("endpoint")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .trim()
        .to_owned();
    let max_results = value
        .get("maxResults")
        .and_then(Value::as_u64)
        .unwrap_or(DEFAULT_MAX_RESULTS as u64)
        .clamp(MIN_MAX_RESULTS, MAX_MAX_RESULTS) as usize;
    let region = value
        .get("region")
        .and_then(Value::as_str)
        .unwrap_or(DEFAULT_REGION)
        .trim()
        .to_owned();
    let timeout_secs = value
        .get("timeoutSecs")
        .and_then(Value::as_u64)
        .unwrap_or(DEFAULT_TIMEOUT_SECS)
        .clamp(MIN_TIMEOUT_SECS, MAX_TIMEOUT_SECS);
    WebSearchRuntime {
        endpoint,
        max_results,
        region,
        timeout_secs,
        api_key: api_key.trim().to_owned(),
    }
}

fn accept_language(region: &str) -> String {
    if region.is_empty() {
        "zh-CN,zh;q=0.9,en;q=0.6".to_owned()
    } else {
        format!("{region},zh;q=0.9,en;q=0.6")
    }
}

fn client_with(timeout_secs: u64) -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .timeout(Duration::from_secs(timeout_secs))
        .user_agent(USER_AGENT)
        .build()
        .map_err(|error| error.to_string())
}

async fn get_text(
    url: &str,
    config: &WebSearchRuntime,
    attach_key: bool,
) -> Result<String, String> {
    let mut request = client_with(config.timeout_secs)?
        .get(url)
        .header("Accept-Language", accept_language(&config.region));
    if attach_key && !config.api_key.is_empty() {
        // 自定义检索服务鉴权：通用 Bearer 形状；endpoint 协议不同可在此扩展 header。
        // 仅检索请求携带 Key；fetch_url 读任意公网页不附带。
        request = request.header("Authorization", format!("Bearer {}", config.api_key));
    }
    let response = request.send().await.map_err(|error| error.to_string())?;
    let status = response.status();
    let bytes = response.bytes().await.map_err(|error| error.to_string())?;
    if !status.is_success() {
        return Err(format!("HTTP {status}"));
    }
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

/// 公网地址校验：只放行 http/https，拒绝回环、私网、链路本地与裸 IPv6。
fn allowed_public(url: &str) -> Result<(), String> {
    let parsed = Url::parse(url).map_err(|_| "网址无法解析".to_owned())?;
    let scheme = parsed.scheme();
    if scheme != "http" && scheme != "https" {
        return Err("只能读 http/https 地址".into());
    }
    let host = parsed.host_str().unwrap_or_default().to_lowercase();
    if host.is_empty() || is_private_host(&host) {
        return Err("拒绝访问本机或内网地址".into());
    }
    Ok(())
}

fn is_private_host(host: &str) -> bool {
    if host == "localhost" || host == "::1" || host.ends_with(".localhost") {
        return true;
    }
    if host.contains(':') {
        // 保守拒绝裸 IPv6（内网/链路本地不在白名单内）。
        return true;
    }
    let parts: Vec<&str> = host.split('.').collect();
    if parts.len() != 4 {
        return false;
    }
    let octets: Vec<u32> = parts.iter().filter_map(|part| part.parse().ok()).collect();
    if octets.len() != 4 {
        return true;
    }
    match octets[0] {
        127 | 10 | 0 => true,
        169 => octets[1] == 254,
        192 => octets[1] == 168,
        172 => (16..=31).contains(&octets[1]),
        _ => false,
    }
}

/// 构造检索请求 URL：endpoint 非空打自定义检索服务（`q`/`region`/`count` 查询参数），空回落内置 DDG HTML 端。
fn search_url(query: &str, config: &WebSearchRuntime) -> Result<String, String> {
    if config.endpoint.is_empty() {
        let mut url =
            Url::parse("https://html.duckduckgo.com/html/").map_err(|error| error.to_string())?;
        url.query_pairs_mut().append_pair("q", query);
        url.query_pairs_mut().append_pair("kl", &config.region);
        Ok(url.into())
    } else {
        let mut url = Url::parse(&config.endpoint)
            .map_err(|error| format!("自定义检索地址无法解析：{error}"))?;
        url.query_pairs_mut().append_pair("q", query);
        url.query_pairs_mut().append_pair("region", &config.region);
        url.query_pairs_mut()
            .append_pair("count", &config.max_results.to_string());
        Ok(url.into())
    }
}

/// 联网搜索。配了自定义 endpoint 就打该服务（JSON `results` 或退回 HTML 解析）；
/// 否则先打 DDG HTML 端，失败再退 lite 端；解析不出结果就返回空列表（不编造）。
pub async fn web_search(query: &str, config: &WebSearchRuntime) -> Result<Vec<SearchHit>, String> {
    let query = query.trim();
    if query.is_empty() {
        return Ok(Vec::new());
    }

    if !config.endpoint.is_empty() {
        let url = search_url(query, config)?;
        let text = get_text(&url, config, true).await?;
        let mut hits = parse_custom_json(&text).unwrap_or_else(|| parse_ddg_html(&text));
        hits.truncate(config.max_results);
        return Ok(hits);
    }

    let mut html = match ddg_html(query, config).await {
        Ok(html) if !looks_empty(&html) => html,
        _ => ddg_lite(query, config).await?,
    };
    let mut hits = parse_ddg_html(&html);
    if hits.is_empty() {
        // HTML 端偶发返回跳转页/空壳，换 lite 端再解析一次。
        html = ddg_lite(query, config).await?;
        hits = parse_ddg_lite(&html);
    }
    hits.truncate(config.max_results);
    Ok(hits)
}

async fn ddg_html(query: &str, config: &WebSearchRuntime) -> Result<String, String> {
    let mut url =
        Url::parse("https://html.duckduckgo.com/html/").map_err(|error| error.to_string())?;
    url.query_pairs_mut().append_pair("q", query);
    url.query_pairs_mut().append_pair("kl", &config.region);
    get_text(url.as_str(), config, false).await
}

async fn ddg_lite(query: &str, config: &WebSearchRuntime) -> Result<String, String> {
    let mut url =
        Url::parse("https://lite.duckduckgo.com/lite/").map_err(|error| error.to_string())?;
    url.query_pairs_mut().append_pair("q", query);
    get_text(url.as_str(), config, false).await
}

/// 解析自定义检索服务的 JSON 返回：`{ "results": [...] }` 或顶层数组；
/// 单条支持 `title`/`url`(或 `link`)/`snippet`(或 `description`)。不是 JSON 或结构不符返回 None，由调用方退回 HTML 解析。
fn parse_custom_json(text: &str) -> Option<Vec<SearchHit>> {
    let value: Value = serde_json::from_str(text).ok()?;
    let items = value
        .get("results")
        .and_then(Value::as_array)
        .or_else(|| value.as_array())?;
    let hits = items
        .iter()
        .filter_map(|item| {
            let title = item
                .get("title")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_owned();
            let url = item
                .get("url")
                .and_then(Value::as_str)
                .or_else(|| item.get("link").and_then(Value::as_str))?
                .to_owned();
            let snippet = item
                .get("snippet")
                .and_then(Value::as_str)
                .or_else(|| item.get("description").and_then(Value::as_str))
                .unwrap_or_default()
                .to_owned();
            Some(SearchHit {
                title,
                url,
                snippet: snippet.chars().take(SNIPPET_LIMIT).collect(),
            })
        })
        .collect();
    Some(hits)
}

fn looks_empty(html: &str) -> bool {
    !html.contains("result__a") && !html.contains("nofollow")
}

fn decode_ddg_url(href: &str) -> String {
    let href = href.trim().to_owned();
    let absolute = if let Some(stripped) = href.strip_prefix("//") {
        format!("https:{stripped}")
    } else {
        href
    };
    let Ok(parsed) = Url::parse(&absolute) else {
        return absolute;
    };
    let uddg = parsed
        .query_pairs()
        .find(|(key, _)| key == "uddg")
        .map(|(_, value)| value.into_owned());
    uddg.unwrap_or(absolute)
}

fn parse_ddg_html(html: &str) -> Vec<SearchHit> {
    let mut hits = Vec::new();
    for block in html.split("result__a").skip(1) {
        let Some((href, title)) = first_anchor(block) else {
            continue;
        };
        let url = decode_ddg_url(&href);
        if !url.starts_with("http") || url.contains("duckduckgo.com") {
            continue;
        }
        let snippet = block
            .find("result__snippet")
            .map(|pos| strip_tags(&block[pos..]))
            .unwrap_or_default();
        hits.push(SearchHit {
            title: strip_tags(&title),
            url,
            snippet: snippet.chars().take(SNIPPET_LIMIT).collect(),
        });
    }
    hits
}

fn parse_ddg_lite(html: &str) -> Vec<SearchHit> {
    let mut hits = Vec::new();
    for block in html.split("rel=\"nofollow\"").skip(1) {
        let Some((href, title)) = first_anchor(block) else {
            continue;
        };
        let url = decode_ddg_url(&href);
        if !url.starts_with("http") || url.contains("duckduckgo.com") {
            continue;
        }
        let snippet = strip_tags(block).chars().take(SNIPPET_LIMIT).collect();
        hits.push(SearchHit {
            title: strip_tags(&title),
            url,
            snippet,
        });
    }
    hits
}

/// 从一段 HTML 里取第一个 `<a href="...">标题</a>`。
fn first_anchor(block: &str) -> Option<(String, String)> {
    let href_pos = block.find("href=\"")? + "href=\"".len();
    let href_end = block[href_pos..].find('"')? + href_pos;
    let href = block[href_pos..href_end].to_owned();
    let rest = &block[href_end..];
    let text_start = rest.find('>')? + 1;
    let text_end = rest[text_start..]
        .find("</a>")
        .unwrap_or(rest.len() - text_start)
        + text_start;
    Some((href, rest[text_start..text_end].to_owned()))
}

/// 读取公网网页正文：去脚本/样式/标签，截到 [`PAGE_LIMIT`] 字；超时取插件配置，不附带检索 Key。
pub async fn fetch_url(url: &str, config: &WebSearchRuntime) -> Result<String, String> {
    let url = url.trim();
    if url.is_empty() {
        return Err("网址为空".into());
    }
    allowed_public(url)?;
    let html = get_text(url, config, false).await?;
    let text = strip_document(&html);
    Ok(text.chars().take(PAGE_LIMIT).collect())
}

/// 工具入口：参数非法/失败都以文本回给模型，不向上抛 panic。
pub async fn web_search_tool(args: &Value, config: &WebSearchRuntime) -> Result<String, String> {
    let query = args
        .get("query")
        .and_then(Value::as_str)
        .unwrap_or_default();
    let hits = web_search(query, config).await?;
    if hits.is_empty() {
        return Ok("没有结果".to_owned());
    }
    serde_json::to_string(&hits).map_err(|error| error.to_string())
}

/// 工具入口：读网页正文；错误原文回给模型。
pub async fn fetch_url_tool(args: &Value, config: &WebSearchRuntime) -> Result<String, String> {
    let url = args.get("url").and_then(Value::as_str).unwrap_or_default();
    fetch_url(url, config).await
}

/// 整页 HTML 转纯文本：块级标签换行，去脚本/样式/注释，解码实体，压空白。
fn strip_document(html: &str) -> String {
    let mut text = html.to_owned();
    text = remove_comments(&text);
    for tag in ["script", "style", "noscript", "svg", "head", "title"] {
        text = remove_block(&text, tag);
    }
    for tag in [
        "br", "/p", "/div", "/li", "/h1", "/h2", "/h3", "/h4", "/h5", "/h6", "/tr", "/section",
        "/article",
    ] {
        text = text.replace(&format!("<{tag}"), &format!("\n<{tag}"));
    }
    text = strip_tags(&text);
    decode_entities(&text)
}

fn remove_comments(html: &str) -> String {
    let mut out = String::with_capacity(html.len());
    let mut rest = html;
    while let Some(start) = rest.find("<!--") {
        out.push_str(&rest[..start]);
        match rest[start + 4..].find("-->") {
            Some(end) => rest = &rest[start + 4 + end + 3..],
            None => {
                rest = "";
                break;
            }
        }
    }
    out.push_str(rest);
    out
}

fn remove_block(html: &str, tag: &str) -> String {
    let mut out = String::with_capacity(html.len());
    let mut rest = html;
    while let Some(start) = find_tag(rest, tag, true) {
        out.push_str(&rest[..start]);
        let after = &rest[start..];
        let close = match find_tag(after, tag, false) {
            Some(close) => close + close_tag_len(tag),
            None => after.len(),
        };
        rest = &after[close..];
    }
    out.push_str(rest);
    out
}

fn find_tag(html: &str, tag: &str, open: bool) -> Option<usize> {
    let needle_open = format!("<{tag}");
    let needle_close = format!("</{tag}");
    let needle = if open {
        needle_open.as_str()
    } else {
        needle_close.as_str()
    };
    let lower = html.to_lowercase();
    let pos = lower.find(needle)?;
    // 开标签后面必须是空白、`>` 或 `/`，避免误匹配同前缀标签。
    let next = html[pos + needle.len()..].chars().next().unwrap_or('>');
    if !open && next == '>' {
        return Some(pos);
    }
    if next.is_whitespace() || next == '>' || next == '/' {
        Some(pos)
    } else {
        None
    }
}

fn close_tag_len(tag: &str) -> usize {
    tag.len() + 3
}

fn strip_tags(html: &str) -> String {
    let mut out = String::with_capacity(html.len());
    let mut rest = html;
    while let Some(start) = rest.find('<') {
        out.push_str(&rest[..start]);
        match rest[start..].find('>') {
            Some(end) => rest = &rest[start + end + 1..],
            None => {
                rest = "";
                break;
            }
        }
    }
    out.push_str(rest);
    decode_entities(&out)
}

fn decode_entities(input: &str) -> String {
    let mut text = input
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&amp;", "&");
    // 数字实体 &#NN; / &#xNN;
    while let Some(start) = text.find("&#") {
        let end = text[start..].find(';').map(|pos| pos + start);
        let Some(end) = end else { break };
        let body = &text[start + 2..end];
        let code = body
            .strip_prefix("x")
            .and_then(|hex| u32::from_str_radix(hex, 16).ok())
            .or_else(|| body.parse::<u32>().ok());
        match code.and_then(char::from_u32) {
            Some(ch) => {
                text.replace_range(start..=end, &ch.to_string());
            }
            None => break,
        }
    }
    text.split_whitespace().collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_private_and_loopback() {
        assert!(allowed_public("https://example.com/x").is_ok());
        assert!(allowed_public("http://localhost:8080/x").is_err());
        assert!(allowed_public("http://127.0.0.1/").is_err());
        assert!(allowed_public("http://192.168.1.5/").is_err());
        assert!(allowed_public("http://10.0.0.2/").is_err());
        assert!(allowed_public("http://172.16.0.1/").is_err());
        assert!(allowed_public("ftp://example.com/").is_err());
    }

    #[test]
    fn strips_tags_and_truncates() {
        let html = "<html><head><style>a{}</style></head><body><p>你好 <b>世界</b></p><script>alert(1)</script></body></html>";
        let text = strip_document(html);
        assert!(text.contains("你好 世界"));
        assert!(!text.contains("alert"));
        assert!(!text.contains("style"));
    }

    #[test]
    fn decodes_uddg_redirect() {
        let url = "//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage&rut=abc";
        assert_eq!(decode_ddg_url(url), "https://example.com/page");
    }

    #[test]
    fn max_results_clamps_to_bounds() {
        assert_eq!(parse_runtime(r#"{"maxResults":0}"#, "").max_results, 1);
        assert_eq!(parse_runtime(r#"{"maxResults":99}"#, "").max_results, 10);
        assert_eq!(parse_runtime("{}", "").max_results, DEFAULT_MAX_RESULTS);
    }

    #[test]
    fn timeout_secs_clamps_to_bounds() {
        assert_eq!(
            parse_runtime(r#"{"timeoutSecs":0}"#, "").timeout_secs,
            MIN_TIMEOUT_SECS
        );
        assert_eq!(
            parse_runtime(r#"{"timeoutSecs":99}"#, "").timeout_secs,
            MAX_TIMEOUT_SECS
        );
        assert_eq!(parse_runtime("{}", "").timeout_secs, DEFAULT_TIMEOUT_SECS);
    }

    #[test]
    fn empty_endpoint_falls_back_to_builtin_ddg() {
        let config = WebSearchRuntime::default();
        let url = search_url("GoRP", &config).expect("URL 构造失败");
        assert!(url.starts_with("https://html.duckduckgo.com/html/"));
        assert!(url.contains("q=GoRP"));
        assert!(url.contains("kl=zh-CN"));
    }

    #[test]
    fn custom_endpoint_request_targets_configured_host() {
        let config = WebSearchRuntime {
            endpoint: "https://api.example.com/search".into(),
            max_results: 5,
            region: "en-US".into(),
            timeout_secs: 15,
            api_key: "secret".into(),
        };
        let url = search_url("GoRP", &config).expect("URL 构造失败");
        assert!(url.starts_with("https://api.example.com/search"));
        assert!(url.contains("q=GoRP"));
        assert!(url.contains("region=en-US"));
        assert!(url.contains("count=5"));
    }

    #[test]
    fn parses_custom_json_results() {
        let text = r#"{"results":[{"title":"标题","url":"https://example.com/a","snippet":"摘要"},{"link":"https://example.com/b","description":"描述"}]}"#;
        let hits = parse_custom_json(text).expect("应解析自定义 JSON");
        assert_eq!(hits.len(), 2);
        assert_eq!(hits[0].url, "https://example.com/a");
        assert_eq!(hits[1].url, "https://example.com/b");
    }

    #[test]
    fn runtime_loads_from_store_and_clamps() {
        let dir = std::env::temp_dir().join(format!("gorp-webtools-{}", uuid::Uuid::new_v4()));
        let store = gorp_core::Store::open(dir).expect("临时 Store 打开失败");
        store
            .set_setting(
                &crate::plugin::web_search_storage_key(),
                Some(r#"{"endpoint":"https://api.example.com/search","maxResults":99,"region":"en-US","timeoutSecs":0}"#),
            )
            .expect("写入配置失败");
        let runtime = WebSearchRuntime::load(&store);
        assert_eq!(runtime.endpoint, "https://api.example.com/search");
        assert_eq!(runtime.max_results, 10);
        assert_eq!(runtime.region, "en-US");
        assert_eq!(runtime.timeout_secs, 3);
    }
}
