mod discover;
mod downloads;
pub mod icons;
mod library;
mod pair;
mod settings_page;
mod sheet;

use crate::api::cinemeta::Title;
use crate::api::gateway::{Gateway, LibState};
use crate::i18n::{self, t};
use crate::settings::Settings;
use crate::state::{self, Pairing};
use dioxus::prelude::*;
use icons::{Icon, I};
use std::collections::HashMap;

static CSS: Asset = asset!("/assets/main.css");

#[derive(Clone, Copy, PartialEq)]
pub enum Tab {
    Discover,
    Movies,
    Series,
    Downloads,
    Server,
}

/// Shared app state.
#[derive(Clone, Copy)]
pub struct Ctx {
    pub pairing: Signal<Option<Pairing>>,
    pub library: Signal<HashMap<String, LibState>>,
    pub toast: Signal<Option<String>>,
    pub sheet: Signal<Option<Title>>,
    pub tab: Signal<Tab>,
    pub settings: Signal<Settings>,
    pub settings_open: Signal<bool>,
    pub lang_open: Signal<bool>,
    /// The phone's language tag (from the WebView), for "System".
    pub system_lang: Signal<String>,
}

impl Ctx {
    pub fn gateway(&self) -> Option<Gateway> {
        self.pairing.read().as_ref().map(Gateway::new)
    }

    pub fn say(mut self, msg: impl Into<String>) {
        self.toast.set(Some(msg.into()));
        // Not tied to the screen that asked: it must clear even if that screen is gone by then.
        dioxus::core::spawn_forever(async move {
            sleep_ms(3200).await;
            self.toast.set(None);
        });
    }

    /// Re-reads what is already in Radarr and Sonarr.
    pub fn refresh_library(mut self) {
        if let Some(g) = self.gateway() {
            spawn(async move {
                let lib = g.library().await;
                self.library.set(lib);
            });
        }
    }

    /// Changes a setting and keeps it.
    pub fn update(mut self, f: impl FnOnce(&mut Settings)) {
        let mut s = self.settings.write();
        f(&mut s);
        s.save();
    }

    /// How many overlays are open (Android's Back button closes them one by one).
    fn depth(&self) -> usize {
        (self.settings_open)() as usize + (self.lang_open)() as usize + self.sheet.read().is_some() as usize
    }

    fn close_top(mut self) {
        if (self.lang_open)() {
            self.lang_open.set(false);
        } else if self.sheet.read().is_some() {
            self.sheet.set(None);
        } else if (self.settings_open)() {
            self.settings_open.set(false);
        }
    }
}

pub async fn sleep_ms(ms: u64) {
    // No timer crate needed: the WebView's setTimeout wakes us up.
    let _ = document::eval(&format!("await new Promise(r => setTimeout(r, {ms})); return 0;")).await;
}

#[component]
pub fn App() -> Element {
    let initial = Settings::load();
    let ctx = use_context_provider(|| Ctx {
        pairing: Signal::new(state::load()),
        library: Signal::new(HashMap::new()),
        toast: Signal::new(None),
        sheet: Signal::new(None),
        tab: Signal::new(Tab::Discover),
        settings: Signal::new(initial),
        settings_open: Signal::new(false),
        lang_open: Signal::new(false),
        system_lang: Signal::new(String::new()),
    });
    let mut ready = use_signal(|| false);
    let mut system_lang = ctx.system_lang;
    use_hook(|| {
        spawn(async move {
            if let Ok(lang) = document::eval("return navigator.language || 'en';").join::<String>().await {
                system_lang.set(lang);
            }
            ready.set(true);
        });
    });

    // The language follows the setting; the whole screen is rebuilt when it changes (the key below).
    let lang_idx = use_memo(move || {
        let idx = i18n::resolve(&ctx.settings.read().lang, &system_lang.read());
        i18n::set_language(idx);
        idx
    });

    use_effect(move || {
        let _ = ctx.pairing.read();
        ctx.refresh_library();
    });

    // Android's Back button: overlays push a history entry, and going back closes the top one.
    let mut pushed = use_signal(|| 0usize);
    let mut expect_pop = use_signal(|| 0usize);
    use_hook(|| {
        spawn(async move {
            let mut ev = document::eval("window.addEventListener('popstate', () => dioxus.send(1)); await new Promise(() => {});");
            while ev.recv::<i32>().await.is_ok() {
                if *expect_pop.peek() > 0 {
                    expect_pop -= 1;
                    continue;
                }
                let have = *pushed.peek();
                pushed.set(have.saturating_sub(1));
                ctx.close_top();
            }
        });
    });
    use_effect(move || {
        let want = ctx.depth();
        let have = *pushed.peek();
        if want > have {
            for _ in have..want {
                let _ = document::eval("history.pushState({aurel: 1}, '');");
            }
        } else if want < have {
            for _ in want..have {
                expect_pop += 1;
                let _ = document::eval("history.back();");
            }
        }
        if want != have {
            pushed.set(want);
        }
    });

    if !ready() {
        return rsx! { document::Stylesheet { href: CSS } div { class: "boot" } };
    }

    let s = ctx.settings.read().clone();
    let idx = lang_idx();
    let rtl = i18n::LANGS[idx].rtl;
    let code = i18n::LANGS[idx].code;
    let tab = (ctx.tab)();
    rsx! {
        div {
            key: "{code}",
            class: "app",
            dir: if rtl { "rtl" } else { "ltr" },
            lang: "{code}",
            "data-theme": "{s.theme}",
            "data-accent": "{s.accent}",
            "data-poster": "{s.poster}",
            document::Stylesheet { href: CSS }
            document::Meta { name: "viewport", content: "width=device-width, initial-scale=1, viewport-fit=cover" }
            main { class: "screen",
                match tab {
                    Tab::Discover => rsx! { discover::Discover {} },
                    Tab::Movies => rsx! { library::Library { series: false } },
                    Tab::Series => rsx! { library::Library { series: true } },
                    Tab::Downloads => rsx! { downloads::Downloads {} },
                    Tab::Server => rsx! { pair::ServerScreen {} },
                }
            }
            NavBar {}
            if (ctx.settings_open)() {
                settings_page::SettingsPage {}
            }
            if let Some(tl) = (ctx.sheet)() {
                sheet::DetailSheet { title: tl }
            }
            if (ctx.lang_open)() {
                settings_page::LanguageSheet {}
            }
            if let Some(msg) = (ctx.toast)() {
                div { class: "toast", role: "status", "{msg}" }
            }
        }
    }
}

/// The title row of a screen, with the Settings button.
#[component]
pub fn TopBar(title: String, children: Element) -> Element {
    let mut ctx = use_context::<Ctx>();
    rsx! {
        header { class: "top",
            h1 { class: "title", "{title}" }
            div { class: "top-actions",
                {children}
                button { class: "icon-btn", "aria-label": t("Settings"), onclick: move |_| ctx.settings_open.set(true), Icon { i: I::Gear } }
            }
        }
    }
}

#[component]
fn NavBar() -> Element {
    let mut ctx = use_context::<Ctx>();
    let cur = (ctx.tab)();
    let items = [
        (Tab::Discover, I::Compass, t("Discover")),
        (Tab::Movies, I::Film, t("Movies")),
        (Tab::Series, I::Tv, t("Series")),
        (Tab::Downloads, I::Download, t("Downloads")),
        (Tab::Server, I::Server, t("Server")),
    ];
    rsx! {
        nav { class: "nav",
            for (tab, icon, label) in items {
                button {
                    class: if cur == tab { "nav-item on" } else { "nav-item" },
                    "aria-current": if cur == tab { "page" } else { "false" },
                    onclick: move |_| {
                        ctx.tab.set(tab);
                        let _ = document::eval("document.querySelector('.screen')?.scrollTo(0, 0);");
                    },
                    span { class: "nav-pill", Icon { i: icon, size: 22 } }
                    span { class: "nav-label", "{label}" }
                }
            }
        }
    }
}
