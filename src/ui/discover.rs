//! Discover: a hero carousel, shelves of posters, search and a type filter.

use super::icons::{Icon, I};
use super::Ctx;
use crate::api::cinemeta::{self, Kind, Title};
use crate::api::gateway::LibState;
use crate::i18n::t;
use dioxus::prelude::*;

#[derive(Clone, PartialEq)]
struct Shelf {
    title: &'static str,
    kind: Kind,
    catalog: &'static str,
    extra: Option<String>,
}

fn shelves(filter: u8) -> Vec<Shelf> {
    let year = current_year();
    let s = |title, kind, catalog, extra: Option<String>| Shelf { title, kind, catalog, extra };
    let movies = vec![
        s(t("Popular movies"), Kind::Movie, "top", None),
        s(t("New movies"), Kind::Movie, "year", Some(format!("genre={year}"))),
        s(t("Top rated movies"), Kind::Movie, "imdbRating", None),
        s(t("Action"), Kind::Movie, "top", Some("genre=Action".into())),
        s(t("Comedy"), Kind::Movie, "top", Some("genre=Comedy".into())),
        s(t("Animation"), Kind::Movie, "top", Some("genre=Animation".into())),
        s(t("Sci-Fi"), Kind::Movie, "top", Some("genre=Sci-Fi".into())),
        s(t("Horror"), Kind::Movie, "top", Some("genre=Horror".into())),
    ];
    let series = vec![
        s(t("Popular series"), Kind::Series, "top", None),
        s(t("New series"), Kind::Series, "year", Some(format!("genre={year}"))),
        s(t("Top rated series"), Kind::Series, "imdbRating", None),
        s(t("Drama"), Kind::Series, "top", Some("genre=Drama".into())),
        s(t("Crime"), Kind::Series, "top", Some("genre=Crime".into())),
        s(t("Animation"), Kind::Series, "top", Some("genre=Animation".into())),
    ];
    match filter {
        1 => movies,
        2 => series,
        _ => {
            let mut out = Vec::new();
            for i in 0..4 {
                out.push(movies[i].clone());
                out.push(series[i].clone());
            }
            out
        }
    }
}

fn current_year() -> i64 {
    let secs = web_time::SystemTime::now().duration_since(web_time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    1970 + (secs as f64 / 31_556_952.0) as i64
}

#[component]
pub fn Discover() -> Element {
    let mut filter = use_signal(|| 0u8);
    let mut query = use_signal(String::new);
    let mut submitted = use_signal(String::new);
    let mut reload = use_signal(|| 0u32);

    let ctx = use_context::<Ctx>();
    let hide = ctx.settings.read().hide_library;
    let lib = ctx.library.read().clone();
    let rows = use_resource(move || async move {
        let _ = reload();
        let list = shelves(filter());
        let loaded = futures::future::join_all(list.iter().map(|s| cinemeta::catalog(s.kind, s.catalog, s.extra.as_deref()))).await;
        let rows: Vec<(Shelf, Vec<Title>)> = list.into_iter().zip(loaded)
            .filter_map(|(s, r)| r.ok().filter(|v| !v.is_empty()).map(|v| (s, v))).collect();
        rows
    });
    let results = use_resource(move || async move {
        let q = submitted();
        if q.trim().is_empty() {
            return None;
        }
        let kinds: &[Kind] = match filter() { 1 => &[Kind::Movie], 2 => &[Kind::Series], _ => &[Kind::Movie, Kind::Series] };
        let found = futures::future::join_all(kinds.iter().map(|k| cinemeta::search(*k, &q))).await;
        let mut all: Vec<Title> = found.into_iter().filter_map(Result::ok).flatten().collect();
        all.sort_by(|a, b| b.rating.parse::<f64>().unwrap_or(0.0).total_cmp(&a.rating.parse::<f64>().unwrap_or(0.0)));
        Some(all)
    });

    rsx! {
        super::TopBar { title: t("Discover") }
        form {
            class: "search",
            role: "search",
            onsubmit: move |e| {
                e.prevent_default();
                submitted.set(query());
                let _ = document::eval("document.querySelector('.screen')?.scrollTo(0, 0);");
            },
            Icon { i: I::Search, size: 20 }
            input {
                r#type: "search",
                enterkeyhint: "search",
                placeholder: t("Search movies and series"),
                "aria-label": t("Search movies and series"),
                value: "{query}",
                oninput: move |e| { query.set(e.value()); if e.value().is_empty() { submitted.set(String::new()); } },
            }
            if !query().is_empty() {
                button {
                    r#type: "button",
                    class: "icon-btn",
                    "aria-label": t("Close"),
                    onclick: move |_| { query.set(String::new()); submitted.set(String::new()); },
                    Icon { i: I::X, size: 18 }
                }
            }
        }
        div { class: "segmented", role: "tablist",
            for (i , label) in [t("All"), t("Movies"), t("Series")].into_iter().enumerate() {
                button {
                    role: "tab",
                    "aria-selected": if filter() == i as u8 { "true" } else { "false" },
                    class: if filter() == i as u8 { "seg on" } else { "seg" },
                    onclick: move |_| filter.set(i as u8),
                    "{label}"
                }
            }
        }
        match &*results.read() {
            Some(Some(list)) => rsx! {
                div { class: "grid",
                    for tl in list.iter().filter(|t| !hide || !lib.contains_key(&t.imdb)).cloned() {
                        Poster { key: "{tl.kind:?}{tl.imdb}", title: tl, wide: false }
                    }
                }
            },
            Some(None) | None if !submitted().is_empty() => rsx! { SkeletonGrid {} },
            _ => match &*rows.read() {
                None => rsx! { SkeletonHome {} },
                Some(rows) if rows.is_empty() => rsx! {
                    div { class: "empty",
                        h2 { {t("Could not load the lists")} }
                        p { {t("Check the internet connection and try again.")} }
                        button { class: "btn tonal", onclick: move |_| reload += 1, Icon { i: I::Refresh, size: 18 } {t("Retry")} }
                    }
                },
                Some(rows) => {
                    let hero: Vec<Title> = rows.iter().flat_map(|(_, v)| v.iter().take(3)).filter(|t| t.background.is_some()).take(8).cloned().collect();
                    rsx! {
                        if !hero.is_empty() { Hero { items: hero } }
                        for (shelf , titles) in rows.iter().cloned().map(|(s, v)| (s, if hide { v.into_iter().filter(|t| !lib.contains_key(&t.imdb)).collect::<Vec<_>>() } else { v })).filter(|(_, v)| !v.is_empty()) {
                            section { class: "shelf", key: "{shelf.title}{shelf.kind:?}",
                                h2 { class: "shelf-title", "{shelf.title}" }
                                div { class: "row",
                                    for tl in titles {
                                        Poster { key: "{tl.imdb}", title: tl, wide: false }
                                    }
                                }
                            }
                        }
                    }
                }
            },
        }
    }
}

#[component]
fn Hero(items: Vec<Title>) -> Element {
    let ctx = use_context::<Ctx>();
    rsx! {
        div { class: "hero-rail",
            for tl in items.into_iter() {
                {
                    let state = ctx.library.read().get(&tl.imdb).copied();
                    let open = tl.clone();
                    rsx! {
                        button {
                            class: "hero",
                            key: "{tl.imdb}",
                            onclick: move |_| { let mut s = ctx.sheet; s.set(Some(open.clone())); },
                            img { class: "hero-img", src: tl.background.clone().unwrap_or_default(), alt: "", decoding: "async" }
                            div { class: "hero-shade" }
                            div { class: "hero-text",
                                strong { class: "hero-name", "{tl.name}" }
                                MetaLine { title: tl.clone() }
                            }
                            StateBadge { state, big: true }
                        }
                    }
                }
            }
        }
    }
}

#[component]
pub fn MetaLine(title: Title) -> Element {
    let kind = if title.kind == Kind::Movie { t("Movie") } else { t("Series") };
    rsx! {
        span { class: "meta",
            if !title.year.is_empty() { span { "{title.year}" } span { class: "dot", "·" } }
            span { "{kind}" }
            if !title.rating.is_empty() {
                span { class: "dot", "·" }
                span { class: "rating", Icon { i: I::Star, size: 13, filled: true } " {title.rating}" }
            }
        }
    }
}

#[component]
pub fn StateBadge(state: Option<LibState>, #[props(default = false)] big: bool) -> Element {
    let size = if big { 18 } else { 14 };
    match state {
        Some(LibState::Available) => rsx! {
            span { class: if big { "badge ok big" } else { "badge ok" }, "aria-label": t("In your library"), Icon { i: I::Check, size } }
        },
        Some(LibState::Wanted) => rsx! {
            span { class: if big { "badge wait big" } else { "badge wait" }, "aria-label": t("Downloading"), Icon { i: I::Download, size } }
        },
        None => rsx! {},
    }
}

#[component]
fn Poster(title: Title, wide: bool) -> Element {
    let ctx = use_context::<Ctx>();
    let state = ctx.library.read().get(&title.imdb).copied();
    let open = title.clone();
    rsx! {
        button {
            class: "poster",
            "aria-label": "{title.name}",
            onclick: move |_| { let mut s = ctx.sheet; s.set(Some(open.clone())); },
            div { class: "poster-frame",
                if let Some(src) = title.poster.clone() {
                    img { src, alt: "", loading: "lazy", decoding: "async" }
                }
                StateBadge { state }
            }
            span { class: "poster-name", "{title.name}" }
        }
    }
}

#[component]
fn SkeletonHome() -> Element {
    rsx! {
        div { class: "hero-rail", div { class: "hero sk" } }
        for _ in 0..3 {
            section { class: "shelf",
                div { class: "sk sk-line" }
                div { class: "row", for _ in 0..6 { div { class: "poster", div { class: "poster-frame sk" } } } }
            }
        }
    }
}

#[component]
fn SkeletonGrid() -> Element {
    rsx! { div { class: "grid", for _ in 0..12 { div { class: "poster", div { class: "poster-frame sk" } } } } }
}
