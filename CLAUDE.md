# Notes for Claude Code (Aurel Server)

## Releases: always publish the app
The owner wants every app build published as a GitHub **release**, not left as a zip artifact (a zip of a
150 MB APK is hard to extract on a phone).

- CI does it: `.github/workflows/apk.yml` builds the **release** APK signed with the owner's own key (secrets `AURELSERVER_*`, see `docs/SIGNING.md`; no test key exists, a missing key fails the build) and publishes a pre-release
  (`build-<run>-<version>`, raw `.apk` + `.sha256`) on every push to `feature/**`, `ccr-*` and `claude/**`.
- After pushing, wait for that run, check it succeeded, then give the user the link to the release
  (https://github.com/MedRAM-RAM/Aurel/releases) and the APK size. Do this in every conversation.
- Never describe the Actions artifact as the way to get the app. If the run fails, read its logs and fix it.
- Stable releases are the owner's call (`release.yml`, tags `v*`); do not create those unasked.
- **Version numbers go up by one step only**, stable and beta alike: see "Version numbers" at the end of this file. After stable
  5.6.0 come the betas 5.6.01, 5.6.02, ... and then stable 5.6.1. `validateVersionName` allows the leading zero, and updates compare
  `versionCode`, which also goes up by one each build.
- **Always bump the version** (`versionCode` and `versionName`) before publishing a build, in `app/build.gradle` **and**
  in the `AUREL_VERSION_CODE` / `AUREL_VERSION_NAME` env of `.github/workflows/apk.yml` (CI builds with those).
  Check the newest `build-*` release first: another branch may already have used the next number. The app does not treat
  a build with the same version as new, so the update bar and the cancel-download feature misbehave otherwise.
- **Release notes = only this release's changes.** Before publishing, replace `app/src/main/assets/release_notes.txt`
  (shown in the app's update dialog and used as the GitHub release text) with `What's new in <version>` and only
  what changed since the previous build. Write release notes in English only. Never keep the notes of earlier versions in it.
- App release notes and in-app update messages must describe app user-facing changes only. Never include website, dashboard, deployment, or administrative changes.
- **Update the README on every release:** the "Latest release" line near the top of `README.md` must name the new version
  and say what is new in one sentence, and the README must always point to the addons repo by its real name
  (`MedRAM-RAM/aurel-addons`).
- **While an update is downloading, show that it is in progress** ("جاري التنزيل" / "downloading") in the update bar.

## Always publish the site too
- At the end of every task, also publish the website (repo MedRAM-RAM/MedRAM-RAM.github.io): edit it directly on
  `main` (or merge any site branch into `main`), point `FALLBACK_RELEASE` in `src/i18n.js` and the version in
  `index.html` at the new app release, push, and check the "Deploy site to GitHub Pages" run succeeded.

## Security and CI rules
- Third-party GitHub Actions are pinned to a commit SHA with the tag as a comment (Dependabot keeps them current); never use `@v4`-style tags.
- Radarr / Sonarr / Prowlarr downloads are checked against the SHA-256 from Servarr's update API (`install/ServiceChecksums`).
- The addon list can be signed (`services/AddonSignature`, keys in `assets/addons_public_keys.txt`, tooling in `tools/addons-signing/`); do not turn enforcement on before a signed `addons.json` release exists.
- Lint fails the build once `app/lint-baseline.xml` exists; coverage is opt-in (`-Pcoverage`); device tests are in `docs/DEVICE_TESTS.md`.
- The stats dashboard takes its admin key only in a header or the sign-in cookie, never in a URL.

## Working here
- The app is **Aurel Server**, package `com.medram.aurelserver` (renamed from Jellyarr in 5.0.0, installs beside the old app). Classes, files and the repo are now named Aurel (5.0.5). Kept on purpose: the site domain `jellyarr.medram.win` and the `com.jellyarr.addons` API (shared with the
  addons repo) keep the old name (shared with other services or old backups). Stats: https://aurel-stats.medram.win (the old jellyarr-stats domain still works).
- `AurelActivity` is being split into Kotlin feature files. Settings sections live in `settings/`; a section is a page of
  Compose lines (`SettingsLines.kt`: `Group`, `SwitchLine`, `OpenLine`, `PickLine`, `CheckLine`, `ResultLine`, `FoldLine`,
  `CopyLine`..., put together with `LinesPage`), and `SettingsKit` holds the older View pieces that Trakt and the Stremio page
  still use. The companion-service installer (downloads, archives, Termux .deb packages, progress dialog) lives in
  `install/`. Put new code there, not in the activity.
- Settings has four tabs and 12 sections (`ui/settings/SettingsTab.kt`; names in `settings/SettingsPages.kt`, whose `find` also
  knows the names of 5.1.73 and older): General (Appearance & language, Startup & permissions, Storage & backup),
  Services (Start & stop services, Account & linking, Downloads & search sites), Addons (Languages & subtitles, Watch in
  other apps, Trakt), System (Updates, Check & help, About the app). A new setting goes into the section it belongs to;
  one switch exists in one place only. A section with several subjects has tabs (`SettingsKit.pages`).
- Build check without a device: `./gradlew :app:compileDebugJavaWithJavac` (needs the Android SDK; set
  `sdk.dir` in `local.properties`, which is git-ignored).
- The app targets ARM64 only; services (Jellyfin, Sonarr, Radarr, Prowlarr, Transmission) run as native processes managed by `MediaServiceManager`.
- Settings > Languages & subtitles (`settings/SubtitlesSettings.kt`): Jellyfin's
  metadata / audio / subtitle languages (`services/MediaLanguages`, ISO 639-2/B codes, names sorted by the UI language),
  automatic subtitles and intro skipping, all kept on the server by `services/JellyfinMediaSetup` (5-minute idempotent
  pass: server + library metadata language, every user's SubtitleMode "Always" and language choices, Intro Skipper
  plugin installed from intro-skipper.org with intros only, Jellyfin restarted for it only when nothing plays).
  `services/AutoSubtitles` asks the addon's `/jellyfin/subtitles` endpoint, keeps up to 5 per language picked by
  `services/SubtitleTiming` (speech-timing agreement with the video's own text subtitles or between candidates, constant
  offsets corrected) and writes `<video>.Aurel <n>.<lang>.srt` beside the video. Keep `SubtitleTimingTest` and
  `JellyfinMediaSetupTest` green.
- Addons: the Stremio & Nuvio addon and the Jellyfin subtitles plugin live in **MedRAM-RAM/aurel-addons** and are
  installed, updated and removed from Settings > Watch in other apps (`settings/StremioSettings.kt`). The Stremio addon is a
  code addon: a jar with classes.dex that `services/AddonManager` loads with a DexClassLoader and drives through
  `com.jellyarr.addons.api.Addon` / `Host` (the same two files as in the addons repo: change both together). It draws its
  own settings from `Addon.describe()`, so a new setting needs no app release (its texts are translated by the app's
  dictionaries: never delete a key only because no source of the app uses it). `services/AddonUpdater` reads the latest
  release's `addons.json` (every 12 h), checks the SHA-256, stores it under files/addons; CI bundles the newest copy as an
  asset (`assets/addons/stremio-bridge/`, offline fallback). The newest of download and bundled copy runs.
- The addon (code in the addons repo: `StremioBridge`, port 7070, secret key in every URL) plays the Jellyfin library and
  serves subtitles. The Jellyfin token and API keys (SubDL) must never appear in a URL or a log line. Its tests
  (`StremioBridgeTest`, ...) run in the addons repo.
- The addon plays the Jellyfin library and serves subtitles, nothing else: no torrent streaming (TorrServer and the Prowlarr
  search were removed in 3.7.0, `LegacyCleanup.removeTorrServer` cleans old installs) and no catalog lists.
  Titles not in the library are shown by their own addons; ours only adds subtitles to them.
- Discover (`discover/`, Compose): adding a series asks which episodes (`Monitor`: whole, latest, future, missing, first,
  or picked seasons). Picked seasons are added with Sonarr's monitor "none" and then switched on with a PUT, because
  Sonarr's add options overwrite the seasons' flags. Choices live in `DiscoverPrefs`.
- No tunnel: the addon is for the home network only (removed in 3.2.0; a one-time cleanup in
  `LegacyCleanup.removeTunnel` deletes old cloudflared installs). Do not bring a public address back.
- Importing finished downloads is Radarr / Sonarr's job only (they copy, then remove the download themselves). The old
  organizer, AutoImport, MediaNameParser, the duplicate purge and the folder quarantine were deleted in 4.66.0; do not
  bring an app-side mover back. Media tab > Import (`ui/media/MediaTab.kt`) is their manual import: it lists
  `GET /api/v3/manualimport` for a folder, lets the user pick the movie / series + episodes, and sends the `ManualImport`
  command (copy or move). Parsing and the command entries live in `services/ArrManualImport.kt` (keep
  `ArrManualImportTest` green). Media tab sections: Import, Libraries, Tools, Download quality.
- Finished downloads Radarr / Sonarr hold back (`importBlocked`): they grab a release by its IMDb number, but import only one
  whose name and year are exactly the title's. `services/BlockedImports` (5.6.01; `services/ArrCare` runs it every 5 minutes)
  confirms those with the service's own `ManualImport` command, and only when the title is certain: the one it was grabbed for
  when a telling word and the year agree, the one the user picked it for (`ManualGrab.picked`), or the exact name.
  `services/TitleMatch` compares with every name the service knows (the folder has the English one of a translated title);
  its `likely` is only ever a proposal on the Import screen. Ask for a held download by its id, never by its folder: only then
  does the service say which title it was grabbed for. Keep `TitleMatchTest` and `BlockedImportsTest` green.
- Navigation: bottom bar `ui/shell/BottomNav.kt` (icons only; Floating, Line or Island, Settings > Appearance & language,
  `AppTheme.getNavStyle`); its Menu item opens the services menu `ui/shell/ServicesMenu.kt` and its three bars morph into an X
  (`MenuMorphDrawable`). The menu has four ways to show itself (`ui/shell/MenuBody.kt`: Arc, Row, Grid, List; same settings page,
  `AppTheme.getMenuStyle`, which goes with the bar until one is chosen). Each takes the bar's own shape (`BarShape`, shared by
  both; the arc's places are in `ArcPlaces`) and grows from the Menu item, so it stands on the right in Arabic: a change to one
  must be looked at in all twelve mixes and both directions (`MenuShots`; keep `ServicesMenuTest` and `ArcPlacesTest` green).
  State dots: filled = on, ring = off; a name that is not written shows on a long press. The bar stays usable above the
  open menu. There is no side drawer and no edge swipe; keep bottom-bar screens out of the services menu. Notifications are the
  header bell only (not in the services menu), and the header has no Menu button (the bottom bar has it).
- Look (`AppTheme`, rules in `design-system/aurel/MASTER.md`): six ready-made looks (`LOOKS`) made of independent choices:
  mode, accent, surface (filled / none / outlined), ground (plum / accent / neutral), icon colours (by section / one),
  corners, bottom bar. One face, Readex Pro (`AppFonts`), for Latin and Arabic together. `fill()` is the lit sign and the one
  main button of a screen, `accent()` is for text and progress, `section(MOVIES...)` the fixed colour of a section. A theme
  change always rebuilds the activity behind a cross-fade (`ThemeSwitch`); do not go back to recolouring views in place.
  Compose screens use `jxColorScheme()` (every M3 role set, or Material's purple leaks in) and the kit in `ui/design/`;
  dialogs use `ui/ThemedAlert` instead of `AlertDialog.Builder`, or `Widgets.dialog`, whose content scrolls so its
  buttons never leave the screen (`DialogButtonsTest`; no Compose `verticalScroll` inside its content). Keep `AppThemeAppearanceTest` green (contrast of every mix).
- Services are named by what they do (`ui/ServiceLooks`: `title` = Movies, `program` = Radarr, small under it) everywhere, the
  notification, tile and widgets included.
- Look at a change without a phone: `AUREL_SHOTS=<folder> ./gradlew :app:testDebugUnitTest --tests '*shots*'` draws the
  screens to PNG (and their texts to .txt). A new screen gets a shot in `app/src/test/java/.../shots`.
- Service screens (`ui/page/PageScreen` + `PageUi`): the summary is one line; the search field opens from a search button
  (`Toolbar.collapsible = false` keeps it always visible, e.g. Prowlarr search). Home tiles: `ui/home/ServiceTiles`
  (layout and order from Settings > Appearance & language > Home; keep `ServiceTilesTest` green). A page is data
  (`Page` of `Block`s): `Block.Body` is translated unless `raw = true` (titles, descriptions, paths).
- No aria2: it was an experimental second torrent engine (4.59-4.70) and was removed in 4.71.0. Transmission is the only
  download client; `LegacyCleanup.removeAria2` cleans old installs (binary, config, engine pref, Arr client). Do not bring an
  engine switch back.
- Download clients: the "transmission" slot runs Transmission or qBittorrent (`QBit.enabled`, `ui/services/DownloadClientSwitch`,
  `MediaServiceManager.chooseDownloader`). Switching is **refused** while the current client holds any torrent (running, or
  finished and not yet imported by Radarr / Sonarr): moving torrents between clients lost tasks in 5.0.38-5.0.40, so do not
  bring automatic moving back. qBittorrent is our own NDK build (`tools/qbit-android`, CI `qbit-android.yml`): Qt built as
  plain Linux on bionic (a Qt-for-Android build calls Java and crashes). Never release a new binary without its emulator
  test passing; `QBit.URL_BINARY` / `SHA256` / `DownloadSizes.QBIT_BYTES` point at the published `qbit-5.3.1-android-<run>`
  release. The Web UI login lives in qBittorrent.conf's `[WebUI]` group (`QBit.conf`). `QbitIntro` is the once-only message
  after the update that explains the new client.
- qBittorrent's pack (5.6.0) also holds the Python its search plugins need (`python.sh`: python.org's Android build, our own
  `python3` program, and `_multiprocessing`, which Android has no semaphores for) and Mozilla's certificates; `QBit.environment`
  points the process at them and at a temporary folder of its own. `QBit.DEFAULTS` are filled in only where qBittorrent.conf has
  no value: plain reads and writes (mapped files take the memory and fail on storage opened with direct I/O), a one-minute
  lock-out after wrong passwords (it hits the app, Radarr and Sonarr too, all on 127.0.0.1), resume data every minute, a stop
  that waits at most ten seconds for the network after everything is saved (`build.sh` makes the process end right there, and
  repairs libtorrent: uTP connections that waited for a closed socket kept a stop from ever ending; look whether a newer one
  still needs that). An
  outdated build is replaced while it runs (`updateQbit`, `QBit.replace` by renaming); only one that may not run at all
  (`QBit.broken`) is replaced before the start, so a new pack's predecessor goes into `QBit.WORKING`. The pack's tests are
  `test/emulator.sh` (x86_64, Android 8 to 17, from an app process) and `test/arm64.sh` (the ARM64 file itself, in QEMU).
  Commit words: `[qbit-publish]` releases the pack, `[qbit-compare]` also measures mapped files.
- Ports: `services/Ports.kt` is the only place with a service's port number; never write 8096, 7878... anywhere else. Before a
  start the manager takes back a port held by our own leftover process, and moves to a free one (`Ports.move`) when another app has it, then
  links the services again and tells the user once (`ui/services/PortDialog`, which also changes a port by hand). An answer on the
  Jellyfin port is ours only when its `Id` is (`services/JellyfinIdentity`). The Stremio addon (aurel-addons, `StremioBridge.JF`)
  still expects Jellyfin on 8096. Keep `PortsTest` green.
- Installed services (start/stop/install/remove) live in Settings > Start & stop services (`ui/services/ServicesTab.kt`,
  shown full page by `SettingsTab`), not in the Media tab.
- Download quality has **one** screen and one Apply: Media > Download quality (`DownloadQualityView`), which shows the
  active profile per service, the resolution and size level, and an Advanced part (filters, exact MB limits, extra
  profiles). `services/DownloadQuality` decides and activates, `services/StackPresets` writes; sizes are MB per item
  from `stack_presets.json`, scaled by the level (`sizeForLevel`), and the app's own profile is
  `Aurel Server Download quality` (`ownProfile`). Settings > Downloads & search sites (`DownloadsSettings`) only links to that
  screen, and holds the Prowlarr sites (`IndexersSettings`). Do not add a second place that
  writes quality profiles or quality definitions; the old `ArrQuality` and the Setup presets page were removed in
  5.0.15. New titles only: a change never reassigns titles already in the library.
- 720p is the last choice of the app's 1080p profile (5.6.01). Two groups, `720p` below `1080p` (`StackPresets.regroup`: Sonarr's
  own order has 720p from the web above 1080p from television), and a delay profile of our own that holds a release back
  until it is 12 hours old unless it is 1080p (`services/Wait1080`): YTS puts 720p out hours before 1080p. It holds only for
  titles on the app's own profile, which the service tags itself (auto tag); never put a delay on the global delay profile
  (id 1), it holds for every profile. Searches started by a command never wait, so an automatic one must leave out what came
  out in the last 12 hours (`SonarrMissingSearch.searches`). Profiles from before 5.6.01 are repaired once
  (`DownloadQuality.keep720Last`). Keep `Last720Test`, `Wait1080Test` and `SonarrMissingSearchTest` green.
- Manual picks always download (`services/ManualGrab.kt`, 5.1.67): quality settings steer automatic downloads only.
  Interactive search grabs the service's own result with POST /release (no profile check, no confirm). An early Prowlarr
  result is pushed; if refused it is matched in the service's list when its search ends, else added straight to the
  download client in the service's folder. Prowlarr has no download client of its own: its Send uses `ManualGrab.toClient`.
  Never merge a feature branch without checking `git log origin/main..<branch>`: watch links (5.2.0) were lost that way.
- First-run setup (`ui/setup/`): three full-screen steps with a pinned button and no scrolling (`SetupOverlay`, `SetupSteps`,
  `SetupFrame`): what will be installed, name and password, permissions. When a step does not fit, the sign at the top
  shrinks before anything scrolls. Then `SetupTasks.runAuto` does the rest (Jellyfin, companions, sign-in, quality, linking,
  every recommended indexer with `Selection.forceIndexers`). The overlay closes at once; a strip under the header
  (`SetupOverlay.buildStrip`) shows the progress with Details / hide, and `ui/home/FirstSteps` says what to do next. `SetupChecks`
  looks at the processor, space and internet before anything starts and turns every failure into plain words
  (`explain`, `explainService`); a failed part can be tried again alone. New installs only (`applyStartDefaults`, never after a
  restore): auto start on, quality `DownloadQuality.freshSelection` (smallest 1080p with `fallback720`, 720p on smaller
  screens, never 4K). Keep `SetupTapTest`, `SetupChecksTest` and the setup shots (320 dp wide included) green.
- Errors are shown in plain words with the button that helps: `SetupChecks` for the server and installs,
  `services/ArrMessages` for what Radarr / Sonarr / Prowlarr answer. Only the logs stay in raw English.
- Update download: `ParallelDownloader` (several Range connections, resumable via a .seg file). Keep
  `ParallelDownloaderTest` green. Stable release: dispatch `apk.yml` with channel=stable on a `[skip ci]` commit.
- Internet outages (`services/NetworkRecovery`): when the internet (validated network) returns after 15 s or more offline,
  the Prowlarr / Radarr / Sonarr / Transmission instances that were running are restarted first, then indexers and download
  clients are tested (`/health` flags them, `testall` clears what works) every 30 s for ~20 min, restarting a service that
  stays broken (3 bad rounds). The same check runs every 10 min while online (20 min restart cooldown). Jellyfin is never
  restarted for lack of internet; it is restarted only if it answers on 127.0.0.1 but not on the phone's LAN address.
  Icon buttons (`UiKit.icon*`) draw their icon as an image span inside the button text.
- `MediaRootMigration` (5.1.5): once, at process start before any service, renames `JellyarrMedia` to `AurelServerMedia` when saved
  settings still point at it, then rewrites the paths in prefs, service configs / databases and torrent resume files (bencode). Waits while
  a stack port answers; marker `files/media_root_migration`. Keep `MediaRootMigrationTest` green.
- Texts are written in English in the sources and translated by `I18n` from `app/src/main/assets/i18n_<language>.json` (11
  files, one line each; edit them with a JSON tool). Only keys inside their `exact` and `templates` objects are loaded; a
  top-level key is ignored. A new text needs all 11 languages: `ScreenTextsTranslatedTest` finds texts without an Arabic one
  and `I18nDictionariesTest` keeps the other languages complete.
- Arabic lines with Latin parts: put values in with `F.tf` / `ltr()` (they isolate only the Latin parts; never nest isolates,
  Android up to 14 draws them in the wrong order). Text isolated as a whole is a name and is not translated. Digits are
  Latin, `F` formats dates in the app's language. `ArabicCounts` gives a counted noun its right form, so write "{0} فيلم" in
  the dictionary and not a form of your own.
- Subtitle sync (`services/SubtitleSync.java`): aligns a candidate to a reference by comparing when speech happens
  (language independent), FFT cross-correlation, then Theil-Sen refinement; applied only with a strong, clearly
  better match, otherwise the file is returned unchanged. The reference is never guessed: only the library file,
  or a hash-matched subtitle. Keep `SyncTest`-style synthetic tests (known offset,
  fps ratio, cuts, unrelated and partial files) green when changing it.

- Trakt live scrobble also covers other players on the phone (`services/ExternalPlayback.kt`, `AurelMediaListener`): the
  media sessions of Stremio / Nuvio with other addons or any video player are read with notification access, the title is
  matched on Trakt by name (and S/E or year), and a title already scrobbled from Jellyfin is skipped. Own switch
  (`TraktApi.prefs` key `external`, on by default). Keep `ExternalPlaybackTest` green. The addons are shown as Aurel;
  their ids (`app.jellyarr.bridge`, the plugin GUID, `JellyarrSubtitles.dll`) and the `Jellyarr Subtitles_<version>` plugin
  folder prefix stay so old installs keep updating.
- Messages to users without an update (`services/Announcements.kt`): a dialog shown once per id. Sent from the stats
  dashboard (`stats-worker`, section "رسالة جديدة": Arabic / English text, version range, last day, https link, preview,
  send, edit, pause, delete), served at https://aurel-stats.medram.win/announcements.json from the D1 table `messages`.
  The app also reads the site's static `public/announcements.json` (4.73.0 read only that one). Keep `AnnouncementsTest` green.
- Aurel Player (5.4.0): `install/PlayerInstall` downloads its latest stable release in the version for this device (`ApkAssets.pick`),
  checks the SHA-256 and opens the installer. `PlayerLinkActivity.PLAYER_CERT_SHA256` is the release key both apps share.
- Watch links (`gateway/`, 5.1.01): `AurelGateway` listens on port 8097 (started with `JellyfinServerService`). A link
  `http://<phone>:8097/k/<key>` pasted as the server address of a Jellyfin app shows Aurel's own page
  (`assets/aurel-web/`, plain JS; the bundle must stay named `main.*.bundle.js`, the Jellyfin Android app waits for it and
  then adds its NativeShell). Every other path is proxied to Jellyfin with `/k/<key>` removed and the link user's token
  added as a header (`GatewayHttp.upstreamRequest`); the page and its URLs only carry the placeholder token `aurel-link`.
  5.3.01: every app on a link is a Jellyfin device of its own. `GatewayHttp.who` reads the device an app names in its own
  `Authorization` header, `GatewayLinks.enter` signs it in once with a token of its own (`apps_<key>`, at most 24 per link,
  the one unused for longest is signed out). Requests that name no device (the watch page) and apps Jellyfin turned away
  share the link's own device (`Link.own`, token `tok_<key>`). `/aurel/hello` says so with `"Devices": true`, which Aurel
  Player needs before it offers "play on another device" on a link.
  Tokens come from a known password or a Quick Connect code the admin key approves (`GatewayLinks.signIn`); logout and
  server administration are refused (`GatewayHttp.guard`). `/aurel/api/` serves info, Cinemeta lists + requests
  (`DiscoverRepository`) and the Radarr / Sonarr queue. Links are made per user in Settings > Watch in other apps > Links
  (`settings/WatchLinksSettings.kt`). Keep `GatewayHttpTest` and `AurelGatewayTest` green.
  5.1.70: each link also has a "This phone" address `http://127.0.0.1:8097/k/<key>` (never changes, works offline).
  `/aurel/hello` (no key) tells Aurel Player the server name / id; the gateway is announced as `_aurel._tcp` (NSD,
  `GatewayDiscovery`). Sign-in calls through a link (`/Users/AuthenticateByName`, Quick Connect) are answered by the
  gateway as the link's user with the placeholder token (`GatewayHttp.localCall`, `GatewayInfo`), so any Jellyfin app
  enters. Quick Connect is kept on (`GatewayLinks.ensureQuickConnect`) and codes are approved per user in the same
  place. `gateway/PlayerLinkActivity` (action `com.medram.aurelserver.action.LINK_PLAYER`) gives Aurel Player on
  the same phone its main user's key, only to package `com.medram.aurelplayer` with its certificate SHA-256.
  5.3.02: `/aurel/api/` is level 2 (`GatewayApi.LEVEL`, `"Api": 2` in `/aurel/hello`): `title`, `item`, `request` with seasons or a
  part, `wanted`, `search`, and for administrators `another`, `cancel`, `forget`, `status`, `start`. Aurel Player reads the level before it offers any
  of it, so raise it when a call changes. An account of the Jellyfin server may call it with its own token (`GatewayCallers`); a link
  asks for titles only while its switch is on (`GatewayLinks.mayAsk`). `POST /aurel/pair` (`SignInAsk`) shows a sign-in code of a
  device in the home network, and never lets anyone in by itself. Titles open in the player with `gateway/PlayerApp`. Keep
  `GatewayApiTest` and `SignInAskTest` green.
  5.4.01: level 3 (`people`, `guest`, `POST person`). Aurel Player on the same phone asks `PlayerLinkProvider` (authority
  `com.medram.aurelserver.player`, `call` only; `PlayerTrust` checks package and certificate): `people` lists the accounts, `link` gives one
  person's link on 127.0.0.1, and Jellyfin is started when it is off (`LocalLink`). `PlayerLinkActivity` stays for players before 2.13.0.
  Guests with a history of their own: `GatewayPeople` makes a Jellyfin account that sees the same libraries as the link's owner, without
  any right over the server (switch `own_people`, at most 30; only people made here can be removed here). Keep `PlayerLinkProviderTest` and
  `GatewayPeopleTest` green.
  5.6.11: level 4 (`releases`, `POST grab`, `quiet` in `request`), administrators only: every release Radarr / Sonarr find for a film, a season
  or an episode, and the one picked is downloaded without a profile check. Links and keys of a release stay on the server.
- Pictures while seeking (5.6.11, `services/SeekPictures`, switch in Languages & subtitles > Subtitles, on by default): switches Jellyfin's
  trickplay on once per video library and runs its task once while nobody plays. Keep `SeekPicturesTest` green.

## Android skills (permanent)
- On every code, Gradle, test, UI or CI task, load `.claude/skills/android-dev-standards` first. It fixes the stack
  (Views + UiKit, Compose + Material 3 in `discover/`, manual DI, SharedPreferences, Coil 2, JUnit4 + Robolectric), routes
  to the right installed skill, settles conflicts between skills and lists the checks to run before finishing.
- Installed skills, their sources and pins: `docs/CLAUDE_SKILLS.md` and `tools/claude-skills/skills.lock.json`.
  Refresh or verify with `python3 tools/claude-skills/sync_skills.py [--check]`. Do not edit vendored skills in place.
- `scrolltide-ai-studio` is for websites only; it never changes the app.
- Commits that change only skills, docs or tooling end with `[skip ci]` (no APK with an unchanged version, no release).

## Design rules (unprompted)
Skills in `.claude/skills/unprompted*` (github.com/mocasus/unprompted, MIT), mode `during` (`.unpromptedrc.json`). Follow them for any UI or copy change.

## graphify

This project has a knowledge graph at graphify-out/ with god nodes, community structure, and cross-file relationships.

Rules:
- When graphify-out/graph.json exists, use the graph before your first grep, search or source-file read for a codebase question, and put this rule in every subagent prompt that explores code. For a precise structural lookup, run a terse `file:line` command — `graphify def NAME`, `graphify callers NAME` / `graphify callees NAME` (add `--depth 3` for callers of callers), `graphify chain FROM TO`, `graphify importers FILE`, `graphify tests NAME`, or `graphify outline FILE`; `callers` already cross-checks with rg, so do not grep again to confirm. Use `graphify query "<question>"` for a broad question about how a feature spans files. Read raw files only for the lines these commands point to. Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for focused concepts. When the answer is under a Markdown heading, `graphify section "<heading>"` prints that section's text, so the .md need not be opened. These return a scoped subgraph, usually much smaller than GRAPH_REPORT.md or raw grep output.
- If graphify-out/wiki/index.md exists, use it for broad navigation instead of raw source browsing.
- Read graphify-out/GRAPH_REPORT.md only for broad architecture review or when query/path/explain do not surface enough context.
- After modifying code, run `graphify update .` to keep the graph current (AST-only, no API cost).
- A committed graphify-out/graph.json is rewritten whole on every build, so a large diff to it in a pull request is expected. Do not flag it as churn or suggest skipping the graph rebuild or its hooks.

<!-- token-workflow:start -->
## Token-efficiency workflow (permanent)
- **Language and voice:** answer the user in Arabic, caveman style: answer first, no greeting, recap or progress chatter. Code, commands, paths and errors stay exact. Skills `caveman` (JuliusBrussee/caveman) and `ponytail` (DietrichGebert/ponytail) stay on; repo rules (English release notes, etc.) win.
- **Shell output:** RTK compresses it through a PreToolUse hook (`.claude/hooks/token-tools.sh`, `rtk gain` shows savings). If a result is empty or garbled, rerun it as `rtk bypass <cmd>`. Do not prefix `rtk` by hand or add another compressor on top. Headroom is local-only (`headroom wrap claude`, telemetry off): cloud sessions own `ANTHROPIC_BASE_URL`, so never wrap or re-route them.
- **Models:** Haiku for search, listing, renames, log triage and boilerplate; Sonnet for normal features and debugging; Opus for architecture, hard bugs and critical review. Use the cheapest that fits. Never enable extra paid usage. `/advisor` (Opus advising a Sonnet session) bills usage credits and needs the user's one-time consent: do not set `advisorModel`; when it is on, call it only before an architectural choice, after two failed fixes, and before a critical review.
- **Context:** one task per session (`/clear` between unrelated tasks). Do not re-read unchanged files. Read ranges (offset/limit), use graphify or a targeted grep first, `git diff --stat` then per-file diffs. Never load whole repositories.
- **CI and builds:** read only the failing job's log tail first (`gh api repos/{o}/{r}/actions/jobs/{id}/logs | tail -n 80`). Do not rebuild when inputs are unchanged; use incremental Gradle. Never skip required tests or release checks.
- **Handoff:** near context exhaustion, or when asked, write `HANDOFF.md` (about 40 lines): objective, done, modified files, decisions, remaining, known issues, branch and commit, build and test status, exact next steps. On resume read it first and continue without redoing work; delete it when the task ends.
<!-- token-workflow:end -->

## "Merge and publish as stable" rule (owner's standing order, all repositories)
When the owner says "ادمج وانشر كمستقر" / "merge and publish as stable", it means: merge **every branch** worked on since the
last stable build into `main` (check all remote branches with `git cherry` / `git log main..<branch>`, not only the current
one; port the content when a branch is too old to merge), make sure nothing is left on a side branch, then publish the stable
release from `main`. Never publish a stable build that leaves earlier branch work out.

## Version numbers (owner's standing order, all repositories)
Every release is exactly **one step** above the release before it, however big the change is. Never skip or jump.
- **Stable:** the last number goes up by one: `1.1.1`, `1.1.2`, ... `1.1.9`, and after 9 comes `1.2.0` (after `1.9.9` comes `2.0.0`).
- **Beta (pre-release):** also one step at a time, written as one more digit behind the last stable: after `1.2.0` come
  `1.2.01`, `1.2.02`, ...; after `1.2.1` come `1.2.11`, `1.2.12`, ...
- The stable after some betas is one step above the last **stable**: `1.2.0`, `1.2.01`, `1.2.02`, then `1.2.1` (not `1.3.0`).
- Before you choose a number, look up the newest release and the newest stable, and count from them.
