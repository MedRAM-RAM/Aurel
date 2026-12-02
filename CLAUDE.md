# Notes for Claude Code (Jellyarr)

## Releases: always publish the app
The owner wants every app build published as a GitHub **release**, not left as a zip artifact (a zip of a
150 MB APK is hard to extract on a phone).

- CI does it: `.github/workflows/apk.yml` builds the debug APK and publishes a pre-release
  (`build-<run>-<version>`, raw `.apk` + `.sha256`) on every push to `feature/**`, `ccr-*` and `claude/**`.
- After pushing, wait for that run, check it succeeded, then give the user the link to the release
  (https://github.com/MedRAM-RAM/Jellyarr/releases) and the APK size. Do this in every conversation.
- Never describe the Actions artifact as the way to get the app. If the run fails, read its logs and fix it.
- Stable releases are the owner's call (`release.yml`, tags `v*`); do not create those unasked.
- **Always bump the version** (`versionCode` and `versionName`) before publishing a build. The app does not treat
  a build with the same version as new, so the update bar and the cancel-download feature misbehave otherwise.
- **Release notes = only this release's changes.** Before publishing, replace `app/src/main/assets/release_notes.txt`
  (shown in the app's update dialog and used as the GitHub release text) with `What's new in <version>` and only
  what changed since the previous build. Never keep the notes of earlier versions in it.
- **While an update is downloading, show that it is in progress** ("جاري التنزيل" / "downloading") in the update bar.

## Always publish the site too
- At the end of every task, also publish the website (repo MedRAM-RAM/MedRAM-RAM.github.io): edit it directly on
  `main` (or merge any site branch into `main`), point `FALLBACK_RELEASE` in `src/i18n.js` and the version in
  `index.html` at the new app release, push, and check the "Deploy site to GitHub Pages" run succeeded.

## Working here
- Build check without a device: `./gradlew :app:compileDebugJavaWithJavac` (needs the Android SDK; set
  `sdk.dir` in `local.properties`, which is git-ignored).
- The app targets ARM64 only; services (Jellyfin, Sonarr, Radarr, Prowlarr, Transmission) run as native processes managed by `MediaServiceManager`.
- Stremio addon: `services/StremioBridge.java` (port 7070, secret key in every URL). Everything goes through
  that one port: Jellyfin streams are proxied, the Jellyfin token and API keys (SubDL) must never
  appear in a URL or a log line. Test it against fake Jellyfin servers; real Cinemeta and
  OpenSubtitles work from the sandbox once their hosts are allowed.
- The addon plays the Jellyfin library and serves subtitles, nothing else: no torrent streaming (TorrServer and the Prowlarr
  search were removed in 3.7.0, `MediaServiceManager.removeLegacyTorrServer` cleans old installs) and no catalog lists.
  Titles not in the library are shown by their own addons; ours only adds subtitles to them.
- Discover (`discover/`, Compose): adding a series asks which episodes (`Monitor`: whole, latest, future, missing, first,
  or picked seasons). Picked seasons are added with Sonarr's monitor "none" and then switched on with a PUT, because
  Sonarr's add options overwrite the seasons' flags. Choices live in `DiscoverPrefs`.
- No tunnel: the addon is for the home network only (removed in 3.2.0; a one-time cleanup in
  `MediaServiceManager.removeLegacyTunnel` deletes old cloudflared installs). Do not bring a public address back.
- Finished downloads: `services/AutoImport.java` (every 10 min and CHECK in the Media tab card `ImportNoticeView`)
  looks at files in Downloads/radarr|sonarr that are not in an unfinished torrent and not in Radarr/Sonarr's import
  history; imports with importMode "copy", waits for the command and checks the movie/episode got a file, else the app
  copies it into the movie/season folder and rescans. Unknown files: `services/MediaNameParser.java` (old Fishbowl
  parser), added only on the same title + year when not in the library; the rest waits for the user. Downloads are
  deleted only after import, by `TransmissionAutoCleanup` per `AutomationPrefs.getAfterImport` (one setting).
  Keep `MediaNameParserTest` green.
- Organizer (Media tab > Organize files, `OrganizeScreen`): `OrganizePlanner` decides destinations (old script's season
  rule + library-aware), `OrganizeExecutor` moves/copies with conflict policy, `OrganizeJournal` records for undo; the
  "Radarr / Sonarr first" engine is `AutoImport.organizeOne`. Keep `OrganizePlannerTest` / `OrganizeExecutorTest` green.
- Update download: `ParallelDownloader` (several Range connections, resumable via a .seg file). Keep
  `ParallelDownloaderTest` green. Stable release: dispatch `apk.yml` with channel=stable on a `[skip ci]` commit.
- Arabic UI strings live in `app/src/main/assets/i18n_ar.json` (one line; edit it with a JSON tool).
- Subtitle sync (`services/SubtitleSync.java`): aligns a candidate to a reference by comparing when speech happens
  (language independent), FFT cross-correlation, then Theil-Sen refinement; applied only with a strong, clearly
  better match, otherwise the file is returned unchanged. The reference is never guessed: only the library file,
  a hash-matched subtitle or a subtitle inside the torrent. Keep `SyncTest`-style synthetic tests (known offset,
  fps ratio, cuts, unrelated and partial files) green when changing it.
