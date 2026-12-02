//! Aurel: the light app for an Aurel Server. Discover titles, add them (they download on their own), follow
//! movies, series and downloads. Everything is Rust (Dioxus); the server is reached through its gateway.

mod api;
mod i18n;
mod settings;
mod state;
mod ui;

fn main() {
    dioxus::launch(ui::App);
}
