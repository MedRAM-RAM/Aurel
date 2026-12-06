package com.jellyarr.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import com.jellyarr.app.services.TraktApi;

/** Receives jellyarr://trakt?code=... after the user allowed the app on Trakt, finishes the sign-in and goes back. */
public final class TraktCallbackActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Uri uri = getIntent() == null ? null : getIntent().getData();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            final String err = TraktApi.finishFromRedirect(app, uri);
            runOnUiThread(() -> {
                Toast.makeText(app, err == null ? I18n.tr("Trakt connected.") : I18n.tr(err), Toast.LENGTH_LONG).show();
                Intent back = new Intent(app, JellyarrActivity.class);
                back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                back.putExtra("trakt_signin", true);
                try { startActivity(back); } catch (Throwable ignored) {}
                finish();
            });
        }, "trakt-signin").start();
    }
}
