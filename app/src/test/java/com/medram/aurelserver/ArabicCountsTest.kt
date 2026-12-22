package com.medram.aurelserver

import org.junit.Assert.assertEquals
import org.junit.Test

class ArabicCountsTest {
    @Test fun theNounFollowsItsNumber() {
        for ((given, expected) in listOf(
            "0 فيلم" to "0 فيلم", "1 فيلم" to "فيلم واحد", "2 فيلم" to "فيلمان", "3 فيلم" to "3 أفلام", "10 فيلم" to "10 أفلام",
            "11 فيلم" to "11 فيلمًا", "99 فيلم" to "99 فيلمًا", "100 فيلم" to "100 فيلم", "103 فيلم" to "103 أفلام", "250 ملف" to "250 ملفًا",
            "1 حلقة" to "حلقة واحدة", "2 حلقة" to "حلقتان", "7 حلقة" to "7 حلقات", "12 حلقة" to "12 حلقة",
            "4 موقع بحث" to "4 مواقع بحث", "2 موقع بحث" to "موقعا بحث", "20 موقع بحث" to "20 موقع بحث",
        )) assertEquals(expected, ArabicCounts.fix(given))
    }

    @Test fun insideASentence() {
        assertEquals("سيُحذف بالفترات الحالية: 3 أفلام وحلقتين.", ArabicCounts.fix("سيُحذف بالفترات الحالية: 3 فيلم و2 حلقة."))
        assertEquals("قبل يومين", ArabicCounts.fix("قبل 2 يوم"))
        assertEquals("قبل 5 أيام", ArabicCounts.fix("قبل 5 يوم"))
        assertEquals("3 من 12 فيلمًا · فيلمان", ArabicCounts.fix("3 من 12 فيلم · 2 فيلم"))
        assertEquals("\u20665\u2069 أفلام", ArabicCounts.fix("\u20665\u2069 فيلم"))
    }

    @Test fun otherNumbersStayAsTheyAre() {
        for (s in listOf("1.5 ساعة", "20:15 يوم", "2/4 حلقة", "9 غيغابايت", "Radarr 5.1", "4 فيلمًا", "بلا أرقام")) assertEquals(s, ArabicCounts.fix(s))
    }
}
