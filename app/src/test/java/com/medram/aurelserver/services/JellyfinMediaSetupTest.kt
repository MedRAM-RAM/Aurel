package com.medram.aurelserver.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class JellyfinMediaSetupTest {
    @Test fun userConfigGetsSubtitlesAlwaysAndAudio() {
        val cfg = JSONObject("""{"SubtitleMode":"Default","SubtitleLanguagePreference":"","AudioLanguagePreference":"","PlayDefaultAudioTrack":true}""")
        assertTrue(JellyfinMediaSetup.wantUserConfig(cfg, "ara", "jpn"))
        assertEquals("Always", cfg.getString("SubtitleMode"))
        assertEquals("ara", cfg.getString("SubtitleLanguagePreference"))
        assertEquals("jpn", cfg.getString("AudioLanguagePreference"))
        assertFalse(cfg.getBoolean("PlayDefaultAudioTrack"))
        // the same again changes nothing, so nothing is written
        assertFalse(JellyfinMediaSetup.wantUserConfig(cfg, "ara", "jpn"))
        // no audio choice: the file's default track
        assertTrue(JellyfinMediaSetup.wantUserConfig(cfg, "ara", ""))
        assertTrue(cfg.getBoolean("PlayDefaultAudioTrack"))
    }

    @Test fun introSkipperIntrosOnly() {
        val cfg = JSONObject("""{"ScanIntroduction":true,"ScanCredits":true,"ScanRecap":true,"ScanPreview":true,
            "ScanCommercial":true,"AutoDetectIntros":false,"UpdateMediaSegments":true,"MaxParallelism":2,"Other":5}""")
        assertTrue(JellyfinMediaSetup.introSettings(cfg))
        assertFalse(cfg.getBoolean("ScanCredits"))
        assertFalse(cfg.getBoolean("ScanRecap"))
        assertTrue(cfg.getBoolean("AutoDetectIntros"))
        assertEquals(1, cfg.getInt("MaxParallelism"))
        assertEquals(5, cfg.getInt("Other"))
        assertFalse(JellyfinMediaSetup.introSettings(cfg))
        // a field an older plugin does not have is not added
        val old = JSONObject("""{"ScanIntroduction":true}""")
        assertFalse(JellyfinMediaSetup.introSettings(old))
        assertFalse(old.has("ScanCredits"))
    }

    @Test fun metadataCountry() {
        assertEquals("BR", JellyfinMediaSetup.countryFor("pt-BR", Locale.US))
        assertEquals("MA", JellyfinMediaSetup.countryFor("ar", Locale("ar", "MA")))
        assertEquals("US", JellyfinMediaSetup.countryFor("ar", Locale("ar")))
    }

    @Test fun countsSubtitlesPerLanguage() {
        val item = JSONObject("""{"MediaStreams":[{"Type":"Video"},{"Type":"Subtitle","Language":"ara"},
            {"Type":"Subtitle","Language":"ar"},{"Type":"Subtitle","Language":"fra"},{"Type":"Subtitle"}]}""")
        assertEquals(mapOf("ara" to 2, "fre" to 1), AutoSubtitles.existingCounts(item))
        assertEquals("Movie (2020).Aurel 2.ar.srt", AutoSubtitles.fileName("Movie (2020)", "ara", 2, "srt"))
    }
}
