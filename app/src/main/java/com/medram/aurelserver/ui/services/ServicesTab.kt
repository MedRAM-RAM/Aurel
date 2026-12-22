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
import com.medram.aurelserver.ui.setup.SetupChecks
import com.medram.aurelserver.ui.ThemedAlert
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
 * Settings > Start & stop services: the services by what they do, and the ones that can still be installed. Every
 * service opens a details sheet with its addresses, credentials, storage and logs (also reached from the Home tiles).
 */
class ServicesTab(act: Activity, private val host: Host) : PageScreen<Unit>(act, arrayOf("Services")) {
    interface Host {
        fun controller(): JellyfinController?
        /** True while this page is on screen. */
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
                JellyfinController.State.RUNNING -> Status("On", AppTheme.success())
                JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING -> Status("Starting", AppTheme.warning())
                JellyfinController.State.CRASHED, JellyfinController.State.FAILED, JellyfinController.State.CRASH_LOOP -> Status("Failed", AppTheme.danger())
                else -> Status("Off", AppTheme.textMuted())
            }
        }
        val st = svc.state
        return when {
            svc.isBlocked -> Status("Does not work here", AppTheme.danger())
            st == ServiceState.CRASH_LOOP_PROTECTION -> Status("Keeps stopping", AppTheme.danger())
            st == ServiceState.FAILED || st == ServiceState.ERROR || st == ServiceState.UNHEALTHY -> Status("Failed", AppTheme.danger())
            svc.isRunning -> Status("On", AppTheme.success())
            st == ServiceState.RECOVERING -> Status("Trying again", AppTheme.warning())
            svc.isStarting -> Status("Starting", AppTheme.warning())
            svc.isInstalled -> Status("Off", AppTheme.textMuted())
            else -> Status("Not installed", AppTheme.textMuted())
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
        toast("Starting the services…")
        mgr.startCompanionServices()
        main.postDelayed({
            mgr.reconcileRunningServices()
            invalidate()
            refresh()
            host.refreshHomeServicesBadge()
        }, 3500)
    }

    /** "4 of 5 are on": what the Settings row says. */
    fun summary(): String {
        if (!host.isMediaStackEnabled()) return F.tr("Only the library is in use")
        val installed = mgr.allServices.filter { !isJellyfin(it) && it.isInstalled }
        val on = installed.count { it.isRunning } + if (jellyfinRunning()) 1 else 0
        return F.tf("{0} of {1} are on", on, installed.size + 1)
    }

    private fun showServices() {
        val blocks = ArrayList<Block>()
        if (!host.isMediaStackEnabled()) {
            blocks.add(Block.Panel("Only the library is in use", listOf(
                Block.Body("The services for movies, series, downloads and search sites were removed from this phone. Your films and settings are still here.",
                    translate = true),
                Block.Buttons(listOf(Act("Install them again", PillStyle.PRIMARY) { host.setMediaStackEnabled(true) })),
            )))
            show(blocks, Block.Summary(0, "—", null, "Services"))
            return
        }

        val all = mgr.allServices
        val installed = all.filter { isJellyfin(it) || it.isInstalled }.sortedBy { !isJellyfin(it) }
        val companions = installed.filter { !isJellyfin(it) }
        val available = all.filter { it !in installed }
        val running = companions.count { it.isRunning } + if (jellyfinRunning()) 1 else 0

        if (companions.isNotEmpty() && companions.none { it.isRunning || it.isStarting }) {
            blocks.add(Block.Buttons(listOf(Act("Start all", PillStyle.PRIMARY, R.drawable.ic_play) { startAll() })))
        }
        installed.forEach { blocks.add(serviceItem(it)) }

        if (available.isNotEmpty()) {
            blocks.add(Block.Label("Not installed yet"))
            if (available.count { !it.isBlocked } > 1) {
                blocks.add(Block.Buttons(listOf(Act("Install several at once", PillStyle.TONAL, R.drawable.ic_add) { host.showInstallServices() })))
            }
            available.forEach { blocks.add(serviceItem(it)) }
        }
        otherClientItem()?.let {
            blocks.add(Block.Label("The other download program"))
            blocks.add(it)
        }
        if (companions.isNotEmpty()) {
            blocks.add(Block.Label("Make room"))
            blocks.add(Block.Buttons(listOf(
                Act("Remove services", PillStyle.OUTLINE, R.drawable.ic_trash) { host.showUninstallServices() },
                Act("Keep only the library", PillStyle.OUTLINE) { confirmLibraryOnly() },
            )))
        }
        show(blocks, Block.Summary(0, "$running / ${installed.size}", null, "Services that are on"))
    }

    /** Lists what is removed when only the library stays, and asks. */
    private fun confirmLibraryOnly() {
        val names = mgr.allServices.filter { !isJellyfin(it) && it.isInstalled && it.id != "transmission" }.map { it.displayName }.toMutableList()
        if (QBit.transmissionInstalled()) names.add("Transmission")
        if (QBit.installed()) names.add("qBittorrent")
        val text = F.tr("These are stopped and removed from this phone:") + "\n" + names.joinToString("\n") { "• $it" } + "\n\n" +
            F.tr("Your films, series and settings stay. You can install them again here.")
        ThemedAlert(act).setTitle(F.tr("Keep only the library?")).setMessage(text)
            .setNegativeButton(F.tr("Cancel"), null)
            .setPositiveButton(F.tr("Remove")) { _, _ ->
                host.setMediaStackEnabled(false)
                afterAction()
            }.show()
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
            tooOld -> acts.add(Act("Needs Android 8", PillStyle.OUTLINE, enabled = false) {})
            installed -> acts.add(Act("Use", PillStyle.PRIMARY) { DownloadClientSwitch.switchTo(act, qbit) { afterAction() } })
            else -> acts.add(Act("Install", PillStyle.TONAL) {
                com.medram.aurelserver.install.ServiceInstaller.installClientWithDialog(act, qbit) { afterAction() }
            })
        }
        return Block.Item(
            title = name,
            subtitle = F.tr(if (installed) "Installed, not in use" else "Not installed"),
            meta = F.tr(if (qbit) "More options, with its own web page" else "Light and simple"),
            icon = ServiceLooks.iconRes(if (qbit) "qbittorrent" else "transmission-daemon"),
            acts = acts,
            key = "other-client",
        )
    }

    private fun serviceItem(svc: ManagedService): Block {
        val installed = isJellyfin(svc) || svc.isInstalled
        val running = if (isJellyfin(svc)) jellyfinRunning() else svc.isRunning
        val st = status(svc)
        val acts = ArrayList<Act>()
        when {
            svc.isBlocked -> acts.add(Act("Does not work on this phone", PillStyle.OUTLINE, enabled = false) {})
            !installed -> acts.add(Act("Install", PillStyle.TONAL) { host.showInstall(svc) })
            svc.state == ServiceState.CRASH_LOOP_PROTECTION -> acts.add(Act("Reset and start again", PillStyle.PRIMARY) {
                mgr.resetCrashLoop(svc.id)
                afterAction()
            })
            running -> acts.add(Act("Stop", PillStyle.OUTLINE) { stop(svc) })
            else -> acts.add(Act(if (svc.state == ServiceState.RECOVERING) "Try now" else "Start",
                PillStyle.TONAL, enabled = !svc.isStarting) { start(svc) })
        }
        return Block.Item(
            title = F.tr(ServiceLooks.title(svc.id)),
            subtitle = ServiceLooks.program(svc.id) + " " + svc.manifest.version,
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
        val s = Sheet(F.tr(ServiceLooks.title(svc.id)), ServiceLooks.program(svc.id) + " " + svc.manifest.version)
        var size = if (installed) F.tr("Measuring…") else "~" + svc.manifest.storageRequiredMb + " MB"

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
            out.add(Block.Buttons(listOf(Act("Open its web page", PillStyle.PRIMARY, R.drawable.ic_open_in_browser) { sheet.dismiss(); openWeb(svc) })))
        }
        out.add(Block.Item(F.tr(st.text), tag = Tag(st.text, st.color), icon = ServiceLooks.iconRes(id)))

        val lastError = svc.lastError
        if (!jellyfin && !lastError.isNullOrBlank() && !running) {
            out.add(Block.Panel("What went wrong", listOf(Block.Body(SetupChecks.explainService(lastError), AppTheme.danger()))))
        }

        // addresses: every LAN endpoint + loopback
        val urls = ArrayList<Block>()
        fun urlRow(label: String, url: String, what: String) =
            Block.Item(F.tr(label), meta = url, trailing = IconAct(R.drawable.ic_copy, "Copy") { copy(what, url) }, titleLines = 1)
        NetworkUtils.getAllAvailableLanEndpoints()?.forEach { e ->
            val u = e.getUrl(port, webPath)
            urls.add(urlRow(e.label, u, svc.displayName + " " + e.label + " URL"))
        }
        val local = localUrl(svc)
        urls.add(urlRow("On this phone", local, svc.displayName + " Local URL"))
        if (running) urls.add(Block.Body("A browser asks you to sign in once for each address.", small = true, translate = true))
        out.add(Block.Panel("Its address", urls))

        // credentials: the unified account login (when set) and the service's API key
        val cred = ArrayList<Block>()
        val unified = UnifiedAccount.isConfigured(act)
        val user = UnifiedAccount.getUsername(act)
        if (unified) cred.add(Block.Item(F.tr("The account of every service"), meta = user ?: "",
            trailing = IconAct(R.drawable.ic_copy, "Copy") { copy(svc.displayName + " Username", user ?: "") }, titleLines = 1))
        when (id) {
            "jellyfin" -> if (!unified) cred.add(Block.Body("The account you made in the setup.", small = true, translate = true))
            "transmission" -> if (!unified && svc.displayName == "qBittorrent") {
                cred.add(Block.Item("admin", meta = F.tr("The app signs in for you; copy the password to sign in from another device."),
                    trailing = IconAct(R.drawable.ic_copy, "Copy password") {
                    copy("qBittorrent password", com.medram.aurelserver.services.QBit.password(act))
                }))
            } else if (!unified) cred.add(Block.Body(
                "It opens without a password. Create the account in Settings, Account & linking, to protect it.", small = true, translate = true))
            else -> {
                val key = mgr.getServiceApiKey(id)
                if (!key.isNullOrEmpty()) cred.add(Block.Item(F.tr("Key for other apps"), meta = key,
                    trailing = IconAct(R.drawable.ic_copy, "Copy") { copy(svc.displayName + " API Key", key) }, titleLines = 1))
                else if (!unified) cred.add(Block.Body("It opens without a password. Its key is made the first time it starts.", small = true, translate = true))
            }
        }
        out.add(Block.Panel("Signing in", cred))

        // status & storage
        val stat = ArrayList<Block>()
        stat.add(Block.KV("Port", port.toString(), true))
        stat.add(Block.KV(if (installed) "Takes" else "Takes after the install", size, true))
        if (!installed) com.medram.aurelserver.install.DownloadSizes.cached(id)?.let {
            stat.add(Block.KV("To download", MediaStorageManager.formatBytes(it), true))
        }
        val storage = MediaStorageManager.getInstance(act)
        val dir: File? = when (id) {
            "radarr" -> storage.moviesDir
            "sonarr" -> storage.tvDir
            "transmission" -> storage.downloadsDir
            "jellyfin" -> storage.mediaRoot
            else -> null
        }
        if (dir != null) stat.add(Block.KV("Folder", dir.absolutePath, true))
        out.add(Block.Panel("Space and folder", stat))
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
            list.add(Act("Remove", PillStyle.DANGER, onClick = then { host.confirmUninstall(svc) }))
        }
        if (running) {
            list.add(Act("Stop", PillStyle.TONAL, onClick = then { stop(svc) }))
        } else {
            list.add(Act("Start", PillStyle.PRIMARY, onClick = then { start(svc) }))
        }
        return list
    }

    /** Opens the service's web page inside the app, starting it first when needed. */
    fun openWeb(svc: ManagedService) {
        if (svc.isBlocked) {
            toast(F.tf("{0} does not work on this phone: {1}", svc.displayName, F.tr(svc.blockedReason)))
            return
        }
        // authentication must be off in config.xml for the in-app web view
        mgr.ensureServiceConfigSanitized(svc.id)
        if (isJellyfin(svc)) {
            if (!jellyfinRunning()) {
                toast("Starting the library…")
                host.triggerServerAction(JellyfinServerService.ACTION_START)
                invalidate()
                refresh()
                host.refreshHomeServicesBadge()
            }
            act.startActivity(Intent(act, JellyfinWebActivity::class.java))
            return
        }
        if (!svc.isRunning) {
            toast(F.tf("Starting {0}…", F.tr(ServiceLooks.title(svc.id))))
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
            toast(F.tf("The page of {0} could not be opened", svc.displayName))
        }
    }

    // ---- logs -------------------------------------------------------------------------------------

    private fun showLogs(svc: ManagedService) {
        val s = Sheet(F.tr(ServiceLooks.title(svc.id)), F.tr("Logs"))
        val errorsOnly = mutableStateOf(true)
        var shown = ""

        fun render() {
            val color: Int
            if (errorsOnly.value) {
                val errs = svc.getErrorAndCrashLogs(200)
                if (errs.isBlank()) {
                    shown = F.tr("No errors were written down.")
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
                Block.Segments(listOf("Errors", "Everything"), if (errorsOnly.value) 0 else 1) {
                    errorsOnly.value = it == 0
                    render()
                },
                Block.Body(shown, color, mono = true, small = true),
            )
        }
        render()
        s.buttons = listOf(
            Act("Copy", PillStyle.OUTLINE, R.drawable.ic_copy) { copy("logs", shown) },
            Act("Save as a file", PillStyle.TONAL) { withReport(svc) { ServiceDiagnostics.export(act, it, svc.id) } },
            Act("Report a problem", PillStyle.OUTLINE) {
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
