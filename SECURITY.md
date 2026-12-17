# Security Policy

We prioritize the security, integrity, and privacy of **Aurel Server**. This document outlines our security architecture, supported versions, and responsible disclosure procedures.

---

## Supported Versions

Security fixes are provided for the latest release only. Please update to the latest version before reporting an issue.

---

## Reporting a Vulnerability

If you discover a security vulnerability or sensitive flaw in Aurel Server, please do **not** open a public issue. We request that you disclose it responsibly:

### How to Report
Use **GitHub private vulnerability reporting**: open the **Security** tab of this repository and choose
**Report a vulnerability** (https://github.com/MedRAM-RAM/Aurel/security/advisories/new). The report stays private
between you and the maintainer. Please do not post details in a public issue, a discussion or the feedback form.

### What to Include in Your Report
To help us triage and resolve the issue quickly, please provide:
- Clear description of the vulnerability and its potential security impact
- Step-by-step reproduction instructions or a minimal Proof-of-Concept (PoC)
- Target Android OS version, patch level, and device model
- Any proposed remediation or patch if available

### Response & Disclosure Process
- **Acknowledgement:** We will acknowledge receipt of your vulnerability report within 48 hours.
- **Remediation:** We will assess severity, develop a fix on a private branch, and verify on physical Android hardware.
- **Coordinated Disclosure:** A patched release will be published alongside public release notes crediting the reporter (unless anonymity is requested).

---

## Security Architecture & Invariants

Aurel Server is engineered around strict security invariants to ensure user safety:

### 1. Network use and privacy
- **No ad or analytics SDKs:** no Google Analytics, Firebase, Mixpanel or similar library is bundled.
- **Anonymous usage statistics (always on):** every few minutes the app sends one small JSON message to
  `aurel-stats.medram.win`: a random install id (not linked to you, your device or any account), app and Android
  version, CPU, phone model, memory and storage size, screen size, language, theme, which companion services are
  installed or running, and whether Trakt is connected. It never sends titles, file names, addresses, tokens, API keys,
  serial numbers, advertising ids or anything from your library, and the server keeps no IP address (only the country).
  The exact list is in `AppStats.kt`; there is no switch to turn it off yet.
- **Other connections the app makes by itself:** update checks and the optional messages from the developer
  (GitHub Releases and `aurel-stats.medram.win/announcements.json`), the addon list (GitHub Releases), downloads of the
  companion services, Intro Skipper and subtitles, and Trakt only if you connect it. The feedback form sends only what you type.
- **Your library and database stay on the device.** Jellyfin, Sonarr, Radarr, Prowlarr and Transmission run locally.

### 2. Sandboxed Process Execution
- Native .NET processes (`dotnet jellyfin.dll`), FFmpeg binaries, and SQLite engines execute exclusively within the Android application's dedicated UID sandbox (`/data/data/com.medram.aurelserver/files/usr`).
- No root access is required or requested. The application operates entirely within unprivileged user space.

### 3. SELinux & Storage Security
- Media directory access strictly respects Android SELinux security boundaries.
- External storage interactions are anchored to the application's guaranteed package folder (`/storage/<UUID>/Android/data/com.medram.aurelserver/files`) or verified POSIX paths to prevent privilege escalation or directory traversal.

### 4. Local Network & Socket Bounds
- Kestrel web server bindings are limited to the local loopback interface (`127.0.0.1:8096`) and the device's local Wi-Fi / Tailscale subnet addresses.
- Aurel Server does not perform automatic UPnP port opening or expose ports to public WAN interfaces.

### 5. Build and update integrity
- The source is open (GPLv3). Release APKs are built by CI (`.github/workflows/apk.yml`) and signed with the owner's
  own key; Android refuses an update signed with a different key, and the in-app updater also checks the SHA-256,
  the package name, the version and the signing certificate before installing.
- **Builds are not reproducible and the app is not obfuscated:** R8 / ProGuard minification is off
  (`minifyEnabled false`), and the media runtime (Jellyfin, FFmpeg, .NET) is a prebuilt archive produced by
  `runtime/publish.sh`, not compiled by `./gradlew`. You can build the app yourself with `./gradlew assembleRelease`,
  but the result will not be byte-identical to the published APK.
- **Companion services:** Radarr, Sonarr and Prowlarr are downloaded from their official GitHub releases and the file is
  checked against the SHA-256 published by the Servarr update API before it is unpacked.
- **Addons:** the Stremio addon is code loaded by the app. Its SHA-256 comes from `addons.json`; once a public key is
  placed in `app/src/main/assets/addons_public_keys.txt`, the app also requires a valid ECDSA signature on `addons.json`
  (see `tools/addons-signing/README.md`). Until that key is added, a compromised release account could ship code to devices.
- **CI:** third-party GitHub Actions are pinned to commit SHAs and kept current by Dependabot; CodeQL and a secret scan run on every push.
- **Dashboard:** the stats dashboard accepts the admin key only in an `Authorization: Bearer` / `X-Admin-Key` header or
  through its sign-in form (HttpOnly cookie), never in the URL.
