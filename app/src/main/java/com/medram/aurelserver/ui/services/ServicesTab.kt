package com.medram.aurelserver.ui.services

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.viewinterop.AndroidView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.JellyfinWebActivity
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.QBit
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.page.Act
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.page.IconAct
import com.medram.aurelserver.ui.page.PageScreen
import com.medram.aurelserver.ui.page.Tag
import com.medram.aurelserver.widget.AurelWidgetProvider
import com.termux.R
import java.io.File
import java.util.Locale

/**
 * Settings > Companion services: stack controls, the companion services and the ones that can be installed. Every
 * service opens a details sheet with its addresses, credentials, storage and logs (also reached from the Home tiles).
 */
class ServicesTab(act: Activity, private val host: Host) : PageScreen<Unit>(act, arrayOf("Services")) {
    interface Host {
        fun controller(): JellyfinController?
        /** True while Settings > Companion services is the page on screen. */
        fun isShown(): Boolean
        fun isMediaStackEnabled(): Boolean
        fun setMediaStackEnabled(enabled: Boolean)
        /** Install several services at once / remove several at once. */
        fun showInstallServices()
        fun showUninstallServices()
        fun refreshHomeServicesBadge()
        fun triggerServerAction(action: String)
        fun showInstall(svc: ManagedService)
        fun confirmUninstall(svc: ManagedService)
        fun lanIp(): String?
    }

    private val mgr: MediaServiceManager get() = MediaServiceManager.getInstance(act)

    private var lastSignature: String? = null

    override fun api() = Unit

    override fun onBack(): Boolean = false

    /** The old views are plain children: detach one from its previous parent before Compose adopts it. */
    private fun embed(v: View): Block = Block.Custom {
        AndroidView(factory = {
            (v.parent as? ViewGroup)?.removeView(v)
            v
        })
    }

    fun build(): View {
        refresh()
        return getView()
    }

    /** The tab was opened: refresh what it shows. */
    fun onShown() {
        lastSignature = null
        refresh()
    }

    /** Forces the next [refresh] to redraw. */
    fun invalidate() {
        lastSignature = null
    }

    private fun signature(): String? = try {
        val sb = StringBuilder()
        sb.append(host.isMediaStackEnabled()).append('|').append(section).append('|')
        sb.append(host.controller()?.state ?: "-").append('|')
        for (s in mgr.allServices) {
            sb.append(s.id).append(':').append(s.state).append(':')
                .append(s.displayName).append(s.isInstalled).append(s.isRunning).append(s.isStarting).append(s.isBlocked).append(';')
        }
        sb.toString()
    } catch (_: Throwable) {
        null
    }

    override fun refresh() {
        // hidden tabs are refreshed when they are opened
        if (!host.isShown() && lastSignature != null) {
            lastSignature = null
            return
        }
        val sig = signature()
        if (sig != null && sig == lastSignature) return
        lastSignature = sig
        showServices()
        AurelWidgetProvider.updateAllWidgets(act)
    }

    // ---- the Services section --------------------------------------------------------------------

    private class Status(val text: String, val color: Int)

    private fun isJellyfin(svc: ManagedService) = "jellyfin".equals(svc.id, ignoreCase = true)

    private fun jellyfinRunning() = host.controller()?.state == JellyfinController.State.RUNNING

    private fun status(svc: ManagedService): Status {
        if (isJellyfin(svc)) {
            return when (host.controller()?.state ?: JellyfinController.State.STOPPED) {
                JellyfinController.State.RUNNING -> Status("Running", AppTheme.success())
                JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING -> Status("Starting", AppTheme.warning())
                JellyfinController.State.CRASHED, JellyfinController.State.FAILED, JellyfinController.State.CRASH_LOOP -> Status("Failed", AppTheme.danger())
                else -> Status("Stopped", AppTheme.textMuted())
            }
        }
        val st = svc.state
        return when {
            svc.isBlocked -> Status("Blocked", AppTheme.danger())
            st == ServiceState.CRASH_LOOP_PROTECTION -> Status("Crash loop", AppTheme.danger())
            st == ServiceState.FAILED || st == ServiceState.ERROR || st == ServiceState.UNHEALTHY -> Status("Failed", AppTheme.danger())
            svc.isRunning -> Status("Running", AppTheme.success())
            st == ServiceState.RECOVERING -> Status("Retrying", AppTheme.warning())
            svc.isStarting -> Status("Starting", AppTheme.warning())
            svc.isInstalled -> Status("Stopped", AppTheme.textMuted())
            else -> Status("Available", AppTheme.textMuted())
        }
    }

    private fun localUrl(svc: ManagedService, ip: String = "127.0.0.1"): String {
        val path = svc.manifest.webPath ?: "/"
        return "http://" + ip + ":" + svc.manifest.defaultPort + if (path == "/") "" else path
    }

    private fun afterAction() = main.postDelayed({
        invalidate()
        refresh()
        host.refreshHomeServicesBadge()
    }, 500)

    private fun start(svc: ManagedService) {
        if (isJellyfin(svc)) host.triggerServerAction(JellyfinServerService.ACTION_START) else mgr.startService(svc.id)
        afterAction()
    }

    private fun stop(svc: ManagedService) {
        if (isJellyfin(svc)) {
            host.triggerServerAction(JellyfinServerService.ACTION_STOP_JELLYFIN)
        } else {
            mgr.stopService(svc.id)
        }
        afterAction()
    }

    private fun restart(svc: ManagedService) {
        mgr.restartService(svc.id)
        afterAction()
    }

    /** An action from a Home tile's pop-up ([com.medram.aurelserver.ui.home.QuickAction]). */
    fun quickAction(id: String, action: String) {
        val svc = mgr.getService(id) ?: return
        when (action) {
            "web" -> openWeb(svc)
            "start" -> start(svc)
            "stop" -> stop(svc)
            "restart" -> restart(svc)
            "logs" -> if (isJellyfin(svc)) showDetails(svc) else showLogs(svc)
            "details" -> showDetails(svc)
        }
    }

    private fun startAll() {
        toast("Starting companion media stack...")
        mgr.startCompanionServices()
        main.postDelayed({
            mgr.reconcileRunningServices()
            invalidate()
            refresh()
            host.refreshHomeServicesBadge()
        }, 3500)
    }

    private fun showServices() {
        val blocks = ArrayList<Block>()
        if (!host.isMediaStackEnabled()) {
            blocks.add(Block.Panel("Media stack is paused", listOf(
                Block.Body("Aurel Server is currently operating in standalone Jellyfin mode to conserve storage and RAM. Companion services are paused.",
                    translate = true),
                Block.Buttons(listOf(Act("Enable companion services", PillStyle.PRIMARY) { host.setMediaStackEnabled(true) })),
            )))
            show(blocks, Block.Summary(0, "—", null, "Paused"))
            return
        }

        val companions = mgr.allServices.filter { !isJellyfin(it) }
        val installed = companions.filter { it.isInstalled }
        val available = companions.filter { !it.isInstalled }
        val running = installed.count { it.isRunning }
        val anyActive = installed.any { it.isRunning || it.isStarting }

        val master = ArrayList<Act>()
        if (!anyActive) master.add(Act("Start all", PillStyle.PRIMARY, R.drawable.ic_play, enabled = installed.isNotEmpty()) { startAll() })
        master.add(Act("Install services", PillStyle.TONAL, R.drawable.ic_add, enabled = available.any { !it.isBlocked }) { host.showInstallServices() })
        blocks.add(Block.Buttons(master))
        blocks.add(Block.Buttons(listOf(
            Act("Uninstall services", PillStyle.OUTLINE, R.drawable.ic_trash, enabled = installed.isNotEmpty()) { host.showUninstallServices() },
        )))

        installed.forEach { blocks.add(serviceItem(it)) }

        if (available.isNotEmpty()) {
            blocks.add(Block.Label(F.tf("Available services ({0})", available.size)))
            available.forEach { blocks.add(serviceItem(it)) }
        }
        otherClientItem()?.let {
            blocks.add(Block.Label("Other download client"))
            blocks.add(it)
        }
        show(blocks, Block.Summary(0, "$running / ${installed.size}", null, "Services active"))
    }

    /**
     * The download client the slot is not using: Transmission and qBittorrent can both be installed, one runs.
     * Installed: "Use" switches to it. Not installed: "Install" adds it beside the current one.
     */
    private fun otherClientItem(): Block? {
        val slot = mgr.getService("transmission") ?: return null
        if (slot.isBlocked) return null
        val qbit = !QBit.enabled(act)
        val name = if (qbit) "qBittorrent" else "Transmission"
        val installed = if (qbit) QBit.installed() else QBit.transmissionInstalled()
        val tooOld = qbit && android.os.Build.VERSION.SDK_INT < 26
        val acts = ArrayList<Act>()
        when {
            tooOld -> acts.add(Act("Incompatible", PillStyle.OUTLINE, enabled = false) {})
            installed -> acts.add(Act("Use", PillStyle.PRIMARY) { DownloadClientSwitch.switchTo(act, qbit) { afterAction() } })
            else -> acts.add(Act("Install", PillStyle.TONAL) {
                com.medram.aurelserver.install.ServiceInstaller.installClientWithDialog(act, qbit) { afterAction() }
            })
        }
        return Block.Item(
            title = name,
            subtitle = F.tr(if (installed) "Installed, not in use" else "Not installed"),
            meta = F.tr(if (qbit) "Categories, its own web page, port 9092" else "Light and simple, port 9091"),
            icon = ServiceLooks.iconRes(if (qbit) "qbittorrent" else "transmission-daemon"),
            acts = acts,
            key = "other-client",
        )
    }

    private fun serviceItem(svc: ManagedService): Block {
        val installed = svc.isInstalled
        val st = status(svc)
        val ip = host.lanIp() ?: "127.0.0.1"
        val acts = ArrayList<Act>()
        when {
            svc.isBlocked -> acts.add(Act("Incompatible", PillStyle.OUTLINE, enabled = false) {})
            !installed -> acts.add(Act("Install", PillStyle.TONAL) { host.showInstall(svc) })
            svc.state == ServiceState.CRASH_LOOP_PROTECTION -> acts.add(Act("Reset crash loop", PillStyle.DANGER) {
                mgr.resetCrashLoop(svc.id)
                afterAction()
            })
            !svc.isRunning -> acts.add(Act(if (svc.state == ServiceState.RECOVERING) "Retry now" else "Start",
                PillStyle.PRIMARY, enabled = !svc.isStarting) { start(svc) })
            else -> {
                acts.add(Act("Stop", PillStyle.DANGER) { stop(svc) })
            }
        }
        return Block.Item(
            title = svc.displayName,
            subtitle = "v" + svc.manifest.version,
            meta = "$ip:${svc.manifest.defaultPort}",
            tag = Tag(st.text, st.color),
            icon = ServiceLooks.iconRes(svc.id),
            acts = acts,
            onClick = { if (installed) showDetails(svc) else host.showInstall(svc) },
            key = svc.id,
        )
    }

    // ---- service details sheet --------------------------------------------------------------------

    fun showDetails(svc: ManagedService?) {
        if (svc == null || dead()) return
        val jellyfin = isJellyfin(svc)
        val installed = jellyfin || svc.isInstalled
        val s = Sheet(svc.displayName, "v" + svc.manifest.version)
        var size = if (installed) "Calculating..." else "~" + svc.manifest.storageRequiredMb + " MB"

        fun build() {
            s.blocks = detailBlocks(svc, installed, size, s)
            s.buttons = detailButtons(svc, installed, s)
        }
        build()
        s.show()
        if (!installed && com.medram.aurelserver.install.DownloadSizes.cached(svc.id) == null) {
            Thread {
                if (com.medram.aurelserver.install.DownloadSizes.fetch(svc.id) != null) main.post { if (s.isShowing) build() }
            }.start()
        }
        if (installed) {
            val inst = File(svc.manifest.installDir)
            val conf = File(svc.manifest.configDir)
            Thread {
                val total = com.medram.aurelserver.ui.Widgets.dirSize(inst) + com.medram.aurelserver.ui.Widgets.dirSize(conf)
                main.post {
                    if (s.isShowing) {
                        size = MediaStorageManager.formatBytes(total)
                        build()
                    }
                }
            }.start()
        }
    }

    private fun detailBlocks(svc: ManagedService, installed: Boolean, size: String, sheet: Sheet): List<Block> {
        val id = svc.id.lowercase(Locale.ROOT)
        val jellyfin = isJellyfin(svc)
        val running = if (jellyfin) jellyfinRunning() else svc.isRunning
        val st = status(svc)
        val port = svc.manifest.defaultPort
        val webPath = svc.manifest.webPath ?: "/"
        val out = ArrayList<Block>()

        if (installed && running) {
            out.add(Block.Buttons(listOf(Act("Web UI", PillStyle.PRIMARY) { sheet.dismiss(); openWeb(svc) })))
        }
        out.add(Block.Item(F.tr(st.text), tag = Tag(st.text, st.color), icon = ServiceLooks.iconRes(id)))

        val lastError = svc.lastError
        if (!jellyfin && !lastError.isNullOrBlank() && !running) {
            out.add(Block.Panel("Diagnostic notice", listOf(Block.Body(lastError, AppTheme.danger(), maxLines = 8, small = true))))
        }

        // addresses: every LAN endpoint + loopback
        val urls = ArrayList<Block>()
        fun urlRow(label: String, url: String, what: String) =
            Block.Item(label, meta = url, trailing = IconAct(R.drawable.ic_copy, "Copy") { copy(what, url) }, titleLines = 1)
        NetworkUtils.getAllAvailableLanEndpoints()?.forEach { e ->
            val u = e.getUrl(port, webPath)
            urls.add(urlRow(e.label, u, svc.displayName + " " + e.label + " URL"))
        }
        val local = localUrl(svc)
        urls.add(urlRow("Local", local, svc.displayName + " Local URL"))
        urls.add(Block.Body("Note: Browsers isolate cookies per IP/host (Same-Origin Policy). Logging in on USB/Wi-Fi IP does not transfer to 127.0.0.1 or other IPs.",
            small = true, translate = true))
        out.add(Block.Panel("Network & LAN access URLs", urls))

        // credentials: the unified account login (when set) and the service's API key
        val cred = ArrayList<Block>()
        val unified = UnifiedAccount.isConfigured(act)
        val user = UnifiedAccount.getUsername(act)
        if (unified) cred.add(Block.Item(F.tr("Unified account"), meta = user ?: "",
            trailing = IconAct(R.drawable.ic_copy, "Copy") { copy(svc.displayName + " Username", user ?: "") }, titleLines = 1))
        when (id) {
            "jellyfin" -> if (!unified) cred.add(Block.Body("Admin account created during initial setup", small = true, translate = true))
            "transmission" -> if (!unified && svc.displayName == "qBittorrent") {
                cred.add(Block.Item("admin", meta = F.tr("The app signs in for you; copy the password to sign in from another device."),
                    trailing = IconAct(R.drawable.ic_copy, "Copy password") {
                    copy("qBittorrent password", com.medram.aurelserver.services.QBit.password(act))
                }))
            } else if (!unified) cred.add(Block.Body(
                "No login required. Set a unified account in Settings > Security & Identity to protect it.", small = true, translate = true))
            else -> {
                val key = mgr.getServiceApiKey(id)
                if (!key.isNullOrEmpty()) cred.add(Block.Item("API", meta = key,
                    trailing = IconAct(R.drawable.ic_copy, "Copy") { copy(svc.displayName + " API Key", key) }, titleLines = 1))
                else if (!unified) cred.add(Block.Body("Zero-Auth (Auto-generated on startup)", small = true, translate = true))
            }
        }
        out.add(Block.Panel("Credentials / authentication", cred))

        // status & storage
        val stat = ArrayList<Block>()
        stat.add(Block.KV("Port", port.toString(), true))
        stat.add(Block.KV(if (installed) "Size" else "Size after install", size, true))
        if (!installed) com.medram.aurelserver.install.DownloadSizes.cached(id)?.let {
            stat.add(Block.KV("Download size", MediaStorageManager.formatBytes(it), true))
        }
        val storage = MediaStorageManager.getInstance(act)
        val dir: File? = when (id) {
            "radarr" -> storage.moviesDir
            "sonarr" -> storage.tvDir
            "transmission" -> storage.downloadsDir
            "jellyfin" -> storage.mediaRoot
            else -> null
        }
        if (dir != null) stat.add(Block.KV("Path", dir.absolutePath, true))
        out.add(Block.Panel("Status & storage", stat))
        return out
    }

    private fun detailButtons(svc: ManagedService, installed: Boolean, s: Sheet): List<Act> {
        fun then(run: () -> Unit): () -> Unit = {
            s.dismiss()
            run()
        }
        val jellyfin = isJellyfin(svc)
        val running = if (jellyfin) jellyfinRunning() else svc.isRunning
        val list = ArrayList<Act>()
        if (!installed) {
            list.add(Act("Install", PillStyle.PRIMARY, onClick = then { host.showInstall(svc) }))
            return list
        }
        if (!jellyfin) {
            list.add(Act("Logs", PillStyle.OUTLINE, onClick = then { showLogs(svc) }))
            list.add(Act("Uninstall", PillStyle.DANGER, onClick = then { host.confirmUninstall(svc) }))
        }
        if (running) {
            list.add(Act("Stop", PillStyle.DANGER, onClick = then { stop(svc) }))
        } else {
            list.add(Act("Start", PillStyle.PRIMARY, onClick = then { start(svc) }))
        }
        return list
    }

    /** Opens the service's web page inside the app, starting it first when needed. */
    fun openWeb(svc: ManagedService) {
        if (svc.isBlocked) {
            toast(svc.displayName + " is blocked: " + svc.blockedReason)
            return
        }
        // authentication must be off in config.xml for the in-app web view
        mgr.ensureServiceConfigSanitized(svc.id)
        if (isJellyfin(svc)) {
            if (!jellyfinRunning()) {
                toast("Starting Aurel Server...")
                host.triggerServerAction(JellyfinServerService.ACTION_START)
                invalidate()
                refresh()
                host.refreshHomeServicesBadge()
            }
            act.startActivity(Intent(act, JellyfinWebActivity::class.java))
            return
        }
        if (!svc.isRunning) {
            toast("Starting " + svc.displayName + "...")
            mgr.startService(svc.id)
            invalidate()
            refresh()
            host.refreshHomeServicesBadge()
        }
        val intent = Intent(act, JellyfinWebActivity::class.java)
            .putExtra(JellyfinWebActivity.EXTRA_URL, localUrl(svc))
            .putExtra(JellyfinWebActivity.EXTRA_TITLE, svc.displayName)
            .putExtra(JellyfinWebActivity.EXTRA_SERVICE_ID, svc.id)
        try {
            act.startActivity(intent)
        } catch (_: Exception) {
            toast("Could not open " + svc.displayName + " in-app webview")
        }
    }

    // ---- logs -------------------------------------------------------------------------------------

    private fun showLogs(svc: ManagedService) {
        val s = Sheet(svc.displayName, "Logs")
        val errorsOnly = mutableStateOf(true)
        var shown = ""

        fun render() {
            val color: Int
            if (errorsOnly.value) {
                val errs = svc.getErrorAndCrashLogs(200)
                if (errs.isBlank()) {
                    shown = "✔ No errors or crashes recorded for " + svc.displayName + ".\n\n" +
                        "Process is running normally with 0 error events.\n" +
                        "Choose All logs above to inspect routine operational output."
                    color = AppTheme.success()
                } else {
                    shown = errs
                    color = AppTheme.danger()
                }
            } else {
                shown = svc.getRecentLogs(200)
                color = AppTheme.text()
            }
            s.blocks = listOf(
                Block.Segments(listOf("Errors & crashes", "All logs"), if (errorsOnly.value) 0 else 1) {
                    errorsOnly.value = it == 0
                    render()
                },
                Block.Body(shown, color, mono = true, small = true),
            )
        }
        render()
        s.buttons = listOf(
            Act("Copy", PillStyle.OUTLINE, R.drawable.ic_copy) { copy("logs", shown) },
            Act("Export .txt", PillStyle.TONAL) { withReport(svc) { ServiceDiagnostics.export(act, it, svc.id) } },
            Act("Report issue", PillStyle.OUTLINE) {
                withReport(svc) {
                    com.medram.aurelserver.diagnostics.BugReportHelper.openBugReportFlow(act, "[" + svc.displayName + "] Issue Report", it)
                }
            },
        )
        s.show()
    }

    /** The report probes Jellyfin over HTTP and reads folders: built off the main thread, used back on it. */
    private fun withReport(svc: ManagedService, use: (String) -> Unit) {
        Thread({
            val text = try { ServiceDiagnostics.report(act, svc) } catch (t: Throwable) { "Report failed: " + t.message }
            act.runOnUiThread { if (!act.isFinishing && !act.isDestroyed) use(text) }
        }, "service-report").start()
    }
}
