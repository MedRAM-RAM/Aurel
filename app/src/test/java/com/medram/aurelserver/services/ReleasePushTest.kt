package com.medram.aurelserver.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleasePushTest {
    @Test fun magnetOnlyResultUsesTheMagnetAsLink() {
        val b = JSONObject(ReleasePush.body(JSONObject().put("title", "Show - 05 [1080p]").put("magnetUrl", "magnet:?xt=urn:btih:abc")
            .put("protocol", "torrent").put("size", 123L).put("indexer", "Nyaa.si")))
        assertEquals("magnet:?xt=urn:btih:abc", b.getString("downloadUrl"))
        assertEquals("torrent", b.getString("protocol"))
        assertEquals(123L, b.getLong("size"))
    }

    @Test fun downloadUrlWinsOverMagnet() {
        val b = JSONObject(ReleasePush.body(JSONObject().put("downloadUrl", "http://127.0.0.1:9696/1/download?x").put("magnetUrl", "magnet:?a")))
        assertEquals("http://127.0.0.1:9696/1/download?x", b.getString("downloadUrl"))
    }

    @Test fun acceptedPushHasNoRefusal() {
        assertNull(ReleasePush.refusal("[{\"title\":\"x\",\"approved\":true,\"rejections\":[]}]"))
        assertNull(ReleasePush.refusal(""))
    }

    @Test fun rejectionsAreReported() {
        assertEquals("Unknown Series\nNot wanted",
            ReleasePush.refusal("[{\"approved\":false,\"rejections\":[\"Unknown Series\",{\"reason\":\"Not wanted\"}]}]"))
        assertEquals("Not accepted", ReleasePush.refusal("{\"approved\":false}"))
    }
}
