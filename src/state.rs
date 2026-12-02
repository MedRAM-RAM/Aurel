//! The pairing with a server, kept in the app's private files.

use serde::{Deserialize, Serialize};
use std::path::PathBuf;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Pairing {
    pub host: String,
    pub port: u16,
    pub key: String,
}

impl Pairing {
    /// Base address of the server gateway, with the secret key.
    pub fn base(&self) -> String {
        format!("http://{}:{}/{}", self.host, self.port, self.key)
    }

    /// Reads an `aurel://pair?host=..&port=..&key=..` link (what the server shows).
    pub fn from_link(link: &str) -> Option<Pairing> {
        let q = link.trim().split_once('?')?.1;
        let (mut host, mut port, mut key) = (None, 7071u16, None);
        for part in q.split('&') {
            let (k, v) = part.split_once('=')?;
            let v = urlencoding::decode(v).ok()?.into_owned();
            match k {
                "host" => host = Some(v),
                "port" => port = v.parse().ok()?,
                "key" => key = Some(v),
                _ => {}
            }
        }
        let (host, key) = (host?, key?);
        let host_ok = !host.is_empty() && host.chars().all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == ':');
        let key_ok = key.len() >= 16 && key.chars().all(|c| c.is_ascii_hexdigit());
        (host_ok && key_ok).then_some(Pairing { host, port, key })
    }
}

pub fn dir() -> PathBuf {
    #[cfg(target_os = "android")]
    {
        PathBuf::from("/data/data/com.aurel.app/files")
    }
    #[cfg(target_arch = "wasm32")]
    {
        // The browser preview has no files: reads and writes simply fail (nothing is kept).
        PathBuf::from("/aurel-preview")
    }
    #[cfg(not(any(target_os = "android", target_arch = "wasm32")))]
    {
        std::env::temp_dir().join("aurel")
    }
}

pub fn load() -> Option<Pairing> {
    let s = std::fs::read_to_string(dir().join("pairing.json")).ok()?;
    serde_json::from_str(&s).ok()
}

pub fn save(p: Option<&Pairing>) {
    let d = dir();
    let _ = std::fs::create_dir_all(&d);
    let f = d.join("pairing.json");
    match p {
        Some(p) => {
            if let Ok(s) = serde_json::to_string(p) {
                let _ = std::fs::write(f, s);
            }
        }
        None => {
            let _ = std::fs::remove_file(f);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_the_server_link() {
        let p = Pairing::from_link("aurel://pair?host=192.168.1.20&port=7071&key=0123456789abcdef0123456789abcdef").unwrap();
        assert_eq!(p.host, "192.168.1.20");
        assert_eq!(p.port, 7071);
        assert_eq!(p.base(), "http://192.168.1.20:7071/0123456789abcdef0123456789abcdef");
    }

    #[test]
    fn refuses_bad_links() {
        assert!(Pairing::from_link("aurel://pair?host=1.2.3.4&key=short").is_none());
        assert!(Pairing::from_link("aurel://pair?host=evil/path&key=0123456789abcdef0123").is_none());
        assert!(Pairing::from_link("nothing").is_none());
    }
}
