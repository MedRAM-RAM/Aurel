package com.medram.aurelserver.services

import android.content.Context
import android.util.Base64
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * The addons index (`addons.json`) of the aurel-addons release lists every addon file with its SHA-256, so whoever
 * can change the index can make every phone run their code. The index is therefore signed offline with ECDSA P-256
 * (SHA-256): the release carries `addons.json.sig` next to it, and the public keys that are trusted are bundled in
 * the app (`assets/addons_public_keys.txt`, one base64 X.509 key per line). A key can be added before an old one
 * is dropped, so the signing key can be replaced with an app update.
 *
 * With no key in the file nothing is enforced yet (the checksum alone is used, as before); see
 * `tools/addons-signing/README.md` for how to switch it on.
 */
object AddonSignature {
    private const val KEYS_ASSET = "addons_public_keys.txt"

    /** The trusted public keys (base64 of the X.509 SubjectPublicKeyInfo), or an empty list while not enforced. */
    @JvmStatic
    fun trustedKeys(c: Context): List<String> = try {
        parseKeys(c.assets.open(KEYS_ASSET).use { String(it.readBytes(), Charsets.UTF_8) })
    } catch (_: Throwable) {
        emptyList()
    }

    /** Lines that are not comments (`#`) or blank. */
    @JvmStatic
    internal fun parseKeys(text: String): List<String> =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()

    /** True when [signature] (DER, as `openssl dgst -sha256 -sign` writes it) is a valid signature of [data] by one of [keys]. */
    @JvmStatic
    fun verify(data: ByteArray, signature: ByteArray, keys: List<String>): Boolean {
        if (signature.isEmpty()) return false
        for (k in keys) {
            try {
                val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(k, Base64.DEFAULT)))
                val s = Signature.getInstance("SHA256withECDSA")
                s.initVerify(pub)
                s.update(data)
                if (s.verify(signature)) return true
            } catch (_: Throwable) {
                // an unreadable key or signature never counts as valid
            }
        }
        return false
    }
}
