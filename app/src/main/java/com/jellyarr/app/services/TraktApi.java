package com.jellyarr.app.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Trakt for the app itself: the user's own Trakt API application (Client ID only, PKCE sign-in, no secret), the
 * sign-in, token refresh and authenticated calls. Tokens live only in this app's private preferences and are never
 * written to a log line or a URL.
 */
public final class TraktApi {
    private static final String TAG = "TraktApi";
    static final String AUTH = "https://auth.trakt.tv";
    static final String API = "https://api.trakt.tv";
    /** Redirect that brings the browser back to the app (registered by {@code TraktCallbackActivity}). */
    public static final String REDIRECT_APP = "jellyarr://trakt";
    /** Fallback redirect: Trakt shows the code on its page and the user pastes it. */
    public static final String REDIRECT_OOB = "urn:ietf:wg:oauth:2.0:oob";
    public static final String NEW_APP_PAGE = "https://developer.trakt.tv/apps/new";
    private static final String PREFS = "trakt";

    private TraktApi() {}

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ settings

    public static String getClientId(Context c) { return prefs(c).getString("client_id", ""); }

    /** Saves the Client ID of the user's Trakt application; a different one signs the account out. */
    public static void setClientId(Context c, String id) {
        String v = id == null ? "" : id.trim();
        if (!v.equals(getClientId(c))) {
            prefs(c).edit().putString("client_id", v).remove("access").remove("refresh").remove("expires").remove("user").apply();
        }
    }

    public static boolean isConnected(Context c) {
        return !getClientId(c).isEmpty() && !prefs(c).getString("refresh", "").isEmpty();
    }

    /** Trakt username of the linked account, or "". */
    public static String getUser(Context c) { return prefs(c).getString("user", ""); }

    public static void disconnect(Context c) {
        String token = prefs(c).getString("access", "");
        String id = getClientId(c);
        prefs(c).edit().remove("access").remove("refresh").remove("expires").remove("user").remove("verifier").remove("state").apply();
        if (!token.isEmpty() && !id.isEmpty()) {
            new Thread(() -> {
                try {
                    post(AUTH + "/oauth/revoke", new JSONObject().put("token", token).put("client_id", id).toString(), id, null);
                } catch (Throwable ignored) {}
            }, "trakt-revoke").start();
        }
    }

    // ------------------------------------------------------------------ sign-in (PKCE)

    static String randomToken(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    static String challenge(String verifier) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.encodeToString(d, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    /**
     * The page where the user allows the app. {@code redirect} is {@link #REDIRECT_APP} (back to the app by itself)
     * or {@link #REDIRECT_OOB} (Trakt shows a code). Both must be listed in the user's Trakt application.
     */
    public static String authorizeUrl(Context c, String redirect) throws Exception {
        String id = getClientId(c);
        if (id.isEmpty()) throw new Exception("Enter the Client ID of your Trakt application first.");
        String verifier = randomToken(48);
        String state = randomToken(16);
        prefs(c).edit().putString("verifier", verifier).putString("state", state).putString("redirect", redirect).apply();
        return AUTH + "/oauth/authorize?response_type=code&client_id=" + Uri.encode(id)
                + "&redirect_uri=" + Uri.encode(redirect) + "&state=" + Uri.encode(state)
                + "&code_challenge=" + Uri.encode(challenge(verifier)) + "&code_challenge_method=S256";
    }

    /** Completes the sign-in from the redirect {@code jellyarr://trakt?code=...&state=...}. Null on success. Blocking. */
    public static String finishFromRedirect(Context c, Uri uri) {
        if (uri == null) return "Trakt did not send a code.";
        String err = uri.getQueryParameter("error");
        if (err != null) return "Trakt: " + err;
        String state = uri.getQueryParameter("state");
        if (state == null || !state.equals(prefs(c).getString("state", ""))) return "This sign-in was not started here. Try again.";
        return exchange(c, uri.getQueryParameter("code"));
    }

    /** Completes the sign-in with a code (or the whole address) the user pasted. Null on success. Blocking. */
    public static String finishFromPaste(Context c, String pasted) {
        String code = pasted == null ? "" : pasted.trim();
        int i = code.indexOf("code=");
        if (i >= 0) {
            code = code.substring(i + 5);
            int amp = code.indexOf('&');
            if (amp >= 0) code = code.substring(0, amp);
        }
        return exchange(c, code);
    }

    private static String exchange(Context c, String code) {
        try {
            if (code == null || code.isEmpty()) return "No code.";
            String verifier = prefs(c).getString("verifier", "");
            if (verifier.isEmpty()) return "Start the sign-in again.";
            String id = getClientId(c);
            JSONObject body = new JSONObject()
                    .put("code", code)
                    .put("client_id", id)
                    .put("redirect_uri", prefs(c).getString("redirect", REDIRECT_APP))
                    .put("grant_type", "authorization_code")
                    .put("code_verifier", verifier);
            Resp r = post(AUTH + "/oauth/token", body.toString(), id, null);
            if (r.code != 200) return "Trakt refused the sign-in (HTTP " + r.code + ")" + errorText(r.body);
            saveTokens(c, new JSONObject(r.body));
            prefs(c).edit().remove("verifier").remove("state").apply();
            try {
                JSONObject s = new JSONObject(get(c, "/users/settings"));
                JSONObject u = s.optJSONObject("user");
                if (u != null) prefs(c).edit().putString("user", u.optString("username", "")).apply();
            } catch (Throwable ignored) {}
            return null;
        } catch (Throwable t) {
            return "Sign-in failed: " + t.getMessage();
        }
    }

    private static String errorText(String body) {
        try {
            JSONObject o = new JSONObject(body);
            String d = o.optString("error_description", o.optString("error", ""));
            return d.isEmpty() ? "" : ": " + d;
        } catch (Throwable t) {
            return "";
        }
    }

    private static void saveTokens(Context c, JSONObject t) throws Exception {
        String access = t.getString("access_token");
        String refresh = t.optString("refresh_token", "");
        long created = t.optLong("created_at", System.currentTimeMillis() / 1000);
        long expires = (created + t.optLong("expires_in", 7 * 86400L)) * 1000L;
        SharedPreferences.Editor e = prefs(c).edit().putString("access", access).putLong("expires", expires);
        if (!refresh.isEmpty()) e.putString("refresh", refresh);
        e.apply();
    }

    /** Refresh tokens are single-use: the new pair replaces the old one. */
    private static synchronized boolean refresh(Context c) {
        try {
            String rt = prefs(c).getString("refresh", "");
            if (rt.isEmpty()) return false;
            String id = getClientId(c);
            JSONObject body = new JSONObject()
                    .put("refresh_token", rt)
                    .put("client_id", id)
                    .put("redirect_uri", prefs(c).getString("redirect", REDIRECT_APP))
                    .put("grant_type", "refresh_token");
            Resp r = post(AUTH + "/oauth/token", body.toString(), id, null);
            if (r.code == 200) {
                saveTokens(c, new JSONObject(r.body));
                return true;
            }
            Log.w(TAG, "refresh: HTTP " + r.code);
            if (r.code == 400 || r.code == 401) prefs(c).edit().remove("access").remove("refresh").apply();
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "refresh: " + t.getMessage());
            return false;
        }
    }

    private static String token(Context c) throws Exception {
        long exp = prefs(c).getLong("expires", 0);
        if (System.currentTimeMillis() > exp - 24 * 3600_000L) refresh(c);
        String a = prefs(c).getString("access", "");
        if (a.isEmpty()) throw new Exception("Trakt is not connected.");
        return a;
    }

    // ------------------------------------------------------------------ calls

    static final class Resp {
        int code;
        String body = "";
    }

    /** GET on api.trakt.tv, signed in when connected. Throws with the HTTP code on failure. */
    public static String get(Context c, String path) throws Exception {
        return call(c, "GET", path, null, isConnected(c));
    }

    public static String post(Context c, String path, String json) throws Exception {
        return call(c, "POST", path, json, true);
    }

    private static String call(Context c, String method, String path, String json, boolean auth) throws Exception {
        String id = getClientId(c);
        if (id.isEmpty()) throw new Exception("Enter the Client ID of your Trakt application first.");
        for (int attempt = 0; attempt < 3; attempt++) {
            Resp r = request(method, API + path, json, id, auth ? token(c) : null);
            if (r.code == 401 && auth && attempt == 0 && refresh(c)) continue;
            if (r.code == 429 && attempt < 2) { Thread.sleep(1500L * (attempt + 1)); continue; }
            if (r.code >= 400) {
                int q = path.indexOf('?');
                throw new Exception("Trakt HTTP " + r.code + " (" + method + " " + (q < 0 ? path : path.substring(0, q)) + ")" + errorText(r.body));
            }
            return r.body;
        }
        throw new Exception("Trakt did not answer.");
    }

    private static Resp post(String url, String json, String clientId, String token) throws Exception {
        return request("POST", url, json, clientId, token);
    }

    private static Resp request(String method, String url, String json, String clientId, String token) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "Jellyarr/1.0");
        conn.setRequestProperty("trakt-api-version", "2");
        conn.setRequestProperty("trakt-api-key", clientId);
        if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (json != null) {
                conn.setDoOutput(true);
                try (OutputStream out = conn.getOutputStream()) { out.write(json.getBytes(StandardCharsets.UTF_8)); }
            }
            Resp r = new Resp();
            r.code = conn.getResponseCode();
            InputStream in = r.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in != null) {
                try (InputStream s = in) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = s.read(buf)) != -1) {
                        out.write(buf, 0, n);
                        if (out.size() > 24 * 1024 * 1024) break;
                    }
                    r.body = new String(out.toByteArray(), StandardCharsets.UTF_8);
                }
            }
            return r;
        } finally {
            conn.disconnect();
        }
    }
}
