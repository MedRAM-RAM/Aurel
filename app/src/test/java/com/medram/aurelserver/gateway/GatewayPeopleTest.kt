package com.medram.aurelserver.gateway

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GatewayPeopleTest {
    @Test
    fun aNameIsWhatJellyfinTakes() {
        assertEquals("سارة أحمد", GatewayPeople.name("  سارة   أحمد/ "))
        assertEquals("O'Neil 2", GatewayPeople.name("O'Neil <2>"))
        assertEquals(32, GatewayPeople.name("a".repeat(80))!!.length)
        assertNull(GatewayPeople.name(" /<>\n"))
    }

    @Test
    fun aTakenNameGetsANumber() {
        assertEquals("Sara", GatewayPeople.free("Sara", listOf("Ali")))
        assertEquals("sara 3", GatewayPeople.free("sara", listOf("Sara", "Sara 2")))
    }

    @Test
    fun aNewPersonSeesTheLibrariesAndRunsNothing() {
        val owner = JSONObject(
            """{"IsAdministrator":true,"EnableContentDeletion":true,"EnableContentDeletionFromFolders":["x"],"EnableRemoteControlOfOtherUsers":true,
               "EnableAllFolders":false,"EnabledFolders":["films"],"MaxParentalRating":13}""",
        )
        val p = GatewayPeople.policy(owner)
        for (power in listOf("IsAdministrator", "EnableContentDeletion", "EnableRemoteControlOfOtherUsers")) assertFalse(power, p.getBoolean(power))
        assertEquals(0, p.getJSONArray("EnableContentDeletionFromFolders").length())
        assertEquals("films", p.getJSONArray("EnabledFolders").getString(0))
        assertEquals(13, p.getInt("MaxParentalRating"))
        assertTrue("the owner's own policy stays as it is", owner.getBoolean("IsAdministrator"))
    }
}
