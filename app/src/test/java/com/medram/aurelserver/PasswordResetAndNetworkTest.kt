package com.medram.aurelserver

import com.medram.aurelserver.security.JellyarrKeystoreCrypto
import org.junit.Assert
import org.junit.Test

class PasswordResetAndNetworkTest {

    @Test
    fun testCgnatIpDetection() {
        Assert.assertTrue(NetworkUtils.isCgnatIp("100.64.0.1"))
        Assert.assertTrue(NetworkUtils.isCgnatIp("100.127.255.254"))
        Assert.assertTrue(NetworkUtils.isCgnatIp("100.85.12.34"))
        Assert.assertFalse(NetworkUtils.isCgnatIp("100.63.255.255"))
        Assert.assertFalse(NetworkUtils.isCgnatIp("100.128.0.1"))
        Assert.assertFalse(NetworkUtils.isCgnatIp("192.168.1.1"))
        Assert.assertFalse(NetworkUtils.isCgnatIp("10.0.0.1"))
        Assert.assertFalse(NetworkUtils.isCgnatIp(null))
        Assert.assertFalse(NetworkUtils.isCgnatIp(""))
    }

    @Test
    fun testLanEndpointUrlGeneration() {
        val ep = NetworkUtils.LanEndpoint("wlan0", "192.168.1.100", "Wi-Fi")
        Assert.assertEquals("http://192.168.1.100:8096", ep.getUrl(8096, "/"))
        Assert.assertEquals("http://192.168.1.100:5055/login", ep.getUrl(5055, "/login"))
        Assert.assertEquals("[Wi-Fi] 192.168.1.100", ep.displayLabel)
    }

    @Test
    fun testPasswordResetExpirationConstants() {
        Assert.assertEquals(5 * 60 * 1000L, PasswordResetManager.EXPIRATION_DURATION_MS)
        Assert.assertEquals("fishbowl_password_reset_channel", PasswordResetManager.CHANNEL_ID)
        Assert.assertEquals(2048, PasswordResetManager.NOTIFICATION_ID)
    }

    @Test
    fun testKeystoreCryptoRoundtripAndTamperResistance() {
        val originalPassword = "FishBowl_Super_Secret_Password_2026!"
        val encrypted = JellyarrKeystoreCrypto.encrypt(null, originalPassword)
        Assert.assertNotNull("Encrypted string should not be null", encrypted)
        Assert.assertNotEquals("Encrypted ciphertext must not match plaintext", originalPassword, encrypted)

        val decrypted = JellyarrKeystoreCrypto.decrypt(null, encrypted)
        Assert.assertEquals("Decrypted password must match original plaintext", originalPassword, decrypted)

        // Tamper resistance: corrupted ciphertext should fail decryption gracefully without crash
        val tampered = encrypted!!.substring(0, encrypted.length - 4) + "AAAA"
        val tamperedDecrypted = JellyarrKeystoreCrypto.decrypt(null, tampered)
        Assert.assertNull("Tampered ciphertext should fail decryption and return null", tamperedDecrypted)
    }
}
