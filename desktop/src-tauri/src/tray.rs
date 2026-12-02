//! 托盘图标：桌面端关窗后缩到托盘，托盘里既能唤起窗口，也能唤起网页版。
//!
//! 网页地址取自 web 桥的环境变量（`PARINK_WEB_ADDR` / `PARINK_WEB_TOKEN`）；
//! 没开桥时「在浏览器打开」会提示先去设置里开。

use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, TrayIconBuilder, TrayIconEvent};
use tauri::Manager;

const TRAY_ID: &str = "parink-tray";

/// 网页版地址；没开桥返回 None。
pub fn web_url() -> Option<String> {
    let addr = std::env::var("PARINK_WEB_ADDR").ok()?;
    let addr = addr.trim();
    if addr.is_empty() {
        return None;
    }
    let token = std::env::var("PARINK_WEB_TOKEN").unwrap_or_default();
    let host = if addr.starts_with("0.0.0.0:") {
        addr.replacen("0.0.0.0:", "127.0.0.1:", 1)
    } else {
        addr.to_owned()
    };
    Some(if token.trim().is_empty() {
        format!("http://{host}/")
    } else {
        format!("http://{host}/?token={token}")
    })
}

fn show_window(app: &tauri::AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

fn open_browser(url: &str) {
    #[cfg(windows)]
    {
        // 不引额外依赖：交给系统默认浏览器。
        let _ = std::process::Command::new("cmd")
            .args(["/c", "start", "", url])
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
                    if let Some(window) = app.get_webview_window("main") {
                        let _ = window.eval(
                            "window.dispatchEvent(new CustomEvent('parink-notice',{detail:'网页版未开启：设置 → 通用里打开后端的本机 web 桥再试'}))",
                        );
                    }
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
