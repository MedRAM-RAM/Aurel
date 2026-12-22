package com.medram.aurelserver.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignInAskTest {
    @Test
    fun readsANumberAndAName() {
        assertEquals(SignInAsk.Ask("123456", "Living room"), SignInAsk.parse("""{"code":"123456","device":"  Living room "}"""))
        assertEquals("Aurel Player", SignInAsk.parse("""{"code":"123456"}""")?.device)
        assertEquals(40, SignInAsk.parse("""{"code":"123456","device":"${"x".repeat(500)}"}""")?.device?.length)
    }

    @Test
    fun aNameCannotPlayTricks() {
        assertEquals("evilgnp TV", SignInAsk.parse("{\"code\":\"123456\",\"device\":\"evil\\u202egnp\\n TV\"}")?.device)
    }

    @Test
    fun refusesTheRest() {
        for (bad in listOf("", "x", "{}", """{"code":"12345"}""", """{"code":"1234567"}""", """{"code":"12345a"}""", """{"code":"١٢٣٤٥٦"}""")) assertNull(bad, SignInAsk.parse(bad))
    }
}
