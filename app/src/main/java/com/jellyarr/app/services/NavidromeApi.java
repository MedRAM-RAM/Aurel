package com.jellyarr.app.services;

import android.content.Context;

import com.jellyarr.app.UnifiedAccount;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** The few Navidrome calls the app needs: is it up, does it have users, create the first admin. */
public final class NavidromeApi {

    private static final String BASE = "http://127.0.0.1:" + NavidromePrefs.PORT;

    private NavidromeApi() {}

    /** [code, body]; code -1 when nothing answered. Blocking. */
    private static Object[] call(String method, String path, String json) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + path).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(8000);
            c.setRequestMethod(method);
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = c.getOutputStream()) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = "";
            if (in != null) {
                try (java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream()) {
                    byte[] buf = new byte[4096];
                    int r;
                    while ((r = in.read(buf)) != -1 && b.size() < 65536) b.write(buf, 0, r);
                    body = b.toString("UTF-8");
                }
            }
            return new Object[]{code, body};
        } catch (Throwable t) {
            return new Object[]{-1, ""};
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static boolean isUp() {
        return (Integer) call("GET", "/ping", null)[0] == 200;
    }

    /** True when the login accepts these credentials. */
    public static boolean canLogin(String user, String pass) {
        try {
            JSONObject o = new JSONObject().put("username", user).put("password", pass);
            return (Integer) call("POST", "/auth/login", o.toString())[0] == 200;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Creates the first (admin) user. Works only while Navidrome has no user. True on success. */
    public static boolean createAdmin(String user, String pass) {
        try {
            JSONObject o = new JSONObject().put("username", user).put("password", pass);
            return (Integer) call("POST", "/auth/createAdmin", o.toString())[0] == 200;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Asks Navidrome to look for new music now (Subsonic API, signed with the unified account). Best effort. */
    public static boolean startScan(Context c) {
        try {
            if (!UnifiedAccount.isConfigured(c)) return false;
            String u = UnifiedAccount.getUsername(c), pw = UnifiedAccount.getPassword(c);
            String salt = Long.toHexString(System.nanoTime());
            byte[] md = java.security.MessageDigest.getInstance("MD5").digest((pw + salt).getBytes(StandardCharsets.UTF_8));
            StringBuilder t = new StringBuilder();
            for (byte b : md) t.append(String.format("%02x", b));
            String q = "u=" + java.net.URLEncoder.encode(u, "UTF-8") + "&t=" + t + "&s=" + salt + "&v=1.16.1&c=jellyarr&f=json";
            return (Integer) call("GET", "/rest/startScan.view?" + q, null)[0] == 200;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * After a start: when a unified account exists and Navidrome has no user yet, the account becomes its admin.
     * Returns a log line, or null when there was nothing to do.
     */
    public static String ensureAdmin(Context c) {
        if (!UnifiedAccount.isConfigured(c)) return null;
        String u = UnifiedAccount.getUsername(c), pw = UnifiedAccount.getPassword(c);
        if (u == null || pw == null || u.isEmpty()) return null;
        if (canLogin(u, pw)) return null;
        if (createAdmin(u, pw)) return "Admin account '" + u + "' created from the unified account.";
        return null; // users already exist (the owner made their own): leave them alone
    }
}
