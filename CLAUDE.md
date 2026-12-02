# Notes for Claude Code (Aurel)

- Aurel is the client app, all Rust (Dioxus 0.7, mobile). No Kotlin/Java of our own: dx generates the Android
  project. Aurel Server (repo MedRAM-RAM/Aurel-Server) runs the services; Aurel talks only to its gateway
  (`services/ServiceGateway.java` there, port 7071, `/<key>/radarr|sonarr|prowlarr|transmission|ping`).
- Design: `assets/main.css` tokens; colors from the logo (cyan accent, gold rating, indigo). Dark first, posters
  carry the color, flat UI (no gradients outside the logo), logical CSS properties for RTL, skeletons not
  spinners for lists, pressed states, safe areas, reduced motion. Review screens with the unslop-anything and
  ui-ux-pro-max skills (in the Jellyarr repo's `.claude/skills`).
- Texts: `src/i18n.rs` (English key -> Arabic). Add the Arabic for every new string.
- Check locally: `cargo test`, then `cargo check --target aarch64-linux-android --features mobile` (set
  `CC_aarch64_linux_android` to the NDK clang). Full APK: `dx bundle --platform android --release`.
- Bump `version` in Cargo.toml and rewrite `RELEASE_NOTES.md` (only this version's changes) for every build;
  CI sets versionCode = 1000 + run number, signs with `keystore/aurel-untrusted.jks` and publishes a release.
- Maven Central rate-limits shared runners: `.github/gradle-mirror.init.gradle` puts Google's mirror first.
