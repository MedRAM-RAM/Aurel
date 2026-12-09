package com.jellyarr.app.ui.downloads

import android.content.Context
import com.jellyarr.app.services.Aria2Downloads
import com.jellyarr.app.services.TransmissionApi

/** The Downloads tab talks to whichever engine is active through this. Blocking calls: off the main thread. */
interface DownloadsBackend {
    fun list(): List<DownloadItem>
    fun start(ids: IntArray?)
    fun stop(ids: IntArray?)
    fun startNow(ids: IntArray)
    fun verify(ids: IntArray)
    fun moveTop(ids: IntArray)
    fun remove(ids: IntArray, files: Boolean)
    /** False where the engine has no such page (aria2: details, history, verify). */
    val hasTransmissionPages: Boolean
}

class TransmissionBackend(private val ctx: Context) : DownloadsBackend {
    private fun api() = TransmissionApi.get(ctx)
    override fun list() = DownloadsModel.parse(api().torrentList())
    override fun start(ids: IntArray?) = api().torrentStart(ids)
    override fun stop(ids: IntArray?) = api().torrentStop(ids)
    override fun startNow(ids: IntArray) = api().torrentStartNow(ids)
    override fun verify(ids: IntArray) = api().torrentVerify(ids)
    override fun moveTop(ids: IntArray) = api().queueMoveTop(ids)
    override fun remove(ids: IntArray, files: Boolean) = api().torrentRemove(ids, files)
    override val hasTransmissionPages = true
}

/** aria2's downloads shown as [DownloadItem]s; its hex gids are mapped to stable ints for the list. */
class Aria2Backend : DownloadsBackend {
    private val byId = HashMap<Int, Aria2Downloads.Item>()

    override fun list(): List<DownloadItem> {
        val items = Aria2Downloads.list() ?: throw IllegalStateException("aria2 is not responding")
        synchronized(byId) {
            byId.clear()
            return items.map { a ->
                val id = idOf(a.gid)
                byId[id] = a
                DownloadsModel.fromAria2(id, a)
            }
        }
    }

    private fun items(ids: IntArray?): List<Aria2Downloads.Item> = synchronized(byId) {
        if (ids == null) byId.values.toList() else ids.toList().mapNotNull { id -> byId[id] }
    }

    private fun check(ok: Boolean) { if (!ok) throw IllegalStateException("aria2 did not accept the command") }

    override fun start(ids: IntArray?) = if (ids == null) check(Aria2Downloads.unpauseAll()) else items(ids).forEach { check(Aria2Downloads.unpause(it.gid)) }
    override fun stop(ids: IntArray?) = if (ids == null) check(Aria2Downloads.pauseAll()) else items(ids).forEach { check(Aria2Downloads.pause(it.gid)) }
    override fun startNow(ids: IntArray) = items(ids).forEach { Aria2Downloads.unpause(it.gid); check(Aria2Downloads.moveTop(it.gid)) }
    override fun verify(ids: IntArray) = throw UnsupportedOperationException("aria2 checks the data when a download is added")
    override fun moveTop(ids: IntArray) = items(ids).forEach { check(Aria2Downloads.moveTop(it.gid)) }
    override fun remove(ids: IntArray, files: Boolean) = items(ids).forEach { Aria2Downloads.remove(it, files) }
    override val hasTransmissionPages = false

    companion object {
        /** gids are 16 hex digits; the last 7 make a positive int that stays the same between refreshes. */
        fun idOf(gid: String): Int = (gid.takeLast(7).toIntOrNull(16) ?: gid.hashCode()) and 0x7fffffff
    }
}
