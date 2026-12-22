package com.medram.aurelserver.gateway

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/** Tells the real Aurel Player from an app that only bears its name. */
internal object PlayerTrust {
    fun isPlayer(ctx: Context, pkg: String?): Boolean =
        pkg == PlayerLinkActivity.PLAYER_PACKAGE && certificates(ctx, pkg).any { it.equals(PlayerLinkActivity.PLAYER_CERT_SHA256, ignoreCase = true) }

    @Suppress("DEPRECATION")
    private fun certificates(ctx: Context, pkg: String): List<String> = try {
        val pm = ctx.packageManager
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            if (info == null) emptyArray() else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        }
        sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
    } catch (_: Throwable) {
        emptyList()
    }
}
