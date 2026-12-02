pub mod cinemeta;
pub mod gateway;

use std::sync::OnceLock;
#[cfg(not(target_arch = "wasm32"))]
use std::time::Duration;

/// One shared HTTP client (connection reuse keeps scrolling smooth).
pub fn http() -> &'static reqwest::Client {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    C.get_or_init(|| {
        let b = reqwest::Client::builder();
        #[cfg(not(target_arch = "wasm32"))]
        let b = b.connect_timeout(Duration::from_secs(6)).timeout(Duration::from_secs(60)).user_agent("Aurel");
        b.build().expect("http client")
    })
}
