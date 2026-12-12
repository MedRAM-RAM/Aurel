package com.medram.aurelserver

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupPartTest {
    @Test fun entriesMapToParts() {
        assertEquals(BackupPart.SETTINGS, BackupPart.of("shared_prefs/a.xml"))
        assertEquals(BackupPart.SERVICES, BackupPart.of("config/sonarr/config.xml"))
        assertEquals(BackupPart.JELLYFIN_ACCOUNTS, BackupPart.of("jellyfin_data/jellyfin.db"))
        assertEquals(BackupPart.JELLYFIN_ARTWORK, BackupPart.of("jellyfin_share/metadata/x.jpg"))
        assertEquals(BackupPart.JELLYFIN_LIBRARIES, BackupPart.of("jellyfin_share/root/default/a"))
        assertNull(BackupPart.of("manifest.json"))
        assertNull(BackupPart.of("shared_prefs_other/a"))
    }

    @Test fun inspectCountsFilesPerPart() {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for (n in listOf("manifest.json", "shared_prefs/a.xml", "shared_prefs/b.xml", "jellyfin_data/jellyfin.db")) {
                z.putNextEntry(ZipEntry(n)); z.write(1); z.closeEntry()
            }
        }
        val m = BackupPart.inspect(ByteArrayInputStream(bos.toByteArray()))
        assertEquals(2, m[BackupPart.SETTINGS])
        assertEquals(1, m[BackupPart.JELLYFIN_ACCOUNTS])
        assertNull(m[BackupPart.SERVICES])
    }
}
