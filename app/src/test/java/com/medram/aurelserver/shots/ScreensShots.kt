package com.medram.aurelserver.shots

import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.DownloadQualityView
import com.medram.aurelserver.MediaLibrariesView
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.discover.DiscoverView
import com.medram.aurelserver.discover.AddOptions
import com.medram.aurelserver.discover.Title
import com.medram.aurelserver.discover.LibState
import com.medram.aurelserver.discover.DiscoverSettings
import com.medram.aurelserver.discover.Filters
import com.medram.aurelserver.discover.FilterSheet
import com.medram.aurelserver.discover.EpisodePicker
import com.medram.aurelserver.discover.DetailSheet
import com.medram.aurelserver.discover.DiscoverRepository
import com.medram.aurelserver.install.TaskProgressDialog
import com.medram.aurelserver.notifications.NotificationCenter
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.notifications.NotificationsView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.security.MessageDigest

/** The screens that have no shots of their own: Discover, notifications, download quality, libraries and dialogs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class ScreensShots {
    private fun padded(act: android.app.Activity, v: View) = ScrollView(act).apply {
        val side = UiKit.dp(act, 16f)
        addView(FrameLayout(act).apply { setPadding(side, side, side, side); addView(v) })
    }

    private fun dialog(act: androidx.appcompat.app.AppCompatActivity, name: String) {
        val d = ShadowDialog.getLatestDialog()
        val v = d.window!!.decorView
        repeat(3) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        val w = act.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1500, View.MeasureSpec.AT_MOST))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = android.graphics.Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(AppTheme.bg())
        v.draw(c)
        java.io.FileOutputStream(File(Shots.out, "$name.png")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        File(Shots.out, "$name.txt").writeText(ScreenText.of(v).joinToString("\n"))
    }

    @Test fun quality() {
        val act = Shots.activity()
        val page = padded(act, com.medram.aurelserver.DownloadQualityView(act).view())
        Shots.view(act, "quality_screen", page, 2000)
        ScreenText.press(page, com.medram.aurelserver.I18n.tr("Advanced"))
        (page.parent as android.view.ViewGroup).removeView(page)
        Shots.view(act, "quality_advanced", page, 4600)
    }

    @Test fun libraries() {
        val act = Shots.activity()
        val screen = MediaLibrariesView(act)
        fun make(name: String, vararg args: Any): Any = Class.forName("com.medram.aurelserver.MediaLibrariesView$$name").declaredConstructors
            .first { it.parameterCount == args.size }.run { isAccessible = true; newInstance(*args) }
        fun set(o: Any, field: String, v: Any?) = o.javaClass.getDeclaredField(field).run { isAccessible = true; set(o, v) }
        @Suppress("UNCHECKED_CAST") fun list(o: Any, field: String) = o.javaClass.getDeclaredField(field).run { isAccessible = true; get(o) } as ArrayList<Any>
        val gb = 1L shl 30
        val phone = make("Drive", "Internal storage", "/storage/emulated/0", 256 * gb, 44 * gb, false)
        val card = make("Drive", "SD card", "/storage/1A2B-3C4D", 512 * gb, 20 * gb, true)
        val movies = make("Lib", "Movies", "movies")
        list(movies, "locs").add(make("Loc", "Movies", "movies", "/storage/emulated/0/AurelServerMedia/Movies").also {
            set(it, "bytes", 38 * gb); set(it, "files", 12L); set(it, "drive", phone); set(it, "radarr", true)
        })
        list(movies, "locs").add(make("Loc", "Movies", "movies", "/storage/1A2B-3C4D/أفلام").also { set(it, "missing", true); set(it, "drive", card) })
        val snap = make("Snapshot")
        list(snap, "drives").addAll(listOf(phone, card))
        list(snap, "libs").add(movies)
        list(snap, "orphans").add(make("Orphan", "sonarr", "tvshows", "/storage/emulated/0/AurelServerMedia/Series"))
        screen.javaClass.getDeclaredMethod("setSnap", snap.javaClass).run { isAccessible = true; invoke(screen, snap) }
        Shots.view(act, "libraries", padded(act, screen.view), 1800)
    }

    @Test fun notifications() {
        val act = Shots.activity()
        NotificationCenter.clear(act)
        Shots.view(act, "notifications_empty", NotificationsView(act) {}.view)
        NotificationCenter.post(act, NotificationCenter.DOWNLOAD, "Download finished", "Fjord.2026.1080p.WEB-DL.x265-GRP")
        NotificationCenter.post(act, NotificationCenter.IMPORT, "Added to the library", "Fjord (2026)")
        NotificationCenter.post(act, NotificationCenter.SERVICE, "Service stopped unexpectedly", "Radarr")
        NotificationCenter.post(act, NotificationCenter.UPDATE, "Update available", "Aurel Server 5.1.74")
        NotificationCenter.markRead(act, NotificationCenter.all(act).last().id)
        Shots.view(act, "notifications", NotificationsView(act) {}.view)
    }

    @Test fun discover() {
        val act = Shots.activity()
        val dir = File(act.cacheDir, "discover").apply { mkdirs() }
        fun shelf(path: String, vararg names: String) {
            val h = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }
            File(dir, "$h.json").writeText(JSONArray().apply {
                names.forEachIndexed { i, n ->
                    put(JSONObject().put("id", "tt${path.hashCode().toString().takeLast(4)}$i").put("name", n).put("releaseInfo", "202${i + 1}")
                        .put("imdbRating", "7.${i + 1}").put("background", "file:///none").put("genres", JSONArray(listOf("Drama"))))
                }
            }.toString())
        }
        shelf("movie/top", "Fjord", "The Long Night", "Paper Moon", "How to Rob a Bank")
        shelf("series/top", "The Bear", "Severance", "Dark", "Chernobyl")
        shelf("movie/imdbRating", "Dune: Part Two", "Paper Moon", "Fjord")
        Shots.view(act, "discover", DiscoverView(act).view, 1800)
    }

    @Test fun discoverSheets() {
        val act = Shots.activity()
        val t = Title("tt1", "movie", "Dune: Part Two", null, null, "2024", "8.5", listOf("Action", "Adventure", "Drama"),
            "Paul Atreides unites with the Fremen while on a warpath of revenge against the conspirators who destroyed his family.")
        val repo = DiscoverRepository(act)
        fun sheet(name: String, height: Int = 1800, content: @androidx.compose.runtime.Composable () -> Unit) =
            Shots.view(act, name, androidx.compose.ui.platform.ComposeView(act).apply {
                setContent { com.medram.aurelserver.ui.design.JxTheme { androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) { content() } } }
            }, height)
        sheet("discover_title") { DetailSheet(t, null, false, false, repo, AddOptions(), {}, {}, {}, false, {}) {} }
        sheet("discover_title_added") { DetailSheet(t, LibState.WANTED, true, false, repo, AddOptions(), {}, {}, {}, false, {}) {} }
        sheet("discover_filters") { FilterSheet(Filters(minRating = 7.0), listOf("Action", "Drama", "Comedy", "Animation", "Crime", "Thriller", "Sci-Fi")) {} }
        val series = JSONObject().put("seasons", JSONArray((0..4).map { JSONObject().put("seasonNumber", it) }))
        sheet("discover_episodes") { EpisodePicker(t.copy(type = "series", name = "Severance"), series) { _, _ -> } }
        com.medram.aurelserver.discover.DiscoverPrefs.setAskEpisodes(act, false)
        sheet("discover_settings") { DiscoverSettings(act, {}, {}, {}) {} }
    }

    @Test fun installDialogs() {
        org.robolectric.shadows.ShadowBuild.setSupportedAbis(arrayOf("arm64-v8a"))
        val act = Shots.activity()
        val mgr = com.medram.aurelserver.services.MediaServiceManager.getInstance(act)
        val d = com.medram.aurelserver.install.InstallDialogs(act) {}
        fun settle(what: String) {
            val old = ShadowDialog.getLatestDialog()
            val end = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < end && ShadowDialog.getLatestDialog() === old) {
                Thread.sleep(50)
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            dialog(act, what)
            ShadowDialog.getLatestDialog()?.dismiss()
        }
        d.showInstall(mgr.getService("radarr")!!)
        settle("dialog_install")
        d.confirmUninstall(mgr.getService("sonarr")!!)
        settle("dialog_remove")
        d.showSelectiveInstall()
        dialog(act, "dialog_install_all")
    }

    @Test fun reportDialog() {
        val act = Shots.activity()
        com.medram.aurelserver.diagnostics.BugReportHelper.openBugReportFlow(act, null, "Unhandled exception: address already in use")
        dialog(act, "dialog_report")
        val f = com.medram.aurelserver.ui.F
        com.medram.aurelserver.settings.SettingsKit(act).showTextDialog(f.tr("Preview"), listOf(
            f.tr("Preview: 12 in the list · 4 would be added · 3 filtered"),
            f.tf("+ {0}: {1}", "Dune (2021)", "Radarr"),
            f.tf("= {0}: {1}", "Severance", f.tr("already there")),
            f.tf("– {0}: {1}", "Heat (1995)", f.tr("older than 2000")),
            f.tf("! {0}: {1}", "Kin (2021)", com.medram.aurelserver.services.ArrMessages.plain("Sonarr did not find it")),
        ).joinToString("\n"))
        dialog(act, "dialog_list_report")
    }

    @Test fun portDialogs() {
        val act = Shots.activity()
        com.medram.aurelserver.ui.services.PortDialog.ask(act, "jellyfin", problem = "Another app uses this port. Choose another number.")
        dialog(act, "dialog_port")
        com.medram.aurelserver.services.Ports.move("jellyfin")
        com.medram.aurelserver.ui.services.PortDialog.tellMoves(act)
        dialog(act, "dialog_port_moved")
    }

    @Test fun dialogs() {
        val act = Shots.activity()
        ThemedAlert(act).setTitle("Delete file?").setMessage("Delete the downloaded file of this episode from disk? This cannot be undone.")
            .setPositiveButton("Delete", null).setNegativeButton("Cancel", null).show()
        dialog(act, "dialog_alert")
        val p = TaskProgressDialog.show(act, com.medram.aurelserver.ui.F.tf("Installing {0}", com.medram.aurelserver.ui.ServiceLooks.fullName("radarr")), "", true, true)
        p.updateDownloadProgress(com.medram.aurelserver.ui.F.tf("Downloading {0}…", "Radarr"), 120L shl 20, 180L shl 20, 2400.0)
        dialog(act, "dialog_progress")
        p.dismiss()
    }
}
