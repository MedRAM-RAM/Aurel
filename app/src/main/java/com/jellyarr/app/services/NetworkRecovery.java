package com.jellyarr.app.services;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Log;

import com.jellyarr.app.NetworkUtils;
import com.jellyarr.app.model.ManagedService;
import com.jellyarr.app.model.ServiceState;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps Prowlarr, Radarr, Sonarr and Transmission working through internet outages.
 *
 * <ul>
 *   <li>When the internet comes back after an outage, the services that were running are restarted first (their
 *       connections, DNS answers and failure back-off are stale), then Prowlarr's indexers and Radarr's / Sonarr's
 *       indexers and download clients are tested again and again until they are healthy. A service that stays broken
 *       is restarted again.</li>
 *   <li>The same check runs every few minutes while online, and restarts a service that is stuck.</li>
 *   <li>Jellyfin is never stopped or restarted because the internet went away (everything it plays is local). It is
 *       restarted only when it answers on 127.0.0.1 but no longer on the phone's network address, which happens when
 *       it was started before Wi-Fi was up and so never listened on it.</li>
 * </ul>
 */
public final class NetworkRecovery {

    private static final String TAG = "NetworkRecovery";
    private static final long DEBOUNCE_MS = 4000L;
    /** Shorter drops are ordinary radio hiccups: nothing is restarted for them. */
    private static final long MIN_OUTAGE_MS = 15_000L;
    private static final long MAINTENANCE_MS = 10 * 60_000L;
    private static final long HEAL_ROUND_MS = 30_000L;
    private static final int HEAL_ROUNDS = 40; // ~20 minutes
    private static final long RESTART_COOLDOWN_MS = 20 * 60_000L;
    private static final long JELLYFIN_COOLDOWN_MS = 10 * 60_000L;

    private static final List<String> RESTARTABLE = Arrays.asList("prowlarr", "radarr", "sonarr", "transmission");
    private static final List<String> HEALABLE = Arrays.asList("prowlarr", "radarr", "sonarr");

    private static volatile NetworkRecovery instance;

    private final Context ctx;
    private final MediaServiceManager manager;
    private final ConnectivityManager cm;
    private final ScheduledExecutorService executor;
    /** Long jobs (recovery takes up to 20 minutes) run here, so network changes keep being noticed meanwhile. */
    private final java.util.concurrent.ExecutorService worker;
    private final AtomicBoolean recovering = new AtomicBoolean(false);
    private final Set<String> activeAtOutage = Collections.synchronizedSet(new HashSet<String>());
    private final Map<String, Integer> badRounds = new HashMap<>();
    private final Map<String, Long> lastRestart = new HashMap<>();
    private ScheduledFuture<?> pending;
    private volatile boolean online = true;
    private volatile long offlineSince = 0L;
    private volatile String lastLanIp = null;
    private volatile long lastJellyfinRestart = 0L;

    private NetworkRecovery(Context c, MediaServiceManager m) {
        this.ctx = c.getApplicationContext();
        this.manager = m;
        this.cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        ThreadFactory tf = new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "Jellyarr-NetworkRecovery");
                t.setDaemon(true);
                return t;
            }
        };
        this.executor = Executors.newSingleThreadScheduledExecutor(tf);
        this.worker = Executors.newCachedThreadPool(tf);
    }

    public static synchronized void start(Context c, MediaServiceManager m) {
        if (instance != null || c == null || m == null) return;
        NetworkRecovery r = new NetworkRecovery(c, m);
        instance = r;
        r.online = hasInternet(r.ctx);
        r.register();
        r.executor.scheduleWithFixedDelay(() -> r.worker.execute(r::maintenanceSafe), 5 * 60_000L, MAINTENANCE_MS, TimeUnit.MILLISECONDS);
        r.scheduleEvaluate(60_000L);
    }

    /** True when the default network has a validated internet connection. */
    public static boolean hasInternet(Context c) {
        try {
            ConnectivityManager x = (ConnectivityManager) c.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (x == null) return false;
            Network n = x.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = x.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Throwable t) {
            return false;
        }
    }

    private void register() {
        if (cm == null) return;
        try {
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) { scheduleEvaluate(DEBOUNCE_MS); }
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) { scheduleEvaluate(DEBOUNCE_MS); }
                @Override public void onLost(Network n) { scheduleEvaluate(DEBOUNCE_MS); }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Could not register network callback: " + t.getMessage());
        }
    }

    private synchronized void scheduleEvaluate(long delayMs) {
        if (pending != null) pending.cancel(false);
        pending = executor.schedule(() -> {
            try {
                evaluate();
            } catch (Throwable t) {
                Log.w(TAG, "Evaluation failed: " + t.getMessage());
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------------ network changes

    private void evaluate() {
        boolean now = hasInternet(ctx);
        if (!now && online) {
            online = false;
            offlineSince = System.currentTimeMillis();
            activeAtOutage.clear();
            for (String id : RESTARTABLE) if (isActiveAndWanted(id)) activeAtOutage.add(id);
            Log.i(TAG, "Internet lost. Running: " + activeAtOutage);
        } else if (now && !online) {
            online = true;
            long outage = System.currentTimeMillis() - offlineSince;
            Set<String> ids = new HashSet<>(activeAtOutage);
            activeAtOutage.clear();
            Log.i(TAG, "Internet is back after " + (outage / 1000) + "s");
            if (outage >= MIN_OUTAGE_MS && !ids.isEmpty()) {
                worker.execute(() -> recoverSafe(ids));
            }
        }
        checkJellyfinLan();
    }

    private boolean isActiveAndWanted(String id) {
        ManagedService ms = manager.getService(id);
        if (ms == null || ms.isUserStopped() || !ms.isInstalled()) return false;
        ServiceState s = ms.getState();
        return s == ServiceState.STARTING || s == ServiceState.PROCESS_READY || s == ServiceState.SOCKET_READY
                || s == ServiceState.API_READY || s == ServiceState.RUNNING || s == ServiceState.UNHEALTHY
                || s == ServiceState.RECOVERING;
    }

    // ------------------------------------------------------------------ recovery after an outage

    private void recoverSafe(Set<String> ids) {
        if (!recovering.compareAndSet(false, true)) return;
        try {
            recover(ids);
        } catch (Throwable t) {
            Log.w(TAG, "Recovery failed: " + t.getMessage());
        } finally {
            recovering.set(false);
        }
    }

    private void recover(Set<String> ids) throws InterruptedException {
        sleep(3000);
        // 1) restart first
        for (String id : RESTARTABLE) {
            if (!ids.contains(id) || !online) continue;
            restartAndWait(id, "Internet is back - restarting to reconnect.");
        }
        // 2) then test and refresh until healthy; restart again what stays broken
        badRounds.clear();
        int okStreak = 0;
        for (int round = 0; round < HEAL_ROUNDS; round++) {
            sleep(round == 0 ? 5000 : HEAL_ROUND_MS);
            if (!hasInternet(ctx)) return; // dropped again: the next return starts over
            boolean allOk = true;
            for (String id : HEALABLE) {
                if (!ids.contains(id) || !isActiveAndWanted(id)) continue;
                if (healRound(id, 3, false) != Health.OK) allOk = false;
            }
            okStreak = allOk ? okStreak + 1 : 0;
            if (okStreak >= 2) break;
        }
        Log.i(TAG, "Recovery finished");
    }

    // ------------------------------------------------------------------ periodic check

    private void maintenanceSafe() {
        try {
            if (!online || recovering.get() || !hasInternet(ctx)) return;
            for (String id : HEALABLE) {
                if (!isActiveAndWanted(id) || !manager.getService(id).getState().isReady()) continue;
                healRound(id, 2, true);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Maintenance failed: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------ one service

    private enum Health { OK, WARN, BAD, DOWN }

    /**
     * Checks one service (testing its indexers / clients when something is flagged) and restarts it when it stays BAD
     * or unreachable for {@code limit} checks in a row, at most once per cooldown.
     */
    private Health healRound(String id, int limit, boolean cooldown) {
        Health h = check(id);
        if (h == Health.OK || h == Health.WARN) {
            badRounds.remove(id);
            return h;
        }
        int n = badRounds.containsKey(id) ? badRounds.get(id) + 1 : 1;
        badRounds.put(id, n);
        Long last = lastRestart.get(id);
        boolean cooled = last == null || System.currentTimeMillis() - last > RESTART_COOLDOWN_MS;
        if (n >= limit && (!cooldown || cooled)) {
            badRounds.remove(id);
            restartAndWait(id, h == Health.DOWN ? "Not answering - restarting." : "Still failing after tests - restarting.");
        }
        return h;
    }

    private Health check(String id) {
        try {
            JSONArray health = health(id);
            if (!flagged(health, id)) return Health.OK;
            // something is flagged (indexers in back-off, a download client down): test them, which clears what works
            test(id);
            return classify(health(id), id);
        } catch (Throwable t) {
            Log.w(TAG, id + " check: " + t.getMessage());
            return Health.DOWN;
        }
    }

    private JSONArray health(String id) throws Exception {
        if ("prowlarr".equals(id)) return ProwlarrApi.get(ctx).health();
        if ("radarr".equals(id)) return RadarrApi.get(ctx).health();
        return SonarrApi.get(ctx).health();
    }

    private void test(String id) {
        try {
            if ("prowlarr".equals(id)) {
                ProwlarrApi.get(ctx).testAllIndexers();
            } else if ("radarr".equals(id)) {
                RadarrApi api = RadarrApi.get(ctx);
                try { api.testAll("indexer"); } catch (Throwable ignored) { }
                try { api.testAll("downloadclient"); } catch (Throwable ignored) { }
            } else {
                SonarrApi api = SonarrApi.get(ctx);
                try { api.testAll("indexer"); } catch (Throwable ignored) { }
                try { api.testAll("downloadclient"); } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            Log.w(TAG, id + " test: " + t.getMessage());
        }
    }

    private static boolean relevant(JSONObject o) {
        String src = (o.optString("source", "") + " " + o.optString("message", "")).toLowerCase(Locale.ROOT);
        return src.contains("indexer") || src.contains("downloadclient") || src.contains("download client")
                || src.contains("application");
    }

    private static boolean flagged(JSONArray health, String id) {
        for (int i = 0; health != null && i < health.length(); i++) {
            JSONObject o = health.optJSONObject(i);
            if (o == null || !relevant(o)) continue;
            String type = o.optString("type", "").toLowerCase(Locale.ROOT);
            if (type.equals("error") || type.equals("warning")) return true;
        }
        return false;
    }

    private static Health classify(JSONArray health, String id) {
        Health h = Health.OK;
        for (int i = 0; health != null && i < health.length(); i++) {
            JSONObject o = health.optJSONObject(i);
            if (o == null || !relevant(o)) continue;
            String type = o.optString("type", "").toLowerCase(Locale.ROOT);
            if (type.equals("error")) return Health.BAD;
            if (type.equals("warning")) h = Health.WARN;
        }
        return h;
    }

    // ------------------------------------------------------------------ restart

    private void restartAndWait(String id, String why) {
        ManagedService ms = manager.getService(id);
        if (ms == null || ms.isUserStopped()) return;
        Log.i(TAG, id + ": " + why);
        ms.appendLog("[Network] " + why);
        lastRestart.put(id, System.currentTimeMillis());
        try {
            manager.restartService(id, ctx, null);
            sleep(8000); // let the stop begin
            long deadline = System.currentTimeMillis() + 180_000L;
            while (System.currentTimeMillis() < deadline) {
                if (ms.getState().isReady() && portOpen(ms.getManifest().getDefaultPort())) break;
                sleep(3000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            Log.w(TAG, id + " restart: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------ Jellyfin

    /**
     * Jellyfin must work without any internet, and for every phone on the network once Wi-Fi is up. If it answers on
     * 127.0.0.1 but not on the phone's own network address, it never listened there: restart it once.
     */
    private void checkJellyfinLan() {
        String ip = NetworkUtils.getRawLanIp();
        boolean changed = ip != null && !ip.equals(lastLanIp);
        lastLanIp = ip;
        if (ip == null || !changed) return;
        if (!manager.isServiceRunning("jellyfin")) return;
        if (System.currentTimeMillis() - lastJellyfinRestart < JELLYFIN_COOLDOWN_MS) return;
        worker.execute(() -> {
            try {
                // the address can take a moment to be usable: three tries
                boolean lanOk = false;
                for (int i = 0; i < 3 && !lanOk; i++) {
                    if (i > 0) sleep(4000);
                    lanOk = portOpen(ip, 8096);
                }
                if (lanOk || !portOpen("127.0.0.1", 8096)) return;
                ManagedService ms = manager.getService("jellyfin");
                if (ms == null || ms.isUserStopped()) return;
                lastJellyfinRestart = System.currentTimeMillis();
                Log.i(TAG, "Jellyfin does not answer on " + ip + " - restarting it so it listens on the network");
                ms.appendLog("[Network] Jellyfin was not listening on the new network address - restarting it.");
                manager.restartService("jellyfin", ctx, null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                Log.w(TAG, "Jellyfin LAN check: " + t.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------ helpers

    private static boolean portOpen(int port) { return portOpen("127.0.0.1", port); }

    private static boolean portOpen(String host, int port) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), 1500);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private static void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
}
