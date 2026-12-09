package com.termux.app

import com.termux.shared.termux.data.TermuxUrlUtils
import org.junit.Assert
import org.junit.Test

class TermuxUrlUtilsTest {
    private fun assertUrlsAre(text: String, vararg urls: String) {
        Assert.assertEquals(LinkedHashSet(urls.toList()), TermuxUrlUtils.extractUrls(text))
    }

    @Test
    fun testExtractUrls() {
        assertUrlsAre("hello http://example.com world", "http://example.com")

        assertUrlsAre("http://example.com\nhttp://another.com", "http://example.com", "http://another.com")

        assertUrlsAre("hello http://example.com world and http://more.example.com with secure https://more.example.com",
            "http://example.com", "http://more.example.com", "https://more.example.com")

        assertUrlsAre("hello https://example.com/#bar https://example.com/foo#bar",
            "https://example.com/#bar", "https://example.com/foo#bar")
    }
}
