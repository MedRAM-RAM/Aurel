# Signing the addons index

The app installs addons (the Stremio & Nuvio code addon, the Jellyfin plugin) from the latest release of
`MedRAM-RAM/aurel-addons`. That release's `addons.json` lists every file with its SHA-256, so anyone who could change
the release (a stolen GitHub account, for example) could make every phone run their code. Signing `addons.json`
offline closes that: the app only trusts an index signed by a key it carries.

The app side is ready (`services/AddonSignature.kt`, used by `AddonUpdater`). It stays **off** until the app has a
public key in `app/src/main/assets/addons_public_keys.txt`, because switching it on before the addons releases are
signed would stop addon updates.

## One-time set-up (owner)

1. Make the key pair on your own computer and keep `addons-signing.pem` secret (password manager, never in a repo):

   ```bash
   tools/addons-signing/keygen.sh
   ```

   It writes `addons-signing.pem` and prints the public key.
2. In the **aurel-addons** repository add the secret `ADDONS_SIGNING_KEY` (the whole content of the .pem file).
3. In the aurel-addons release workflow, after `addons.json` is written, sign it and upload both files:

   ```bash
   echo "$ADDONS_SIGNING_KEY" > key.pem
   tools/addons-signing/sign.sh key.pem addons.json    # writes addons.json.sig
   rm key.pem
   gh release upload "$TAG" addons.json addons.json.sig --clobber
   ```
4. Publish one addons release that carries `addons.json.sig`.
5. Only then, in this repository, add the printed public key as a line of
   `app/src/main/assets/addons_public_keys.txt` and ship an app release. From that release on, an index without a
   valid signature is refused, in the app and in the CI step that bundles the offline copy.

## Replacing the key

Add the new public key as a second line, ship an app release, switch the addons workflow to the new private key,
and drop the old line in a later release. Both keys are accepted meanwhile.

## What it does not cover

The copy of the addon bundled inside the APK is covered by the APK's own signature. A stolen signing key is the one
thing this cannot survive: keep it off GitHub and off any shared machine.
