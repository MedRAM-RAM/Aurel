package com.jellyarr.app.ui.downloads

import org.json.JSONArray
import org.json.JSONObject

/** What the Downloads list shows about one torrent (read from Transmission's torrent-get answer). */
class DownloadItem(
    val id: Int,
    val name: String,
    val status: Int,
    /** 0..1: verification progress while checking, metadata progress for a fresh magnet, else the download. */
    val progress: Double,
    val size: Long,
    val left: Long,
    val rateDown: Long,
    val rateUp: Long,
    val eta: Long,
    val hasError: Boolean,
    val errorText: String,
    val done: Boolean,
    val queuePos: Int,
    val addedDate: Long,
    val ratio: Double,
) {
    val state: DState
        get() = when {
            hasError -> DState.FAILED
            status == ST_CHECKING || status == ST_DOWNLOADING -> DState.ACTIVE
            status == ST_CHECK_WAIT || status == ST_DOWNLOAD_WAIT -> DState.QUEUED
            done -> DState.COMPLETED
            status == ST_STOPPED -> DState.PAUSED
            else -> DState.QUEUED
        }

    val isStopped: Boolean get() = status == ST_STOPPED

    companion object {
        const val ST_STOPPED = 0
        const val ST_CHECK_WAIT = 1
        const val ST_CHECKING = 2
        const val ST_DOWNLOAD_WAIT = 3
        const val ST_DOWNLOADING = 4
    }
}

enum class DState { ACTIVE, QUEUED, PAUSED, COMPLETED, FAILED }

enum class DFilter { ALL, ACTIVE, PAUSED, COMPLETED, FAILED }

enum class DSort { QUEUE, ADDED, PROGRESS, SIZE, NAME }

class DownloadsSummary(val down: Long, val up: Long, val active: Int, val queued: Int, val paused: Int, val total: Int)

object DownloadsModel {

    fun parse(a: JSONArray?): List<DownloadItem> {
        if (a == null) return emptyList()
        val out = ArrayList<DownloadItem>(a.length())
        for (i in 0 until a.length()) {
            val t = a.optJSONObject(i) ?: continue
            out.add(item(t))
        }
        return out
    }

    fun item(t: JSONObject): DownloadItem {
        val status = t.optInt("status")
        val size = t.optLong("sizeWhenDone")
        val left = t.optLong("leftUntilDone", 1)
        val percent = t.optDouble("percentDone", 0.0)
        val done = percent >= 1.0 || (size > 0 && left == 0L)
        val progress = when {
            status == DownloadItem.ST_CHECKING -> t.optDouble("recheckProgress", 0.0)
            t.optDouble("metadataPercentComplete", 1.0) < 1.0 -> t.optDouble("metadataPercentComplete", 0.0)
            else -> percent
        }
        val err = t.optInt("error")
        return DownloadItem(
            id = t.optInt("id"),
            name = t.optString("name", "").ifBlank { "#" + t.optInt("id") },
            status = status,
            progress = progress.coerceIn(0.0, 1.0),
            size = size,
            left = left.coerceAtLeast(0),
            rateDown = t.optLong("rateDownload"),
            rateUp = t.optLong("rateUpload"),
            eta = t.optLong("eta", -1),
            hasError = err == 2 || err == 3,
            errorText = t.optString("errorString", ""),
            done = done,
            queuePos = t.optInt("queuePosition"),
            addedDate = t.optLong("addedDate"),
            ratio = t.optDouble("uploadRatio", 0.0),
        )
    }

    /** One aria2 download as a list item (aria2 states mapped to Transmission's status codes). */
    fun fromAria2(id: Int, a: com.jellyarr.app.services.Aria2Downloads.Item): DownloadItem {
        val done = a.finished
        val status = when (a.status) {
            "active" -> if (done) 6 else DownloadItem.ST_DOWNLOADING
            "waiting" -> DownloadItem.ST_DOWNLOAD_WAIT
            else -> DownloadItem.ST_STOPPED
        }
        val left = (a.total - a.done).coerceAtLeast(0)
        return DownloadItem(
            id = id,
            name = a.name,
            status = status,
            progress = if (a.total > 0) (a.done.toDouble() / a.total).coerceIn(0.0, 1.0) else 0.0,
            size = a.total,
            left = left,
            rateDown = a.down,
            rateUp = a.up,
            eta = if (a.down > 0 && left > 0) left / a.down else -1,
            hasError = a.status == "error",
            errorText = a.errorMessage,
            done = done,
            queuePos = a.queuePos,
            addedDate = 0,
            ratio = 0.0,
        )
    }

    fun matches(i: DownloadItem, f: DFilter): Boolean = when (f) {
        DFilter.ALL -> true
        DFilter.ACTIVE -> i.state == DState.ACTIVE || i.state == DState.QUEUED
        DFilter.PAUSED -> i.state == DState.PAUSED
        DFilter.COMPLETED -> i.state == DState.COMPLETED
        DFilter.FAILED -> i.state == DState.FAILED
    }

    /** The list to draw: filtered, searched (case-insensitive, every word must appear), then sorted. */
    fun view(items: List<DownloadItem>, filter: DFilter, query: String, sort: DSort): List<DownloadItem> {
        val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        val shown = items.filter { i ->
            matches(i, filter) && words.all { w -> i.name.lowercase().contains(w) }
        }
        val order: Comparator<DownloadItem> = when (sort) {
            DSort.QUEUE -> compareBy<DownloadItem> { groupRank(it) }.thenBy { it.queuePos }
            DSort.ADDED -> compareByDescending { it.addedDate }
            DSort.PROGRESS -> compareByDescending { it.progress }
            DSort.SIZE -> compareByDescending { it.size }
            DSort.NAME -> Comparator { a, b -> a.name.compareTo(b.name, ignoreCase = true) }
        }
        return shown.sortedWith(order)
    }

    /** Moving things first, finished ones last. */
    private fun groupRank(i: DownloadItem): Int = when (i.state) {
        DState.ACTIVE -> 0
        DState.QUEUED -> 1
        DState.FAILED -> 2
        DState.PAUSED -> 3
        DState.COMPLETED -> 4
    }

    fun totals(items: List<DownloadItem>): DownloadsSummary = DownloadsSummary(
        down = items.sumOf { it.rateDown },
        up = items.sumOf { it.rateUp },
        active = items.count { it.state == DState.ACTIVE },
        queued = items.count { it.state == DState.QUEUED },
        paused = items.count { it.state == DState.PAUSED },
        total = items.size,
    )
}
