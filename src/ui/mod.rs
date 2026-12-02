mod discover;
mod downloads;
pub mod icons;
mod library;
mod pair;
mod sheet;

use crate::api::cinemeta::Title;
use crate::api::gateway::{Gateway, LibState};
use crate::i18n::{self, t};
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
}

impl Ctx {
    pub fn gateway(&self) -> Option<Gateway> {
        self.pairing.read().as_ref().map(Gateway::new)
    }

    pub fn say(mut self, msg: impl Into<String>) {
        self.toast.set(Some(msg.into()));
        spawn(async move {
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
}

pub async fn sleep_ms(ms: u64) {
    // No timer crate needed: the WebView's setTimeout wakes us up.
    let _ = document::eval(&format!("await new Promise(r => setTimeout(r, {ms})); return 0;")).await;
}

#[component]
pub fn App() -> Element {
    let ctx = use_context_provider(|| Ctx {
        pairing: Signal::new(state::load()),
        library: Signal::new(HashMap::new()),
        toast: Signal::new(None),
        sheet: Signal::new(None),
        tab: Signal::new(Tab::Discover),
    });
    let mut rtl = use_signal(|| false);
    use_effect(move || {
        spawn(async move {
            if let Ok(lang) = document::eval("return navigator.language || 'en';").join::<String>().await {
                i18n::set_language(&lang);
                rtl.set(i18n::is_rtl());
            }
        });
    });
    use_effect(move || {
        let _ = ctx.pairing.read();
        ctx.refresh_library();
    });

    let tab = (ctx.tab)();
    rsx! {
        document::Stylesheet { href: CSS }
        document::Meta { name: "viewport", content: "width=device-width, initial-scale=1, viewport-fit=cover" }
        div {
            class: "app",
            dir: if rtl() { "rtl" } else { "ltr" },
            lang: if rtl() { "ar" } else { "en" },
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
            if let Some(tl) = (ctx.sheet)() {
                sheet::DetailSheet { title: tl }
            }
            if let Some(msg) = (ctx.toast)() {
                div { class: "toast", role: "status", "{msg}" }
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
                    onclick: move |_| ctx.tab.set(tab),
                    span { class: "nav-pill", Icon { i: icon, size: 22 } }
                    span { class: "nav-label", "{label}" }
                }
            }
        }
    }
}
