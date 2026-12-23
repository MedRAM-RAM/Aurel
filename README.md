<p align="center"><img src="art/logo/aurel_logo.svg" width="112" alt="Aurel Server logo" /></p>

<h1 align="center">Aurel Server</h1>

<p align="center">
  <b>Your phone becomes the whole home cinema: library, search, downloads and streaming, managed from one screen.</b><br>
  <i>Jellyfin, Radarr, Sonarr, Prowlarr, Transmission and a Stremio addon, set up and kept in sync for you.</i>
</p>

<p align="center">
  <a href="https://github.com/MedRAM-RAM/Aurel/releases"><img src="https://img.shields.io/github/v/release/MedRAM-RAM/Aurel?include_prereleases&style=flat-square&label=Release&color=3DDC84" alt="Latest release" /></a>
  <a href="https://github.com/MedRAM-RAM/Aurel/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/MedRAM-RAM/Aurel/build.yml?style=flat-square&logo=githubactions&logoColor=white&label=CI" alt="CI" /></a>
  <img src="https://img.shields.io/badge/Platform-Android%20ARM64-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android ARM64" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL%20v3.0-F1C40F?style=flat-square" alt="GPLv3" /></a>
</p>

---

**Latest release: [5.6.1](https://github.com/MedRAM-RAM/Aurel/releases/latest)** (stable) · The services menu comes in four forms that match the bottom bar, 720p is taken only when no 1080p release comes, and many more finished downloads reach the library by themselves.

You can [support Aurel on Ko-fi](https://ko-fi.com/medram) from the Settings header, next to notifications.

## What it is

Aurel Server is a home media server you carry in your pocket. Install one APK on an Android phone or TV box and it
runs the full stack natively, without root, containers or a cloud account, then does the tedious part for you:

- **Set up in minutes, not evenings.** One account for every service, ready-made indexers and quality profiles,
  and downloads, search sites, API keys and folders linked together for you.
- **Run it all from the app.** Native screens for Radarr, Sonarr, Prowlarr, Transmission and your Jellyfin library,
  a Discover screen to find and add titles, storage across drives, backups and automation. No web dashboards to juggle.
- **Watch anywhere at home.** Jellyfin for every device, plus a built-in Stremio addon for Stremio and Nuvio:
  your library with direct play, and subtitles that are checked and synced automatically. Just copy the addon URL; nothing to configure on a router or a domain.
- **12 interface languages** with right-to-left Arabic, and six ready-made looks you can mix: colours, cards, corners, pure black.

## Services

| Service | Port | Role |
| :--- | :--- | :--- |
| **Jellyfin** | `8096` | Media server: libraries, streaming, hardware transcoding |
| **Sonarr** | `8989` | TV shows: monitoring, search, import and renaming |
| **Radarr** | `7878` | Movies: monitoring, search, import and renaming |
| **Prowlarr** | `9696` | Indexer manager, synced to Sonarr and Radarr |
| **Transmission** | `9091` | BitTorrent download client |
| **Aurel Server addon** *(optional)* | `7070` | Stremio addon for Stremio and Nuvio on your home network (built into the app) |

All services listen on the phone and on your local network only.

## Features

### Everyday use
- **One app, one account.** A single username and password for Jellyfin, Sonarr, Radarr, Prowlarr and
  Transmission, kept in sync from Settings › **Account & linking**. With an account set, the web interfaces always ask
  for it, so signing out really signs out.
- **Named by what they do.** Every service carries its function in your language (Movies, Series, Downloads, Search sites,
  Library) with the program's own name small under it.
- **Discover.** Browse and search movies and series, see whether a title is already in your library or wanted, and add it to
  Radarr or Sonarr in one tap. For a series you choose which episodes to monitor: everything, latest season, future
  episodes, missing, the first season or seasons you pick.
- **Downloads.** One list for everything that is downloading, with pause / start all, selection and limits. Radarr and Sonarr
  download into their own folders by label and import the finished files themselves.
- **Built-in clients.** Full Sonarr, Radarr, Prowlarr and Transmission screens (library, add, interactive search,
  calendar, queue, history, wanted, system) and a Jellyfin library browser. Every screen has the same one-line summary and
  a search button that opens the search box only when you need it.
- **Home.** A sign that lights up while the server runs, with the address for your other devices, every unfinished
  download in one bar, a tile for each service, and the phone's processor, memory and free space. Tap a tile for its
  address and quick actions (web page, start / stop, restart, logs, details).
- **Services menu.** Tap **Menu** in the bottom bar (its three bars fold into an X) for the services, each with a green dot
  while it runs and an empty ring while it is off, and for Media and Activity. It takes the shape of your bottom bar and
  opens from the side your language starts at.

### Set-up and management
- **First setup in three steps.** What will be installed, a name and a password, the permissions; then the app installs
  the services, links them and adds the search sites by itself while you look around. Each step fits the screen, and a
  step that fails says why in plain words and can be tried again.
- **Linking.** Settings › **Account & linking** connects download folders, the download client, the search sites, API keys
  and existing media, again by itself whenever a service is installed or switched on.
- **Download quality.** Media › **Download quality** shows the profile Radarr and Sonarr give to new titles and sets
  it in one place: a resolution, a size level, and — folded away — the smart filters that block CAM, 3D and
  hardcoded-subtitle releases, the exact MB limits and the extra ready-made profiles (*Saver 720p*, *Balanced 1080p*,
  *High 4K*). One **Apply** writes all of it; re-applying updates what Aurel Server created and never touches your own
  profiles. The ready-made search sites (public, each tested when added) are in Settings › **Downloads & search sites**.
- **Manual import.** Media › **Import** is Radarr's and Sonarr's own manual import: pick a folder, choose the movie or
  series and episodes for each file, and copy or move them in. Finished downloads are otherwise imported by Radarr and
  Sonarr, never by the app.
- **Media storage.** Movies and TV libraries as Jellyfin sees them, with their folders, sizes and the drive
  they live on. Move a library folder to another path or another drive; Jellyfin, Radarr and Sonarr are
  updated automatically.
- **Companion services.** Install, start, stop and remove Sonarr, Radarr, Prowlarr and Transmission from
  Settings › **Start & stop services**.
- **Check & help.** Settings › **Check & help** tests the phone, permissions, internet, space and services, says what is
  wrong with a button that fixes it, and holds the playback test, the repair tools and the logs.
- **Trakt.** Use your own Trakt app to sync watched history and send Trakt lists to Radarr and Sonarr.
- **Automation and recovery.** Transmission auto-cleanup and auto-recheck, automatic missing-episode search, Wi-Fi-only mode.
  When the internet comes back after an outage, the services that were running are checked and restarted if they stay
  broken, so downloads resume without you opening the app.
- **Updates in the app.** Stable and beta channels, fast parallel download that resumes, install from the notification.
- **Backup & restore** of every service configuration and database.

### Appearance (Settings › Appearance & language)
- **Ready-made looks:** *Aurel* (plum with a gold sign and a colour for every section), *Daylight*, *Violet*, *Lit sign* (no
  cards), *Black* for OLED screens and *Control room* (neutral graphite, sharp corners), each with a live picture.
- **Or mix your own:** system / light / dark / black, ten accent colours or your wallpaper's (Android 12+), filled, outlined or
  no cards, the tint of the background, one icon colour or one for each section, corners, and high contrast.
- **Bottom bar:** icons only: *Floating*, *Line* or *Island*.
- **Services menu:** what the bar's Menu button opens: *Arc*, *Row*, *Grid* or *List*, each drawn to match the bar you chose.
- **Home services:** lay the service tiles out as *Balanced* (rows that always fill the width, 5 services = 3 + 2), *Grid*,
  *Compact* or *List*, ordered by default, running first, A–Z or your own order.
- **Arabic, Bengali, Simplified Chinese, English, French, German, Hindi, Indonesian, Japanese, Portuguese, Russian and Spanish** with offline dictionaries. **Home screen widgets** and a quick-settings tile.

### Streaming and subtitles
- **Stremio addon.** Installed from Settings › **Watch in other apps** (it is downloaded from
  [aurel-addons](https://github.com/MedRAM-RAM/aurel-addons) and kept up to date). Add its URL to Stremio, or to
  any app that takes Stremio addons (**Open in Nuvio** hands the address to Nuvio), and you get your Jellyfin library with
  direct play, plus subtitles from Jellyfin, SubDL, Wyzie, SubSource, OpenSubtitles.com (your own keys), OpenSubtitles V3
  and any other Stremio subtitle addon (shown in turn so no source fills the list), in the languages you pick, with the
  ones that match the playing file first (old Arabic/Hebrew/Cyrillic files are converted to UTF-8). Titles that are not
  in your library are shown by their own addons; ours only adds subtitles to them.
  **Automatic subtitle sync:** the best subtitles of each language are downloaded while the list is built and checked
  (really the right script, then timing against something known to fit the video: a subtitle that matched the file's
  hash, or a text track of the library file). A clearly out-of-sync subtitle is shifted (offset, 23.976/24/25/30 fps
  conversions, one cut point) and anything doubtful is left untouched. Each subtitle's `title` (shown by Nuvio and other
  players) says the source, the fit percentage and what was done. Jellyfin's key never appears in a URL.
  It works on your home network: the device that plays must be on the same Wi-Fi as the phone. No tunnel, account or
  domain is needed.
- **Languages and automatic subtitles.** Settings › **Languages & subtitles** holds Jellyfin's metadata, audio and subtitle
  languages (chosen from full language names, applied to the server, the libraries and every user), downloads up to 5
  subtitles per language for each new title as soon as it reaches the library (best timing first, saved beside the
  video), and installs Intro Skipper for a Skip intro button. You never need Jellyfin's web settings for this.
- **Subtitles inside Jellyfin.** A small Jellyfin plugin, *Aurel Subtitles* (`jellyfin-plugin/`, built in CI; its
  structure follows [subbuzz](https://github.com/josdion/subbuzz) by josdion, GPLv3), adds an Aurel Server source to Jellyfin's own
  *Search for subtitles*. It asks the app on the same phone, so Jellyfin gets the same sources, ranking and sync as the
  Stremio addon. The app installs and updates it by itself and manages it from Settings › Languages & subtitles.

## Download quality

**Media › Download quality** is the one place quality is set; Radarr and Sonarr must be installed and running. The
screen has three parts: the profile each service currently gives to new titles (tap to pick another), the resolution
and size level for new downloads, and an **Advanced** part with the smart filters, the exact size limits and extra
profiles. One **Apply** writes everything.

The app keeps a single profile per service, `Aurel Server Download quality`, built from the chosen resolution (web,
HDTV and Blu-ray of that resolution; remux and raw disc releases are left out) and made the profile new titles are
added with, from Discover, from Trakt lists and by hand. Titles already in the library keep the profile they have.

The size level fills in the limits below, and editing a limit replaces the level for that resolution: both are the
same numbers in MB per movie or episode.

Extra profiles, created next to your own for you to pick from:

| Profile | Qualities |
| :--- | :--- |
| **Saver 720p** | 720p web / HDTV / Blu-ray, prefers x265 |
| **Balanced 1080p** | 1080p web / HDTV / Blu-ray |
| **High 4K** | 4K web / Blu-ray with 1080p as fallback, no remux |

Size limits are set per resolution, for every quality of that resolution:

| Resolution | Movie (min – max, typical) | Episode (min – max, typical) |
| :--- | :--- | :--- |
| HD 720p | 400 MB – 2 GB (≈ 900 MB) | 100 MB – 700 MB (≈ 250 MB) |
| FHD 1080p | 700 MB – 4 GB (≈ 1.5 GB) | 150 MB – 1 GB (≈ 400 MB) |
| 4K | 2 GB – 12 GB (≈ 5 GB) | 400 MB – 3 GB (≈ 1.2 GB) |

- Profiles are created as `Aurel Server <name>`; applying again updates them in place. Your own profiles are never changed.
- *Radarr and Sonarr store sizes in MB per minute*; the app converts using a typical runtime of 120 minutes per
  movie and 45 minutes per episode. Turn the limits off under **Advanced** if you manage them yourself.
- Linking never touches quality or size: they are yours and this screen's.
- Smart filters are custom formats that score CAM/Telesync, 3D and hardcoded-subtitle releases at -10000 (rejected).
  They need Radarr 4+ / Sonarr 4+; on older versions they are skipped.
- The search sites (Settings › **Downloads & search sites**) are 10 popular public trackers. Each one is tested when added and skipped if the test fails; the ones behind
  Cloudflare (1337x, TorrentGalaxy, LimeTorrents, uIndex) are tagged to use the built-in Cloudflare solver. After adding, Prowlarr pushes them to Radarr and Sonarr.
- The catalogue is `app/src/main/assets/stack_presets.json`. Placing a file named `stack_presets.json` in the app's
  files directory overrides it, so indexers and profiles can be updated without a new release.

You are responsible for what you download; check the laws that apply to you.

## Requirements

- 64-bit ARM device (`arm64-v8a`), Android 7.0 or newer (Android 11+ recommended)
- 4 GB RAM minimum, 6 GB or more to run every service at once
- About 1 GB free internal storage for the runtime

## Installation

1. Download the latest APK from [Releases](https://github.com/MedRAM-RAM/Aurel/releases).
2. Install it. The setup asks for two permissions: **All files access**, so the services can read and write your media
   folders, and **unrestricted battery use**, so Android does not stop the server in the background.
3. Open Aurel Server and follow the three steps: what will be installed, a name and a password, the permissions.
4. Tap **Start setup**. The library is ready first; the other services are installed, linked and given search sites in the
   background, with the progress under the header.
5. Optional: set Media › **Download quality** (see *Download quality* above), and open Settings › **Languages & subtitles** and
   Settings › **Watch in other apps** for automatic subtitles, skip intro and the Stremio addon.

Jellyfin is then available at `http://<phone-ip>:8096` from any device on your network.

## Storage layout

```text
/storage/emulated/0/AurelServerMedia/
├── Movies/      Radarr and Jellyfin movies
├── TV/          Sonarr and Jellyfin TV shows
├── Downloads/   download staging (one folder per Radarr / Sonarr label)
└── Backups/     configuration and database backups
```

Folders on an SD card or USB drive can be added as library paths and media can be moved between drives from
**Media › Libraries**.

## Building from source

```bash
git clone https://github.com/MedRAM-RAM/Aurel.git
cd Aurel

./gradlew testDebugUnitTest   # unit tests
./gradlew assembleDebug       # debug APKs (use arm64-v8a for the server)
```

Requirements: JDK 17+, Android SDK 36, NDK 29. The server runtime requires ARM64 even when using the universal APK. Pre-releases are published by
the *Build APK (Aurel Server)* workflow.

## Legal

Aurel Server does not host, index or distribute any media. The companion services are general-purpose tools; you are
responsible for using them only with content you are allowed to download and keep.

Aurel Server is an independent project and is not affiliated with Jellyfin, the Servarr projects, Transmission,
Termux, Microsoft or Google.

## Credits

- Developed by MedRAM.
- [Jellyfin](https://jellyfin.org), [Sonarr, Radarr and Prowlarr](https://wiki.servarr.com),
  [Transmission](https://transmissionbt.com), [Termux](https://termux.dev) and
  [.NET](https://dotnet.microsoft.com). The full list, with the licenses we must carry, is in
  [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

## License

[GNU General Public License v3.0](LICENSE). Third-party notices are in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).


### Translation credits

The ten additional dictionaries were generated offline using [Argos Translate models](https://github.com/argosopentech/argospm-index) and [OPUS-MT](https://opus.nlpl.eu/Opus-MT/) by Jörg Tiedemann, Santhosh Thottingal and contributors ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) where applicable). The setup, the main controls, the settings and the error messages were translated again by hand for 5.3.0; other machine translations may need correction. Unmatched text falls back to English.
