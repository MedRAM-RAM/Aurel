//! The bottom sheet for one title: details and the one action, Add. For a series it continues with
//! "Which episodes?" (whole series, latest season, future only, missing, first season, or picked seasons).

use super::discover::{MetaLine, StateBadge};
use super::icons::{Icon, I};
use super::Ctx;
use crate::api::cinemeta::{Kind, Title};
use crate::api::gateway::{LibState, Monitor};
use crate::i18n::t;
use dioxus::prelude::*;
use serde_json::Value;

#[component]
pub fn DetailSheet(title: Title) -> Element {
    let mut ctx = use_context::<Ctx>();
    let state = ctx.library.read().get(&title.imdb).copied();
    let mut busy = use_signal(|| false);
    let mut series_lookup = use_signal(|| None::<Value>);
    let mut expanded = use_signal(|| false);
    let tl = title.clone();

    let add = move |_| {
        let tl = tl.clone();
        let Some(g) = ctx.gateway() else {
            ctx.say(t("Connect a server to add titles."));
            return;
        };
        busy.set(true);
        spawn(async move {
            if tl.kind == Kind::Movie {
                match g.add_movie(&tl).await {
                    Ok(()) => {
                        ctx.library.write().insert(tl.imdb.clone(), LibState::Wanted);
                        ctx.say(t("Added. It will download automatically."));
                        ctx.sheet.set(None);
                    }
                    Err(e) => ctx.say(e),
                }
            } else {
                match g.lookup_series(&tl).await {
                    Ok(v) => {
                        let (ask, default) = { let s = ctx.settings.read(); (s.ask_episodes, s.default_monitor) };
                        if ask {
                            series_lookup.set(Some(v));
                        } else {
                            let monitor = match default { 1 => Monitor::LatestSeason, 2 => Monitor::Future, 3 => Monitor::Missing, 4 => Monitor::FirstSeason, _ => Monitor::All };
                            match g.add_series(&v, &monitor).await {
                                Ok(()) => {
                                    ctx.library.write().insert(tl.imdb.clone(), LibState::Wanted);
                                    ctx.say(t("Added. It will download automatically."));
                                    ctx.sheet.set(None);
                                }
                                Err(e) => ctx.say(e),
                            }
                        }
                    }
                    Err(e) => ctx.say(e),
                }
            }
            busy.set(false);
        });
    };

    rsx! {
        div { class: "scrim", onclick: move |_| ctx.sheet.set(None) }
        div { class: "sheet", role: "dialog", "aria-modal": "true", "aria-label": "{title.name}",
            div { class: "grabber" }
            if let Some(lookup) = series_lookup() {
                SeasonPicker { title: title.clone(), lookup }
            } else {
                div { class: "sheet-art",
                    if let Some(src) = title.background.clone().or(title.poster.clone()) { img { src, alt: "" } }
                    div { class: "sheet-shade" }
                }
                div { class: "sheet-head",
                    if let Some(src) = title.poster.clone() { img { class: "sheet-poster", src, alt: "" } }
                    div { class: "sheet-titles",
                        h2 { "{title.name}" }
                        MetaLine { title: title.clone() }
                    }
                }
                if !title.genres.is_empty() {
                    div { class: "chips", for g in title.genres.iter() { span { class: "chip", "{t_genre(g)}" } } }
                }
                if !title.description.is_empty() {
                    p {
                        class: if expanded() { "desc open" } else { "desc" },
                        onclick: move |_| expanded.toggle(),
                        "{title.description}"
                    }
                }
                div { class: "sheet-actions",
                    match state {
                        Some(s) => rsx! {
                            div { class: "btn block quiet", StateBadge { state: Some(s) }
                                {if s == LibState::Available { t("In your library") } else { t("Downloading") }}
                            }
                        },
                        None => rsx! {
                            button { class: "btn block primary", disabled: busy(), onclick: add,
                                if busy() { span { class: "spinner" } } else { Icon { i: I::Plus, size: 20 } }
                                {if busy() && title.kind == Kind::Series { t("Looking up the series…") } else { t("Add to library") }}
                            }
                        },
                    }
                }
            }
        }
    }
}

fn t_genre(g: &str) -> String {
    let s: &'static str = match g {
        "Action" => "Action", "Comedy" => "Comedy", "Animation" => "Animation", "Drama" => "Drama", "Crime" => "Crime",
        "Sci-Fi" => "Sci-Fi", "Horror" => "Horror", "Adventure" => "Adventure", "Thriller" => "Thriller",
        "Romance" => "Romance", "Fantasy" => "Fantasy", "Family" => "Family", "Mystery" => "Mystery",
        "Documentary" => "Documentary", "History" => "History", "War" => "War", "Western" => "Western",
        "Music" => "Music", "Biography" => "Biography", "Sport" => "Sport",
        _ => return g.to_string(),
    };
    t(s).to_string()
}

#[component]
fn SeasonPicker(title: Title, lookup: Value) -> Element {
    let mut ctx = use_context::<Ctx>();
    let seasons: Vec<i64> = lookup["seasons"].as_array().map(|a| a.iter().filter_map(|s| s["seasonNumber"].as_i64()).collect()).unwrap_or_default();
    let mut choice = use_signal(|| 0usize);
    let all_regular: Vec<i64> = seasons.iter().copied().filter(|n| *n > 0).collect();
    let mut picked = use_signal(move || all_regular.iter().max().map(|m| vec![*m]).unwrap_or_default());
    let mut busy = use_signal(|| false);
    let options = [
        (t("Whole series"), t("Every season, past and future.")),
        (t("Latest season"), t("Only the most recent season.")),
        (t("Future episodes"), t("Nothing now; new episodes as they air.")),
        (t("Missing episodes"), t("Episodes you do not have yet.")),
        (t("First season"), t("Start from the beginning.")),
        (t("Choose seasons"), t("Pick the seasons to download.")),
    ];
    let imdb = title.imdb.clone();
    let lk = lookup.clone();
    let go = move |_| {
        let Some(g) = ctx.gateway() else { return };
        let monitor = match choice() {
            0 => Monitor::All,
            1 => Monitor::LatestSeason,
            2 => Monitor::Future,
            3 => Monitor::Missing,
            4 => Monitor::FirstSeason,
            _ => Monitor::Seasons(picked()),
        };
        let (lk, imdb) = (lk.clone(), imdb.clone());
        busy.set(true);
        spawn(async move {
            match g.add_series(&lk, &monitor).await {
                Ok(()) => {
                    ctx.library.write().insert(imdb, LibState::Wanted);
                    ctx.say(t("Added. It will download automatically."));
                    ctx.sheet.set(None);
                }
                Err(e) => ctx.say(e),
            }
            busy.set(false);
        });
    };
    rsx! {
        div { class: "picker",
            h2 { class: "picker-title", {t("Which episodes?")} }
            p { class: "picker-sub", "{title.name}" }
            div { class: "options", role: "radiogroup",
                for (i , (label , help)) in options.into_iter().enumerate() {
                    button {
                        role: "radio",
                        "aria-checked": if choice() == i { "true" } else { "false" },
                        class: if choice() == i { "option on" } else { "option" },
                        onclick: move |_| choice.set(i),
                        span { class: "radio" }
                        span { class: "option-text", strong { "{label}" } small { "{help}" } }
                    }
                }
            }
            if choice() == 5 {
                div { class: "season-chips",
                    for n in seasons.iter().copied() {
                        button {
                            class: if picked().contains(&n) { "chip pick on" } else { "chip pick" },
                            "aria-pressed": if picked().contains(&n) { "true" } else { "false" },
                            onclick: move |_| {
                                let mut p = picked.write();
                                if let Some(i) = p.iter().position(|x| *x == n) { p.remove(i); } else { p.push(n); }
                            },
                            if n == 0 { {t("Specials")} } else { {crate::i18n::season(n)} }
                        }
                    }
                }
            }
            div { class: "sheet-actions",
                button {
                    class: "btn block primary",
                    disabled: busy() || (choice() == 5 && picked().is_empty()),
                    onclick: go,
                    if busy() { span { class: "spinner" } } else { Icon { i: I::Check, size: 20 } }
                    {t("Add series")}
                }
            }
        }
    }
}
