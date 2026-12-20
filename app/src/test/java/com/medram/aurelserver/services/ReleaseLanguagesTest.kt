package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseLanguagesTest {
    @Test fun dualAudioWithEnglishSubs() {
        val r = ReleaseLanguages.fromTitle("Show S01E05 1080p WEB Dual Audio Japanese English Eng Subs")
        assertTrue(r.multiAudio)
        assertEquals(setOf("ja", "en"), r.audio)
        assertEquals(setOf("en"), r.subs)
    }

    @Test fun subsListAfterTheWordSubs() {
        val r = ReleaseLanguages.fromTitle("Movie 2024 720p Subs Arabic French")
        assertEquals(setOf("ar", "fr"), r.subs)
        assertTrue(r.audio.isEmpty())
    }

    @Test fun animeTags() {
        val r = ReleaseLanguages.fromTitle("[SubsPlease] Show - 05 (1080p) [Multi-Sub]")
        assertTrue(r.multiSubs)
        assertTrue(ReleaseLanguages.fromTitle("Movie 2023 1080p WEBRip ESub").subs.contains("en"))
        assertEquals(setOf("fr"), ReleaseLanguages.fromTitle("Film 2022 VOSTFR 1080p").subs)
        assertTrue(ReleaseLanguages.fromTitle("Movie 2023 HDTS HC").hardSubs)
    }

    @Test fun dubbedLanguageIsAudio() {
        val r = ReleaseLanguages.fromTitle("Show S02 Arabic Dubbed 720p")
        assertEquals(setOf("ar"), r.audio)
        assertTrue(r.subs.isEmpty())
    }

    @Test fun plainTitleHasNothing() = assertTrue(ReleaseLanguages.fromTitle("Show.S01E01.1080p.WEB.h264-GRP").isEmpty)

    @Test fun subtitleAndAudioFiles() {
        val r = ReleaseLanguages.fromFiles(listOf("Show/Show.S01E01.mkv", "Show/Subs/2_English.srt", "Show/Subs/Show.ara.srt",
            "Show/Show.S01E01.ar.ass", "Show/Audio/Show.S01E01.Japanese.mka"))
        assertEquals(setOf("en", "ar"), r.subs)
        assertEquals(setOf("ja"), r.audio)
    }

    @Test fun unnamedSubtitleFilesStillCount() = assertTrue(ReleaseLanguages.fromFiles(listOf("a/b.srt")).multiSubs)

    @Test fun pageLinesAndFileList() {
        val page = "Home\nLanguage: English\nSubtitles: Arabic, Spanish\nFiles\nShow.S01E01.mkv 1.2 GB\nShow.S01E01.French.srt 40 KB\nComments"
        val r = ReleaseLanguages.fromPage(page)
        assertEquals(setOf("en"), r.audio)
        assertEquals(setOf("ar", "es", "fr"), r.subs)
    }
}

class ReleasePageTest {
    @Test fun htmlBecomesLines() {
        val html = "<html><head><style>.a{}</style><script>var x='Subtitles: German';</script></head><body>" +
            "<div>Audio: <b>Japanese</b></div><table><tr><td>Show.S01E01.Arabic.srt</td><td>40&nbsp;KB</td></tr></table></body></html>"
        val text = ReleasePage.htmlToText(html)
        assertEquals("Audio: Japanese\nShow.S01E01.Arabic.srt\n40 KB", text)
        val r = ReleaseLanguages.fromPage(text)
        assertEquals(setOf("ja"), r.audio)
        assertEquals(setOf("ar"), r.subs)
    }
}
