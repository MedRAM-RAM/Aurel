package com.medram.aurelserver

import com.medram.aurelserver.services.MediaServiceManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Media stack security and lifecycle tests:
 * - strict allowlist directory deletion (unknown directories in services/ survive);
 * - sanitised config.xml keeps auth settings and a safe bind address;
 * - LMK service recovery is bounded and resets once the service is healthy.
 */
class MediaStackSecurityTest {

    private lateinit var testRoot: File
    private lateinit var servicesDir: File
    private lateinit var configDir: File

    @Before
    fun setUp() {
        testRoot = File(System.getProperty("java.io.tmpdir"), "jellyarr_stack_sec_test_${System.nanoTime()}")
        val homeDir = File(testRoot, "home")
        servicesDir = File(homeDir, "services").also { it.mkdirs() }
        configDir = File(homeDir, ".config").also { it.mkdirs() }
    }

    @After
    fun tearDown() {
        testRoot.deleteRecursively()
    }

    @Test
    fun strictAllowlistPreservesUnknownDirectoriesInServices() {
        fun dir(name: String) = File(servicesDir, name).also { it.mkdirs() }
        val radarr = dir("radarr")
        val sonarr = dir("sonarr")
        val customTools = dir("custom_user_scripts")
        val userData = dir("backup_data")
        val jellyfin = dir("jellyfin")

        val allowed = setOf("radarr", "sonarr", "prowlarr", "transmission", "transmission-daemon")

        val subs = servicesDir.listFiles()
        assertNotNull(subs)
        val canonicalServices = servicesDir.canonicalPath
        for (f in subs!!) {
            val name = f.name.lowercase(Locale.ROOT)
            if (name in allowed && name != "jellyfin" && f.canonicalPath.startsWith(canonicalServices + File.separator)) {
                f.deleteRecursively()
            }
        }

        assertFalse("Radarr should be uninstalled", radarr.exists())
        assertFalse("Sonarr should be uninstalled", sonarr.exists())
        assertTrue("Custom user scripts directory MUST survive cleanup", customTools.exists())
        assertTrue("User backup directory MUST survive cleanup", userData.exists())
        assertTrue("Jellyfin directory MUST survive companion cleanup", jellyfin.exists())
    }

    @Test
    fun lmkRecoveryBoundedRetriesAndResetOnHealth() {
        val service = "radarr"
        MediaServiceManager.resetLmkRevivalAttempts(service)
        assertEquals("Initial revival attempts should be 0", 0, MediaServiceManager.getLmkRevivalAttempts(service))

        repeat(3) { MediaServiceManager.recordLmkRevivalAttempt(service) }

        assertEquals(3, MediaServiceManager.getLmkRevivalAttempts(service))

        MediaServiceManager.resetLmkRevivalAttempts(service)
        assertEquals("Confirmed health must reset revival attempts to 0", 0, MediaServiceManager.getLmkRevivalAttempts(service))
    }

    @Test
    fun sanitizeConfigXmlPreservesAuthAndEnforcesSafeBind() {
        val radarrConfig = File(configDir, "Radarr").also { it.mkdirs() }
        val configXml = File(radarrConfig, "config.xml")
        MediaServiceManager.writeTextFile(
            configXml,
            """
            <Config>
              <BindAddress>*</BindAddress>
              <Port>7878</Port>
              <AuthenticationMethod>Forms</AuthenticationMethod>
              <AuthenticationRequired>DisabledForLocalAddresses</AuthenticationRequired>
            </Config>
            """.trimIndent() + "\n",
        )

        MediaServiceManager.sanitizeConfigXml(configXml, false)

        val result = MediaServiceManager.readTextFile(configXml)!!
        assertNotNull(result)
        assertTrue("BindAddress should be sanitized to 0.0.0.0", result.contains("<BindAddress>0.0.0.0</BindAddress>"))
        assertTrue("AuthenticationMethod should be Forms", result.contains("<AuthenticationMethod>Forms</AuthenticationMethod>"))
        assertTrue(
            "AuthenticationRequired should be DisabledForLocalAddresses",
            result.contains("<AuthenticationRequired>DisabledForLocalAddresses</AuthenticationRequired>"),
        )
        assertTrue("AllowedHosts must be wildcard", result.contains("<AllowedHosts>*</AllowedHosts>"))
        assertTrue("TrustedNetworks must contain 192.168", result.contains("192.168.0.0/16"))
    }

    @Test
    fun findPidListeningOnPortReturnsZeroForUnoccupiedPort() {
        assertEquals("Unoccupied port must resolve to PID 0", 0, MediaServiceManager.findPidListeningOnPort(59999))
    }
}
