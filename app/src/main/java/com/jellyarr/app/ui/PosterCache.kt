package com.jellyarr.app.ui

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
    private val waiting = HashMap<String, MutableList<ImageView>>()
    private val failed = HashSet<String>()

    /**
     * Shows the image for [key] in [iv]: from memory at once, else [loader] runs off the UI thread. The view's tag
     * is set to the key so a recycled view never receives a stale bitmap.
     */
    fun bind(iv: ImageView, key: String, loader: () -> Bitmap?) {
        iv.tag = key
        cache.get(key)?.let {
            iv.setImageBitmap(it)
            return
        }
        if (key in failed) return
        waiting[key]?.let {
            it.add(iv)
            return
        }
        waiting[key] = mutableListOf(iv)
        try {
            pool.execute {
                val bmp = try { loader() } catch (t: Throwable) { null }
                main.post {
                    val views = waiting.remove(key)
                    if (bmp == null) {
                        failed.add(key)
                        return@post
                    }
                    cache.put(key, bmp)
                    views?.forEach { v -> if (key == v.tag) v.setImageBitmap(bmp) }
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
