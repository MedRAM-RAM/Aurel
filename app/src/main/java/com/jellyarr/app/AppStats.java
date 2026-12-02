package com.jellyarr.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.jellyarr.app.model.ManagedService;
import com.jellyarr.app.services.MediaServiceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/**
 * Anonymous, aggregate usage statistics used to improve the app (how many installs are active now, which versions
 * and devices are in use, which services are used). Sends only: a random install id (not linked to the user, the
 * device or any account), app version, Android version, CPU ABI, device model, UI language and the list of
 * running services. Never sends titles, file names, addresses, tokens, API keys or anything from the library.
 * The server does not store IP addresses (only the country Cloudflare derives from the connection).
 */
public final class AppStats {

    /** Base URL of the stats worker (see /stats-worker). */
    private static final String ENDPOINT = "https://jellyarr-stats.medram.win/p";
    private static final String PREFS = "app_stats";
    private static final long INTERVAL_MS = 5 * 60 * 1000L;
    private static volatile boolean started;

    private AppStats() {}

    public static synchronized void start(final Context context) {
        if (started) return;
        started = true;
        final Context app = context.getApplicationContext();
        Thread t = new Thread(() -> {
            try { Thread.sleep(15000); } catch (InterruptedException ignored) {}
            while (true) {
                try { send(app); } catch (Throwable ignored) {}
                try { Thread.sleep(INTERVAL_MS); } catch (InterruptedException e) { return; }
            }
        }, "app-stats");
        t.setDaemon(true);
        t.start();
    }

    private static String installId(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String id = p.getString("id", null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            p.edit().putString("id", id).apply();
        }
        return id;
    }

    private static void send(Context c) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", installId(c));
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            o.put("vc", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
            o.put("vn", pi.versionName);
        } catch (Throwable ignored) {}
        o.put("sdk", Build.VERSION.SDK_INT);
        o.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "");
        o.put("model", Build.MANUFACTURER + " " + Build.MODEL);
        o.put("lang", Locale.getDefault().getLanguage());
        JSONArray running = new JSONArray();
        try {
            for (ManagedService ms : MediaServiceManager.getInstance(c).getAllServices()) {
                if (ms.getState() == com.jellyarr.app.model.ServiceState.RUNNING) running.put(ms.getId());
            }
        } catch (Throwable ignored) {}
        o.put("svc", running);
        try { o.put("stremio", c.getSharedPreferences("stremio_bridge", Context.MODE_PRIVATE).getBoolean("enabled", false)); } catch (Throwable ignored) {}

        HttpURLConnection h = (HttpURLConnection) new URL(ENDPOINT).openConnection();
        h.setConnectTimeout(8000);
        h.setReadTimeout(8000);
        h.setRequestMethod("POST");
        h.setDoOutput(true);
        h.setRequestProperty("Content-Type", "application/json");
        try (OutputStream os = h.getOutputStream()) {
            os.write(o.toString().getBytes(StandardCharsets.UTF_8));
        }
        h.getResponseCode();
        h.disconnect();
    }
}
