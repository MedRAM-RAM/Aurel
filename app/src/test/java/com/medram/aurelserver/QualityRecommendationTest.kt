package com.medram.aurelserver

import com.medram.aurelserver.services.QualityRecommendation
import com.medram.aurelserver.services.QualityRecommendation.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class QualityRecommendationTest {
    @Test fun firstUseUsesScreenShortSideAndSmallestSize() {
        assertEquals(QualityRecommendation.Choice(1080, Size.SMALL), QualityRecommendation.firstUse(2400, 1080))
        assertEquals(QualityRecommendation.Choice(720, Size.SMALL), QualityRecommendation.firstUse(720, 1600))
        assertEquals(QualityRecommendation.Choice(480, Size.SMALL), QualityRecommendation.firstUse(480, 800))
    }

    @Test fun suggestedSizeRespondsToFreeSpaceAndHandlesUnknown() {
        val gib = 1024L * 1024 * 1024
        assertEquals(Size.SMALL, QualityRecommendation.suggest(1080, 2400, null).size)
        assertEquals(Size.SMALL, QualityRecommendation.suggest(1080, 2400, 20 * gib - 1).size)
        assertEquals(Size.MEDIUM, QualityRecommendation.suggest(1080, 2400, 20 * gib).size)
        assertEquals(Size.LARGE, QualityRecommendation.suggest(1080, 2400, 80 * gib).size)
    }
}
