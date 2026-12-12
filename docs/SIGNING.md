# Release signing (Aurel Server)

Every published APK is signed with the owner's own key. There is no test or debug key fallback: CI fails
when the key is missing (`REQUIRE_RELEASE_SIGNING=true`). The key never enters the repository or any chat.

## 1. Create the key (once, on your own computer)

```
keytool -genkeypair -v -keystore aurelserver-release.jks -alias aurelserver -keyalg RSA -keysize 4096 -validity 10000
```

`keytool` asks for a store password, a key password and your name. Write the passwords down.
**Back the `.jks` file up in two places.** Android installs an update only when the signature is the same, so
if the file is lost every user has to uninstall and reinstall the app.

## 2. Add four GitHub secrets (repo MedRAM-RAM/Jellyarr > Settings > Secrets and variables > Actions)

| Secret | Value |
| --- | --- |
| `AURELSERVER_KEYSTORE_BASE64` | `base64 -w0 aurelserver-release.jks` (on macOS: `base64 -i aurelserver-release.jks`) |
| `AURELSERVER_KEY_ALIAS` | `aurelserver` |
| `AURELSERVER_KEYSTORE_PASSWORD` | the store password |
| `AURELSERVER_KEY_PASSWORD` | the key password |

## 3. Build

`apk.yml` (every push to `feature/**`, `ccr-*`, `claude/**`, or manual dispatch with `channel=stable`) and
`release.yml` read the secrets, build `assembleRelease` and check the signature with `apksigner`.

Local build: export `AURELSERVER_KEYSTORE_PATH`, `AURELSERVER_KEYSTORE_PASSWORD`, `AURELSERVER_KEY_ALIAS`,
`AURELSERVER_KEY_PASSWORD`, then `./gradlew assembleRelease`. Without them the release APK is unsigned.
