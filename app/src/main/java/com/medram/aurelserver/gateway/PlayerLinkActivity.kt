package com.medram.aurelserver.gateway

import com.medram.aurelserver.services.Ports
import com.medram.aurelserver.ui.F
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import coil.load
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinAccountManager
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.ThemedAlert

/** Only the signed companion can request a local link. */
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

    private fun trustedCaller() = PlayerTrust.isPlayer(this, callingActivity?.packageName ?: callingPackage)

    companion object {
        const val PLAYER_PACKAGE = "com.medram.aurelplayer"

        /** SHA-256 of Aurel Player's signing certificate: the owner's release key, the one Aurel Server has (2.11.0 on). */
        const val PLAYER_CERT_SHA256 = "345506c510e3e7c88c16c550b813d9f6265d1b300c556d5b4714ea14c20c5d69"
    }
}

/** External intents are never treated as an in-app camera scan. Require a deliberate account tap. */
class PairCodeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val code = PairingCode.parse(intent.dataString)
        if (code == null || intent.action != Intent.ACTION_VIEW) { finish(); return }
        chooseAccount(this, code) { result ->
            val message = if (result.hasExtra("approved")) "Approved. The other app signs in now."
                else "Jellyfin refused this code. Check it, or get a new code in the other app."
            SignInAsk.clear(this)
            android.widget.Toast.makeText(this, I18n.tr(message), android.widget.Toast.LENGTH_LONG).show()
            finish()
        }
    }
}

private fun chooseAccount(activity: Activity, code: PairingCode?, complete: (Intent) -> Unit) {
    val app = activity.applicationContext
    AppTheme.init(activity)
    I18n.init(activity)
    activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    var connecting = false
    fun select(user: JellyfinAccountManager.JellyfinUser) {
        if (connecting) return
        connecting = true
        kotlin.concurrent.thread(name = "player-link") {
            val result = try {
                if (code != null) {
                    if (code.matches(GatewayInfo.publicInfo()?.optString("Id").orEmpty()) &&
                        GatewayLinks.approveQuickConnect(app, code.digits, user.id))
                        Intent().putExtra("approved", true) else Intent().putExtra("error", "failed")
                } else localLink(app, user)
            } catch (_: Exception) { Intent().putExtra("error", "failed") }
            activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) complete(result) }
        }
    }

    kotlin.concurrent.thread(name = "pair-users") {
        val users = runCatching {
            JellyfinAccountManager.getRegisteredUsers(app).filter { it.id.isNotBlank() }
        }.getOrDefault(emptyList())
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            if (users.isEmpty()) { complete(Intent().putExtra("error", "no_user")); return@runOnUiThread }
            if (code == null && users.size == 1) {
                select(users.single())
                return@runOnUiThread
            }
            activity.showProfiles(users, code, ::select) { name ->
                if (connecting) return@showProfiles
                connecting = true
                kotlin.concurrent.thread(name = "pair-person") {
                    val person = runCatching {
                        GatewayPeople.add(app, name, (users.firstOrNull { it.isAdmin } ?: users.first()).id)
                    }.getOrNull()
                    val approved = person != null && code != null && code.matches(GatewayInfo.publicInfo()?.optString("Id").orEmpty()) &&
                        GatewayLinks.approveQuickConnect(app, code.digits, person.userId)
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed)
                            complete(if (approved) Intent().putExtra("approved", true) else Intent().putExtra("error", "failed"))
                    }
                }
            }
        }
    }
}

/** Players before 2.12.0 ask only once, so this waits for a library that has to start first. */
private fun localLink(app: android.content.Context, user: JellyfinAccountManager.JellyfinUser): Intent {
    var got = LocalLink.of(app, user)
    val until = android.os.SystemClock.elapsedRealtime() + 60_000
    while (got.getString(LocalLink.ERROR) == LocalLink.STARTING && android.os.SystemClock.elapsedRealtime() < until) {
        Thread.sleep(1_000)
        got = LocalLink.of(app, user)
    }
    if (got.getString(LocalLink.ERROR) == LocalLink.STARTING) return Intent().putExtra("error", "down")
    return Intent().putExtras(got)
}

private fun Activity.showProfiles(
    users: List<JellyfinAccountManager.JellyfinUser>,
    code: PairingCode?,
    select: (JellyfinAccountManager.JellyfinUser) -> Unit,
    addPerson: (String) -> Unit,
) {
    val ctx = this
    fun dp(n: Int) = UiKit.dp(ctx, n.toFloat())
    val body = UiKit.column(ctx).apply {
        gravity = Gravity.CENTER
        setPadding(dp(22), dp(44), dp(22), dp(24))
        layoutDirection = if (I18n.isArabic()) android.view.View.LAYOUT_DIRECTION_RTL else android.view.View.LAYOUT_DIRECTION_LTR
    }
    body.addView(UiKit.overline(ctx, "Aurel Player"))
    body.addView(UiKit.space(ctx, 10))
    body.addView(UiKit.display(ctx, if (code == null) I18n.tr("Choose a profile") else F.joinDot(I18n.tr("Sign in a player"), code.digits)))
    if (code != null) body.addView(UiKit.body(ctx, I18n.tr("Only approve if this code matches your player.")))
    body.addView(UiKit.space(ctx, 20))
    val columns = if (resources.configuration.screenWidthDp >= 520) 3 else 2
    for (group in users.chunked(columns)) {
        val row = UiKit.row(ctx).apply { gravity = Gravity.CENTER }
        for (user in group) {
            val cell = UiKit.column(ctx).apply {
                gravity = Gravity.CENTER
                background = UiKit.pressable(ctx, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
                setPadding(dp(6), dp(18), dp(6), dp(16))
                isFocusable = true
                filterTouchesWhenObscured = true
                setOnClickListener { select(user) }
            }
            val avatar = FrameLayout(ctx).apply {
                background = UiKit.shape(ctx, AppTheme.inner(), 0, 200)
                clipToOutline = true
                addView(UiKit.display(ctx, user.username.take(1).uppercase()).apply {
                    gravity = Gravity.CENTER
                    setTextColor(AppTheme.text())
                }, -1, -1)
                addView(ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    load("http://127.0.0.1:${Ports.jellyfin}/Users/${user.id}/Images/Primary?maxWidth=180")
                }, -1, -1)
            }
            cell.addView(avatar, dp(76), dp(76))
            cell.addView(UiKit.space(ctx, 10))
            cell.addView(UiKit.title(ctx, user.username).apply { gravity = Gravity.CENTER })
            row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
        }
        body.addView(row, minOf(dp(460), resources.displayMetrics.widthPixels - dp(44)), -2)
    }
    if (code != null) {
        body.addView(UiKit.space(ctx, 14))
        body.addView(UiKit.body(ctx, I18n.tr("Someone else gets a watch history of their own. Nobody sees what the other one watched.")).apply { gravity = Gravity.CENTER })
        body.addView(UiKit.space(ctx, 10))
        body.addView(UiKit.outline(ctx, I18n.tr("Someone else")) { askName(ctx, addPerson) }, -2, dp(48))
    }
    body.addView(UiKit.space(ctx, 14))
    body.addView(UiKit.outline(ctx, I18n.tr("Cancel")) { finish() }, -2, dp(48))
    setContentView(ScrollView(ctx).apply {
        setBackgroundColor(AppTheme.bg())
        isFillViewport = true
        addView(body, -1, -2)
    })
}

/** Asks for the name of a new person; an empty one is not taken. */
internal fun askName(from: android.content.Context, done: (String) -> Unit) {
    // The sign-in page has the platform's own theme, which this dialog cannot be drawn with.
    val ctx = androidx.appcompat.view.ContextThemeWrapper(from, com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar)
    val field = UiKit.input(ctx, I18n.tr("Name"))
    val card = FrameLayout(ctx).apply {
        val side = UiKit.dp(ctx, 22f)
        setPadding(side, side / 2, side, 0)
        addView(field, -1, -2)
    }
    val dialog = ThemedAlert(ctx).setTitle(I18n.tr("Who is it?")).setView(card)
        .setPositiveButton(I18n.tr("Add")) { _, _ -> GatewayPeople.name(field.text.toString())?.let(done) }
        .setNegativeButton(I18n.tr("Cancel"), null).create()
    dialog.show()
}
