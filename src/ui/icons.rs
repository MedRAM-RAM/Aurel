//! Line icons (Lucide paths, ISC license), drawn inline so they follow the text color.

use dioxus::prelude::*;

#[derive(Clone, Copy, PartialEq)]
pub enum I {
    Compass,
    Film,
    Tv,
    Download,
    Server,
    Search,
    Plus,
    Check,
    X,
    Star,
    Refresh,
    Gear,
    Back,
    Chevron,
}

fn paths(i: I) -> &'static [&'static str] {
    match i {
        I::Compass => &["M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20z", "m16.24 7.76-2.12 6.36-6.36 2.12 2.12-6.36z"],
        I::Film => &["M3 3h18v18H3z", "M7 3v18", "M17 3v18", "M3 7.5h4", "M3 12h18", "M3 16.5h4", "M17 7.5h4", "M17 16.5h4"],
        I::Tv => &["M2 7h20v15H2z", "m17 2-5 5-5-5"],
        I::Download => &["M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4", "m7 10 5 5 5-5", "M12 15V3"],
        I::Server => &["M2 2h20v8H2z", "M2 14h20v8H2z", "M6 6h.01", "M6 18h.01"],
        I::Search => &["M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16z", "m21 21-4.3-4.3"],
        I::Plus => &["M12 5v14", "M5 12h14"],
        I::Check => &["M20 6 9 17l-5-5"],
        I::X => &["M18 6 6 18", "m6 6 12 12"],
        I::Star => &["m12 2 3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01z"],
        I::Refresh => &["M21 12a9 9 0 1 1-2.64-6.36L21 8", "M21 3v5h-5"],
        I::Gear => &[
            "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z",
            "M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0z",
        ],
        I::Back => &["m12 19-7-7 7-7", "M19 12H5"],
        I::Chevron => &["m9 18 6-6-6-6"],
    }
}

#[component]
pub fn Icon(i: I, #[props(default = 22)] size: u32, #[props(default = false)] filled: bool) -> Element {
    rsx! {
        svg {
            class: "icon",
            width: "{size}",
            height: "{size}",
            view_box: "0 0 24 24",
            fill: if filled { "currentColor" } else { "none" },
            stroke: "currentColor",
            stroke_width: "2",
            stroke_linecap: "round",
            stroke_linejoin: "round",
            "aria-hidden": "true",
            for d in paths(i).iter() {
                path { d: "{d}" }
            }
        }
    }
}
