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

class OpenSslLibsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun binary(vararg names: String) = tmp.newFile("daemon").apply {
        writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0) +
            names.joinToString("\u0000", postfix = "\u0000").toByteArray(Charsets.ISO_8859_1))
    }

    @Test fun transmissionBuiltOnOpenSsl4NeedsItsLibraries() {
        val lib = tmp.newFolder("lib")
        java.io.File(lib, "libssl.so.3").createNewFile()
        java.io.File(lib, "libcrypto.so.3").createNewFile()
        val daemon = binary("libevent-2.1.so", "libcurl.so", "libssl.so.4", "libcrypto.so.4", "OPENSSL_4.0.0")
        org.junit.Assert.assertEquals(listOf("libcrypto.so.4", "libssl.so.4"), TermuxPackages.missingOpenSslLibs(daemon, lib))
    }

    @Test fun nothingMissingWhenTheLibrariesAreThere() {
        val lib = tmp.newFolder("lib")
        java.io.File(lib, "libssl.so.3").createNewFile()
        java.io.File(lib, "libcrypto.so.3").createNewFile()
        assertTrue(TermuxPackages.missingOpenSslLibs(binary("libssl.so.3", "libcrypto.so.3"), lib).isEmpty())
        assertTrue(TermuxPackages.missingOpenSslLibs(java.io.File(lib, "absent"), lib).isEmpty())
    }
}
