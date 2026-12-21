package com.medram.aurelserver.gateway

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import java.security.MessageDigest

/**
 * Aurel Player on this phone signs itself in with no input: it starts this activity for a result and gets the watch
 * link key of the server's main user, then talks to 127.0.0.1:8097, which keeps working with no Wi-Fi, no internet
 * and whatever the phone's address becomes. Only Aurel Player (its package and signing certificate) gets an answer.
 */
class PlayerLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = Intent()
        try {
            when {
                !trustedCaller() -> result.putExtra("error", "caller")
                !GatewayLinks.enabled(this) -> result.putExtra("error", "off")
                else -> {
                    AurelGateway.start(applicationContext)
                    val link = GatewayLinks.primary(this)
                    if (link == null) result.putExtra("error", "no_user")
                    else {
                        result.putExtra("key", link.key).putExtra("user", link.userName).putExtra("port", AurelGateway.PORT)
                        setResult(RESULT_OK, result)
                        finish()
                        return
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "link for the player: " + t.javaClass.simpleName)
            result.putExtra("error", "failed")
        }
        setResult(RESULT_CANCELED, result)
        finish()
    }

    private fun trustedCaller(): Boolean {
        val pkg = callingActivity?.packageName ?: callingPackage ?: return false
        if (pkg != PLAYER_PACKAGE) return false
        return certificates(pkg).any { it.equals(PLAYER_CERT_SHA256, ignoreCase = true) }
    }

    @Suppress("DEPRECATION")
    private fun certificates(pkg: String): List<String> = try {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val info = packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            if (info == null) emptyArray() else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        } else {
            packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        }
        sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
    } catch (_: Throwable) {
        emptyList()
    }

    companion object {
        private const val TAG = "PlayerLink"
        const val PLAYER_PACKAGE = "com.medram.aurelplayer"

        /** SHA-256 of Aurel Player's signing certificate (app/aurel-debug.keystore in MedRAM-RAM/AurelPlayer). */
        const val PLAYER_CERT_SHA256 = "91df9d83399b75244ef2619435a20e99681a122340ffd2aa7a14be55e8babe96"
    }
}
