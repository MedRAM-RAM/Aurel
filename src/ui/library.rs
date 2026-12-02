//! Movies and Series: what is on the server, newest first, with how far each one got.

use super::discover::StateBadge;
use super::icons::{Icon, I};
use super::Ctx;
use crate::api::gateway::{Item, LibState};
use crate::i18n::t;
use dioxus::prelude::*;

#[component]
pub fn Library(series: bool) -> Element {
    let mut ctx = use_context::<Ctx>();
    let mut reload = use_signal(|| 0u32);
    let items = use_resource(move || async move {
        let _ = reload();
        let g = ctx.gateway()?;
        let r = if series { g.series().await } else { g.movies().await };
        Some(r.map(|mut v| { v.reverse(); v }))
    });
    let title = if series { t("Series") } else { t("Movies") };
    rsx! {
        header { class: "top",
            h1 { class: "title", "{title}" }
            button { class: "icon-btn", "aria-label": t("Refresh"), onclick: move |_| reload += 1, Icon { i: I::Refresh } }
        }
        match &*items.read() {
            None => rsx! { div { class: "grid", for _ in 0..9 { div { class: "poster", div { class: "poster-frame sk" } } } } },
            Some(None) => rsx! {
                div { class: "empty",
                    h2 { {t("Connect a server")} }
                    button { class: "btn tonal", onclick: move |_| ctx.tab.set(super::Tab::Server), Icon { i: I::Server, size: 18 } {t("Connect")} }
                }
            },
            Some(Some(Err(e))) => rsx! {
                div { class: "empty",
                    h2 { {t("Not reachable")} }
                    p { "{e}" }
                    button { class: "btn tonal", onclick: move |_| reload += 1, Icon { i: I::Refresh, size: 18 } {t("Retry")} }
                }
            },
            Some(Some(Ok(list))) if list.is_empty() => rsx! {
                div { class: "empty", h2 { {t("Nothing here yet")} } p { {t("Titles you add from Discover show up here.")} } }
            },
            Some(Some(Ok(list))) => rsx! {
                div { class: "grid",
                    for it in list.iter().cloned() { LibraryCard { key: "{it.id}", item: it, series } }
                }
            },
        }
    }
}

#[component]
fn LibraryCard(item: Item, series: bool) -> Element {
    let pct = item.percent.clamp(0.0, 100.0);
    rsx! {
        div { class: "poster",
            div { class: "poster-frame",
                if let Some(src) = item.poster.clone() { img { src, alt: "", loading: "lazy", decoding: "async" } }
                StateBadge { state: Some(item.state) }
                if series && item.state == LibState::Wanted {
                    div { class: "progress", div { class: "progress-fill", style: "width: {pct}%" } }
                }
            }
            span { class: "poster-name", "{item.name}" }
            if item.year > 0 { span { class: "poster-sub", "{item.year}" } }
        }
    }
}
