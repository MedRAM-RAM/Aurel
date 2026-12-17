package com.medram.aurelserver

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import android.os.Build

/**
 * Runs on a real ARM64 phone or an arm64 emulator (the runtime is ARM64-only, so x86_64 CI emulators cannot run it).
 * Covers what the JVM unit tests cannot: the installed package and the first-run unpack of the runtime.
 * Run it with `./gradlew :app:connectedDebugAndroidTest` (see docs/DEVICE_TESTS.md).
 */
@RunWith(AndroidJUnit4::class)
class RuntimeSmokeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun installedPackageIsAurelServer() {
        assertEquals("com.medram.aurelserver", context.packageName)
    }

    @Test
    fun runtimeUnpacksOnFirstRun() {
        assumeTrue("The runtime is ARM64 only", Build.SUPPORTED_ABIS.contains("arm64-v8a"))
        val ok = JellyfinBootstrapper.initializeIfNeeded(context)
        assertTrue("Runtime unpack failed: ${JellyfinBootstrapper.getLastError()}", ok)
        assertTrue(JellyfinBootstrapper.isInitialized(context))
    }
}
