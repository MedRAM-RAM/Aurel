package com.medram.aurelserver.gateway

import org.junit.Assert.*
import org.junit.Test

class PairingCodeTest {
    @Test fun qrIsBoundToServer() {
        val code = PairingCode.parse("aurel://pair/012345?server=ABC-123")!!
        assertEquals("012345", code.digits)
        assertTrue(code.matches("abc-123"))
        assertFalse(code.matches("other"))
        assertFalse(code.matches(""))
        assertEquals("012345", PairingCode.parse("aurel://pair/012345")?.digits)
    }
    @Test fun ignoresOtherUrlsAndInvalidCodes() {
        for (bad in listOf(null, "012345", "aurel://pair/12345", "aurel://pair/123456?server=x&key=y", "https://pair/123456")) {
            assertNull(PairingCode.parse(bad))
        }
        assertEquals("012345", PairingCode.manual("٠١٢٣٤٥")?.digits)
        assertNull(PairingCode.manual("123-45"))
    }
}
