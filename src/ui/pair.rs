//! Server: pair with an Aurel Server (paste its link) and see whether it answers.

use super::icons::{Icon, I};
use super::Ctx;
use crate::api::gateway::Gateway;
use crate::i18n::t;
use crate::state::{self, Pairing};
use dioxus::prelude::*;

#[component]
pub fn ServerScreen() -> Element {
    let mut ctx = use_context::<Ctx>();
    let mut link = use_signal(String::new);
    let mut busy = use_signal(|| false);
    let mut error = use_signal(|| None::<String>);
    let status = use_resource(move || async move {
        let p = (ctx.pairing)()?;
        Some(Gateway::new(&p).ping().await)
    });

    let connect = move |e: FormEvent| {
        e.prevent_default();
        let Some(p) = Pairing::from_link(&link()) else {
            error.set(Some(t("This link is not valid.").into()));
            return;
        };
        busy.set(true);
        error.set(None);
        spawn(async move {
            match Gateway::new(&p).ping().await {
                Ok(_) => {
                    state::save(Some(&p));
                    ctx.pairing.set(Some(p));
                    link.set(String::new());
                    ctx.say(t("Connected"));
                }
                Err(_) => error.set(Some(t("The server did not answer. Check that it is on and on the same network.").into())),
            }
            busy.set(false);
        });
    };

    rsx! {
        header { class: "top", h1 { class: "title", {t("Server")} } }
        if let Some(p) = (ctx.pairing)() {
            div { class: "card",
                div { class: "server-row",
                    span { class: "server-icon", Icon { i: I::Server } }
                    div { class: "server-text",
                        strong { "{p.host}:{p.port}" }
                        match &*status.read() {
                            Some(Some(Ok(v))) => {
                                let services = v["services"].as_array().map(|a| a.iter().filter_map(|s| s.as_str()).collect::<Vec<_>>().join(" · ")).unwrap_or_default();
                                rsx! { span { class: "ok-text", {t("Connected")} } small { "{services}" } }
                            }
                            Some(Some(Err(_))) => rsx! { span { class: "bad-text", {t("Not reachable")} } },
                            _ => rsx! { span { class: "sk sk-line short" } },
                        }
                    }
                }
                button {
                    class: "btn quiet block",
                    onclick: move |_| { state::save(None); ctx.pairing.set(None); ctx.library.set(Default::default()); },
                    Icon { i: I::X, size: 18 } {t("Disconnect")}
                }
            }
        } else {
            form { class: "card", onsubmit: connect,
                h2 { {t("Connect a server")} }
                p { class: "muted", {t("Open Aurel Server on the phone that runs your services, then paste its pairing link here.")} }
                label { class: "field",
                    span { {t("Pairing link")} }
                    input {
                        r#type: "url",
                        inputmode: "url",
                        autocomplete: "off",
                        spellcheck: "false",
                        placeholder: "aurel://pair?host=…",
                        value: "{link}",
                        oninput: move |e| link.set(e.value()),
                    }
                }
                if let Some(e) = error() { p { class: "bad-text", role: "alert", "{e}" } }
                button { class: "btn block primary", r#type: "submit", disabled: busy() || link().trim().is_empty(),
                    if busy() { span { class: "spinner" } } else { Icon { i: I::Check, size: 20 } }
                    {t("Connect")}
                }
            }
        }
    }
}
