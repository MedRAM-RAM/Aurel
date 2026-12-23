package com.medram.aurelserver.services

import android.util.Log
import com.medram.aurelserver.model.ServiceManifest
import com.medram.aurelserver.util.Files
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.util.Locale

/** Files of the companion services on disk: safe deletion, uninstall and finding the executable. */
internal object ServiceFiles {
    private const val TAG = "ServiceFiles"

    /**
     * Deletes a file or folder tree, but only inside the app's own folders (Termux home / files). A symbolic link is
     * removed as a link and never followed. Returns true when the path is gone.
     */
    fun deleteRecursive(f: File?): Boolean {
        if (f == null || (!f.exists() && !Files.isSymlink(f))) return true
        // A link is removed as a link: never follow it into the folder it points to.
        if (Files.isSymlink(f)) return f.delete()
        try {
            val canonical = f.canonicalPath
            val home = TermuxConstants.TERMUX_HOME_DIR.canonicalFile
            val filesDir = TermuxConstants.TERMUX_FILES_DIR.canonicalFile
            if (canonical == home.path || canonical == filesDir.path) {
                Log.e(TAG, "Refusing recursive deletion of app root directory: $canonical")
                return false
            }
            val allowed = canonical.startsWith(home.path + File.separator) ||
                canonical.startsWith(filesDir.path + File.separator)
            if (!allowed) {
                Log.e(TAG, "Refusing recursive deletion outside permitted app directories: $canonical")
                return false
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Cannot canonicalize path for deletion check: " + f.absolutePath)
            return false
        }

        if (f.isDirectory) f.listFiles()?.forEach { deleteRecursive(it) }
        f.setWritable(true, false)
        return f.delete()
    }

    /** Removes the files of an installed service. The config folder only when [purgeConfig] is set. */
    fun uninstall(m: ServiceManifest, purgeConfig: Boolean) {
        val home = TermuxConstants.TERMUX_HOME_DIR
        val prefix = TermuxConstants.TERMUX_PREFIX_DIR
        val config = m.configDir.let { File(it) }
        val install = m.installDir.let { File(it) }

        // The executable itself (it may sit outside the install folder, e.g. in prefix/bin)
        val exe = File(m.executableOrDllPath)
        if (exe.exists()) exe.delete()
        // qBittorrent's runtime, certificates and Python; its plugins and torrents are in the data folder.
        if (exe.name == "qbittorrent-nox") deleteRecursive(File(prefix, "lib/qbittorrent"))

        // installDir, never prefix / prefix/bin / prefix/lib / home
        if (install != prefix && install != File(prefix, "bin") && install != File(prefix, "lib") && install != home) {
            deleteRecursive(install)
        }
        if (purgeConfig && config != home) deleteRecursive(config)

        val data = File(m.dataDir)
        // qBittorrent keeps BT_backup (torrent metadata and resume state) in its data directory.
        if ((purgeConfig || exe.name != "qbittorrent-nox") && data != home && data != config && data != install) deleteRecursive(data)

        val log = File(m.logDir)
        if (log != home && log != config) deleteRecursive(log)
    }

    /** The service's .dll / executable somewhere below [dir]. */
    fun findExecutableOrDll(dir: File?, id: String): File? {
        if (dir == null || !dir.exists() || !dir.isDirectory) return null
        val cap = id.substring(0, 1).uppercase(Locale.ROOT) + id.substring(1)
        val files = dir.listFiles() ?: return null
        for (f in files) {
            if (f.isFile) {
                val name = f.name
                if (name.equals("$cap.dll", true) || name.equals("$id.dll", true) || name.equals(id, true)) return f
            } else if (f.isDirectory && !f.name.startsWith(".")) {
                findExecutableOrDll(f, id)?.let { return it }
            }
        }
        return null
    }
}
