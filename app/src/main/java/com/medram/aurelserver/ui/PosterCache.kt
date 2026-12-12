package com.medram.aurelserver.ui

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * One poster cache for the whole app. Every service screen used to keep its own LruCache and its own three-thread
 * pool, so a phone with the Library, Sonarr and Radarr tabs open held three caches (up to ~64 MB) and nine idle
 * threads. Now: one bounded cache (1/16 of the heap, at most 24 MB), one pool whose threads exit when idle, and
 * requests for the same image coalesce. The cache is dropped when Android asks the app to trim memory.
 */
object PosterCache {

    private val main = Handler(Looper.getMainLooper())

    private val cache: LruCache<String, Bitmap> = run {
        val maxKb = Runtime.getRuntime().maxMemory() / 1024L
        val kb = maxOf(4096L, minOf(maxKb / 16L, 24L * 1024L)).toInt()
        object : LruCache<String, Bitmap>(kb) {
            override fun sizeOf(key: String, value: Bitmap): Int = maxOf(1, value.byteCount / 1024)
        }
    }

    private val pool = ThreadPoolExecutor(3, 3, 15, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "posters").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }.apply { allowCoreThreadTimeOut(true) }

    // main thread only
    private val waiting = HashMap<String, MutableList<(Bitmap) -> Unit>>()
    private val failed = HashSet<String>()

    /**
     * Shows the image for [key] in [iv]: from memory at once, else [loader] runs off the UI thread. The view's tag
     * is set to the key so a recycled view never receives a stale bitmap.
     */
    fun bind(iv: ImageView, key: String, loader: () -> Bitmap?) {
        iv.tag = key
        get(key, loader) { bmp -> if (key == iv.tag) iv.setImageBitmap(bmp) }
    }

    /** Memory copy of [key], if it is there. */
    fun peek(key: String): Bitmap? = cache.get(key)

    /**
     * Delivers the image for [key] to [done] on the main thread: from memory at once, else after [loader] ran off
     * the UI thread. Nothing is delivered when loading fails. Main thread only.
     */
    fun get(key: String, loader: () -> Bitmap?, done: (Bitmap) -> Unit) {
        cache.get(key)?.let {
            done(it)
            return
        }
        if (key in failed) return
        waiting[key]?.let {
            it.add(done)
            return
        }
        waiting[key] = mutableListOf(done)
        try {
            pool.execute {
                val bmp = try { loader() } catch (t: Throwable) { null }
                main.post {
                    val cbs = waiting.remove(key)
                    if (bmp == null) {
                        failed.add(key)
                        return@post
                    }
                    cache.put(key, bmp)
                    cbs?.forEach { it(bmp) }
                }
            }
        } catch (e: RejectedExecutionException) {
            waiting.remove(key)
        }
    }

    /** Lets images that failed (service was down) be tried again. */
    fun forgetFailures() {
        main.post { failed.clear() }
    }

    @JvmStatic
    fun trim(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> cache.evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> cache.trimToSize(cache.maxSize() / 2)
        }
    }
}
