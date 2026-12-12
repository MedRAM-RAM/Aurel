package com.medram.aurelserver.install

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxPackagesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun realDebIsAccepted() {
        val f = tmp.newFile("a.deb").apply { writeBytes("!<arch>\ndebian-binary   ".toByteArray()) }
        assertTrue(TermuxPackages.isArArchive(f))
    }

    @Test fun htmlPageFromAMirrorIsRejected() {
        val f = tmp.newFile("b.deb").apply { writeText("<!doctype html><html>404</html>") }
        assertFalse(TermuxPackages.isArArchive(f))
        assertFalse(TermuxPackages.isArArchive(tmp.newFile("empty.deb")))
    }
}
