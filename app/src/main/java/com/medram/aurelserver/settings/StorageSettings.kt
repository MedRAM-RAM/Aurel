package com.medram.aurelserver.settings

import android.content.Intent
import android.os.Environment
import android.os.StatFs
import android.view.View
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinStorageActivity
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.StorageDriveHelper
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.QBit
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.setup.SetupChecks
import com.termux.R
import com.termux.shared.termux.TermuxConstants
import java.io.File

/** Settings > Storage & backup > Space: what is free, what the app itself takes, the media folders and the drives. */
class StorageSettings(private val kit: SettingsKit, private val onClearCache: Runnable) {
    private val act = kit.act

    /** What a share of the app's own space is, and what it is made of. */
    internal class Use(val title: String, val hint: String, val parts: List<Pair<String, Long>>) {
        val bytes = parts.sumOf { it.second }
    }

    internal class Space(
        val free: Long, val total: Long, val uses: List<Use>, val temporary: Long, val oldCopy: Long,
        val drives: List<StorageDriveHelper.DriveInfo>,
    )

    private var space by mutableStateOf<Space?>(null)
    private var failed by mutableStateOf(false)
    private var scanning = false
    private var built = false

    private val home: File get() = TermuxConstants.TERMUX_HOME_DIR
    private val prefix: File get() = TermuxConstants.TERMUX_PREFIX_DIR
    private fun size(f: File): Long = Widgets.dirSize(f)

    fun build(): View {
        built = true
        refresh()
        return LinesPage(act) { Page() }.build()
    }

    /** Measures again in the background; the old figures stay until the new ones are there. */
    fun refresh() {
        if (!built || scanning) return
        scanning = true
        kit.runBg {
            val s = runCatching { measure() }.getOrNull()
            kit.ui {
                scanning = false
                failed = s == null
                if (s != null) space = s
            }
        }
    }

    /** Screenshot tests: figures without a scan. */
    internal fun preview(s: Space) {
        scanning = true
        space = s
    }

    private fun measure(): Space {
        val services = File(home, "services")
        val share = File(home, ".local/share/jellyfin")
        val library = size(File(prefix, "lib/jellyfin"))
        val movies = size(File(services, "radarr"))
        val series = size(File(services, "sonarr"))
        val sites = size(File(services, "prowlarr"))
        val downloads = size(File(prefix, "bin/transmission-daemon")) + size(QBit.binary()) + size(File(prefix, "lib/qbittorrent"))
        val video = size(File(prefix, "opt/jellyfin")) + size(File(prefix, "bin/ffmpeg")) + size(File(prefix, "bin/ffprobe"))
        val oldCopy = size(File(services, "radarr.bak"))
        val named = library + movies + series + sites + downloads + video + oldCopy
        val app = act.packageCodePath?.let { size(File(it)) } ?: 0L
        val disk = StatFs(act.filesDir.absolutePath)
        return Space(
            free = disk.availableBytes, total = disk.totalBytes,
            uses = listOf(
                Use("Programs", "The library and the services", listOf(
                    "Library" to library, "Movies" to movies, "Series" to series, "Search sites" to sites, "Downloads" to downloads,
                    "Video conversion" to video, "Parts they share" to maxOf(0L, size(prefix) + size(services) - named),
                )),
                Use("Library data", "Titles, posters, accounts and settings", listOf(
                    "Titles, accounts and what was watched" to size(File(share, "data")),
                    "Posters and pictures" to size(File(share, "metadata")),
                    "Plugins" to size(File(share, "plugins")),
                    "Settings of the services" to size(File(home, ".config")),
                    "Logs" to size(File(share, "log")),
                    "The app itself" to app,
                )),
            ),
            temporary = CacheCleaner.size(act), oldCopy = oldCopy,
            drives = MediaStorageManager.getConnectedExternalDrives(act),
        )
    }

    @Composable
    private fun Page() {
        val s = space
        Group("Free space") {
            Inside {
                if (s == null) {
                    Text(tr(if (failed) "The space could not be measured." else "Measuring…"), color = Jx.muted, fontSize = 14.sp)
                } else {
                    Free(s.free, s.total)
                    if (s.free < SetupChecks.GOOD_FREE_BYTES) {
                        Text(tr("New downloads may stop. Delete something you no longer need, or move the movies to a drive."),
                            color = Jx.warn, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
        Group("Movies, series and downloads") {
            OpenLine("Folders and drives", "Where they are kept, how much they take, and moving them", R.drawable.ic_storage) { openFolders() }
        }
        s?.drives?.forEach { Drive(it) }
        if (s != null) {
            Group("Used by Aurel Server") {
                for (use in s.uses) FigureLine(use.title, use.hint, F.size(use.bytes)) {
                    for ((name, bytes) in use.parts) if (bytes > 0) SpecLine(name, F.size(bytes))
                }
                FigureLine("Temporary files", "Converted video and saved pictures. They come back when they are needed.", F.size(s.temporary))
                Inside {
                    PillButton(tr("Clear temporary files"), { onClearCache.run() }, Modifier.fillMaxWidth(), style = PillStyle.TONAL,
                        icon = R.drawable.ic_trash)
                    if (s.oldCopy > 0) {
                        PillButton(F.tf("Delete the old copy of Radarr ({0})", F.size(s.oldCopy)), { deleteOldCopy(s.oldCopy) },
                            Modifier.fillMaxWidth().padding(top = 8.dp), style = PillStyle.TONAL, icon = R.drawable.ic_trash)
                    }
                }
            }
        }
    }

    /** "120 GB free" of "256 GB", and how full it is. */
    @Composable
    private fun Free(free: Long, total: Long) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(F.tf("{0} free", F.size(free)), color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Text(F.tf("of {0}", F.size(total)), color = Jx.muted, fontSize = 14.sp)
        }
        if (total > 0) ProgressLine((total - free).toFloat() / total, Modifier.padding(top = 12.dp), height = 8.dp,
            color = if (free < SetupChecks.GOOD_FREE_BYTES) Jx.warn else Jx.accent)
    }

    @Composable
    private fun Drive(d: StorageDriveHelper.DriveInfo) {
        var busy by remember { mutableStateOf(false) }
        val readOnly = Environment.MEDIA_MOUNTED_READ_ONLY.equals(d.state, ignoreCase = true)
        Group(d.name) {
            Inside {
                if (d.totalBytes > 0) Free(d.freeBytes, d.totalBytes)
                Text(ltr(d.rootPath), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                if (readOnly) Row(Modifier.padding(top = 8.dp)) { Badge(tr("Read only: nothing can be saved on it"), Jx.warn) }
                PillButton(tr("Get ready to unplug"), {
                    busy = true
                    kit.runBg {
                        val ok = MediaStorageManager.flushAndSyncStorage()
                        kit.ui {
                            busy = false
                            kit.toast(I18n.tr(if (ok) "Everything is written to the drive. Stop playback and downloads, then unplug it."
                                else "The drive did not answer. Turn the server off before you unplug it."))
                        }
                    }
                }, Modifier.fillMaxWidth().padding(top = 12.dp), busy = busy)
            }
        }
    }

    private fun openFolders() = act.startActivity(Intent(act, JellyfinStorageActivity::class.java))

    /** An installation of Radarr that an old version of the app put aside. */
    private fun deleteOldCopy(bytes: Long) = kit.runBg {
        MediaServiceManager.deleteRecursive(File(home, "services/radarr.bak"))
        kit.ui {
            kit.toast(F.tf("{0} freed.", F.size(bytes)), false)
            refresh()
        }
    }

    companion object {
        fun summary(c: android.content.Context): String = runCatching {
            F.tf("{0} free", F.size(StatFs(c.filesDir.absolutePath).availableBytes))
        }.getOrDefault("")
    }
}
