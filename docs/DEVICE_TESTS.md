# Device tests

The JVM unit tests (`./gradlew testDebugUnitTest`) run in CI. The real runtime unpack and the service start cycle need an
ARM64 Android device, so they live in `app/src/androidTest` and are run by hand:

```bash
# phone with USB debugging, or an arm64 emulator
./gradlew :app:connectedDebugAndroidTest
```

- `RuntimeSmokeTest` checks the installed package and that the first-run unpack of the Jellyfin runtime finishes
  (it downloads the runtime on the first run, so the device needs internet).
- GitHub's hosted runners are x86_64, so this suite is not part of CI. A self-hosted ARM64 runner or a device farm
  would be needed to run it automatically; until then, run it before each stable release.
- Add a test for the start / stop cycle of a service here when `MediaServiceManager` gets a testable seam.

## Coverage

`./gradlew testDebugUnitTest -Pcoverage` and then `./gradlew :app:createDebugUnitTestCoverageReport` write a JaCoCo
report under `app/build/reports/coverage/`. It is off by default because it slows the tests down.
