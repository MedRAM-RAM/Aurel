---
description: Create a cached GitHub Actions workflow that builds the debug APK and uploads it as an artifact
---
If `.github/workflows/` already has a workflow that runs `assembleDebug` (or publishes an APK), say so in one line and stop.
Otherwise create `.github/workflows/android-build.yml`: on push to the default branch, JDK 17 (`actions/setup-java`), `gradle/actions/setup-gradle` (or `actions/cache` on `~/.gradle/caches`, `~/.gradle/wrapper`), `./gradlew assembleDebug`, then `actions/upload-artifact` of `app/build/outputs/apk/debug/*.apk`. Keep it minimal. Then commit and push. No explanations.
