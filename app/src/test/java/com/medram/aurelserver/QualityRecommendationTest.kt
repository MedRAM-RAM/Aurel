package com.medram.aurelserver

import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.QualityRecommendation
import org.junit.Assert.assertEquals
import org.junit.Test

class QualityRecommendationTest {
    @Test fun resolutionFollowsTheScreenShortSideAndStopsAtTheOnesWeOffer() {
        assertEquals("1080p", DownloadQuality.resolutionName(1080))
        assertEquals("2160p", DownloadQuality.resolutionName(2160))
        assertEquals("720p", DownloadQuality.resolutionName(720))
        assertEquals("720p", DownloadQuality.resolutionName(480))
        assertEquals("1080p", QualityRecommendation.suggest(2400, 1080, null).resolution)
        assertEquals("720p", QualityRecommendation.suggest(720, 1600, null).resolution)
    }

    @Test fun suggestedSizeRespondsToFreeSpaceAndHandlesUnknown() {
        val gib = 1024L * 1024 * 1024
        assertEquals(0, QualityRecommendation.suggest(1080, 2400, null).level)
        assertEquals(0, QualityRecommendation.suggest(1080, 2400, 20 * gib - 1).level)
        assertEquals(1, QualityRecommendation.suggest(1080, 2400, 20 * gib).level)
        assertEquals(2, QualityRecommendation.suggest(1080, 2400, 80 * gib).level)
    }
}
