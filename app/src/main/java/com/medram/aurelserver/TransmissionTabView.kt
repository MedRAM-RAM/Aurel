package com.medram.aurelserver

import android.app.Activity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.services.TransmissionApi
import com.medram.aurelserver.services.TransmissionApi.Companion.ST_CHECKING
import com.medram.aurelserver.services.TransmissionApi.Companion.ST_CHECK_WAIT
import com.medram.aurelserver.services.TransmissionApi.Companion.ST_DOWNLOADING
import com.medram.aurelserver.services.TransmissionApi.Companion.ST_DOWNLOAD_WAIT
import com.medram.aurelserver.services.TransmissionApi.Companion.ST_SEEDING
import com.medram.aurelserver.services.TransmissionApi.Companion.ST_SEED_WAIT
import com.medram.aurelserver.services.TransmissionApi.Companion.ST_STOPPED
import com.medram.aurelserver.services.TransmissionHistory
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.page.Act
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.page.PageScreen
import com.medram.aurelserver.ui.page.Tag
import com.termux.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * "Transmission" screen: a native client for the local Transmission daemon, drawn with the same parts as the
 * Downloads tab.
 *
 * - Speed: live rates, alternative (turtle) limits, global limits and statistics.
 * - Settings: folders, seeding, peers and queues, DHT/PEX/LPD, encryption, blocklist, port test.
 * - Pages opened from the Downloads tab: a torrent (files, peers, trackers, info, actions), Add torrent, History.
 */
class TransmissionTabView(activity: Activity) : PageScreen<TransmissionApi>(activity, SECTIONS, primaryCount = SECTIONS.size) {

    private var detailId = 0
    private var detailTab = D_FILES
    private var detailData: JSONObject? = null
    private var pollPending = false
    private var pollAgain = false
    private var versionRequested = false
    private var version = ""
    private var failureShown = false

    private var speedForm: SpeedForm? = null
    private var speedSession: JSONObject? = null
    private var speedStats: JSONObject? = null

    /** Called when a page opened from Downloads is done (a torrent was added); the host goes back to the caller. */
    var finished: Runnable? = null

    // ================================================================== contract

    private val qbit get() = com.medram.aurelserver.services.QBit.enabled(act)

    override fun api(): TransmissionApi = TransmissionApi.get(act)

    override val tickMs: Long = 3000L
    override fun wantsTick() = detailId > 0 || (section == S_SPEED && speedForm != null)
    override fun onTick() = requestSilent()
    override fun inDetail() = detailId > 0

    override fun onLeaveSection() {
        detailId = 0
        detailData = null
        speedForm = null
    }

    override fun sectionTitle(i: Int): String = when (i) {
        S_ADD -> "Add torrent"
        S_CENTER -> "History"
        else -> super.sectionTitle(i)
    }

    // Opened from Downloads: the activity returns there.
    override fun onBackBar() {
        @Suppress("DEPRECATION")
        act.onBackPressed()
    }

    override fun onBack(): Boolean {
        if (detailId > 0) {
            detailId = 0
            detailData = null
            refresh()
            return true
        }
        if (section != S_SPEED) {
            go(S_SPEED)
            return true
        }
        return false
    }

    override fun refresh() {
        gen++
        failureShown = false
        if (detailId > 0) {
            loadDetail(detailData != null && detailData!!.optInt("id") == detailId)
        } else {
            detailData = null
            when (section) {
                S_ADD -> renderAdd()
                S_SPEED -> loadSpeed()
                S_CENTER -> loadHistory()
                else -> loadSettings()
            }
        }
        syncTicker()
    }

    override fun errorText(t: Throwable): String = when {
        TransmissionApi.isNotRunning(t) -> F.tr(if (qbit) "qBittorrent is not running" else "Transmission is not running")
        TransmissionApi.isAuthError(t) -> if (qbit) F.tr("qBittorrent login failed — check the account in Settings > Security & Identity") else F.tr(TransmissionApi.AUTH_FAILED)
        else -> F.firstLine(t)
    }

    // ================================================================== polling

    /** Refreshes the current live screen without a loading state; never stacks requests. */
    private fun requestSilent() {
        when {
            detailId > 0 -> loadDetail(true)
            section == S_SPEED -> tickSpeed()
        }
    }

    private fun beginPoll(): Boolean {
        if (pollPending) {
            pollAgain = true
            return false
        }
        pollPending = true
        return true
    }

    private fun pollDone() {
        pollPending = false
        if (pollAgain) {
            pollAgain = false
            main.postDelayed({ if (wantsTick() && isLive()) requestSilent() }, 150)
        }
    }

    private fun showFailure(t: Throwable, what: String) {
        show(listOf(when {
            TransmissionApi.isNotRunning(t) -> offlineBlock("transmission", com.medram.aurelserver.services.QBit.name(act), {
                try {
                    api().sessionGet(); true
                } catch (e: Throwable) {
                    TransmissionApi.isAuthError(e)
                }
            })
            TransmissionApi.isAuthError(t) -> errorBlock(if (qbit) "qBittorrent login failed" else "Transmission login failed", "Check the account in Settings > Security & Identity, then retry.")
            else -> errorBlock(what, F.firstLine(t))
        }), key = "failure")
        failureShown = true
    }

    private fun requestVersion() {
        if (versionRequested) return
        versionRequested = true
        async({ api -> api.sessionGet().optString("version", "") }, { versionRequested = false }) { v ->
            val s = v.trim()
            val sp = s.indexOf(' ')
            version = if (sp > 0) s.substring(0, sp) else s
        }
    }

    /** Entry points for the Downloads screen: open one of this screen's sections, or one torrent's page. */
    fun showAdd() { onLeaveSection(); go(S_ADD) }
    fun showSettings() { onLeaveSection(); go(S_SETTINGS) }
    fun showHistory() { onLeaveSection(); go(S_CENTER) }
    fun showTorrent(id: Int) { onLeaveSection(); section = S_SPEED; openDetail(id) }

    private fun openDetail(id: Int) {
        if (id <= 0) return
        detailId = id
        detailTab = D_FILES
        detailData = null
        refresh()
    }

    private fun num(v: Any) = ltr(v.toString())

    // ================================================================== torrent DETAIL

    private fun loadDetail(silent: Boolean) {
        val g = gen
        val id = detailId
        if (silent) {
            if (!beginPoll()) return
        } else {
            show(listOf(Block.Loading("Loading torrent…")), back = "Downloads", key = "d$id")
        }
        async({ api -> api.torrentDetails(id) }, { e ->
            if (silent) pollDone()
            if (g != gen || id != detailId) return@async
            if ((e.message ?: "").startsWith("Torrent not found")) {
                toast("This torrent was removed.")
                detailId = 0
                detailData = null
                refresh()
            } else if (!silent || (detailData == null && !failureShown)) {
                showFailure(e, "Could not load the torrent")
            }
        }) { t ->
            if (silent) pollDone()
            if (g != gen || id != detailId) return@async
            failureShown = false
            detailData = t
            renderDetail()
        }
    }

    /** Runs a torrent command with the button [key] busy, then refreshes the live screen. */
    private fun run(key: String?, okMsg: String?, job: (TransmissionApi) -> Unit) =
        action(key, okMsg, { requestSilent() }, false, job)

    private fun renderDetail() {
        val t = detailData ?: return
        if (t.optInt("id") != detailId) return
        val id = detailId
        val ids = intArrayOf(id)
        val stopped = t.optInt("status") == ST_STOPPED
        val p = progressOf(t)
        val color = stateColor(t)
        val blocks = ArrayList<Block>()
        blocks.add(Block.Item(t.optString("name", "?"), meta = sizeLine(t, p), tag = Tag(statusLabel(t), color), progress = p.toFloat(),
            progressColor = color, titleLines = 4,
            note = errorNote(t) ?: F.joinDot("↓ " + ltr(F.speed(t.optLong("rateDownload"))), "↑ " + ltr(F.speed(t.optLong("rateUpload"))),
                F.tr("ETA") + " " + ltr(eta(t.optLong("eta", -1))), F.tf("Ratio {0}", ltr(ratio(t.optDouble("uploadRatio", -1.0)))),
                F.tf("Peers {0}/{1}", num(t.optInt("peersSendingToUs") + t.optInt("peersGettingFromUs")), num(t.optInt("peersConnected")))),
            noteColor = if (errorNote(t) != null) errorColor(t) else AppTheme.textSecondary(),
            acts = listOf(
                Act(if (stopped) "Resume" else "Pause", PillStyle.PRIMARY, if (stopped) R.drawable.ic_play else R.drawable.ic_pause, key = "tr-toggle") {
                    run("tr-toggle", if (stopped) "Resumed." else "Paused.") { api -> if (stopped) api.torrentStart(ids) else api.torrentStop(ids) }
                },
                Act("Verify", PillStyle.OUTLINE, key = "tr-verify") { run("tr-verify", "Verifying local data…") { it.torrentVerify(ids) } },
                Act("Reannounce", PillStyle.OUTLINE, key = "tr-announce") { run("tr-announce", "Reannounce requested.") { it.torrentReannounce(ids) } },
            ), key = "head"))
        blocks.add(Block.Buttons(listOf(
            Act("Move", PillStyle.OUTLINE, R.drawable.ic_folder_move) { showMoveDialog(id, t.optString("downloadDir", "")) },
            Act("Queue", PillStyle.OUTLINE) { showQueueDialog(id) },
            Act("Remove", PillStyle.DANGER, R.drawable.ic_trash) { showRemoveDialog(id, t.optString("name", "")) },
        )))
        blocks.add(Block.Segments(DETAIL_TABS, detailTab) {
            detailTab = it
            renderDetail()
            requestSilent()
        })
        when (detailTab) {
            D_FILES -> filesBlocks(t, blocks)
            D_PEERS -> peersBlocks(t, blocks)
            D_TRACKERS -> trackersBlocks(t, blocks)
            else -> infoBlocks(t, blocks)
        }
        show(blocks, back = "Downloads", key = "d$id-$detailTab")
    }

    private fun errorNote(t: JSONObject): String? {
        val e = t.optInt("error")
        val es = t.optString("errorString", "")
        if (e == TransmissionApi.ERR_NONE || es.isEmpty()) return null
        return (if (e == TransmissionApi.ERR_TRACKER_WARNING) F.tr("Tracker warning") + ": " else "") + es
    }

    private fun errorColor(t: JSONObject) =
        if (t.optInt("error") == TransmissionApi.ERR_TRACKER_WARNING) AppTheme.warning() else AppTheme.danger()

    // ---- files

    private fun filesBlocks(t: JSONObject, out: ArrayList<Block>) {
        val id = t.optInt("id")
        val files = t.optJSONArray("files")
        val stats = t.optJSONArray("fileStats")
        if (files == null || files.length() == 0) {
            out.add(Block.Empty("No file list yet", "Transmission is still fetching the torrent's metadata.", R.drawable.ic_downloads))
            return
        }
        val n = files.length()
        val shown = minOf(n, MAX_FILE_ROWS)
        out.add(Block.Buttons(listOf(
            Act("Select All", PillStyle.OUTLINE, key = "tr-all") { bulkWanted(id, n, true) },
            Act("Select None", PillStyle.OUTLINE, key = "tr-none") { bulkWanted(id, n, false) },
        )))
        for (i in 0 until shown) {
            val f = files.optJSONObject(i) ?: continue
            val fs = stats?.optJSONObject(i)
            val len = f.optLong("length")
            val done = fs?.optLong("bytesCompleted") ?: f.optLong("bytesCompleted")
            val wanted = fs == null || fs.optBoolean("wanted", true)
            val priority = (fs?.optInt("priority", 0) ?: 0).coerceIn(-1, 1)
            val frac = if (len > 0) done.toDouble() / len.toDouble() else 0.0
            val tag = when {
                !wanted -> Tag("Skipped", AppTheme.textMuted())
                priority > 0 -> Tag("High", AppTheme.warning())
                priority < 0 -> Tag("Low", AppTheme.textMuted())
                else -> null
            }
            out.add(Block.Item(f.optString("name", "?"), meta = pct(frac) + " · " + ltr(F.size(done)) + " / " + ltr(F.size(len)), tag = tag,
                progress = frac.toFloat(), progressColor = if (wanted) AppTheme.accent() else AppTheme.textMuted(),
                onClick = { fileMenu(id, i, f.optString("name", "?"), wanted, priority) }, key = "f$i"))
        }
        if (n > shown) out.add(Block.Body(F.tf("Showing the first {0} of {1} files.", shown, n), small = true))
    }

    private fun fileMenu(id: Int, index: Int, name: String, wanted: Boolean, priority: Int) {
        if (debounce()) return
        actions(name, null, listOf(
            Triple(if (wanted) "Skip this file" else "Download this file", false) {
                run(null, null) { api -> api.setFilesWanted(id, intArrayOf(index), !wanted) }
            },
            Triple("File priority", false) {
                choose("File priority", PRIORITIES, priority + 1) { sel ->
                    run(null, null) { api -> api.setFilePriority(id, intArrayOf(index), sel - 1) }
                }
            },
        ))
    }

    private fun bulkWanted(id: Int, n: Int, wanted: Boolean) {
        val all = IntArray(n) { it }
        run(if (wanted) "tr-all" else "tr-none", if (wanted) "All files selected." else "All files deselected.") { api ->
            api.setFilesWanted(id, all, wanted)
        }
    }

    // ---- peers, trackers

    private fun peersBlocks(t: JSONObject, out: ArrayList<Block>) {
        val peers = objects(t.optJSONArray("peers"))
        if (peers.isEmpty()) {
            out.add(Block.Empty("No connected peers", null, R.drawable.ic_downloads))
            return
        }
        peers.forEachIndexed { i, p ->
            val client = p.optString("clientName", "")
            out.add(Block.Item(p.optString("address", "?") + ":" + p.optInt("port"),
                subtitle = F.joinDot(client.ifEmpty { F.tr("Unknown client") }, pct(p.optDouble("progress", 0.0)), p.optString("flagStr", "")),
                meta = "↓ " + ltr(F.speed(p.optLong("rateToClient"))) + " · ↑ " + ltr(F.speed(p.optLong("rateToPeer"))), key = "p$i"))
        }
    }

    private fun trackersBlocks(t: JSONObject, out: ArrayList<Block>) {
        val ts = objects(t.optJSONArray("trackerStats"))
        if (ts.isEmpty()) {
            out.add(Block.Empty("No trackers", "This torrent relies on DHT and peer exchange.", R.drawable.ic_downloads))
            return
        }
        ts.forEachIndexed { i, k ->
            val host = k.optString("host", "")
            val res = k.optString("lastAnnounceResult", "")
            val ok = k.optBoolean("lastAnnounceSucceeded", false)
            val announced = k.optBoolean("hasAnnounced", res.isNotEmpty())
            val lastT = k.optLong("lastAnnounceTime")
            val nextT = k.optLong("nextAnnounceTime")
            val bad = announced && !ok && res.isNotEmpty()
            out.add(Block.Item(host.ifEmpty { k.optString("announce", "?") },
                subtitle = if (res.isEmpty() || !announced) F.tr("No announce yet") else res,
                meta = F.joinDot(F.tf("Seeds {0}", num(maxOf(0, k.optInt("seederCount")))),
                    F.tf("Leechers {0}", num(maxOf(0, k.optInt("leecherCount")))),
                    if (lastT > 0) F.tf("Last {0}", F.relTime(lastT * 1000L)) else null,
                    if (nextT > 0) F.tf("Next {0}", F.relTime(nextT * 1000L)) else null),
                tag = if (bad) Tag("Error", AppTheme.danger()) else null, key = "k$i"))
        }
    }

    // ---- info

    private fun infoBlocks(t: JSONObject, out: ArrayList<Block>) {
        val id = t.optInt("id")
        val rows = ArrayList<Block>()
        rows.add(Block.KV("Location", t.optString("downloadDir", ""), mono = true))
        rows.add(Block.KV("Hash", t.optString("hashString", ""), mono = true))
        rows.add(Block.KV("Added", ltr(date(t.optLong("addedDate")))))
        rows.add(Block.KV("Completed", ltr(date(t.optLong("doneDate")))))
        rows.add(Block.KV("Total size", ltr(F.size(t.optLong("totalSize")))))
        rows.add(Block.KV("Downloaded", ltr(F.size(t.optLong("downloadedEver")))))
        rows.add(Block.KV("Uploaded", ltr(F.size(t.optLong("uploadedEver")))))
        rows.add(Block.KV("Corrupt", ltr(F.size(t.optLong("corruptEver")))))
        rows.add(Block.KV("Pieces", ltr(t.optInt("pieceCount").toString() + " × " + F.size(t.optLong("pieceSize")))))
        rows.add(Block.KV("Private", F.tr(if (t.optBoolean("isPrivate")) "Yes" else "No")))
        t.optString("creator", "").takeIf { it.isNotEmpty() }?.let { rows.add(Block.KV("Created by", it)) }
        t.optString("comment", "").takeIf { it.isNotEmpty() }?.let { rows.add(Block.KV("Comment", it)) }
        val labels = (0 until (t.optJSONArray("labels")?.length() ?: 0))
            .mapNotNull { t.optJSONArray("labels")?.optString(it, "")?.takeIf { s -> s.isNotEmpty() } }
        val labelText = labels.joinToString(", ")
        rows.add(Block.KV("Labels", labelText))
        val unl = F.tr("Unlimited")
        rows.add(Block.KV("Speed limits",
            ltr((if (t.optBoolean("downloadLimited")) "↓ " + t.optInt("downloadLimit") + " kB/s" else "↓ ") + (if (t.optBoolean("downloadLimited")) "" else unl) + " · " +
                (if (t.optBoolean("uploadLimited")) "↑ " + t.optInt("uploadLimit") + " kB/s" else "↑ $unl"))))
        val magnet = t.optString("magnetLink", "")
        rows.add(Block.Buttons(listOf(
            Act("Labels", PillStyle.OUTLINE) { showLabelsDialog(id, labelText) },
            Act("Limits", PillStyle.OUTLINE) { showLimitsDialog(t) },
            Act("Copy Magnet", PillStyle.OUTLINE, R.drawable.ic_copy) {
                if (magnet.isEmpty()) toast("No magnet link available.") else {
                    copy("magnet", magnet)
                    toast("Magnet link copied.")
                }
            },
        )))
        out.add(Block.Panel("Details", rows))
        val bp = t.optInt("bandwidthPriority").coerceIn(-1, 1)
        if (!qbit) out.add(Block.Panel("Bandwidth priority", listOf(Block.Segments(PRIORITIES, bp + 1) { sel ->
            if (sel - 1 != bp) run(null, "Priority updated.") { api -> api.setBandwidthPriority(intArrayOf(id), sel - 1) }
        })))
    }

    // ---- dialogs

    private fun showMoveDialog(id: Int, currentDir: String) {
        if (debounce()) return
        val dir = mutableStateOf(currentDir)
        val move = mutableStateOf(true)
        val s = Sheet("Move torrent")
        s.blocks = listOfNotNull(
            Block.Field("New location", dir, mono = true),
            if (qbit) null else Block.Toggle("Move existing data", "Off: only point Transmission at data that is already there.", move),
        )
        s.confirmButtons("Move", key = "tr-move") {
            val loc = dir.value.trim()
            if (loc.isEmpty()) {
                toast("Enter a folder path.")
                return@confirmButtons
            }
            val mv = move.value
            action("tr-move", "Location updated.", { s.dismiss(); requestSilent() }, true) { api ->
                api.torrentSetLocation(intArrayOf(id), loc, mv)
            }
        }
        s.show()
    }

    private fun showQueueDialog(id: Int) {
        val ids = intArrayOf(id)
        choose("Queue", listOf("Start now (skip the queue)", "Move to top", "Move up", "Move down", "Move to bottom"), -1) { sel ->
            run(null, if (sel == 0) "Started." else "Queue updated.") { api ->
                when (sel) {
                    0 -> api.torrentStartNow(ids)
                    1 -> api.queueMoveTop(ids)
                    2 -> api.queueMoveUp(ids)
                    3 -> api.queueMoveDown(ids)
                    else -> api.queueMoveBottom(ids)
                }
            }
        }
    }

    private fun showRemoveDialog(id: Int, name: String) {
        if (debounce()) return
        val s = Sheet("Remove torrent", name)
        s.blocks = listOf(Block.Body("Remove only the torrent and keep its files, or delete the downloaded files too.", translate = true))
        s.buttons = listOf(
            Act("Cancel", PillStyle.OUTLINE) { s.dismiss() },
            Act("Keep Files", PillStyle.OUTLINE) {
                s.dismiss()
                doRemove(id, false)
            },
            Act("Delete Files", PillStyle.DANGER) {
                s.dismiss()
                confirm("Delete files?", "Permanently delete the downloaded files from disk? This cannot be undone.", "Delete", true) {
                    doRemove(id, true)
                }
            },
        )
        s.show()
    }

    private fun doRemove(id: Int, deleteData: Boolean) {
        action(null, if (deleteData) "Torrent and files removed." else "Torrent removed.", {
            if (detailId == id) {
                detailId = 0
                detailData = null
            }
            @Suppress("DEPRECATION")
            if (section == S_SPEED && finished == null) refresh() else act.onBackPressed()
        }) { api -> api.torrentRemove(intArrayOf(id), deleteData) }
    }

    private fun showLabelsDialog(id: Int, current: String) {
        if (debounce()) return
        val labels = mutableStateOf(current)
        val s = Sheet("Labels")
        s.blocks = listOf(Block.Field("Comma-separated labels", labels))
        s.confirmButtons("Save", key = "tr-labels") {
            val out = labels.value.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            s.dismiss()
            run(null, "Labels saved.") { api -> api.setLabels(intArrayOf(id), out.toTypedArray()) }
        }
        s.show()
    }

    private fun showLimitsDialog(t: JSONObject) {
        if (debounce()) return
        val id = t.optInt("id")
        val dl = mutableStateOf(t.optBoolean("downloadLimited"))
        val dlv = mutableStateOf(t.optInt("downloadLimit").toString())
        val ul = mutableStateOf(t.optBoolean("uploadLimited"))
        val ulv = mutableStateOf(t.optInt("uploadLimit").toString())
        val s = Sheet("Speed limits")
        s.blocks = listOf(
            Block.Toggle("Limit download", null, dl),
            Block.Field("Download limit (kB/s)", dlv, number = true),
            Block.Toggle("Limit upload", null, ul),
            Block.Field("Upload limit (kB/s)", ulv, number = true),
        )
        s.confirmButtons("Save", key = "tr-limits") {
            val dlK = dlv.value.trim().toIntOrNull() ?: 0
            val ulK = ulv.value.trim().toIntOrNull() ?: 0
            val dlOn = dl.value
            val ulOn = ul.value
            s.dismiss()
            run(null, "Limits saved.") { api -> api.setTorrentSpeedLimits(id, dlOn, dlK, ulOn, ulK) }
        }
        s.show()
    }

    // ================================================================== ADD

    private val addLinks = mutableStateOf("")
    private val addDir = mutableStateOf("")
    private val addPaused = mutableStateOf(false)
    private var addHint = ""

    private fun renderAdd() {
        // Pre-fill from the clipboard when it holds a magnet link.
        val clip = readClipboard()
        if (addLinks.value.isEmpty() && clip.startsWith("magnet:", ignoreCase = true)) addLinks.value = clip
        drawAdd()
        val g = gen
        async({ api -> api.sessionGet().optString("download-dir", "") }, { }) { s ->
            if (g == gen && s.isNotEmpty()) {
                addHint = F.tf("Default: {0}", s)
                if (section == S_ADD) drawAdd()
            }
        }
    }

    private fun drawAdd() {
        val rows = ArrayList<Block>()
        rows.add(Block.Body("Paste magnet links, .torrent URLs or info hashes, one per line.", translate = true))
        rows.add(Block.Field("Links", addLinks, "magnet:?xt=urn:btih:…", mono = true, lines = 4))
        rows.add(Block.Field("Download folder (optional)", addDir, addHint, mono = true))
        // Folders Radarr / Sonarr watch (their Transmission category): a torrent saved there is picked up, renamed
        // and moved into their library by Radarr / Sonarr themselves, when the movie / series is in their library.
        try {
            val msm = MediaStorageManager.getInstance(act)
            val radarrDir = msm.radarrDownloadsDir.absolutePath
            val sonarrDir = msm.sonarrDownloadsDir.absolutePath
            rows.add(Block.Buttons(listOf(
                Act("Movie → Radarr", PillStyle.OUTLINE) { addDir.value = radarrDir },
                Act("Series → Sonarr", PillStyle.OUTLINE) { addDir.value = sonarrDir },
            )))
        } catch (ignored: Throwable) {
        }
        rows.add(Block.Toggle("Start paused", null, addPaused))
        rows.add(Block.Buttons(listOf(
            Act("Paste", PillStyle.OUTLINE) {
                val clip = readClipboard()
                if (clip.isEmpty()) toast("Clipboard is empty.") else {
                    val cur = addLinks.value.trim()
                    addLinks.value = if (cur.isEmpty()) clip else cur + "\n" + clip
                }
            },
            Act("Add", PillStyle.PRIMARY, R.drawable.ic_add, key = "tr-add") { doAdd() },
        )))
        show(listOf(
            Block.Panel("Add torrent", rows),
            Block.Body("Saved in the Radarr / Sonarr folder, a finished torrent is imported by Radarr / Sonarr (renamed and moved into the library Jellyfin reads) when the movie or series is in their library. Other folders are not imported.",
                small = true, translate = true),
        ), key = "add")
    }

    private class AddResult(val added: Int, val dup: Int, val failed: Int, val lastError: String?)

    private fun doAdd() {
        val items = LinkedHashSet<String>()
        for (line in addLinks.value.split(Regex("[\\r\\n]+"))) {
            var s = line.trim()
            if (s.isEmpty()) continue
            if (s.matches(Regex("(?i)[0-9a-f]{40}")) || s.matches(Regex("(?i)[a-z2-7]{32}"))) s = "magnet:?xt=urn:btih:$s"
            items.add(s)
        }
        if (items.isEmpty()) {
            toast("Paste a magnet link or URL first.")
            return
        }
        if (isBusy("tr-add")) return
        val dd = addDir.value.trim()
        val pz = addPaused.value
        setBusy("tr-add", true)
        async({ api ->
            var added = 0
            var dup = 0
            var failed = 0
            var lastError: String? = null
            for (s in items) {
                try {
                    val r = api.torrentAdd(s, null, dd, pz)
                    if (r.has("torrent-duplicate")) dup++ else added++
                } catch (e: Exception) {
                    if (TransmissionApi.isNotRunning(e) || TransmissionApi.isAuthError(e)) throw e
                    failed++
                    lastError = F.firstLine(e)
                }
            }
            AddResult(added, dup, failed, lastError)
        }, { e ->
            setBusy("tr-add", false)
            toast(errorText(e))
        }, slow = true) { r ->
            setBusy("tr-add", false)
            val sb = StringBuilder(F.tf("{0} added", r.added))
            if (r.dup > 0) sb.append(", ").append(F.tf("{0} already present", r.dup))
            if (r.failed > 0) sb.append(", ").append(F.tf("{0} failed", r.failed)).append(": ").append(F.tr(r.lastError))
            toast(sb.toString())
            if (r.failed == 0) addLinks.value = ""
            if (r.added > 0 && r.failed == 0) finished?.run() ?: go(S_SPEED)
        }
    }

    // ================================================================== SPEED

    private class SpeedForm(s: JSONObject) {
        val alt = mutableStateOf(s.optBoolean("alt-speed-enabled"))
        val altDown = mutableStateOf(s.optInt("alt-speed-down", 50).toString())
        val altUp = mutableStateOf(s.optInt("alt-speed-up", 50).toString())
        val downOn = mutableStateOf(s.optBoolean("speed-limit-down-enabled"))
        val down = mutableStateOf(s.optInt("speed-limit-down", 100).toString())
        val upOn = mutableStateOf(s.optBoolean("speed-limit-up-enabled"))
        val up = mutableStateOf(s.optInt("speed-limit-up", 100).toString())

        fun commit(o: JSONObject) {
            o.put("alt-speed-down", int(altDown, 50))
            o.put("alt-speed-up", int(altUp, 50))
            o.put("speed-limit-down-enabled", downOn.value)
            o.put("speed-limit-down", int(down, 100))
            o.put("speed-limit-up-enabled", upOn.value)
            o.put("speed-limit-up", int(up, 100))
        }
    }

    private fun loadSpeed() {
        val g = gen
        show(listOf(Block.Loading("Loading speed settings…")), key = "speed-loading")
        requestVersion()
        async({ api -> Pair(api.sessionGet(), api.sessionStats()) }, { e ->
            if (g == gen) showFailure(e, "Could not load speed settings")
        }) { (s, st) ->
            if (g == gen && section == S_SPEED && detailId == 0) {
                speedForm = SpeedForm(s)
                speedSession = s
                speedStats = st
                renderSpeed()
                syncTicker()
            }
        }
    }

    private fun tickSpeed() {
        if (speedForm == null || !beginPoll()) return
        val g = gen
        async({ api -> api.sessionStats() }, { pollDone() }) { st ->
            pollDone()
            if (g == gen && section == S_SPEED && speedForm != null) {
                speedStats = st
                renderSpeed()
            }
        }
    }

    private fun renderSpeed() {
        val f = speedForm ?: return
        val st = speedStats ?: return
        val d = st.optLong("downloadSpeed")
        val u = st.optLong("uploadSpeed")
        val summary = Block.Summary(R.drawable.ic_downloads, "↓ " + ltr(F.speed(d)), "↑ " + ltr(F.speed(u)),
            F.joinDot(F.tf("{0} active · {1} paused · {2} total", num(st.optInt("activeTorrentCount")),
                num(st.optInt("pausedTorrentCount")), num(st.optInt("torrentCount"))), if (version.isNotEmpty()) "v$version" else ""))
        val blocks = listOf(
            Block.Panel("Alternative speed limits", listOf(
                Block.Toggle("Turtle mode", "Switch to the alternative limits below right now.", f.alt) { checked ->
                    async({ api -> api.sessionSet(JSONObject().put("alt-speed-enabled", checked)) }, { e ->
                        f.alt.value = !checked
                        toast(errorText(e))
                    }) { toast(if (checked) "Turtle mode on." else "Turtle mode off.") }
                },
                Block.Field("Alternative download limit (kB/s)", f.altDown, number = true),
                Block.Field("Alternative upload limit (kB/s)", f.altUp, number = true),
            )),
            Block.Panel("Global speed limits", listOf(
                Block.Toggle("Limit download speed", null, f.downOn),
                Block.Field("Download limit (kB/s)", f.down, number = true),
                Block.Toggle("Limit upload speed", null, f.upOn),
                Block.Field("Upload limit (kB/s)", f.up, number = true),
            )),
            Block.Buttons(listOf(Act("Save Limits", PillStyle.PRIMARY, key = "tr-save") { saveSession("Speed limits saved.") { f.commit(it) } })),
            statsPanel("This session", st.optJSONObject("current-stats")),
            statsPanel("All time", st.optJSONObject("cumulative-stats")),
        )
        show(blocks, summary, key = "speed")
    }

    private fun statsPanel(title: String, cs: JSONObject?): Block.Panel {
        if (cs == null) return Block.Panel(title, listOf(Block.Body("No statistics yet.", small = true, translate = true)))
        val dl = cs.optLong("downloadedBytes")
        val ul = cs.optLong("uploadedBytes")
        val rows = arrayListOf<Block>(
            Block.KV("Downloaded", ltr(F.size(dl))),
            Block.KV("Uploaded", ltr(F.size(ul))),
            Block.KV("Ratio", ltr(if (dl > 0) ratio(ul.toDouble() / dl.toDouble()) else "—")),
            Block.KV("Files added", num(cs.optLong("filesAdded"))),
            Block.KV("Active time", F.duration(cs.optLong("secondsActive"))),
        )
        if (cs.has("sessionCount")) rows.add(Block.KV("Sessions", num(cs.optLong("sessionCount"))))
        return Block.Panel(title, rows)
    }

    private fun saveSession(okMsg: String, fill: (JSONObject) -> Unit) {
        val args = JSONObject()
        try {
            fill(args)
        } catch (e: Exception) {
            toast(F.firstLine(e))
            return
        }
        action("tr-save", okMsg) { api -> api.sessionSet(args) }
    }

    // ================================================================== SETTINGS

    private class SettingsForm(s: JSONObject) {
        val dir = mutableStateOf(s.optString("download-dir", ""))
        val incOn = mutableStateOf(s.optBoolean("incomplete-dir-enabled"))
        val inc = mutableStateOf(s.optString("incomplete-dir", ""))
        val startAdded = mutableStateOf(s.optBoolean("start-added-torrents", true))
        val ratioOn = mutableStateOf(s.optBoolean("seedRatioLimited"))
        val ratio = mutableStateOf(String.format(Locale.US, "%.2f", s.optDouble("seedRatioLimit", 2.0)))
        val idleOn = mutableStateOf(s.optBoolean("idle-seeding-limit-enabled"))
        val idle = mutableStateOf(s.optInt("idle-seeding-limit", 30).toString())
        val peersGlobal = mutableStateOf(s.optInt("peer-limit-global", 200).toString())
        val peersTorrent = mutableStateOf(s.optInt("peer-limit-per-torrent", 50).toString())
        val dqOn = mutableStateOf(s.optBoolean("download-queue-enabled", true))
        val dq = mutableStateOf(s.optInt("download-queue-size", 5).toString())
        val sqOn = mutableStateOf(s.optBoolean("seed-queue-enabled"))
        val sq = mutableStateOf(s.optInt("seed-queue-size", 10).toString())
        val dht = mutableStateOf(s.optBoolean("dht-enabled", true))
        val pex = mutableStateOf(s.optBoolean("pex-enabled", true))
        val lpd = mutableStateOf(s.optBoolean("lpd-enabled"))
        val enc = mutableIntStateOf(ENC_VALUES.indexOf(s.optString("encryption", "preferred")).coerceAtLeast(0))
        val blOn = mutableStateOf(s.optBoolean("blocklist-enabled"))
        val blUrl = mutableStateOf(s.optString("blocklist-url", ""))
        var blSize = s.optInt("blocklist-size")

        fun commit(o: JSONObject) {
            dir.value.trim().takeIf { it.isNotEmpty() }?.let { o.put("download-dir", it) }
            o.put("incomplete-dir-enabled", incOn.value)
            inc.value.trim().takeIf { it.isNotEmpty() }?.let { o.put("incomplete-dir", it) }
            o.put("start-added-torrents", startAdded.value)
            o.put("seedRatioLimited", ratioOn.value)
            o.put("seedRatioLimit", maxOf(0.0, dbl(ratio, 2.0)))
            o.put("idle-seeding-limit-enabled", idleOn.value)
            o.put("idle-seeding-limit", maxOf(1, int(idle, 30)))
            o.put("peer-limit-global", maxOf(1, int(peersGlobal, 200)))
            o.put("peer-limit-per-torrent", maxOf(1, int(peersTorrent, 50)))
            o.put("download-queue-enabled", dqOn.value)
            o.put("download-queue-size", maxOf(1, int(dq, 5)))
            o.put("seed-queue-enabled", sqOn.value)
            o.put("seed-queue-size", maxOf(1, int(sq, 10)))
            o.put("dht-enabled", dht.value)
            o.put("pex-enabled", pex.value)
            o.put("lpd-enabled", lpd.value)
            o.put("encryption", ENC_VALUES[enc.intValue])
            o.put("blocklist-enabled", blOn.value)
            blUrl.value.trim().takeIf { it.isNotEmpty() }?.let { o.put("blocklist-url", it) }
        }
    }

    private var settingsForm: SettingsForm? = null
    private var settingsInfo: JSONObject? = null

    private var qbitForm: com.medram.aurelserver.ui.downloads.QBitSettings? = null
    private var qbitFree = -1L

    /** qBittorrent has its own settings (its preferences, not Transmission's), drawn by [QBitSettings]. */
    private fun loadQbitSettings() {
        val g = gen
        show(listOf(Block.Loading("Loading settings…")), key = "settings-loading")
        async({ api ->
            val info = api.rpc("qbit-prefs", null)
            val path = info.optJSONObject("prefs")?.optString("save_path").orEmpty()
            Pair(info, runCatching { java.io.File(path).usableSpace }.getOrDefault(-1L))
        }, { e -> if (g == gen) showFailure(e, "Could not load settings") }) { (info, free) ->
            if (g == gen && section == S_SETTINGS && detailId == 0) {
                qbitForm = com.medram.aurelserver.ui.downloads.QBitSettings(info)
                qbitFree = free
                renderQbitSettings()
            }
        }
    }

    private fun renderQbitSettings() {
        val f = qbitForm ?: return
        show(listOf(f.statusPanel(qbitFree)) + f.blocks() + listOf(
            Block.Buttons(listOf(Act("Save Settings", PillStyle.PRIMARY, key = "tr-save") {
                val changes = try { f.changes() } catch (e: IllegalArgumentException) { toast(e.message); return@Act }
                if (changes.length() == 0) { toast("Nothing changed."); return@Act }
                action("tr-save", "Settings saved.", after = { loadQbitSettings() }) { api -> api.rpc("qbit-prefs-set", changes) }
            })),
            Block.Body("Aurel Server keeps the download folders of Radarr and Sonarr in place when qBittorrent restarts.",
                small = true, translate = true),
        ), key = "settings")
    }

    private fun loadSettings() {
        if (qbit) return loadQbitSettings()
        val g = gen
        show(listOf(Block.Loading("Loading settings…")), key = "settings-loading")
        async({ api ->
            val s = api.sessionGet()
            try {
                s.put("_free", api.freeSpace(s.optString("download-dir", "")))
            } catch (ignored: Throwable) {
                // free-space is optional
            }
            s
        }, { e -> if (g == gen) showFailure(e, "Could not load settings") }) { s ->
            if (g == gen && section == S_SETTINGS && detailId == 0) {
                settingsForm = SettingsForm(s)
                settingsInfo = s
                renderSettings()
            }
        }
    }

    private fun renderSettings() {
        val f = settingsForm ?: return
        val s = settingsInfo ?: return
        val info = arrayListOf<Block>(Block.KV("Version", ltr(s.optString("version", ""))), Block.KV("RPC version", num(s.optInt("rpc-version"))))
        val free = s.optLong("_free", -1)
        if (free >= 0) info.add(Block.KV("Free space", ltr(F.size(free))))
        show(listOfNotNull(
            Block.Panel("Daemon", info),
            Block.Panel("Folders", listOf(
                Block.Field("Download folder", f.dir, mono = true),
                Block.Toggle("Use a separate folder for incomplete files", null, f.incOn),
                Block.Field("Incomplete folder", f.inc, mono = true),
                Block.Toggle("Start added torrents", null, f.startAdded),
            )),
            Block.Panel("Seeding", listOf(
                Block.Toggle("Stop seeding at ratio", null, f.ratioOn),
                Block.Field("Ratio limit", f.ratio, number = true),
                Block.Toggle("Stop seeding when inactive", null, f.idleOn),
                Block.Field("Inactive for (minutes)", f.idle, number = true),
            )),
            Block.Panel("Peers and queues", listOfNotNull(
                Block.Field("Global peer limit", f.peersGlobal, number = true),
                Block.Field("Peer limit per torrent", f.peersTorrent, number = true),
                Block.Toggle("Limit active downloads", null, f.dqOn),
                Block.Field("Max active downloads", f.dq, number = true),
                if (qbit) null else Block.Toggle("Limit active seeds", null, f.sqOn),
                Block.Field("Max active seeds", f.sq, number = true),
            )),
            Block.Panel("Network", listOf(
                Block.Toggle("DHT", "Distributed hash table peer discovery.", f.dht),
                Block.Toggle("PEX", "Peer exchange.", f.pex),
                Block.Toggle("LPD", "Local peer discovery.", f.lpd),
                Block.Choice("Encryption", ENC_LABELS, f.enc),
            )),
            if (qbit) null else Block.Panel("Blocklist", listOf(
                Block.Toggle("Enable blocklist", null, f.blOn),
                Block.Field("Blocklist URL", f.blUrl, mono = true),
                Block.Body(F.tf("Rules loaded: {0}", num(f.blSize)), small = true),
                Block.Buttons(listOf(
                    Act("Update Blocklist", PillStyle.OUTLINE, key = "tr-bl") { updateBlocklist(f) },
                    Act("Test Port", PillStyle.OUTLINE, key = "tr-port") { testPort() },
                )),
            )),
            Block.Buttons(listOf(Act("Save Settings", PillStyle.PRIMARY, key = "tr-save") { saveSession("Settings saved.") { f.commit(it) } })),
            Block.Body("Aurel Server re-applies some of these (for example the seeding ratio and folders) when Transmission restarts.",
                small = true, translate = true),
        ), key = "settings")
    }

    private fun updateBlocklist(f: SettingsForm) {
        if (isBusy("tr-bl")) return
        setBusy("tr-bl", true)
        async({ api -> api.blocklistUpdate() }, { e ->
            setBusy("tr-bl", false)
            toast(errorText(e))
        }, slow = true) { n ->
            setBusy("tr-bl", false)
            f.blSize = n
            if (section == S_SETTINGS) renderSettings()
            toast(F.tf("Blocklist updated: {0} rules", n))
        }
    }

    private fun testPort() {
        if (isBusy("tr-port")) return
        setBusy("tr-port", true)
        async({ api -> api.portTest() }, { e ->
            setBusy("tr-port", false)
            toast(errorText(e))
        }, slow = true) { open ->
            setBusy("tr-port", false)
            toast(if (open) "The peer port is open." else "The peer port is closed.")
        }
    }

    // ================================================================== History & cleanup

    private fun loadHistory() {
        val g = gen
        show(listOf(Block.Loading("Loading…")), key = "history-loading")
        async({ _ -> TransmissionHistory.read(act, 300) }, { e -> if (g == gen) toast(errorText(e)) }) { entries ->
            if (g != gen || section != S_CENTER) return@async
            val blocks = ArrayList<Block>()
            blocks.add(Block.Panel("Clean up", listOf(
                Block.Option(R.drawable.ic_check_all, "Clear Completed Tasks", "Removes finished and inactive torrents. Downloaded files stay.") {
                    cleanup("Clearing completed downloads…") { m -> "Cleared ${m.clearCompletedTransmissionTorrents(false)} item(s)." }
                },
                Block.Option(R.drawable.ic_trash, "Remove All from Queue", "Clears every torrent from the list. Media files stay on disk.") {
                    cleanup("Clearing queue items…") { m -> "Cleared ${m.clearAllTransmissionTorrents(false)} item(s)." }
                },
                Block.Option(R.drawable.ic_trash, "Erase All & Delete Files", "Permanently deletes every torrent and its downloaded files.", danger = true) {
                    confirm("Delete all downloads?", "Every torrent and all of its downloaded files are deleted from disk. This cannot be undone.", "Delete", true) {
                        cleanup("Purging downloads and disk storage…") { m -> "Purged ${m.clearAllTransmissionTorrents(true)} download(s)." }
                    }
                },
            )))
            if (entries.isEmpty()) {
                blocks.add(Block.Empty("No downloads logged yet", "Events are recorded while Transmission is running.", R.drawable.ic_history))
            } else {
                blocks.add(Block.Label(F.tf("{0} events · newest first", entries.size),
                    action = Act("Clear log", PillStyle.DANGER) {
                        confirm("Clear the download log?", "The list of events below is erased. Torrents and files are not touched.", "Clear", true) {
                            TransmissionHistory.clear(act)
                            toast("History cleared.")
                            loadHistory()
                        }
                    }))
                entries.forEachIndexed { i, e ->
                    val color = when (e.event) {
                        "COMPLETED", "RECOVERED" -> AppTheme.success()
                        "FAILED" -> AppTheme.danger()
                        "CANCELLED", "REMOVED" -> AppTheme.warning()
                        "ADDED" -> AppTheme.accent()
                        else -> AppTheme.textMuted()
                    }
                    blocks.add(Block.Item(e.name, subtitle = e.detail.takeIf { !it.isNullOrEmpty() },
                        meta = ltr(F.dateTime(e.timeMs)), tag = Tag(F.capitalize(e.event.lowercase(Locale.ROOT).replace('-', ' ')), color),
                        titleLines = 3, key = "e$i"))
                }
            }
            show(blocks, key = "history")
        }
    }

    private fun cleanup(start: String, work: (MediaStorageManager) -> String) {
        toast(start)
        async({ _ -> work(MediaStorageManager.getInstance(act)) }, { e -> toast(errorText(e)) }, slow = true) { msg ->
            toast(msg)
            if (section == S_CENTER) loadHistory()
        }
    }

    // ================================================================== helpers

    internal fun preview(torrent: JSONObject) {
        detailId = torrent.optInt("id")
        detailData = torrent
        renderDetail()
    }

    internal fun previewSpeed(session: JSONObject, stats: JSONObject) {
        speedForm = SpeedForm(session)
        speedStats = stats
        renderSpeed()
    }

    companion object {
        // Speed and Settings sit in the section bar; Add and History are pages opened from the Downloads tab.
        private const val S_SPEED = 0
        private const val S_SETTINGS = 1
        private const val S_ADD = 2
        private const val S_CENTER = 3
        private val SECTIONS = arrayOf("Speed", "Settings")

        private val PRIORITIES = listOf("Low", "Normal", "High")
        private val ENC_VALUES = listOf("required", "preferred", "tolerated")
        private val ENC_LABELS = listOf("Required", "Preferred", "Allowed")

        private const val D_FILES = 0
        private const val D_PEERS = 1
        private const val D_TRACKERS = 2
        private val DETAIL_TABS = listOf("Files", "Peers", "Trackers", "Info")

        private const val MAX_FILE_ROWS = 400

        private fun objects(a: JSONArray?): List<JSONObject> =
            if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

        private fun int(s: MutableState<String>, def: Int): Int = s.value.trim().toIntOrNull() ?: def

        private fun dbl(s: MutableState<String>, def: Double): Double = s.value.trim().replace(',', '.').toDoubleOrNull() ?: def

        private fun isDone(t: JSONObject) = t.optDouble("percentDone", 0.0) >= 1.0 ||
            (t.optLong("sizeWhenDone") > 0 && t.optLong("leftUntilDone", 1) == 0L)

        private fun hasError(t: JSONObject): Boolean {
            val e = t.optInt("error")
            return e == TransmissionApi.ERR_TRACKER_ERROR || e == TransmissionApi.ERR_LOCAL
        }

        /** 0..1: verification progress while checking, metadata progress for fresh magnets, else percentDone. */
        private fun progressOf(t: JSONObject): Double {
            if (t.optInt("status") == ST_CHECKING) return t.optDouble("recheckProgress", 0.0)
            if (t.optDouble("metadataPercentComplete", 1.0) < 1.0) return t.optDouble("metadataPercentComplete", 0.0)
            return t.optDouble("percentDone", 0.0)
        }

        private fun statusLabel(t: JSONObject): String {
            if (hasError(t)) return "Error"
            t.optString("stateNote").takeIf { it.isNotEmpty() }?.let { return it }
            return when (t.optInt("status")) {
                ST_STOPPED -> if (isDone(t)) "Completed" else "Paused"
                ST_CHECK_WAIT -> "Queued to verify"
                ST_CHECKING -> "Verifying"
                ST_DOWNLOAD_WAIT -> "Queued"
                ST_DOWNLOADING -> if (t.optDouble("metadataPercentComplete", 1.0) < 1.0) "Fetching metadata" else "Downloading"
                ST_SEED_WAIT -> "Queued to seed"
                ST_SEEDING -> "Seeding"
                else -> "Unknown"
            }
        }

        /** Downloading = accent, seeding / completed = success, paused = muted, error = danger, waiting = warning. */
        private fun stateColor(t: JSONObject): Int {
            if (hasError(t)) return AppTheme.danger()
            return when (t.optInt("status")) {
                ST_STOPPED -> if (isDone(t)) AppTheme.success() else AppTheme.textMuted()
                ST_DOWNLOADING -> AppTheme.accent()
                ST_SEEDING, ST_SEED_WAIT -> AppTheme.success()
                else -> AppTheme.warning()
            }
        }

        private fun sizeLine(t: JSONObject, p: Double): String {
            val want = t.optLong("sizeWhenDone")
            val have = maxOf(0L, want - t.optLong("leftUntilDone"))
            return when {
                want > 0 && !isDone(t) -> pct(p) + " · " + ltr(F.size(have)) + " / " + ltr(F.size(want))
                want > 0 -> pct(p) + " · " + ltr(F.size(want))
                else -> pct(p)
            }
        }

        private fun pct(frac: Double): String {
            val f = if (frac.isNaN() || frac < 0) 0.0 else minOf(frac, 1.0)
            return ltr(String.format(Locale.US, "%.1f%%", f * 100.0))
        }

        private fun ratio(r: Double): String = if (r < 0 || r.isNaN()) "—" else String.format(Locale.US, "%.2f", r)

        /** Transmission uses -1 for "not available" and -2 for "unknown". */
        private fun eta(secs: Long): String = if (secs < 0) "—" else F.duration(secs)

        private fun date(epochSec: Long): String = if (epochSec <= 0) "" else F.dateTime(epochSec * 1000L)
    }
}
