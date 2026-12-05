# Notes for Claude Code (Aurel)

- Aurel is the client app, all Rust (Dioxus 0.7, mobile). No Kotlin/Java of our own: dx generates the Android
  project. Aurel Server (repo MedRAM-RAM/Aurel-Server) runs the services; Aurel talks only to its gateway
  (`services/ServiceGateway.java` there, port 7071, `/<key>/radarr|sonarr|prowlarr|transmission|ping`).
- Design: `assets/main.css` tokens; colors from the logo (cyan accent, gold rating, indigo). Dark first, posters
  carry the color, flat UI (no gradients outside the logo), logical CSS properties for RTL, skeletons not
  spinners for lists, pressed states, safe areas, reduced motion. Review screens with the unslop-anything and
  ui-ux-pro-max skills (in the Jellyarr repo's `.claude/skills`).
- Texts: English is the source. `i18n/keys.txt` lists every text, one per line; `i18n/<code>.txt` has the translation as
  `N|text` (N = line number in keys.txt). Add a new text to keys.txt (append, never reorder) and to every language file;
  `cargo test` checks that all 15 languages cover every line in order. `t("English text")` looks it up.
- Settings (`src/settings.rs`, `src/ui/settings_page.rs`) are saved as settings.json; theme/accent/poster size are
  `data-*` attributes on `.app` that switch the CSS tokens. The language change rebuilds the screen (key on `.app`).
- Android specifics are patched into the dx-generated project by `.github/patch-android.py` (version, signing,
  cleartext HTTP to the LAN server, window theme). dx's default blocks http:// to anything but 127.0.0.1.
- Look at the UI before shipping: `dx build --platform web --features web` (needs `cargo install wasm-bindgen-cli
  --version 0.2.130` and esbuild on PATH, e.g. `npm i esbuild@0.27.3`, with NO_DOWNLOADS=1), then
  `node tools/preview.js` takes phone-size screenshots with mocked Cinemeta and server answers (Playwright).
- Check locally: `cargo test`, then `cargo check --target aarch64-linux-android --features mobile` (set
  `CC_aarch64_linux_android` to the NDK clang). Full APK: `dx bundle --platform android --release`.
- Bump `version` in Cargo.toml and rewrite `RELEASE_NOTES.md` (only this version's changes) for every build;
  CI sets versionCode = 1000 + run number, signs with `keystore/aurel-untrusted.jks` and publishes a release.
- Maven Central rate-limits shared runners: `.github/gradle-mirror.init.gradle` puts Google's mirror first.

## Design rules (unprompted)
Skills in `.claude/skills/unprompted*` (github.com/mocasus/unprompted, MIT), mode `during` (`.unpromptedrc.json`). Follow them for any UI or copy change.
