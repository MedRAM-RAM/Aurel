package com.medram.aurelserver.services

import org.junit.Assert.*
import org.junit.Test

class QualitySelectionTest {
    @Test fun rejectsInvalidLimitsBeforeApplying() {
        for (values in listOf(doubleArrayOf(5.0, 4.0, 6.0), doubleArrayOf(0.0, 0.0, 0.0),
            doubleArrayOf(-1.0, 1.0, 2.0), doubleArrayOf(1.0, Double.NaN, 3.0),
            doubleArrayOf(1.0, 2.0, Double.POSITIVE_INFINITY))) {
            assertFalse(StackPresets.validSizes(values))
        }
        assertTrue(StackPresets.validSizes(doubleArrayOf(0.0, 400.0, 1024.0)))
    }

    @Test fun preservesSelectionAndCopiesEditableSizes() {
        val original = StackPresets.Selection().apply {
            profileIds.add("high"); filterKeys.add("x265"); indexerIds.add("example")
            radarr = false; sonarr = true; upgrades = false
            customSizes["sonarr/1080p"] = doubleArrayOf(150.0, 400.0, 1024.0)
        }
        val copy = StackPresets.Selection().apply { restore(original.encode()) }
        assertEquals(original.profileIds, copy.profileIds)
        assertEquals(original.filterKeys, copy.filterKeys)
        assertEquals(original.indexerIds, copy.indexerIds)
        assertFalse(copy.radarr); assertTrue(copy.sonarr); assertFalse(copy.upgrades)
        assertArrayEquals(original.customSizes["sonarr/1080p"], copy.customSizes["sonarr/1080p"], 0.0)
        copy.customSizes.getValue("sonarr/1080p")[0] = 200.0
        assertEquals(150.0, original.customSizes.getValue("sonarr/1080p")[0], 0.0)
    }
}
