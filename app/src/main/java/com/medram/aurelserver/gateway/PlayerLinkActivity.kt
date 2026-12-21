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
        if (!trustedCaller()) {
            complete(Intent().putExtra("error", "caller"))
            return
        }
        val app = applicationContext
        kotlin.concurrent.thread(name = "player-link") {
            val result = try {
                if (!GatewayLinks.enabled(app)) Intent().putExtra("error", "off")
                else {
                    AurelGateway.start(app)
                    val id = if (AurelGateway.isRunning) GatewayInfo.publicInfo(refresh = true)?.optString("Id") else null
                    when {
                        !AurelGateway.isRunning -> Intent().putExtra("error", "gateway")
                        id.isNullOrBlank() -> Intent().putExtra("error", "down")
                        !GatewayLinks.enabled(app) -> Intent().putExtra("error", "off")
                        else -> GatewayLinks.primary(app)?.let { link ->
                            Intent().putExtra("key", link.key).putExtra("user", link.userName)
                                .putExtra("port", AurelGateway.PORT).putExtra("serverId", id)
                        } ?: Intent().putExtra("error", "no_user")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "link for the player: " + e.javaClass.simpleName)
                Intent().putExtra("error", "failed")
            }
            runOnUiThread { if (!isFinishing && !isDestroyed) complete(result) }
        }
    }

    private fun complete(result: Intent) {
        setResult(if (result.hasExtra("key")) RESULT_OK else RESULT_CANCELED, result)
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
