//! 托盘图标：桌面端关窗后缩到托盘，托盘里既能唤起窗口，也能唤起网页版。
//!
//! 网页地址取自 web 桥的环境变量（`PARINK_WEB_ADDR` / `PARINK_WEB_TOKEN`）；
//! 没开桥或配置被 web 桥拒绝时返回 `None`。

use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, TrayIconBuilder, TrayIconEvent};
use tauri::Manager;

const TRAY_ID: &str = "parink-tray";

/// 网页版地址；没开桥或被 web 桥安全策略拒绝时返回 `None`。
pub fn web_url() -> Option<String> {
    let addr = std::env::var("PARINK_WEB_ADDR").ok();
    let token = std::env::var("PARINK_WEB_TOKEN").ok();
    web_url_from(addr.as_deref(), token.as_deref())
}

pub(crate) fn web_url_from(addr: Option<&str>, token: Option<&str>) -> Option<String> {
    let addr = addr?.trim();
    let token = token.unwrap_or_default().trim();
    if !crate::webserve::is_allowed_binding(addr, token) {
        return None;
    }
    if addr.chars().any(|ch| {
        ch.is_whitespace() || ch.is_control() || matches!(ch, '/' | '?' | '#' | '@' | '\\')
    }) {
        return None;
    }
    let (raw_host, port_str) = addr.rsplit_once(':')?;
    if raw_host.is_empty() || port_str.parse::<u16>().is_err() {
        return None;
    }
    let host = if let Some(port) = addr.strip_prefix("0.0.0.0:") {
        format!("127.0.0.1:{port}")
    } else if let Some(port) = addr.strip_prefix("[::]:") {
        format!("[::1]:{port}")
    } else {
        addr.to_owned()
    };
    let built = if token.is_empty() {
        format!("http://{host}/")
    } else {
        format!(
            "http://{host}/?token={}",
            crate::webserve::percent_encode(token)
        )
    };
    let parsed = url::Url::parse(&built).ok()?;
    if parsed.scheme() != "http" || parsed.host().is_none() || parsed.path() != "/" {
        return None;
    }
    Some(built)
}

fn is_safe_browser_url(url: &str) -> bool {
    if url.chars().any(|ch| ch.is_control() || ch.is_whitespace()) {
        return false;
    }
    match url::Url::parse(url) {
        Ok(parsed) => matches!(parsed.scheme(), "http" | "https") && parsed.host().is_some(),
        Err(_) => false,
    }
}

fn show_window(app: &tauri::AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

fn open_browser(url: &str) {
    if !is_safe_browser_url(url) {
        eprintln!("[tray] 拒绝打开非法 URL");
        return;
    }
    #[cfg(windows)]
    {
        // 直接调用 rundll32（不经 cmd.exe），避免 `&` / `|` / `^` / `%` 等 shell 元字符注入。
        let _ = std::process::Command::new("rundll32")
            .args(["url.dll,FileProtocolHandler", url])
            .spawn();
    }
    #[cfg(target_os = "macos")]
    {
        let _ = std::process::Command::new("open").arg(url).spawn();
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        let _ = std::process::Command::new("xdg-open").arg(url).spawn();
    }
}

pub fn setup(app: &tauri::AppHandle) -> tauri::Result<()> {
    let open_window =
        MenuItem::with_id(app, "open-window", "打开 Parink 窗口", true, None::<&str>)?;
    let open_web = MenuItem::with_id(app, "open-web", "在浏览器打开", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "退出 Parink", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&open_window, &open_web, &quit])?;

    let mut builder = TrayIconBuilder::with_id(TRAY_ID)
        .tooltip("Parink")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id.as_ref() {
            "open-window" => show_window(app),
            "open-web" => match web_url() {
                Some(url) => open_browser(&url),
                None => {
                    show_window(app);
                    eprintln!("[tray] 网页版未开启：需配置 PARINK_WEB_ADDR（非回环地址还需配置 PARINK_WEB_TOKEN）");
                }
            },
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            // 左键双击唤起桌面窗口；单击不动作，右键出菜单（菜单里能开网页版）。
            if let TrayIconEvent::DoubleClick {
                button: MouseButton::Left,
                ..
            } = event
            {
                show_window(tray.app_handle());
            }
        });

    if let Ok(icon) = tauri::image::Image::from_bytes(include_bytes!("../icons/32x32.png")) {
        builder = builder.icon(icon.to_owned());
    }
    builder.build(app)?;
    Ok(())
}

/// 关窗改成缩到托盘（托盘常驻，网页版才一直可用）。
pub fn hide_on_close(window: &tauri::WebviewWindow) {
    let handle = window.clone();
    window.on_window_event(move |event| {
        if let tauri::WindowEvent::CloseRequested { api, .. } = event {
            api.prevent_close();
            let _ = handle.hide();
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn web_url_encodes_token_and_trims_whitespace() {
        assert_eq!(
            web_url_from(Some(" 127.0.0.1:17650 "), Some(" a&calc|b=c+d%20 ")).as_deref(),
            Some("http://127.0.0.1:17650/?token=a%26calc%7Cb%3Dc%2Bd%2520")
        );
        // 空白令牌等同未设置令牌，回环地址允许无 token 启动。
        assert_eq!(
            web_url_from(Some("127.0.0.1:17650"), Some("   ")).as_deref(),
            Some("http://127.0.0.1:17650/")
        );
    }

    #[test]
    fn web_url_rewrites_wildcard_ipv4_and_ipv6_hosts() {
        assert_eq!(
            web_url_from(Some("0.0.0.0:17650"), Some("secret")).as_deref(),
            Some("http://127.0.0.1:17650/?token=secret")
        );
        assert_eq!(
            web_url_from(Some("[::]:17650"), Some("secret")).as_deref(),
            Some("http://[::1]:17650/?token=secret")
        );
    }

    #[test]
    fn web_url_returns_none_for_tokenless_non_loopback_or_invalid_addr() {
        assert_eq!(web_url_from(Some("0.0.0.0:17650"), None), None);
        assert_eq!(web_url_from(Some("0.0.0.0:17650"), Some("   ")), None);
        assert_eq!(web_url_from(Some("[::]:17650"), None), None);
        assert_eq!(web_url_from(Some("192.168.1.10:17650"), Some("")), None);
        assert_eq!(web_url_from(None, Some("secret")), None);
        assert_eq!(web_url_from(Some("   "), Some("secret")), None);
        // 含 shell 元字符的非法端口会被直接拒绝。
        assert_eq!(web_url_from(Some("127.0.0.1:17650&calc"), Some("ok")), None);
    }

    #[test]
    fn safe_browser_url_rejects_non_http_and_control_chars() {
        assert!(is_safe_browser_url("http://127.0.0.1:17650/?token=a%26b"));
        assert!(!is_safe_browser_url("file:///C:/Windows/win.ini"));
        assert!(!is_safe_browser_url("javascript:alert(1)"));
        assert!(!is_safe_browser_url("http://127.0.0.1:17650/\ncalc"));
    }
}
