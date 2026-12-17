# Contributing to Aurel Server

Thank you for your interest in contributing to Aurel Server. We welcome contributions from developers, testers, designers, and documentation contributors.

---

## Community & Upstream Notice

- **Unofficial Community Project:** Aurel Server is an independent, unofficial community project and is not affiliated with, maintained by, or endorsed by the official Jellyfin project or its core developers.
- **Do Not Contact Upstream Jellyfin:** Please do not submit bug reports, support tickets, or inquiries regarding Aurel Server to official Jellyfin forums, issue trackers, or Discord servers. Direct all contributions, questions, and issues exclusively to this repository.
- **Tone & Code Hygiene:** This project enforces a strict zero-emoji policy across all code, commit messages, documentation, UI strings, and issue templates.

---

## Ways to Contribute

### Report Bugs
Found a bug or runtime exception? Please open an issue on GitHub with:
- Clear description of the unexpected behavior
- Exact device model, Android OS version, and chipset architecture (ARM64)
- Step-by-step reproduction instructions
- Relevant log output (use the on-disk Serilog log viewer or adb logcat)
- Screenshots or screen recordings for UI defects

### Suggest Enhancements
Have an architectural idea or UI refinement? Open an issue detailing:
- Clear explanation of the proposed feature
- Motivation and practical utility for Android self-hosted streaming
- Proposed implementation approach or API constraints (e.g. Android SELinux, Bionic compatibility)

### Improve Documentation
Contributions to project documentation, technical guides, and code comments are welcome:
- Fix factual inaccuracies, outdated instructions, or typos
- Improve setup guides for specific Android OEMs (Xiaomi, Vivo, Samsung, etc.)
- Expand hardware transcoding and network architecture documentation

### Submit Code Changes
To contribute code to Aurel Server:

1. **Fork the Repository:** Create your own fork on GitHub.
2. **Branch from main:** `git checkout -b feature/your-feature-name`
3. **Make Surgical Edits:** Keep changes targeted and modular. Avoid unnecessary formatting churn.
4. **Adhere to Code Style:**
   - Colors come from the theme, never from hard-coded hex values: Views use `AppTheme` (the user picks the style and
     accent in Settings > Appearance), Compose screens use `jxColorScheme()`. Reusable tokens live in `design-system/`.
   - New code is Kotlin (Java files already in the project stay Java). Put new settings and installer code in
     `settings/` and `install/`, not in `AurelActivity`.
   - Zero emojis in code, strings, log messages, and documentation.
   - Keep working on every supported device: `minSdk` 21 in `gradle.properties`, Android 7.0 or newer is the documented requirement.
   - Add or update unit tests (JUnit4, Robolectric where Android classes are needed) for the logic you change.
5. **Verify on Physical Hardware:**
   - Build and test on a physical ARM64 Android device.
   - Confirm `./gradlew assembleDebug` and `./gradlew assembleRelease` pass with zero errors.
6. **Submit a Pull Request:** Open a PR against `main` with a clear explanation of changes, test evidence, and related issue numbers.

---

## Development Environment Setup

### Prerequisites
- Windows 10/11, macOS, or Linux
- OpenJDK 17 or OpenJDK 21
- Android SDK (platform 36, build-tools 36.0.0) and NDK 29.0.14206865 (see `.github/workflows/apk.yml`)
- Physical ARM64 Android device with USB debugging enabled (recommended)

### Build and Verification Commands
```bash
# Clone the repository
git clone https://github.com/MedRAM-RAM/Aurel.git
cd Aurel

# Compile the Kotlin / Java sources (needs sdk.dir in local.properties)
./gradlew :app:compileDebugJavaWithJavac

# Run unit tests
./gradlew testDebugUnitTest

# Run Android Lint analysis
./gradlew :app:lintDebug

# Compile debug APK
./gradlew assembleDebug

# Install directly to connected device
adb install -r -d app/build/outputs/apk/debug/AurelServer-v*-debug-*.apk

# Compile production release universal APK
./gradlew assembleRelease
```

---

## Pull Request Checklist

Before submitting your pull request, verify:
- [ ] Code builds cleanly with `./gradlew assembleDebug` and `./gradlew assembleRelease`.
- [ ] No emojis in code, commits, comments, or documentation.
- [ ] No secrets, tokens or API keys in code, logs or URLs.
- [ ] UI changes use theme colors (`AppTheme`, `jxColorScheme()`), not fixed hex values, and look right in every theme (including AMOLED).
- [ ] `./gradlew testDebugUnitTest` and `./gradlew :app:lintDebug` pass.
- [ ] Storage paths respect Android SELinux constraints (test external drive handling if applicable).
- [ ] Commit message is descriptive, concise, and follows conventional commit formatting.
