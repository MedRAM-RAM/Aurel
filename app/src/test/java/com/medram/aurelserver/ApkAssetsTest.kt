package com.medram.aurelserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApkAssetsTest {
    private val v = "4.50.0"
    private val all = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "universal").flatMap {
        listOf("AurelServer-v$v-$it.apk", "AurelServer-v$v-$it.apk.sha256")
    }

    private fun apk(vararg abis: String) = ApkAssets.pick(all, abis.toList())?.apk

    @Test fun arm64PhoneGetsArm64() = assertEquals("AurelServer-v$v-arm64-v8a.apk", apk("arm64-v8a", "armeabi-v7a", "armeabi"))

    @Test fun oldPhoneGetsV7() = assertEquals("AurelServer-v$v-armeabi-v7a.apk", apk("armeabi-v7a", "armeabi"))

    @Test fun emulatorGetsX86_64() = assertEquals("AurelServer-v$v-x86_64.apk", apk("x86_64", "arm64-v8a"))

    @Test fun aurelPlayerComesInTheVersionOfTheDevice() {
        val names = all.map { it.replace("AurelServer-v$v", "AurelPlayer-2.11.0") }
        val pick = { abis: List<String> -> ApkAssets.pick(names, abis)!! }
        assertEquals("AurelPlayer-2.11.0-arm64-v8a.apk", pick(listOf("arm64-v8a", "armeabi-v7a", "armeabi")).apk)
        assertEquals("AurelPlayer-2.11.0-armeabi-v7a.apk", pick(listOf("armeabi-v7a", "armeabi")).apk) // most TV boxes
        assertEquals("AurelPlayer-2.11.0-universal.apk", pick(listOf("x86")).apk)
        assertEquals("AurelPlayer-2.11.0-armeabi-v7a.apk.sha256", pick(listOf("armeabi-v7a", "armeabi")).sha256)
    }

    @Test fun checksumIsTheChosenFiles() =
        assertEquals("AurelServer-v$v-armeabi-v7a.apk.sha256", ApkAssets.pick(all, listOf("armeabi-v7a"))?.sha256)

    @Test fun missingOwnBuildFallsBackToUniversal() {
        val names = all.filterNot { it.contains("x86_64") }
        assertEquals("AurelServer-v$v-universal.apk", ApkAssets.pick(names, listOf("x86_64", "arm64-v8a"))?.apk)
    }

    @Test fun neverAnUnsuitableBuild() {
        val names = listOf("AurelServer-v$v-arm64-v8a.apk", "AurelServer-v$v-arm64-v8a.apk.sha256")
        assertNull(ApkAssets.pick(names, listOf("armeabi-v7a", "armeabi")))
        assertNull(ApkAssets.pick(names, listOf("x86")))
    }

    @Test fun oldUntaggedReleaseIsArm64Only() {
        val names = listOf("Jellyarr-debug.apk", "Aurel Server-debug.apk.sha256")
        assertEquals("Jellyarr-debug.apk", ApkAssets.pick(names, listOf("arm64-v8a"))?.apk)
        assertNull(ApkAssets.pick(names, listOf("x86_64")))
    }

    @Test fun oldUniversalOnlyReleaseWorksEverywhere() {
        val names = listOf("Jellyarr-v4.47.0-debug-universal.apk", "Jellyarr-v4.47.0-debug-universal.apk.sha256")
        assertEquals("Jellyarr-v4.47.0-debug-universal.apk", ApkAssets.pick(names, listOf("armeabi-v7a"))?.apk)
    }
}
