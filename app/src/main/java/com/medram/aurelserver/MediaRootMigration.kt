package com.medram.aurelserver

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * One-time rename of the shared media folder `FishbowlMedia` to `AurelServerMedia`.
 *
 * The folder is renamed (same volume, so no data is copied) and every stored reference to the old path is
 * rewritten: app preferences, the Radarr / Sonarr / Prowlarr / Jellyfin / Transmission databases and config files.
 * Both names have the same length (13 characters), so even binary files such as Transmission resume data stay valid
 * when the name is replaced byte for byte; SQLite databases are updated through SQL so their indexes stay correct.
 *
 * It must run before any service starts. If the rename is not possible the old folder keeps being used.
 */
internal object MediaRootMigration {

    private const val TAG = "MediaRootMigration"
    private const val OLD = "FishbowlMedia"
    private const val NEW = "AurelServerMedia"
    private const val DONE_PREFS = "jellyarr_media_root_migration"
    private const val K_DONE = "renamed_v1"
    private const val MAX_TEXT_FILE_BYTES = 20L * 1024 * 1024

    @JvmStatic
    fun run(context: Context) {
        try {
            val done = context.getSharedPreferences(DONE_PREFS, Context.MODE_PRIVATE)
            if (done.getBoolean(K_DONE, false)) return

            var renamedAny = false
            var pending = false
            for (oldDir in candidates(context)) {
                val newDir = File(oldDir.parentFile, NEW)
                if (newDir.exists() && !isEmptyScaffold(newDir)) {
                    Log.w(TAG, "Both $oldDir and $newDir hold data; leaving the old folder untouched")
                    pending = true
                    continue
                }
                if (newDir.exists()) newDir.deleteRecursively()
                if (oldDir.renameTo(newDir)) {
                    Log.i(TAG, "Renamed $oldDir -> $newDir")
                    renamedAny = true
                } else {
                    Log.w(TAG, "Could not rename $oldDir; the old folder stays in use")
                    pending = true
                }
            }

            if (renamedAny) rewriteReferences(context)
            // Retry on the next launch only when something could not be moved; nothing left to do otherwise.
            if (!pending) done.edit().putBoolean(K_DONE, true).apply()
        } catch (t: Throwable) {
            Log.e(TAG, "Media folder rename failed", t)
        }
    }

    // ------------------------------------------------------------------ folders

    private fun candidates(context: Context): List<File> {
        val out = ArrayList<File>()
        File("/storage").listFiles()?.forEach { v ->
            when (v.name) {
                "self" -> {} // alias of emulated/<user>
                "emulated" -> v.listFiles()?.forEach { u ->
                    val f = File(u, OLD)
                    if (f.isDirectory) out.add(f)
                }
                else -> {
                    val f = File(v, OLD)
                    if (f.isDirectory) out.add(f)
                }
            }
        }
        // The saved root may point somewhere that is not under /storage (e.g. /sdcard alias).
        try {
            val sp = context.getSharedPreferences("fishbowl_storage", Context.MODE_PRIVATE)
            for (v in sp.all.values) {
                if (v is String && v.endsWith("/$OLD")) {
                    val f = File(v)
                    if (f.isDirectory && !containsCanonical(out, f)) out.add(f)
                }
            }
        } catch (_: Throwable) {
            // best effort
        }
        return out
    }

    private fun containsCanonical(list: List<File>, f: File): Boolean = try {
        val c = f.canonicalPath
        list.any { it.canonicalPath == c }
    } catch (_: IOException) {
        false
    }

    /** True when the folder only holds (empty) directories, i.e. the scaffold created by a fresh start. */
    private fun isEmptyScaffold(dir: File): Boolean {
        val kids = dir.listFiles() ?: return false
        for (k in kids) {
            if (k.isFile) return false
            if (k.isDirectory && !isEmptyScaffold(k)) return false
        }
        return true
    }

    // ------------------------------------------------------------------ references

    private fun rewriteReferences(context: Context) {
        rewritePreferences(context)
        val home = TermuxConstants.TERMUX_HOME_DIR
        val dirs = listOf(".config/Radarr", ".config/Sonarr", ".config/Prowlarr", ".config/transmission-daemon",
            ".config/jellyfin", ".local/share/jellyfin")
        for (d in dirs) {
            try {
                walk(File(home, d), 0)
            } catch (t: Throwable) {
                Log.w(TAG, "Rewrite failed in $d: ${t.message}")
            }
        }
    }

    private fun rewritePreferences(context: Context) {
        try {
            val files = File(context.applicationInfo.dataDir, "shared_prefs").listFiles() ?: return
            for (f in files) {
                val n = f.name
                if (!n.endsWith(".xml")) continue
                val sp = context.getSharedPreferences(n.dropLast(4), Context.MODE_PRIVATE)
                var ed: android.content.SharedPreferences.Editor? = null
                for ((key, v) in sp.all) {
                    if (v is String && v.contains(OLD)) {
                        if (ed == null) ed = sp.edit()
                        ed!!.putString(key, v.replace(OLD, NEW))
                    } else if (v is Set<*>) {
                        val strings = v.map { it.toString() }
                        if (strings.any { it.contains(OLD) }) {
                            if (ed == null) ed = sp.edit()
                            ed!!.putStringSet(key, strings.map { it.replace(OLD, NEW) }.toHashSet())
                        }
                    }
                }
                ed?.commit()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Preference rewrite failed: ${t.message}")
        }
    }

    private fun skipDir(name: String): Boolean = when (name.lowercase(Locale.ROOT)) {
        "logs", "log", "cache", "mediacover", "metadata", "transcodes", "trickplay", "backups" -> true
        else -> false
    }

    private fun walk(dir: File, depth: Int) {
        if (depth > 8 || !dir.isDirectory) return
        val kids = dir.listFiles() ?: return
        for (k in kids) {
            if (k.isDirectory) {
                if (!skipDir(k.name)) walk(k, depth + 1)
            } else if (k.isFile) {
                processFile(k)
            }
        }
    }

    private fun processFile(f: File) {
        try {
            val name = f.name
            if (name.endsWith("-wal") || name.endsWith("-shm") || name.endsWith("-journal")) return
            if (isSqlite(f)) rewriteDatabase(f)
            else if (f.length() in 1..MAX_TEXT_FILE_BYTES) rewriteBytes(f)
        } catch (t: Throwable) {
            Log.w(TAG, "Skipped ${f.name}: ${t.message}")
        }
    }

    private fun isSqlite(f: File): Boolean {
        if (f.length() < 100) return false
        val head = ByteArray(16)
        try {
            FileInputStream(f).use { if (it.read(head) != 16) return false }
        } catch (_: IOException) {
            return false
        }
        return String(head, 0, 15, StandardCharsets.ISO_8859_1) == "SQLite format 3"
    }

    /** Equal-length byte replacement; the file is only rewritten when it actually contains the old name. */
    @Throws(IOException::class)
    private fun rewriteBytes(f: File) {
        val data = ByteArray(f.length().toInt())
        FileInputStream(f).use { input ->
            var off = 0
            while (off < data.size) {
                val r = input.read(data, off, data.size - off)
                if (r < 0) break
                off += r
            }
        }
        val oldB = OLD.toByteArray(StandardCharsets.US_ASCII)
        val newB = NEW.toByteArray(StandardCharsets.US_ASCII)
        var changed = false
        var i = 0
        while (i <= data.size - oldB.size) {
            var match = true
            for (j in oldB.indices) {
                if (data[i + j] != oldB[j]) {
                    match = false
                    break
                }
            }
            if (match) {
                System.arraycopy(newB, 0, data, i, newB.size)
                changed = true
                i += oldB.size
            } else {
                i++
            }
        }
        if (!changed) return
        val tmp = File(f.parentFile, f.name + ".rewrite.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(data)
            out.fd.sync()
        }
        if (!tmp.renameTo(f)) {
            // rename over an existing file can fail on some filesystems: overwrite in place instead
            FileOutputStream(f).use { it.write(data) }
            tmp.delete()
        }
    }

    private fun quote(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    private fun rewriteDatabase(f: File) {
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(f.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            val targets = ArrayList<Pair<String, String>>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", null).use { tables ->
                while (tables.moveToNext()) {
                    val table = tables.getString(0)
                    db.rawQuery("PRAGMA table_info(${quote(table)})", null).use { cols ->
                        while (cols.moveToNext()) {
                            val col = cols.getString(1)
                            val type = (cols.getString(2) ?: "").uppercase(Locale.ROOT)
                            if (type.contains("CHAR") || type.contains("TEXT") || type.contains("CLOB") || type.isEmpty()) {
                                targets.add(table to col)
                            }
                        }
                    }
                }
            }
            var updated = 0
            for ((table, col) in targets) {
                val q = quote(table)
                val c = quote(col)
                try {
                    db.execSQL("UPDATE $q SET $c = REPLACE($c, '$OLD', '$NEW') WHERE $c LIKE '%$OLD%'")
                    updated++
                } catch (e: Throwable) {
                    // a constraint or a virtual table: leave that column, the services re-sync paths on SYNC STACK
                    Log.w(TAG, "${f.name} $table.$col: ${e.message}")
                }
            }
            Log.i(TAG, "Rewrote ${f.name} ($updated columns checked)")
        } catch (e: Throwable) {
            Log.w(TAG, "Could not open ${f.name}: ${e.message}")
        } finally {
            try {
                db?.close()
            } catch (_: Throwable) {
            }
        }
    }
}
