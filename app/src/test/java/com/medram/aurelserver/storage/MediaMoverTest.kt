package com.medram.aurelserver.storage

import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class MediaMoverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun write(f: File, size: Int): File {
        f.parentFile!!.mkdirs()
        f.writeBytes(ByteArray(size))
        return f
    }

    @Test
    fun movesTreeIntoEmptyDestination() {
        val src = tmp.newFolder("src")
        val dst = File(tmp.root, "dst")
        write(File(src, "Movie A (2001)/Movie A (2001).mkv"), 100)
        write(File(src, "Movie B (2002)/Movie B (2002).mp4"), 50)

        val r = MediaMover.move(src, dst, null, null)

        Assert.assertTrue(r.errors.toString(), r.ok())
        Assert.assertEquals(2, r.filesMoved)
        Assert.assertEquals(150, r.bytesMoved)
        Assert.assertTrue(File(dst, "Movie A (2001)/Movie A (2001).mkv").isFile)
        Assert.assertTrue(File(dst, "Movie B (2002)/Movie B (2002).mp4").isFile)
        Assert.assertTrue(src.isDirectory)
        val left = src.list()
        Assert.assertEquals(0, left?.size ?: -1)
    }

    @Test
    fun mergesFoldersSkipsIdenticalAndRenamesConflicts() {
        val src = tmp.newFolder("src")
        val dst = tmp.newFolder("dst")
        write(File(src, "Show/S01/e1.mkv"), 10)
        write(File(src, "Show/S01/e2.mkv"), 20)
        write(File(dst, "Show/S01/e1.mkv"), 10)   // same size: already moved
        write(File(dst, "Show/S01/e2.mkv"), 99)   // different file with the same name

        val r = MediaMover.move(src, dst, null, null)

        Assert.assertTrue(r.errors.toString(), r.ok())
        Assert.assertEquals(1, r.filesSkippedIdentical)
        Assert.assertEquals(1, r.filesRenamed)
        Assert.assertEquals(99, File(dst, "Show/S01/e2.mkv").length())
        Assert.assertEquals(20, File(dst, "Show/S01/e2 (2).mkv").length())
        Assert.assertFalse(File(src, "Show").exists())
    }

    @Test
    fun refusesOverlappingFolders() {
        val src = tmp.newFolder("lib")
        val inside = File(src, "sub")
        var r = MediaMover.move(src, inside, null, null)
        Assert.assertFalse(r.ok())
        r = MediaMover.move(inside.parentFile!!, src, null, null)
        Assert.assertFalse(r.ok())
    }

    @Test
    fun cancelStopsBeforeTheNextFile() {
        val src = tmp.newFolder("src")
        val dst = tmp.newFolder("dst")
        write(File(src, "a.mkv"), 1)
        write(File(src, "b.mkv"), 1)
        val cancel = AtomicBoolean(true)

        val r = MediaMover.move(src, dst, null, cancel)

        Assert.assertTrue(r.cancelled)
        Assert.assertEquals(0, r.filesMoved)
        Assert.assertTrue(File(src, "a.mkv").exists())
    }

    @Test
    fun measureCountsFilesAndBytes() {
        val d = tmp.newFolder("m")
        write(File(d, "x/1.mkv"), 7)
        write(File(d, "y/z/2.mkv"), 5)
        val s = MediaMover.measure(d, 1000)
        Assert.assertEquals(2, s.files)
        Assert.assertEquals(12, s.bytes)
        Assert.assertFalse(s.truncated)
    }

    @Test
    fun uniqueNameKeepsExtension() {
        val d = tmp.newFolder("u")
        write(File(d, "a.mkv"), 1)
        write(File(d, "a (2).mkv"), 1)
        Assert.assertEquals("a (3).mkv", MediaMover.uniqueName(d, "a.mkv").name)
    }
}
