package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceNameTest {
    private val getprop = """
        [ro.build.id]: [UP1A.231005.007]
        [ro.product.marketname]: [Redmi Note 13 Pro+ 5G]
        [ro.product.model]: [23117RA68G]
        [persist.sys.timezone]: [Asia/Riyadh]
    """.trimIndent()

    @Test fun readsOnlyTheMarketingKeys() {
        val props = DeviceName.parseProps(getprop)
        assertEquals(setOf("ro.product.marketname"), props.keys)
        assertEquals("Redmi Note 13 Pro+ 5G", DeviceName.pick(props, "23117RA68G"))
    }

    @Test fun fallsBackToTheNextKey() {
        val props = mapOf("ro.product.marketname" to "", "ro.vendor.oplus.market.name" to "Reno10 5G")
        assertEquals("Reno10 5G", DeviceName.pick(props, "CPH2531"))
    }

    @Test fun ignoresAnameThatIsJustTheModelCode() {
        assertEquals("", DeviceName.pick(mapOf("ro.product.marketname" to "2201122C"), "2201122C"))
        assertEquals("", DeviceName.pick(emptyMap(), "SM-G9860"))
    }
}
