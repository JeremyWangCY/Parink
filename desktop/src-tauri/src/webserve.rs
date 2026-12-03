//! 本机 web 桥：让浏览器里的前端用同一套命令跑真实后端。
//!
//! 默认关闭，由环境变量开启：
//! - `PARINK_WEB_ADDR`：监听地址，例如 `127.0.0.1:17650`；不设则不启动。
//! - `PARINK_WEB_TOKEN`：访问令牌，请求需带 `?token=`、`Authorization: Bearer <token>` 或已签发的
//!   `HttpOnly` 会话 Cookie；留空表示不校验（仅限回环地址）。
//! - `PARINK_WEB_DIST`：前端静态目录，默认 `desktop/dist`。
//!
//! 端点：
//! - `POST /api/invoke`：`{"cmd": "...", "args": {...}}` → `{"ok": true, "data": ...}` / `{"ok": false, "error": "..."}`
//! - `GET /api/events`：SSE，转发 `generation` / `parink:log` / `plugin-notice` 三个事件
//! - `GET /api/health`：探活
//! - `GET /*`：静态文件（前端构建产物）

use std::future::Future;
use std::path::{Component, Path, PathBuf};
use std::time::Duration;

use serde_json::{json, Value};
use tauri::Listener;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::broadcast;

/// 转发给浏览器的事件名（与 `api.ts` 里的 `listen` 对应）。
const EVENT_NAMES: [&str; 3] = ["generation", "parink:log", "plugin-notice"];

/// 请求头上限（64 KiB），防止慢速或超大头耗尽内存。
const MAX_HEADER_BYTES: usize = 64 * 1024;
/// 请求体上限（32 MiB），防止恶意 `Content-Length` 触发 OOM。
const MAX_BODY_BYTES: usize = 32 * 1024 * 1024;
/// 单次读空闲超时与整请求读总超时，防止 slowloris 占死连接。
const READ_IDLE_TIMEOUT: Duration = Duration::from_secs(15);
const READ_TOTAL_TIMEOUT: Duration = Duration::from_secs(30);

const TOKEN_COOKIE_NAME: &str = "parink_token";

const UNAUTHORIZED_HTML: &str = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><title>Parink - 需要访问令牌</title></head><body><p>需要访问令牌：请从托盘菜单「在浏览器打开」或在地址后附加 <code>?token=...</code> 访问。</p></body></html>";

/// 启动 web 桥；没配 `PARINK_WEB_ADDR` 时直接返回，不影响桌面端。
pub fn start(app: tauri::AppHandle) {
    let Ok(addr) = std::env::var("PARINK_WEB_ADDR") else {
        return;
    };
    let addr = addr.trim().to_owned();
    if addr.is_empty() {
        return;
    }
    let token = std::env::var("PARINK_WEB_TOKEN")
        .unwrap_or_default()
        .trim()
        .to_owned();
    // `/api/invoke` 能读库、写文件，等于把整个客户端开放出去：只允许「回环地址 + 可留空令牌」，
    // 非回环地址必须配令牌，否则拒绝启动。
    if !is_allowed_binding(&addr, &token) {
        eprintln!("[web] {addr} 不是回环地址且未设置 PARINK_WEB_TOKEN，拒绝启动（会把库和文件操作暴露到网络）");
        return;
    }
    let dist = std::env::var("PARINK_WEB_DIST")
        .ok()
        .map(PathBuf::from)
        .unwrap_or_else(default_dist);

    let (events, receiver) = broadcast::channel::<String>(512);
    let receiver = std::sync::Arc::new(std::sync::Mutex::new(receiver));
    for name in EVENT_NAMES {
        let events = events.clone();
        let _ = app.listen(name.to_string(), move |event| {
            let frame = json!({
                "event": name,
                "payload": serde_json::from_str::<Value>(event.payload()).unwrap_or(Value::Null),
            });
            let _ = events.send(frame.to_string());
        });
    }

    eprintln!("[web] 桥已启动 http://{addr}（dist={}）", dist.display());
    std::thread::spawn(move || {
        let runtime = match tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .enable_all()
            .build()
        {
            Ok(runtime) => runtime,
            Err(error) => {
                eprintln!("[web] 运行时创建失败：{error}");
                return;
            }
        };
        runtime.block_on(async move {
            let listener = match tokio::net::TcpListener::bind(&addr).await {
                Ok(listener) => listener,
                Err(error) => {
                    eprintln!("[web] 监听 {addr} 失败：{error}");
                    return;
                }
            };
            loop {
                let Ok((stream, _peer)) = listener.accept().await else {
                    continue;
                };
                let app = app.clone();
                let token = token.clone();
                let dist = dist.clone();
                let events = receiver
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner())
                    .resubscribe();
                tokio::task::spawn(async move {
                    if let Err(error) = serve(stream, app, token, dist, events).await {
                        eprintln!("[web] 请求处理失败：{error}");
                    }
                });
            }
        });
    });
}

/// 监听地址是否只对本机开放（`127.0.0.1:*`、`[::1]:*`、`localhost:*`）。
pub(crate) fn is_loopback(addr: &str) -> bool {
    let host = match addr.rsplit_once(':') {
        Some((host, _port)) => host.trim_start_matches('[').trim_end_matches(']'),
        None => addr,
    };
    match host.parse::<std::net::IpAddr>() {
        Ok(ip) => ip.is_loopback(),
        Err(_) => host.eq_ignore_ascii_case("localhost"),
    }
}

/// `(addr, token)` 组合是否允许启动 web 桥（与 `tray::web_url` 共用同一口径）。
pub(crate) fn is_allowed_binding(addr: &str, token: &str) -> bool {
    !addr.is_empty() && (!token.is_empty() || is_loopback(addr))
}

/// 按 RFC 3986 非保留字符做百分号编码（用于 `?token=` 与 `Set-Cookie`）。
pub(crate) fn percent_encode(input: &str) -> String {
    const HEX: &[u8; 16] = b"0123456789ABCDEF";
    let mut out = String::with_capacity(input.len());
    for byte in input.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'~') {
            out.push(byte as char);
        } else {
            out.push('%');
            out.push(HEX[(byte >> 4) as usize] as char);
            out.push(HEX[(byte & 0x0f) as usize] as char);
        }
    }
    out
}

fn hex_val(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

/// 严格百分号解码（不把 `+` 当空格，用于 URL 路径与 Cookie 值）。
fn percent_decode_strict(input: &str) -> Result<String, &'static str> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return Err("非法百分号编码");
            }
            let hi = hex_val(bytes[i + 1]).ok_or("非法百分号编码")?;
            let lo = hex_val(bytes[i + 2]).ok_or("非法百分号编码")?;
            out.push((hi << 4) | lo);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).map_err(|_| "无效 UTF-8")
}

fn default_dist() -> PathBuf {
    // 仓库布局：desktop/dist（`npm run build` 的产物）；安装后兜底到 exe 同级 dist。
    let candidate = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("..")
        .join("dist");
    if candidate.exists() {
        return candidate;
    }
    std::env::current_exe()
        .ok()
        .and_then(|path| path.parent().map(|dir| dir.join("dist")))
        .unwrap_or_else(|| PathBuf::from("dist"))
}

struct Request {
    method: String,
    path: String,
    query: String,
    headers: Vec<(String, String)>,
    body: Vec<u8>,
}

impl Request {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(key, _)| key.eq_ignore_ascii_case(name))
            .map(|(_, value)| value.as_str())
    }
}

enum ReadRequestError {
    HeadersTooLarge,
    PayloadTooLarge,
    BadRequest(&'static str),
    Timeout,
    Io(std::io::Error),
}

async fn read_with_timeout(
    stream: &mut TcpStream,
    buf: &mut [u8],
    deadline: tokio::time::Instant,
) -> Result<usize, ReadRequestError> {
    let idle_deadline = tokio::time::Instant::now() + READ_IDLE_TIMEOUT;
    let effective = deadline.min(idle_deadline);
    match tokio::time::timeout_at(effective, stream.read(buf)).await {
        Ok(Ok(n)) => Ok(n),
        Ok(Err(error)) => Err(ReadRequestError::Io(error)),
        Err(_) => Err(ReadRequestError::Timeout),
    }
}

async fn read_request(stream: &mut TcpStream) -> Result<Option<Request>, ReadRequestError> {
    let deadline = tokio::time::Instant::now() + READ_TOTAL_TIMEOUT;
    let mut buffer = Vec::new();
    let mut chunk = [0u8; 8192];
    let head_end = loop {
        if let Some(pos) = find(&buffer, b"\r\n\r\n") {
            if pos > MAX_HEADER_BYTES {
                return Err(ReadRequestError::HeadersTooLarge);
            }
            break pos;
        }
        if buffer.len() > MAX_HEADER_BYTES {
            return Err(ReadRequestError::HeadersTooLarge);
        }
        let read = read_with_timeout(stream, &mut chunk, deadline).await?;
        if read == 0 {
            return if buffer.is_empty() {
                Ok(None)
            } else {
                Err(ReadRequestError::BadRequest("请求头不完整"))
            };
        }
        buffer.extend_from_slice(&chunk[..read]);
    };
    let head = String::from_utf8_lossy(&buffer[..head_end]).to_string();
    let mut lines = head.split("\r\n");
    let request_line = lines.next().unwrap_or_default();
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or_default().to_owned();
    let target = parts.next().unwrap_or_default().to_owned();
    if method.is_empty() || target.is_empty() {
        return Err(ReadRequestError::BadRequest("非法请求行"));
    }
    let (path, query) = match target.split_once('?') {
        Some((path, query)) => (path.to_owned(), query.to_owned()),
        None => (target, String::new()),
    };
    let mut headers = Vec::new();
    for line in lines {
        if let Some((key, value)) = line.split_once(':') {
            headers.push((key.trim().to_owned(), value.trim().to_owned()));
        }
    }
    let mut content_length: Option<usize> = None;
    for (key, value) in &headers {
        if key.eq_ignore_ascii_case("content-length") {
            let parsed = value
                .trim()
                .parse::<usize>()
                .map_err(|_| ReadRequestError::BadRequest("非法 Content-Length"))?;
            if let Some(prev) = content_length {
                if prev != parsed {
                    return Err(ReadRequestError::BadRequest("冲突的 Content-Length"));
                }
            }
            content_length = Some(parsed);
        }
    }
    let length = content_length.unwrap_or(0);
    if length > MAX_BODY_BYTES {
        return Err(ReadRequestError::PayloadTooLarge);
    }
    let mut body = buffer[head_end + 4..].to_vec();
    while body.len() < length {
        let remaining = length - body.len();
        let to_read = remaining.min(chunk.len());
        let read = read_with_timeout(stream, &mut chunk[..to_read], deadline).await?;
        if read == 0 {
            return Err(ReadRequestError::BadRequest("请求体不完整"));
        }
        body.extend_from_slice(&chunk[..read]);
    }
    body.truncate(length);
    Ok(Some(Request {
        method,
        path,
        query,
        headers,
        body,
    }))
}

fn find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack
        .windows(needle.len())
        .position(|window| window == needle)
}

async fn write_response_with_headers(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    extra_headers: &[(&str, &str)],
    body: &[u8],
) -> std::io::Result<()> {
    let mut head = format!(
        "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n",
        body.len()
    );
    for (name, value) in extra_headers {
        head.push_str(name);
        head.push_str(": ");
        head.push_str(value);
        head.push_str("\r\n");
    }
    head.push_str("Connection: close\r\n\r\n");
    stream.write_all(head.as_bytes()).await?;
    stream.write_all(body).await?;
    stream.flush().await
}

async fn write_response(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &[u8],
) -> std::io::Result<()> {
    write_response_with_headers(stream, status, content_type, &[], body).await
}

async fn write_json(stream: &mut TcpStream, status: &str, value: &Value) -> std::io::Result<()> {
    let body = serde_json::to_vec(value).unwrap_or_else(|_| b"{}".to_vec());
    write_response(stream, status, "application/json; charset=utf-8", &body).await
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn query_token(query: &str) -> Option<String> {
    url::form_urlencoded::parse(query.as_bytes())
        .find(|(key, _)| key == "token")
        .map(|(_, value)| value.into_owned())
}

fn cookie_token(request: &Request) -> Option<String> {
    let header = request.header("cookie")?;
    for part in header.split(';') {
        let Some((name, raw_value)) = part.trim().split_once('=') else {
            continue;
        };
        if name.trim() == TOKEN_COOKIE_NAME {
            if let Ok(decoded) = percent_decode_strict(raw_value.trim()) {
                return Some(decoded);
            }
        }
    }
    None
}

fn token_ok(request: &Request, token: &str) -> bool {
    if token.is_empty() {
        return true; // 只监听本机，留空即不校验
    }
    let expected = token.as_bytes();
    if let Some(bearer) = request.header("authorization") {
        if let Some(rest) = bearer.strip_prefix("Bearer ") {
            if constant_time_eq(rest.trim().as_bytes(), expected) {
                return true;
            }
        }
    }
    if let Some(value) = query_token(&request.query) {
        if constant_time_eq(value.as_bytes(), expected) {
            return true;
        }
    }
    if let Some(value) = cookie_token(request) {
        if constant_time_eq(value.as_bytes(), expected) {
            return true;
        }
    }
    false
}

/// 校验 `Origin` 头：无 `Origin` 放行；存在 `Origin` 时必须与 `Host` 同源（`http` + 同主机 + 同端口）。
fn is_same_origin(request: &Request) -> bool {
    let Some(origin) = request.header("origin") else {
        return true;
    };
    let origin = origin.trim();
    let Ok(origin_url) = url::Url::parse(origin) else {
        return false;
    };
    if origin_url.scheme() != "http"
        || !origin_url.username().is_empty()
        || origin_url.password().is_some()
        || origin_url.path() != "/"
        || origin_url.query().is_some()
        || origin_url.fragment().is_some()
    {
        return false;
    }
    let Some(host) = request.header("host") else {
        return false;
    };
    let host = host.trim();
    if host.is_empty()
        || host.chars().any(|ch| {
            ch.is_whitespace() || ch.is_control() || matches!(ch, '/' | '?' | '#' | '@' | '\\')
        })
    {
        return false;
    }
    let Ok(host_url) = url::Url::parse(&format!("http://{host}/")) else {
        return false;
    };
    let same_host = match (origin_url.host_str(), host_url.host_str()) {
        (Some(a), Some(b)) => a.eq_ignore_ascii_case(b),
        _ => false,
    };
    same_host && origin_url.port_or_known_default() == host_url.port_or_known_default()
}

/// `POST /api/invoke` 强制 `Content-Type: application/json`，阻止跨站简单请求（如 `text/plain`）伪造调用。
fn is_json_content_type(request: &Request) -> bool {
    let Some(value) = request.header("content-type") else {
        return false;
    };
    let media_type = value.split(';').next().unwrap_or_default().trim();
    media_type.eq_ignore_ascii_case("application/json")
}

#[derive(Debug, PartialEq, Eq)]
enum StaticPathError {
    BadRequest(&'static str),
    Forbidden(&'static str),
    NotFound,
}

/// 严格校验并解析静态资源路径：先拒绝 `..`、`\`、`:`、空字节与 Windows 盘符/UNC 前缀，
/// 再规范化并确认最终路径严格落在 `dist` 根目录以内。
fn resolve_static_path(dist: &Path, raw_path: &str) -> Result<PathBuf, StaticPathError> {
    if !raw_path.starts_with('/') {
        return Err(StaticPathError::BadRequest("非法请求路径"));
    }
    if raw_path.contains('\0')
        || raw_path.contains('\\')
        || raw_path.contains(':')
        || raw_path.starts_with("//")
    {
        return Err(StaticPathError::BadRequest("非法请求路径"));
    }
    let decoded = percent_decode_strict(raw_path).map_err(StaticPathError::BadRequest)?;
    if !decoded.starts_with('/')
        || decoded.starts_with("//")
        || decoded
            .chars()
            .any(|ch| ch == '\0' || ch == '\\' || ch == ':' || ch.is_control())
    {
        return Err(StaticPathError::BadRequest("非法请求路径"));
    }

    let trimmed = decoded.trim_start_matches('/');
    let mut segments = Vec::new();
    if !trimmed.is_empty() {
        let trimmed_end = trimmed.strip_suffix('/').unwrap_or(trimmed);
        for segment in trimmed_end.split('/') {
            if segment.is_empty() || segment == "." || segment == ".." {
                return Err(StaticPathError::BadRequest("禁止路径穿越"));
            }
            let mut comps = Path::new(segment).components();
            match (comps.next(), comps.next()) {
                (Some(Component::Normal(_)), None) => segments.push(segment),
                _ => return Err(StaticPathError::BadRequest("非法路径段")),
            }
        }
    }

    let dist_canon = std::fs::canonicalize(dist).map_err(|_| StaticPathError::NotFound)?;
    let mut candidate = dist_canon.clone();
    if segments.is_empty() {
        candidate.push("index.html");
    } else {
        for segment in &segments {
            candidate.push(segment);
        }
    }

    let resolved = if candidate.exists() {
        let canon = std::fs::canonicalize(&candidate).map_err(|_| StaticPathError::NotFound)?;
        if !canon.starts_with(&dist_canon) {
            return Err(StaticPathError::Forbidden("禁止访问目录外文件"));
        }
        if canon.is_dir() {
            let index = canon.join("index.html");
            let index_canon =
                std::fs::canonicalize(&index).map_err(|_| StaticPathError::NotFound)?;
            if !index_canon.starts_with(&dist_canon) {
                return Err(StaticPathError::Forbidden("禁止访问目录外文件"));
            }
            index_canon
        } else {
            canon
        }
    } else {
        // 前端是单页应用：合法的未知路由回落到 dist/index.html。
        let fallback = dist_canon.join("index.html");
        let fallback_canon =
            std::fs::canonicalize(&fallback).map_err(|_| StaticPathError::NotFound)?;
        if !fallback_canon.starts_with(&dist_canon) {
            return Err(StaticPathError::Forbidden("禁止访问目录外文件"));
        }
        fallback_canon
    };

    Ok(resolved)
}

/// 注入前端 web 桥标记与启动期报错收集；绝不向 HTML 写入 `PARINK_WEB_TOKEN`。
fn inject_web_bootstrap(html: &str) -> String {
    let injected = "<script>window.__PARINK_WEB__=true;window.__parinkErrors=[];(function(){var push=function(){try{window.__parinkErrors.push(Array.prototype.slice.call(arguments).map(function(item){return String(item&&item.stack||item)}).join(' '))}catch(e){}};window.addEventListener('error',function(event){push('error:',event.message||event.error)});window.addEventListener('unhandledrejection',function(event){push('rejection:',event.reason&&event.reason.message||event.reason)});var original=console.error.bind(console);console.error=function(){push.apply(null,['console.error:'].concat(Array.prototype.slice.call(arguments)));original.apply(null,arguments)}})();</script>";
    if let Some(pos) = html.find("<head>") {
        let mut out = html.to_owned();
        out.insert_str(pos + "<head>".len(), injected);
        out
    } else {
        format!("{injected}{html}")
    }
}

async fn serve(
    stream: TcpStream,
    app: tauri::AppHandle,
    token: String,
    dist: PathBuf,
    events: broadcast::Receiver<String>,
) -> std::io::Result<()> {
    handle_stream(stream, token, dist, events, move |cmd, args| {
        let app = app.clone();
        async move { crate::webserve_dispatch::dispatch(&app, &cmd, &args).await }
    })
    .await
}

async fn handle_stream<F, Fut>(
    mut stream: TcpStream,
    token: String,
    dist: PathBuf,
    mut events: broadcast::Receiver<String>,
    dispatch: F,
) -> std::io::Result<()>
where
    F: FnOnce(String, Value) -> Fut,
    Fut: Future<Output = Result<Value, String>>,
{
    let request = match read_request(&mut stream).await {
        Ok(Some(request)) => request,
        Ok(None) => return Ok(()),
        Err(ReadRequestError::HeadersTooLarge) => {
            return write_json(
                &mut stream,
                "431 Request Header Fields Too Large",
                &json!({"ok": false, "error": "请求头过大"}),
            )
            .await;
        }
        Err(ReadRequestError::PayloadTooLarge) => {
            return write_json(
                &mut stream,
                "413 Payload Too Large",
                &json!({"ok": false, "error": "请求体超过 32 MiB 上限"}),
            )
            .await;
        }
        Err(ReadRequestError::BadRequest(msg)) => {
            return write_json(
                &mut stream,
                "400 Bad Request",
                &json!({"ok": false, "error": msg}),
            )
            .await;
        }
        Err(ReadRequestError::Timeout) => {
            return write_json(
                &mut stream,
                "408 Request Timeout",
                &json!({"ok": false, "error": "请求读取超时"}),
            )
            .await;
        }
        Err(ReadRequestError::Io(error)) => return Err(error),
    };

    // 跨源请求直接 403，不反射通配 CORS，避免任意网页读写本机桥。
    if !is_same_origin(&request) {
        return write_json(
            &mut stream,
            "403 Forbidden",
            &json!({"ok": false, "error": "拒绝跨源请求"}),
        )
        .await;
    }

    // 预检/OPTIONS 在鉴权前干净返回 204（跨源 OPTIONS 已在上一步被 403 拦截）。
    if request.method == "OPTIONS" {
        return write_response_with_headers(
            &mut stream,
            "204 No Content",
            "text/plain",
            &[("Allow", "GET, POST, OPTIONS")],
            b"",
        )
        .await;
    }

    // 启用令牌时，所有接口与页面均需通过校验（支持 ?token=、Bearer、HttpOnly Cookie）。
    if !token_ok(&request, &token) {
        if request.path.starts_with("/api/") {
            return write_json(
                &mut stream,
                "401 Unauthorized",
                &json!({"ok": false, "error": "token 无效"}),
            )
            .await;
        }
        return write_response(
            &mut stream,
            "401 Unauthorized",
            "text/html; charset=utf-8",
            UNAUTHORIZED_HTML.as_bytes(),
        )
        .await;
    }

    match (request.method.as_str(), request.path.as_str()) {
        ("GET", "/api/health") => {
            write_json(
                &mut stream,
                "200 OK",
                &json!({"ok": true, "bridge": "parink"}),
            )
            .await
        }
        ("GET", "/api/events") => {
            let head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: keep-alive\r\n\r\n";
            stream.write_all(head.as_bytes()).await?;
            stream.write_all(b": connected\n\n").await?;
            stream.flush().await?;
            loop {
                let frame = tokio::select! {
                    received = events.recv() => match received {
                        Ok(frame) => frame,
                        Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                        Err(_) => break,
                    },
                    _ = tokio::time::sleep(Duration::from_secs(15)) => {
                        if stream.write_all(b": ping\n\n").await.is_err() {
                            break;
                        }
                        let _ = stream.flush().await;
                        continue;
                    }
                };
                let message = format!("data: {frame}\n\n");
                if stream.write_all(message.as_bytes()).await.is_err() {
                    break;
                }
                if stream.flush().await.is_err() {
                    break;
                }
            }
            Ok(())
        }
        ("POST", "/api/invoke") => {
            if !is_json_content_type(&request) {
                return write_json(
                    &mut stream,
                    "415 Unsupported Media Type",
                    &json!({"ok": false, "error": "Content-Type 必须为 application/json"}),
                )
                .await;
            }
            let parsed: Value = match serde_json::from_slice(&request.body) {
                Ok(value) => value,
                Err(error) => {
                    return write_json(
                        &mut stream,
                        "400 Bad Request",
                        &json!({"ok": false, "error": format!("请求体不是 JSON：{error}")}),
                    )
                    .await;
                }
            };
            let cmd = parsed
                .get("cmd")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_owned();
            if cmd.is_empty() {
                return write_json(
                    &mut stream,
                    "400 Bad Request",
                    &json!({"ok": false, "error": "缺少 cmd"}),
                )
                .await;
            }
            let args = parsed.get("args").cloned().unwrap_or(Value::Null);
            let result = dispatch(cmd, args).await;
            let payload = match result {
                Ok(data) => json!({"ok": true, "data": data}),
                Err(error) => json!({"ok": false, "error": error}),
            };
            write_json(&mut stream, "200 OK", &payload).await
        }
        ("GET", path) => {
            let target = match resolve_static_path(&dist, path) {
                Ok(target) => target,
                Err(StaticPathError::BadRequest(msg)) => {
                    return write_json(
                        &mut stream,
                        "400 Bad Request",
                        &json!({"ok": false, "error": msg}),
                    )
                    .await;
                }
                Err(StaticPathError::Forbidden(msg)) => {
                    return write_json(
                        &mut stream,
                        "403 Forbidden",
                        &json!({"ok": false, "error": msg}),
                    )
                    .await;
                }
                Err(StaticPathError::NotFound) => {
                    return write_json(
                        &mut stream,
                        "404 Not Found",
                        &json!({"ok": false, "error": "找不到静态文件"}),
                    )
                    .await;
                }
            };
            match tokio::fs::read(&target).await {
                Ok(body) => {
                    let is_html = target
                        .extension()
                        .and_then(|ext| ext.to_str())
                        .is_some_and(|ext| ext.eq_ignore_ascii_case("html"));
                    if is_html {
                        let text = String::from_utf8_lossy(&body);
                        let patched = inject_web_bootstrap(&text);
                        // 令牌校验通过后签发 HttpOnly; SameSite=Strict Cookie，
                        // 让浏览器加载同源 JS/CSS 子资源及后续请求无缝携带凭据，且不把令牌写进 HTML。
                        let set_cookie = if !token.is_empty()
                            && cookie_token(&request).as_deref() != Some(token.as_str())
                        {
                            Some(format!(
                                "{TOKEN_COOKIE_NAME}={}; HttpOnly; SameSite=Strict; Path=/",
                                percent_encode(&token)
                            ))
                        } else {
                            None
                        };
                        let mut extra = Vec::new();
                        if let Some(ref cookie) = set_cookie {
                            extra.push(("Set-Cookie", cookie.as_str()));
                        }
                        return write_response_with_headers(
                            &mut stream,
                            "200 OK",
                            "text/html; charset=utf-8",
                            &extra,
                            patched.as_bytes(),
                        )
                        .await;
                    }
                    let content_type = content_type_for(&target);
                    write_response(&mut stream, "200 OK", content_type, &body).await
                }
                Err(_) => {
                    write_json(
                        &mut stream,
                        "404 Not Found",
                        &json!({"ok": false, "error": "找不到静态文件"}),
                    )
                    .await
                }
            }
        }
        _ => {
            write_json(
                &mut stream,
                "405 Method Not Allowed",
                &json!({"ok": false, "error": "不支持的方法"}),
            )
            .await
        }
    }
}

fn content_type_for(path: &Path) -> &'static str {
    match path
        .extension()
        .and_then(|ext| ext.to_str())
        .unwrap_or_default()
        .to_ascii_lowercase()
        .as_str()
    {
        "html" => "text/html; charset=utf-8",
        "js" | "mjs" => "text/javascript; charset=utf-8",
        "css" => "text/css; charset=utf-8",
        "json" => "application/json; charset=utf-8",
        "svg" => "image/svg+xml",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "webp" => "image/webp",
        "woff2" => "font/woff2",
        "ico" => "image/x-icon",
        "wasm" => "application/wasm",
        _ => "application/octet-stream",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn request(query: &str, headers: &[(&str, &str)]) -> Request {
        Request {
            method: "POST".into(),
            path: "/api/invoke".into(),
            query: query.into(),
            headers: headers
                .iter()
                .map(|(key, value)| ((*key).to_owned(), (*value).to_owned()))
                .collect(),
            body: Vec::new(),
        }
    }

    async fn send_raw_http(raw: &str, token: &str, dist: PathBuf) -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
            .await
            .expect("bind loopback");
        let addr = listener.local_addr().expect("local addr");
        let token = token.to_owned();
        let (_tx, rx) = broadcast::channel::<String>(8);

        let server = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.expect("accept");
            handle_stream(stream, token, dist, rx, |cmd, _args| async move {
                Ok(json!({"echo": cmd}))
            })
            .await
            .expect("handle_stream");
        });

        let mut client = TcpStream::connect(addr).await.expect("connect");
        client.write_all(raw.as_bytes()).await.expect("write");
        client.shutdown().await.expect("shutdown");
        let mut resp = Vec::new();
        client.read_to_end(&mut resp).await.expect("read");
        server.await.expect("server join");
        String::from_utf8_lossy(&resp).into_owned()
    }

    #[test]
    fn token_accepts_query_bearer_and_cookie_and_rejects_wrong_secret() {
        assert!(token_ok(&request("token=abc", &[]), "abc"));
        assert!(token_ok(&request("token=a%26b%3Dc%2Bd", &[]), "a&b=c+d"));
        assert!(token_ok(
            &request("", &[("Authorization", "Bearer abc")]),
            "abc"
        ));
        assert!(token_ok(
            &request("", &[("Cookie", "other=1; parink_token=a%26b%3Dc")]),
            "a&b=c"
        ));
        assert!(!token_ok(&request("token=nope", &[]), "abc"));
        assert!(!token_ok(&request("", &[]), "abc"));
        // 空 token（显式关闭校验，仅本机）一律放行。
        assert!(token_ok(&request("", &[]), ""));
    }

    #[test]
    fn content_type_covers_frontend_assets() {
        assert_eq!(
            content_type_for(Path::new("a/index.html")),
            "text/html; charset=utf-8"
        );
        assert_eq!(
            content_type_for(Path::new("a/index.js")),
            "text/javascript; charset=utf-8"
        );
        assert_eq!(
            content_type_for(Path::new("a/index.css")),
            "text/css; charset=utf-8"
        );
        assert_eq!(content_type_for(Path::new("a/logo.png")), "image/png");
        assert_eq!(
            content_type_for(Path::new("a/data.bin")),
            "application/octet-stream"
        );
    }

    /// 只有回环地址才允许留空令牌；其余地址必须配令牌，否则拒绝启动。
    #[test]
    fn only_loopback_addresses_may_skip_the_token() {
        assert!(is_loopback("127.0.0.1:17650"));
        assert!(is_loopback("localhost:17650"));
        assert!(is_loopback("[::1]:17650"));
        assert!(!is_loopback("0.0.0.0:17650"));
        assert!(!is_loopback("192.168.1.10:17650"));
        assert!(!is_loopback("[::]:17650"));
        assert!(is_allowed_binding("127.0.0.1:17650", ""));
        assert!(is_allowed_binding("0.0.0.0:17650", "secret"));
        assert!(!is_allowed_binding("0.0.0.0:17650", ""));
        assert!(!is_allowed_binding("[::]:17650", ""));
    }

    #[test]
    fn resolve_static_path_rejects_traversal_windows_drives_unc_and_null_bytes() {
        let dir = tempfile::Builder::new()
            .prefix("parink-webserve-test-")
            .tempdir()
            .expect("tempdir");
        let dist = dir.path().join("dist");
        std::fs::create_dir_all(dist.join("assets")).expect("mkdir");
        std::fs::write(dist.join("index.html"), "<html><head></head></html>").expect("index");
        std::fs::write(dist.join("assets").join("app.js"), "console.log(1)").expect("js");
        std::fs::write(dir.path().join("secret.txt"), "top-secret").expect("secret");

        for bad in [
            "/../secret.txt",
            "/../../../../etc/passwd",
            "/%2e%2e/secret.txt",
            "/assets/../../secret.txt",
            "/assets/..%2f..%2fsecret.txt",
            "/C:/Windows/win.ini",
            "/C%3A/Windows/win.ini",
            "/c:/Users/test/gorp.db",
            "/\\\\server\\share\\file",
            "//server/share/file",
            "/assets\\app.js",
            "/assets%5capp.js",
            "/index.html%00.js",
            "relative-without-leading-slash",
        ] {
            let result = resolve_static_path(&dist, bad);
            assert!(
                matches!(
                    result,
                    Err(StaticPathError::BadRequest(_)) | Err(StaticPathError::Forbidden(_))
                ),
                "应拒绝非法路径 {bad:?}，实际得到 {result:?}"
            );
        }

        let dist_canon = std::fs::canonicalize(&dist).expect("canon");
        let root = resolve_static_path(&dist, "/").expect("root");
        assert_eq!(root, dist_canon.join("index.html"));
        let js = resolve_static_path(&dist, "/assets/app.js").expect("js");
        assert_eq!(js, dist_canon.join("assets").join("app.js"));
        // 合法 SPA 子路由回落到 dist/index.html。
        let spa = resolve_static_path(&dist, "/chat/42").expect("spa");
        assert_eq!(spa, dist_canon.join("index.html"));
    }

    #[test]
    fn same_origin_and_json_content_type_guards() {
        assert!(is_same_origin(&request("", &[])));
        assert!(is_same_origin(&request(
            "",
            &[
                ("Host", "127.0.0.1:17650"),
                ("Origin", "http://127.0.0.1:17650"),
            ]
        )));
        assert!(is_same_origin(&request(
            "",
            &[("Host", "[::1]:17650"), ("Origin", "http://[::1]:17650")]
        )));
        assert!(!is_same_origin(&request(
            "",
            &[("Host", "127.0.0.1:17650"), ("Origin", "https://evil.com")]
        )));
        assert!(!is_same_origin(&request(
            "",
            &[
                ("Host", "127.0.0.1:17650"),
                ("Origin", "http://127.0.0.1:3000"),
            ]
        )));
        assert!(!is_same_origin(&request(
            "",
            &[("Host", "127.0.0.1:17650"), ("Origin", "null")]
        )));
        assert!(!is_same_origin(&request(
            "",
            &[("Origin", "http://127.0.0.1:17650")]
        )));

        assert!(is_json_content_type(&request(
            "",
            &[("Content-Type", "application/json")]
        )));
        assert!(is_json_content_type(&request(
            "",
            &[("Content-Type", "application/json; charset=utf-8")]
        )));
        assert!(!is_json_content_type(&request(
            "",
            &[("Content-Type", "text/plain")]
        )));
        assert!(!is_json_content_type(&request("", &[])));
    }

    #[tokio::test]
    async fn http_unauthenticated_html_never_leaks_token_and_omits_wildcard_cors() {
        let dir = tempfile::Builder::new()
            .prefix("parink-webserve-auth-")
            .tempdir()
            .expect("tempdir");
        std::fs::write(
            dir.path().join("index.html"),
            "<!doctype html><html><head><title>Parink</title></head><body>ok</body></html>",
        )
        .expect("index");

        let secret = "super-secret-token-xyz";
        let unauth = send_raw_http(
            "GET / HTTP/1.1\r\nHost: 127.0.0.1:17650\r\n\r\n",
            secret,
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            unauth.starts_with("HTTP/1.1 401 Unauthorized\r\n"),
            "{unauth}"
        );
        assert!(!unauth.contains(secret), "未鉴权响应绝不能泄露令牌");
        assert!(!unauth.contains("__PARINK_TOKEN__"));
        assert!(!unauth.contains("Access-Control-Allow-Origin"));

        // 凭 ?token= 访问：返回 200 + HttpOnly Cookie，但 HTML 本身同样不注入服务端令牌。
        let authed = send_raw_http(
            &format!("GET /?token={secret} HTTP/1.1\r\nHost: 127.0.0.1:17650\r\n\r\n"),
            secret,
            dir.path().to_path_buf(),
        )
        .await;
        assert!(authed.starts_with("HTTP/1.1 200 OK\r\n"), "{authed}");
        assert!(authed.contains("Set-Cookie: parink_token="), "{authed}");
        assert!(authed.contains("HttpOnly; SameSite=Strict"), "{authed}");
        assert!(!authed.contains("Access-Control-Allow-Origin"));
        let (_, body) = authed.split_once("\r\n\r\n").expect("http split");
        assert!(body.contains("window.__PARINK_WEB__=true;"));
        assert!(!body.contains(secret), "HTML 正文不应回显服务端令牌");
        assert!(!body.contains("__PARINK_TOKEN__"));
    }

    #[tokio::test]
    async fn http_cross_origin_non_json_traversal_and_oversized_body_are_rejected() {
        let dir = tempfile::Builder::new()
            .prefix("parink-webserve-sec-")
            .tempdir()
            .expect("tempdir");
        std::fs::write(dir.path().join("index.html"), "<head></head>").expect("index");

        // 1. 跨源请求（含 OPTIONS 与 POST）统一 403，且无通配 CORS。
        let cross_post = send_raw_http(
            "POST /api/invoke HTTP/1.1\r\nHost: 127.0.0.1:17650\r\nOrigin: https://evil.example\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}",
            "",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            cross_post.starts_with("HTTP/1.1 403 Forbidden\r\n"),
            "{cross_post}"
        );
        assert!(!cross_post.contains("Access-Control-Allow-Origin"));

        let cross_opt = send_raw_http(
            "OPTIONS /api/invoke HTTP/1.1\r\nHost: 127.0.0.1:17650\r\nOrigin: https://evil.example\r\n\r\n",
            "secret",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            cross_opt.starts_with("HTTP/1.1 403 Forbidden\r\n"),
            "{cross_opt}"
        );

        // 2. 同源 OPTIONS 不被 401 拦下。
        let same_opt = send_raw_http(
            "OPTIONS /api/invoke HTTP/1.1\r\nHost: 127.0.0.1:17650\r\nOrigin: http://127.0.0.1:17650\r\n\r\n",
            "secret",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            same_opt.starts_with("HTTP/1.1 204 No Content\r\n"),
            "{same_opt}"
        );

        // 3. POST /api/invoke 拒绝 text/plain（415），接受同源 application/json（200）。
        let text_plain = send_raw_http(
            "POST /api/invoke HTTP/1.1\r\nHost: 127.0.0.1:17650\r\nOrigin: http://127.0.0.1:17650\r\nContent-Type: text/plain\r\nContent-Length: 14\r\n\r\n{\"cmd\":\"ping\"}",
            "",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            text_plain.starts_with("HTTP/1.1 415 Unsupported Media Type\r\n"),
            "{text_plain}"
        );

        let valid_json = send_raw_http(
            "POST /api/invoke HTTP/1.1\r\nHost: 127.0.0.1:17650\r\nOrigin: http://127.0.0.1:17650\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: 14\r\n\r\n{\"cmd\":\"ping\"}",
            "",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            valid_json.starts_with("HTTP/1.1 200 OK\r\n"),
            "{valid_json}"
        );
        assert!(valid_json.contains("\"echo\":\"ping\""), "{valid_json}");

        // 4. 静态文件目录穿越与 Windows 盘符路径即使无令牌也一律 400。
        let traversal = send_raw_http(
            "GET /../../../../etc/passwd HTTP/1.1\r\nHost: 127.0.0.1:17650\r\n\r\n",
            "",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            traversal.starts_with("HTTP/1.1 400 Bad Request\r\n"),
            "{traversal}"
        );

        let win_drive = send_raw_http(
            "GET /C:/Windows/win.ini HTTP/1.1\r\nHost: 127.0.0.1:17650\r\n\r\n",
            "",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            win_drive.starts_with("HTTP/1.1 400 Bad Request\r\n"),
            "{win_drive}"
        );

        // 5. 超大 Content-Length 返回 413。
        let huge = send_raw_http(
            &format!(
                "POST /api/invoke HTTP/1.1\r\nHost: 127.0.0.1:17650\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n",
                MAX_BODY_BYTES + 1
            ),
            "",
            dir.path().to_path_buf(),
        )
        .await;
        assert!(
            huge.starts_with("HTTP/1.1 413 Payload Too Large\r\n"),
            "{huge}"
        );
    }
}
