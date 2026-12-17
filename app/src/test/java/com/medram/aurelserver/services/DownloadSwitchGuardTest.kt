package com.medram.aurelserver.services

import com.medram.aurelserver.services.DownloadSwitchGuard.Result
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadSwitchGuardTest {
    @Test fun transmissionChecksAllRowsEvenWithoutTraffic() {
        for (status in 1..4) assertEquals(Result.ACTIVE, DownloadSwitchGuard.evaluate(
            JSONArray().put(JSONObject().put("status", 0)).put(JSONObject().put("status", status)), false))
        for (status in listOf(0, 5, 6)) assertEquals(Result.READY,
            DownloadSwitchGuard.evaluate(JSONArray().put(JSONObject().put("status", status)), false))
    }

    @Test fun qbitDistinguishesPausedAndStalledDownloads() {
        fun checkState(state: String) = DownloadSwitchGuard.evaluate(
            JSONArray().put(JSONObject().put("state", state).put("dlspeed", 0)), true)
        for (s in listOf("queuedDL", "downloading", "forcedDL", "metaDL", "stalledDL", "checkingDL"))
            assertEquals(Result.ACTIVE, checkState(s))
        for (s in listOf("stoppedDL", "pausedDL", "uploading", "stalledUP"))
            assertEquals(Result.READY, checkState(s))
        assertEquals(Result.UNAVAILABLE, checkState("unknown"))
    }

    @Test fun malformedResponsesDoNotAuthorizeSwitching() {
        for (qbit in listOf(false, true)) {
            assertEquals(Result.UNAVAILABLE, DownloadSwitchGuard.evaluate(null, qbit))
            assertEquals(Result.UNAVAILABLE, DownloadSwitchGuard.evaluate(JSONArray().put(JSONObject()), qbit))
            assertEquals(Result.READY, DownloadSwitchGuard.evaluate(JSONArray(), qbit))
        }
    }
}
