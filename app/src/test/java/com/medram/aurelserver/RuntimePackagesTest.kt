package com.medram.aurelserver

import com.medram.aurelserver.install.DebVersion
import com.medram.aurelserver.install.PackageIndex
import com.medram.aurelserver.install.Planner
import com.medram.aurelserver.install.RuntimePackages
import com.medram.aurelserver.install.StagedInstall
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RuntimePackagesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun debianVersionOrder() {
        assertTrue(DebVersion.compare("12.4-1", "10.11.11-2") > 0)
        assertTrue(DebVersion.compare("10.0.16", "10.0.12") > 0)
        assertTrue(DebVersion.compare("10.0.9", "10.0.12") < 0)
        assertTrue(DebVersion.compare("1.0~rc1", "1.0") < 0)
        assertTrue(DebVersion.compare("1:1.0", "2.0") > 0)
        assertEquals(0, DebVersion.compare("3.116.1-1", "3.116.1-1"))
        assertTrue(DebVersion.compare("3.119.4", "3.119") > 0)
    }

    private val indexText = """
Package: jellyfin-server
Version: 12.4-1
Depends: aspnetcore-runtime-10.0, dotnet-host, dotnet-runtime-10.0, libskiasharp (>= 3.119), libskiasharp (<< 4), libesqlite3, jellyfin-ffmpeg
Filename: pool/main/j/jellyfin-server/jellyfin-server_12.4-1_aarch64.deb
SHA256: aa
Size: 100

Package: jellyfin-ffmpeg
Version: 12.4-1
Depends: libx264 | libx265
Filename: pool/f.deb
SHA256: bb
Size: 10

Package: aspnetcore-runtime-10.0
Version: 10.0.16
Depends: dotnet-runtime-10.0
Filename: pool/a.deb
Size: 10

Package: dotnet-runtime-10.0
Version: 10.0.16
Depends: dotnet-hostfxr-10.0, libicu
Filename: pool/d.deb
Size: 10

Package: dotnet-hostfxr-10.0
Version: 10.0.16
Filename: pool/h.deb
Size: 1

Package: dotnet-host
Version: 11.0
Filename: pool/dh.deb
Size: 1

Package: libskiasharp
Version: 3.119.4
Filename: pool/s.deb
Size: 1

Package: libesqlite3
Version: 3.50
Filename: pool/e.deb
Size: 1

Package: libicu
Version: 78
Filename: pool/i.deb
Size: 1
"""

    @Test fun plansOnlyWhatChanges() {
        val index = PackageIndex.parse(indexText.byteInputStream())
        val installed = mapOf(
            "jellyfin-server" to "10.11.11-2", "jellyfin-ffmpeg" to "10.11.11-2", "dotnet-host" to "10.0",
            "libskiasharp" to "3.116.1.20241024-1", "libesqlite3" to "3.40", "libicu" to "70", "libx264" to "1",
        )
        val plan = Planner(index, installed, RuntimePackages.CORE).plan(listOf("jellyfin-server"))
        assertEquals(
            setOf("jellyfin-server", "jellyfin-ffmpeg", "aspnetcore-runtime-10.0", "dotnet-runtime-10.0", "dotnet-hostfxr-10.0", "libskiasharp"),
            plan.install.map { it.name }.toSet(),
        )
    }

    @Test fun parsesStatusAndSkipsRemoved() {
        val s = "Package: a\nStatus: install ok installed\nVersion: 1\n\nPackage: b\nStatus: deinstall ok config-files\nVersion: 2\n\n"
        assertEquals(mapOf("a" to "1"), PackageIndex.parseStatus(s.byteInputStream()))
    }

    private fun put(f: File, text: String) { f.parentFile!!.mkdirs(); f.writeText(text) }

    @Test fun commitReplacesAndRollbackRestores() {
        val prefix = tmp.newFolder("usr")
        put(File(prefix, "lib/jellyfin/old.dll"), "old")
        put(File(prefix, "lib/shared.so"), "oldso")
        val stage = tmp.newFolder("stage")
        put(File(stage, "lib/jellyfin/new.dll"), "new")
        put(File(stage, "lib/shared.so"), "newso")
        put(File(stage, "lib/extra/x"), "x")
        val backup = File(tmp.root, "backup")
        val j = StagedInstall.commit(stage, prefix, backup, listOf("lib/jellyfin"))
        assertFalse(File(prefix, "lib/jellyfin/old.dll").exists())
        assertEquals("new", File(prefix, "lib/jellyfin/new.dll").readText())
        assertEquals("newso", File(prefix, "lib/shared.so").readText())
        StagedInstall.rollback(j)
        assertEquals("old", File(prefix, "lib/jellyfin/old.dll").readText())
        assertFalse(File(prefix, "lib/jellyfin/new.dll").exists())
        assertEquals("oldso", File(prefix, "lib/shared.so").readText())
        assertFalse(File(prefix, "lib/extra").exists())
    }
}
