package com.medram.aurelserver.gateway

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A link is as good as a password, so an app that is not the player must not get one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerLinkProviderTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()

    @Test
    fun anotherAppGetsNothing() {
        val provider = Robolectric.setupContentProvider(PlayerLinkProvider::class.java)
        for (method in listOf("people", "link")) {
            val answer = provider.call(method, "u1", null)!!
            assertEquals("caller", answer.getString(LocalLink.ERROR))
            assertNull(answer.getString(LocalLink.KEY))
            assertNull(answer.getString("people"))
        }
    }

    @Test
    fun theNameAloneDoesNotMakeAnAppThePlayer() {
        assertFalse(PlayerTrust.isPlayer(ctx, PlayerLinkActivity.PLAYER_PACKAGE))
        assertFalse(PlayerTrust.isPlayer(ctx, ctx.packageName))
        assertFalse(PlayerTrust.isPlayer(ctx, null))
    }
}
