package com.medram.aurelserver.util

import org.junit.Assert
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun deleteRemovesTree() {
        val d = tmp.newFolder("a")
        val f = File(d, "b/c.txt")
        f.parentFile!!.mkdirs()
        f.outputStream().use { it.write(1) }
        Assert.assertTrue(Files.deleteRecursively(d))
        Assert.assertFalse(d.exists())
    }

    @Test
    fun deleteDoesNotFollowSymlinks() {
        val target = tmp.newFolder("target")
        val keep = File(target, "keep.txt")
        keep.outputStream().use { it.write(1) }
        val tree = tmp.newFolder("tree")
        val link = File(tree, "link")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath())
        } catch (e: Exception) {
            Assume.assumeNoException("symlinks not supported", e)
        }
        Assert.assertTrue(Files.isSymlink(link))
        Assert.assertTrue(Files.deleteRecursively(tree))
        Assert.assertFalse(tree.exists())
        Assert.assertTrue("target content must survive", keep.exists())
    }

    @Test
    fun copyAndReadText() {
        val src = tmp.newFile("s.txt")
        Assert.assertTrue(Files.writeText(src, "hello\nworld"))
        val dst = File(tmp.root, "x/y/d.txt")
        Files.copy(src, dst)
        Assert.assertEquals("hello\nworld", Files.readText(dst))
        Assert.assertNull(Files.readText(File(tmp.root, "missing")))
    }

    @Test
    fun fmtBytes() {
        Assert.assertEquals("0 B", Fmt.bytes(0))
        Assert.assertEquals("512 B", Fmt.bytes(512))
        Assert.assertEquals("1.50 KB", Fmt.bytes(1536))
        Assert.assertEquals("150 MB", Fmt.bytes(150L * 1024 * 1024))
    }
}
