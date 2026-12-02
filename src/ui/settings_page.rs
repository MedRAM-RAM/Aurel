//! Settings: appearance, language, general behavior, the server and about.

use super::icons::{Icon, I};
use super::Ctx;
use crate::i18n::{self, t};
use dioxus::prelude::*;

#[component]
pub fn SettingsPage() -> Element {
    let mut ctx = use_context::<Ctx>();
    let s = ctx.settings.read().clone();
    let lang_name = if s.lang == "system" { t("System").to_string() } else { i18n::LANGS.iter().find(|l| l.code == s.lang).map(|l| l.name.to_string()).unwrap_or_default() };
    let server = ctx.pairing.read().as_ref().map(|p| format!("{}:{}", p.host, p.port));

    let themes = [("system", t("System")), ("dark", t("Dark")), ("light", t("Light"))];
    let accents = [("cyan", t("Cyan")), ("violet", t("Violet")), ("green", t("Green")), ("rose", t("Rose")), ("amber", t("Amber"))];
    let sizes = [("s", t("Small")), ("m", t("Medium")), ("l", t("Large"))];
    let choices = [t("Whole series"), t("Latest season"), t("Future episodes"), t("Missing episodes"), t("First season")];
    let refresh = [2u8, 3, 5, 10];

    rsx! {
        div { class: "page", role: "dialog", "aria-modal": "true", "aria-label": t("Settings"),
            header { class: "page-top",
                button { class: "icon-btn flip", "aria-label": t("Back"), onclick: move |_| ctx.settings_open.set(false), Icon { i: I::Back } }
                h1 { class: "page-title", {t("Settings")} }
            }

            section { class: "group",
                h2 { class: "group-title", {t("Appearance")} }
                div { class: "card flat",
                    div { class: "setting",
                        span { class: "setting-label", {t("Theme")} }
                        div { class: "segmented", role: "radiogroup",
                            for (v , label) in themes {
                                button {
                                    role: "radio",
                                    "aria-checked": if s.theme == v { "true" } else { "false" },
                                    class: if s.theme == v { "seg on" } else { "seg" },
                                    onclick: move |_| ctx.update(|x| x.theme = v.to_string()),
                                    "{label}"
                                }
                            }
                        }
                    }
                    div { class: "setting",
                        span { class: "setting-label", {t("Accent color")} }
                        div { class: "swatches", role: "radiogroup",
                            for (v , label) in accents {
                                button {
                                    role: "radio",
                                    "aria-checked": if s.accent == v { "true" } else { "false" },
                                    "aria-label": "{label}",
                                    title: "{label}",
                                    class: if s.accent == v { "swatch on" } else { "swatch" },
                                    "data-swatch": "{v}",
                                    onclick: move |_| ctx.update(|x| x.accent = v.to_string()),
                                    if s.accent == v { Icon { i: I::Check, size: 18 } }
                                }
                            }
                        }
                    }
                    div { class: "setting",
                        span { class: "setting-label", {t("Poster size")} }
                        div { class: "segmented", role: "radiogroup",
                            for (v , label) in sizes {
                                button {
                                    role: "radio",
                                    "aria-checked": if s.poster == v { "true" } else { "false" },
                                    class: if s.poster == v { "seg on" } else { "seg" },
                                    onclick: move |_| ctx.update(|x| x.poster = v.to_string()),
                                    "{label}"
                                }
                            }
                        }
                    }
                }
            }

            section { class: "group",
                h2 { class: "group-title", {t("Language")} }
                div { class: "card flat",
                    button { class: "row-btn", onclick: move |_| ctx.lang_open.set(true),
                        span { class: "setting-label", {t("Language")} }
                        span { class: "row-value", "{lang_name}" }
                        span { class: "flip", Icon { i: I::Chevron, size: 18 } }
                    }
                }
            }

            section { class: "group",
                h2 { class: "group-title", {t("General")} }
                div { class: "card flat",
                    Switch {
                        label: t("Ask which episodes when adding a series"),
                        on: s.ask_episodes,
                        onchange: move |v| ctx.update(|x| x.ask_episodes = v),
                    }
                    if !s.ask_episodes {
                        div { class: "setting",
                            span { class: "setting-label", {t("Default choice")} }
                            div { class: "chips-wrap", role: "radiogroup",
                                for (i , label) in choices.into_iter().enumerate() {
                                    button {
                                        role: "radio",
                                        "aria-checked": if s.default_monitor as usize == i { "true" } else { "false" },
                                        class: if s.default_monitor as usize == i { "chip pick on" } else { "chip pick" },
                                        onclick: move |_| ctx.update(|x| x.default_monitor = i as u8),
                                        "{label}"
                                    }
                                }
                            }
                        }
                    }
                    Switch {
                        label: t("Hide titles already in my library"),
                        on: s.hide_library,
                        onchange: move |v| ctx.update(|x| x.hide_library = v),
                    }
                    div { class: "setting",
                        span { class: "setting-label", {t("Downloads refresh")} }
                        div { class: "segmented", role: "radiogroup",
                            for n in refresh {
                                button {
                                    role: "radio",
                                    "aria-checked": if s.refresh_secs == n { "true" } else { "false" },
                                    class: if s.refresh_secs == n { "seg on" } else { "seg" },
                                    onclick: move |_| ctx.update(|x| x.refresh_secs = n),
                                    "{n}s"
                                }
                            }
                        }
                    }
                    button {
                        class: "row-btn",
                        onclick: move |_| {
                            crate::api::cinemeta::clear_cache();
                            ctx.say(t("Cache cleared."));
                        },
                        span { class: "setting-label", {t("Clear cache")} }
                    }
                }
            }

            section { class: "group",
                h2 { class: "group-title", {t("Server")} }
                div { class: "card flat",
                    button {
                        class: "row-btn",
                        onclick: move |_| { ctx.settings_open.set(false); ctx.tab.set(super::Tab::Server); },
                        span { class: "setting-label", {t("Server")} }
                        span { class: "row-value", {server.clone().unwrap_or_else(|| t("Connect a server").to_string())} }
                        span { class: "flip", Icon { i: I::Chevron, size: 18 } }
                    }
                }
            }

            section { class: "group",
                h2 { class: "group-title", {t("About")} }
                div { class: "card flat",
                    div { class: "setting inline",
                        span { class: "setting-label", "Aurel" }
                        span { class: "row-value", {format!("{} {}", t("Version"), env!("CARGO_PKG_VERSION"))} }
                    }
                    p { class: "muted pad", {t("Lists come from Cinemeta. Movies and series are added through your Aurel Server.")} }
                }
            }
        }
    }
}

#[component]
fn Switch(label: String, on: bool, onchange: EventHandler<bool>) -> Element {
    rsx! {
        button {
            class: "row-btn",
            role: "switch",
            "aria-checked": if on { "true" } else { "false" },
            onclick: move |_| onchange.call(!on),
            span { class: "setting-label", "{label}" }
            span { class: if on { "switch on" } else { "switch" }, span { class: "knob" } }
        }
    }
}

#[component]
pub fn LanguageSheet() -> Element {
    let mut ctx = use_context::<Ctx>();
    let cur = ctx.settings.read().lang.clone();
    let mut entries: Vec<(String, String)> = vec![("system".into(), t("System").to_string())];
    entries.extend(i18n::LANGS.iter().map(|l| (l.code.to_string(), l.name.to_string())));
    rsx! {
        div { class: "scrim over", onclick: move |_| ctx.lang_open.set(false) }
        div { class: "sheet over", role: "dialog", "aria-modal": "true", "aria-label": t("Language"),
            div { class: "grabber" }
            h2 { class: "picker-title pad", {t("Language")} }
            div { class: "options pad", role: "radiogroup",
                for (code , name) in entries {
                    {
                        let c = code.clone();
                        rsx! {
                            button {
                                key: "{code}",
                                role: "radio",
                                "aria-checked": if cur == code { "true" } else { "false" },
                                class: if cur == code { "option on" } else { "option" },
                                onclick: move |_| { let c = c.clone(); ctx.update(|x| x.lang = c); ctx.lang_open.set(false); },
                                span { class: "radio" }
                                span { class: "option-text", strong { "{name}" } }
                            }
                        }
                    }
                }
            }
        }
    }
}
