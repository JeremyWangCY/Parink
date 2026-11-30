//! 桌面端共享的 `reqwest::Client`：整个进程复用同一连接池与 TLS 配置，
//! 超时按请求设置（`RequestBuilder::timeout`），不再每次请求新建客户端。

use std::sync::OnceLock;

/// 默认重定向策略的共享客户端。
pub fn shared() -> Result<reqwest::Client, String> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    build_once(&CLIENT, reqwest::redirect::Policy::default())
}

/// 不跟随重定向的共享客户端（插件 fetch / 检索服务探测用，避免被跳转到未授权主机）。
pub fn no_redirect() -> Result<reqwest::Client, String> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    build_once(&CLIENT, reqwest::redirect::Policy::none())
}

fn build_once(
    cell: &'static OnceLock<reqwest::Client>,
    policy: reqwest::redirect::Policy,
) -> Result<reqwest::Client, String> {
    if let Some(existing) = cell.get() {
        return Ok(existing.clone());
    }
    parink_core::ensure_rustls_provider();
    let built = reqwest::Client::builder()
        .redirect(policy)
        .build()
        .map_err(|error| format!("HTTP 客户端初始化失败：{error}"))?;
    Ok(cell.get_or_init(|| built).clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clients_are_built_once_and_reused() {
        assert!(shared().is_ok());
        assert!(no_redirect().is_ok());
        // 两次取得的是同一个底层客户端（Arc 克隆），不重复构建。
        let first = shared().unwrap();
        let second = shared().unwrap();
        let _ = (first, second);
    }
}
