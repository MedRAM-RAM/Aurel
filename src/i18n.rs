//! Languages. The app follows the phone's language until the user picks one in Settings.
//! English is the source: `i18n/keys.txt` lists every text (one per line) and `i18n/<code>.txt` holds the
//! translations as `N|text`, N being the line number in keys.txt. A missing translation shows the English text.

use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Mutex, OnceLock};

pub struct Lang {
    pub code: &'static str,
    /// Name in its own language, as shown in the language picker.
    pub name: &'static str,
    pub rtl: bool,
    source: &'static str,
}

pub const LANGS: &[Lang] = &[
    Lang { code: "en", name: "English", rtl: false, source: "" },
    Lang { code: "ar", name: "العربية", rtl: true, source: include_str!("../i18n/ar.txt") },
    Lang { code: "es", name: "Español", rtl: false, source: include_str!("../i18n/es.txt") },
    Lang { code: "fr", name: "Français", rtl: false, source: include_str!("../i18n/fr.txt") },
    Lang { code: "de", name: "Deutsch", rtl: false, source: include_str!("../i18n/de.txt") },
    Lang { code: "pt", name: "Português", rtl: false, source: include_str!("../i18n/pt.txt") },
    Lang { code: "ru", name: "Русский", rtl: false, source: include_str!("../i18n/ru.txt") },
    Lang { code: "tr", name: "Türkçe", rtl: false, source: include_str!("../i18n/tr.txt") },
    Lang { code: "zh", name: "简体中文", rtl: false, source: include_str!("../i18n/zh.txt") },
    Lang { code: "ja", name: "日本語", rtl: false, source: include_str!("../i18n/ja.txt") },
    Lang { code: "ko", name: "한국어", rtl: false, source: include_str!("../i18n/ko.txt") },
    Lang { code: "hi", name: "हिन्दी", rtl: false, source: include_str!("../i18n/hi.txt") },
    Lang { code: "id", name: "Bahasa Indonesia", rtl: false, source: include_str!("../i18n/id.txt") },
    Lang { code: "it", name: "Italiano", rtl: false, source: include_str!("../i18n/it.txt") },
    Lang { code: "fa", name: "فارسی", rtl: true, source: include_str!("../i18n/fa.txt") },
    Lang { code: "ur", name: "اردو", rtl: true, source: include_str!("../i18n/ur.txt") },
];

const KEYS: &str = include_str!("../i18n/keys.txt");

static CURRENT: AtomicUsize = AtomicUsize::new(0);

type Table = HashMap<&'static str, &'static str>;

fn tables() -> &'static Mutex<HashMap<usize, &'static Table>> {
    static T: OnceLock<Mutex<HashMap<usize, &'static Table>>> = OnceLock::new();
    T.get_or_init(|| Mutex::new(HashMap::new()))
}

fn keys() -> &'static Vec<&'static str> {
    static K: OnceLock<Vec<&'static str>> = OnceLock::new();
    K.get_or_init(|| KEYS.lines().collect())
}

fn table(idx: usize) -> &'static Table {
    let mut all = tables().lock().unwrap();
    if let Some(t) = all.get(&idx) {
        return t;
    }
    let keys = keys();
    let mut t: Table = HashMap::new();
    for line in LANGS[idx].source.lines() {
        if let Some((n, text)) = line.split_once('|') {
            if let Some(key) = n.parse::<usize>().ok().and_then(|n| keys.get(n.wrapping_sub(1))) {
                if !text.is_empty() {
                    t.insert(*key, text);
                }
            }
        }
    }
    let leaked: &'static Table = Box::leak(Box::new(t));
    all.insert(idx, leaked);
    leaked
}

/// The language for a setting value: a code like "fr", or "system" (the phone's language, English if unknown).
pub fn resolve(setting: &str, system_tag: &str) -> usize {
    let want = if setting == "system" { system_tag } else { setting };
    let want = want.to_ascii_lowercase();
    let base = want.split(['-', '_']).next().unwrap_or("en");
    LANGS.iter().position(|l| l.code == base).unwrap_or(0)
}

pub fn set_language(idx: usize) {
    CURRENT.store(idx.min(LANGS.len() - 1), Ordering::Relaxed);
}

/// The text in the current language; the English text itself when there is no translation.
pub fn t(en: &'static str) -> &'static str {
    let idx = CURRENT.load(Ordering::Relaxed);
    if idx == 0 {
        return en;
    }
    table(idx).get(en).copied().unwrap_or(en)
}

/// "Season 3" in the current language.
pub fn season(n: i64) -> String {
    t("Season {n}").replace("{n}", &n.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_language_covers_every_text_in_order() {
        let keys = keys();
        assert_eq!(keys.len(), 106);
        for l in LANGS.iter().skip(1) {
            let lines: Vec<&str> = l.source.lines().collect();
            assert_eq!(lines.len(), keys.len(), "{}: line count", l.code);
            for (i, line) in lines.iter().enumerate() {
                let (n, text) = line.split_once('|').unwrap_or_else(|| panic!("{}: line {} has no number", l.code, i + 1));
                assert_eq!(n.parse::<usize>().unwrap(), i + 1, "{}: numbering at line {}", l.code, i + 1);
                assert!(!text.trim().is_empty(), "{}: empty text at line {}", l.code, i + 1);
                // placeholders must survive translation
                assert_eq!(keys[i].contains("{n}"), text.contains("{n}"), "{}: {{n}} at line {}", l.code, i + 1);
            }
        }
    }

    #[test]
    fn picks_the_phone_language() {
        assert_eq!(LANGS[resolve("system", "fr-FR")].code, "fr");
        assert_eq!(LANGS[resolve("system", "zh-Hans-CN")].code, "zh");
        assert_eq!(LANGS[resolve("system", "xx")].code, "en");
        assert_eq!(LANGS[resolve("ar", "en")].code, "ar");
    }
}
