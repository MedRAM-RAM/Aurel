//! The user's choices, kept in the app's private files next to the pairing.

use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// "dark" | "light" | "system"
    pub theme: String,
    /// "cyan" | "violet" | "green" | "rose" | "amber"
    pub accent: String,
    /// "s" | "m" | "l"
    pub poster: String,
    /// "system" or a language code from `i18n::LANGS`
    pub lang: String,
    /// Ask which episodes to download when adding a series.
    pub ask_episodes: bool,
    /// What to download when not asking: 0 whole series, 1 latest season, 2 future, 3 missing, 4 first season.
    pub default_monitor: u8,
    pub hide_library: bool,
    /// Seconds between refreshes of the Downloads screen.
    pub refresh_secs: u8,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            theme: "dark".into(),
            accent: "cyan".into(),
            poster: "m".into(),
            lang: "system".into(),
            ask_episodes: true,
            default_monitor: 0,
            hide_library: false,
            refresh_secs: 3,
        }
    }
}

impl Settings {
    pub fn load() -> Settings {
        std::fs::read_to_string(crate::state::dir().join("settings.json"))
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default()
    }

    pub fn save(&self) {
        let d = crate::state::dir();
        let _ = std::fs::create_dir_all(&d);
        if let Ok(s) = serde_json::to_string(self) {
            let _ = std::fs::write(d.join("settings.json"), s);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_fields_fall_back_to_defaults() {
        let s: Settings = serde_json::from_str(r#"{"theme":"light"}"#).unwrap();
        assert_eq!(s.theme, "light");
        assert_eq!(s.accent, "cyan");
        assert!(s.ask_episodes);
    }
}
