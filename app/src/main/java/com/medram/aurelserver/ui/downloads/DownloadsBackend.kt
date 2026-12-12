package com.medram.aurelserver.ui.downloads

import android.content.Context
import com.medram.aurelserver.services.TransmissionApi

/** The Downloads tab talks to Transmission through this. Blocking calls: off the main thread. */
interface DownloadsBackend {
    fun list(): List<DownloadItem>
    fun start(ids: IntArray?)
    fun stop(ids: IntArray?)
    fun startNow(ids: IntArray)
    fun verify(ids: IntArray)
    fun moveTop(ids: IntArray)
    fun remove(ids: IntArray, files: Boolean)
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
}
