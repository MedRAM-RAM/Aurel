package com.medram.aurelserver

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.medram.aurelserver.services.TraktApi

/** Receives jellyarr://trakt?code=... after the user allowed the app on Trakt, finishes the sign-in and goes back. */
class TraktCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val app = applicationContext
        Thread({
            val err: String? = TraktApi.finishFromRedirect(app, uri)
            runOnUiThread {
                Toast.makeText(app, if (err == null) I18n.tr("Trakt connected.") else I18n.tr(err), Toast.LENGTH_LONG).show()
                val back = Intent(app, JellyarrActivity::class.java)
                back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                back.putExtra("trakt_signin", true)
                try { startActivity(back) } catch (ignored: Throwable) {}
                finish()
            }
        }, "trakt-signin").start()
    }
}
