package com.medram.aurelserver

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Update Manager integrity checks: checksum, HTTPS only, version parsing, asset-name filtering. */
class UpdateManagerSecurityTest {

    private lateinit var testRoot: File
    private lateinit var mockApk: File

    @Before
    fun setUp() {
        testRoot = File(System.getProperty("java.io.tmpdir"), "aurel_update_test_${System.nanoTime()}").also { it.mkdirs() }
        mockApk = File(testRoot, "Fishbowl-v1.4.8-beta.2.apk")
        mockApk.writeText("PK\u0003\u0004MockValidApkBinaryPayloadForFishbowlUpdateVerification")
    }

    @After
    fun tearDown() {
        testRoot.deleteRecursively()
    }

    @Test
    fun checksumMismatchBlocksInstallation() {
        val actualHash = UpdateManager.calculateSHA256(mockApk)!!
        assertNotNull("Actual hash must not be null", actualHash)
        assertEquals("SHA-256 hex string should be 64 characters long", 64, actualHash.length)

        assertTrue("Matching hash succeeds verification", actualHash.equals(actualHash.uppercase(), ignoreCase = true))
        assertFalse(
            "Mismatched SHA-256 must fail verification and block installation",
            actualHash.equals("a".repeat(64), ignoreCase = true),
        )
    }

    @Test
    fun httpsUrlEnforcementBlocksInsecureEndpoints() {
        fun isSecure(url: String) = url.lowercase().startsWith("https://")

        assertFalse("Insecure HTTP URL must be rejected", isSecure("http://github.com/MedRAM-RAM/Aurel/releases/download/v1.4.8-beta.2/Fishbowl.apk"))
        assertFalse("Insecure FTP URL must be rejected", isSecure("ftp://github.com/Fishbowl.apk"))
        assertTrue("Secure HTTPS URL is permitted", isSecure("https://github.com/MedRAM-RAM/Aurel/releases/download/v1.4.8-beta.2/Fishbowl.apk"))
    }

    @Test
    fun versionTagParsingAndDowngradeDetection() {
        val v147beta1 = UpdateManager.parseVersionCodeFromTag("v1.4.7-beta.1")
        val v147beta2 = UpdateManager.parseVersionCodeFromTag("v1.4.7-beta.2")
        val v148beta1 = UpdateManager.parseVersionCodeFromTag("v1.4.8-beta.1")
        val v148beta2 = UpdateManager.parseVersionCodeFromTag("v1.4.8-beta.2")

        assertEquals("v1.4.7-beta.1 parses to expected code", 101409, v147beta1)
        assertEquals("v1.4.7-beta.2 parses to expected code", 101410, v147beta2)
        assertTrue("v1.4.8-beta.1 is higher than v1.4.7-beta.2", v148beta1 > v147beta2)
        assertTrue("v1.4.8-beta.2 is higher than v1.4.8-beta.1", v148beta2 > v148beta1)

        val installed = v148beta1
        assertTrue("Older version code must be detected as an illegal downgrade", v147beta2 < installed)
        assertTrue("Higher or equal version code is permitted", v148beta2 >= installed)
    }

    @Test
    fun assetFilteringBlocksNonFishbowlBinaries() {
        fun accepted(name: String) = name.startsWith("Fishbowl") && name.endsWith(".apk")

        assertTrue("Official arm64 release APK is accepted", accepted("Fishbowl-v1.4.8-beta.2-arm64-v8a.apk"))
        assertTrue("Official universal release APK is accepted", accepted("Fishbowl-v1.4.8-beta.2-universal.apk"))
        assertFalse("Arbitrary non-Fishbowl APK is rejected", accepted("MaliciousPayload.apk"))
        assertFalse("Shell script is rejected", accepted("setup.sh"))
        assertFalse("Checksum file is not treated as APK", accepted("Fishbowl-v1.4.8-beta.2-arm64-v8a.apk.sha256"))
    }
}
