//! Downloads: Transmission's torrents, refreshed every few seconds while the screen is open.

use super::icons::{Icon, I};
use super::{sleep_ms, Ctx};
use crate::api::gateway::Torrent;
use crate::i18n::t;
use dioxus::prelude::*;

#[component]
pub fn Downloads() -> Element {
    let ctx = use_context::<Ctx>();
    let mut list = use_signal(|| None::<Result<Vec<Torrent>, String>>);
    use_future(move || async move {
        loop {
            match ctx.gateway() {
                Some(g) => list.set(Some(g.torrents().await)),
                None => list.set(Some(Err(t("Connect a server").to_string()))),
            }
            sleep_ms(ctx.settings.peek().refresh_secs.max(1) as u64 * 1000).await;
        }
    });
    rsx! {
        super::TopBar { title: t("Downloads") }
        match &*list.read() {
            None => rsx! { div { class: "list", for _ in 0..4 { div { class: "dl sk" } } } },
            Some(Err(e)) => rsx! { div { class: "empty", h2 { {t("Not reachable")} } p { "{e}" } } },
            Some(Ok(v)) if v.is_empty() => rsx! {
                div { class: "empty", Icon { i: I::Download, size: 40 } h2 { {t("No downloads right now")} } }
            },
            Some(Ok(v)) => rsx! {
                div { class: "list",
                    for tr in v.iter().cloned() { DownloadRow { key: "{tr.id}", tr } }
                }
            },
        }
    }
}

fn human(bytes: i64) -> String {
    let b = bytes as f64;
    if b >= 1e9 { format!("{:.1} GB", b / 1e9) } else if b >= 1e6 { format!("{:.0} MB", b / 1e6) } else { format!("{:.0} KB", b / 1e3) }
}

fn eta(s: i64) -> String {
    if s < 0 { return String::new(); }
    if s >= 3600 { format!("{}h {}m", s / 3600, (s % 3600) / 60) } else { format!("{}m", (s / 60).max(1)) }
}

#[component]
fn DownloadRow(tr: Torrent) -> Element {
    let pct = tr.percent.clamp(0.0, 100.0);
    let status = match tr.status {
        0 => t("Paused"),
        1 | 3 | 5 => t("Waiting"),
        6 => t("Seeding"),
        _ if pct >= 100.0 => t("Done"),
        _ => t("Downloading"),
    };
    let detail = if tr.status == 4 && pct < 100.0 {
        format!("{} · {}/s · {} {}", status, human(tr.rate_down), eta(tr.eta), t("left"))
    } else {
        format!("{} · {}", status, human(tr.size))
    };
    rsx! {
        div { class: "dl",
            div { class: "dl-name", "{tr.name}" }
            div { class: "progress", role: "progressbar", "aria-valuenow": "{pct:.0}", "aria-valuemin": "0", "aria-valuemax": "100",
                div { class: if pct >= 100.0 { "progress-fill done" } else { "progress-fill" }, style: "width: {pct}%" }
            }
            div { class: "dl-meta", span { "{detail}" } span { class: "num", "{pct:.0}%" } }
        }
    }
}
