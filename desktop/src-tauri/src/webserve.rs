//! 本机 web 桥：让浏览器里的前端用同一套命令跑真实后端。
//!
//! 只监听 `127.0.0.1`，由环境变量开启（默认关闭）：
//! - `PARINK_WEB_ADDR`：监听地址，例如 `127.0.0.1:17650`；不设则不启动。
//! - `PARINK_WEB_TOKEN`：访问令牌，请求需带 `?token=` 或 `Authorization: Bearer <token>`；留空表示不校验（仅限本机）。
//! - `PARINK_WEB_DIST`：前端静态目录，默认 `desktop/dist`。
//!
//! 端点：
//! - `POST /api/invoke`：`{"cmd": "...", "args": {...}}` → `{"ok": true, "data": ...}` / `{"ok": false, "error": "..."}`
//! - `GET /api/events`：SSE，转发 `generation` / `parink:log` / `plugin-notice` 三个事件
//! - `GET /api/health`：探活
//! - `GET /*`：静态文件（前端构建产物）

use std::path::{Path, PathBuf};
use std::time::Duration;

use serde_json::{json, Value};
use tauri::Listener;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::broadcast;

/// 转发给浏览器的事件名（与 `api.ts` 里的 `listen` 对应）。
const EVENT_NAMES: [&str; 3] = ["generation", "parink:log", "plugin-notice"];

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
    if token.is_empty() && !is_loopback(&addr) {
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
        let runtime = match tokio::runtime::Builder::new_current_thread()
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
                let events = match receiver.lock() {
                    Ok(receiver) => receiver.resubscribe(),
                    Err(_) => return,
                };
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
fn is_loopback(addr: &str) -> bool {
    let host = match addr.rsplit_once(':') {
        Some((host, _port)) => host.trim_start_matches('[').trim_end_matches(']'),
        None => addr,
    };
    match host.parse::<std::net::IpAddr>() {
        Ok(ip) => ip.is_loopback(),
        Err(_) => host.eq_ignore_ascii_case("localhost"),
    }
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

async fn read_request(stream: &mut TcpStream) -> std::io::Result<Option<Request>> {
    let mut buffer = Vec::new();
    let mut chunk = [0u8; 8192];
    let head_end = loop {
        if let Some(pos) = find(&buffer, b"\r\n\r\n") {
            break pos;
        }
        let read = stream.read(&mut chunk).await?;
        if read == 0 {
            return Ok(None);
        }
        buffer.extend_from_slice(&chunk[..read]);
        if buffer.len() > 16 * 1024 * 1024 {
            return Err(std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                "请求头过大",
            ));
        }
    };
    let head = String::from_utf8_lossy(&buffer[..head_end]).to_string();
    let mut lines = head.split("\r\n");
    let request_line = lines.next().unwrap_or_default();
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or_default().to_owned();
    let target = parts.next().unwrap_or("/").to_owned();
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
    let mut body = buffer[head_end + 4..].to_vec();
    let length: usize = headers
        .iter()
        .find(|(key, _)| key.eq_ignore_ascii_case("content-length"))
        .and_then(|(_, value)| value.parse().ok())
        .unwrap_or(0);
    while body.len() < length {
        let read = stream.read(&mut chunk).await?;
        if read == 0 {
            break;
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

async fn write_response(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &[u8],
) -> std::io::Result<()> {
    let head = format!(
        "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(head.as_bytes()).await?;
    stream.write_all(body).await?;
    stream.flush().await
}

async fn write_json(stream: &mut TcpStream, status: &str, value: &Value) -> std::io::Result<()> {
    let body = serde_json::to_vec(value).unwrap_or_else(|_| b"{}".to_vec());
    write_response(stream, status, "application/json; charset=utf-8", &body).await
}

fn token_ok(request: &Request, token: &str) -> bool {
    if token.is_empty() {
        return true; // 只监听本机，留空即不校验
    }
    if let Some(bearer) = request.header("authorization") {
        if let Some(rest) = bearer.strip_prefix("Bearer ") {
            if rest.trim() == token {
                return true;
            }
        }
    }
    request.query.split('&').any(|pair| {
        let Some((key, value)) = pair.split_once('=') else {
            return false;
        };
        key == "token" && value == token
    })
}

async fn serve(
    mut stream: TcpStream,
    app: tauri::AppHandle,
    token: String,
    dist: PathBuf,
    mut events: broadcast::Receiver<String>,
) -> std::io::Result<()> {
    let Some(request) = read_request(&mut stream).await? else {
        return Ok(());
    };
    // 只校验 API：静态资源是页面自己的 JS/CSS，浏览器请求不会带 token；
    // 页面 HTML 里已经把 token 注入给前端，真正的数据命令仍然要凭它。
    if request.path.starts_with("/api/") && !token_ok(&request, &token) {
        return write_json(
            &mut stream,
            "401 Unauthorized",
            &json!({"error": "token 无效"}),
        )
        .await;
    }
    match (request.method.as_str(), request.path.as_str()) {
        ("OPTIONS", _) => write_response(&mut stream, "204 No Content", "text/plain", b"").await,
        ("GET", "/api/health") => {
            write_json(
                &mut stream,
                "200 OK",
                &json!({"ok": true, "bridge": "parink"}),
            )
            .await
        }
        ("GET", "/api/events") => {
            let head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-store\r\nConnection: keep-alive\r\nAccess-Control-Allow-Origin: *\r\n\r\n";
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
                .unwrap_or_default();
            if cmd.is_empty() {
                return write_json(
                    &mut stream,
                    "400 Bad Request",
                    &json!({"ok": false, "error": "缺少 cmd"}),
                )
                .await;
            }
            let args = parsed.get("args").cloned().unwrap_or(Value::Null);
            let result = crate::webserve_dispatch::dispatch(&app, cmd, &args).await;
            let payload = match result {
                Ok(data) => json!({"ok": true, "data": data}),
                Err(error) => json!({"ok": false, "error": error}),
            };
            write_json(&mut stream, "200 OK", &payload).await
        }
        ("GET", path) => {
            let relative = path.trim_start_matches('/');
            let relative = if relative.is_empty() {
                "index.html"
            } else {
                relative
            };
            let target = dist.join(relative);
            let target = if target.is_dir() {
                target.join("index.html")
            } else if target.exists() {
                target
            } else {
                // 前端是单页应用：未知路径回落到 index.html。
                dist.join("index.html")
            };
            match tokio::fs::read(&target).await {
                Ok(body) => {
                    let is_html = target
                        .extension()
                        .and_then(|ext| ext.to_str())
                        .is_some_and(|ext| ext.eq_ignore_ascii_case("html"));
                    if is_html {
                        // 让前端知道「这是 web 桥、要真数据」，并把令牌带进页面，
                        // 免得用户手动拼 ?token= 才能继续用事件流。
                        let text = String::from_utf8_lossy(&body).to_string();
                        // 顺带收集前端启动期的报错：浏览器里没控制台可看时，
                        // 重新打开页面再用 window.__parinkErrors 就能取到底层原因。
                        let injected = format!(
                            "<script>window.__PARINK_WEB__=true;window.__PARINK_TOKEN__={};window.__parinkErrors=[];(function(){{var push=function(){{try{{window.__parinkErrors.push(Array.prototype.slice.call(arguments).map(function(item){{return String(item&&item.stack||item)}}).join(' '))}}catch(e){{}}}};window.addEventListener('error',function(event){{push('error:',event.message||event.error)}});window.addEventListener('unhandledrejection',function(event){{push('rejection:',event.reason&&event.reason.message||event.reason)}});var original=console.error.bind(console);console.error=function(){{push.apply(null,['console.error:'].concat(Array.prototype.slice.call(arguments)));original.apply(null,arguments)}}}})();</script>",
                            serde_json::to_string(&token).unwrap_or_else(|_| "\"\"".into())
                        );
                        let patched = if let Some(pos) = text.find("<head>") {
                            let mut out = text.clone();
                            out.insert_str(pos + "<head>".len(), &injected);
                            out
                        } else {
                            format!("{injected}{text}")
                        };
                        return write_response(
                            &mut stream,
                            "200 OK",
                            "text/html; charset=utf-8",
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
                        &json!({"error": format!("找不到静态文件：{}", target.display())}),
                    )
                    .await
                }
            }
        }
        _ => {
            write_json(
                &mut stream,
                "405 Method Not Allowed",
                &json!({"error": "不支持的方法"}),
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

    fn request(query: &str, header: Option<(&str, &str)>) -> Request {
        Request {
            method: "POST".into(),
            path: "/api/invoke".into(),
            query: query.into(),
            headers: header
                .map(|(key, value)| vec![(key.to_owned(), value.to_owned())])
                .unwrap_or_default(),
            body: Vec::new(),
        }
    }

    #[test]
    fn token_accepts_query_and_bearer_and_rejects_wrong_secret() {
        assert!(token_ok(&request("token=abc", None), "abc"));
        assert!(token_ok(
            &request("", Some(("Authorization", "Bearer abc"))),
            "abc"
        ));
        assert!(!token_ok(&request("token=nope", None), "abc"));
        assert!(!token_ok(&request("", None), "abc"));
        // 空 token（显式关闭校验，仅本机）一律放行。
        assert!(token_ok(&request("", None), ""));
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
    }
}
