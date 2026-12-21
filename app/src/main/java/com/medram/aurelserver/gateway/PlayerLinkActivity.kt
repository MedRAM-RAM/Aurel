package com.medram.aurelserver.gateway

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import java.security.MessageDigest

/** Both QR approval and local link delivery require an explicit account choice. */
class PlayerLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!trustedCaller()) {
            complete(Intent().putExtra("error", "caller"))
            return
        }
        chooseAccount(this, null, ::complete)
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

class PairCodeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val code = intent.dataString?.let { Regex("aurel://pair/([0-9]{6})").matchEntire(it)?.groupValues?.get(1) }
        if (code == null) { finish(); return }
        chooseAccount(this, code) { result ->
            val message = if (result.hasExtra("approved")) "Approved. The other app signs in now."
                else "Jellyfin refused this code. Check it, or get a new code in the other app."
            android.widget.Toast.makeText(this, com.medram.aurelserver.I18n.tr(message), android.widget.Toast.LENGTH_LONG).show()
            finish()
        }
    }
}

private fun chooseAccount(activity: Activity, code: String?, complete: (Intent) -> Unit) {
    val app = activity.applicationContext
    fun tr(text: String) = com.medram.aurelserver.I18n.tr(text)
    fun background(task: () -> Intent) {
        kotlin.concurrent.thread(name = "player-link") {
            val result = try { task() } catch (_: Exception) { Intent().putExtra("error", "failed") }
            activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) complete(result) }
        }
    }
    activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    kotlin.concurrent.thread(name = "pair-users") {
        val users = runCatching {
            com.medram.aurelserver.JellyfinAccountManager.getRegisteredUsers(app).filter { it.id.isNotBlank() }
        }.getOrDefault(emptyList())
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            if (users.isEmpty()) { complete(Intent().putExtra("error", "no_user")); return@runOnUiThread }
            val title = if (code == null) tr("Sign in to Aurel Player on this phone") else "Quick Connect · $code"
            android.app.AlertDialog.Builder(activity).setTitle(title)
                .setItems(users.map { it.username }.toTypedArray()) { _, index ->
                    val user = users[index]
                    val prompt = if (code == null) tr("Allow this app to access your library?")
                        else tr("Only approve if this code matches your player.") + "\n" + code
                    android.app.AlertDialog.Builder(activity).setTitle(user.username).setMessage(prompt)
                        .setPositiveButton(tr("APPROVE")) { _, _ ->
                            background {
                                when {
                                    code != null -> if (GatewayLinks.approveQuickConnect(app, code, user.id))
                                        Intent().putExtra("approved", true) else Intent().putExtra("error", "failed")
                                    !GatewayLinks.enabled(app) -> Intent().putExtra("error", "off")
                                    else -> {
                                        AurelGateway.start(app)
                                        val id = GatewayInfo.publicInfo(refresh = true)?.optString("Id")
                                        when {
                                            !AurelGateway.isRunning || !GatewayLinks.enabled(app) -> Intent().putExtra("error", "gateway")
                                            id.isNullOrBlank() -> Intent().putExtra("error", "down")
                                            else -> {
                                                val link = GatewayLinks.ensure(app, user.id, user.username)
                                                Intent().putExtra("key", link.key).putExtra("user", link.userName)
                                                    .putExtra("port", AurelGateway.PORT).putExtra("serverId", id)
                                            }
                                        }
                                    }
                                }
                            }
                        }.setNegativeButton(android.R.string.cancel) { _, _ -> activity.finish() }
                        .setOnCancelListener { activity.finish() }.show()
                }.setNegativeButton(android.R.string.cancel) { _, _ -> activity.finish() }
                .setOnCancelListener { activity.finish() }.show()
        }
    }
}
