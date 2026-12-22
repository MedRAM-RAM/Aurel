package com.medram.aurelserver

import android.app.Activity
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.medram.aurelserver.settings.AboutSettings
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.shots.ScreenText
import com.medram.aurelserver.ui.F
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-ldltr-w320dp-h640dp-mdpi")
class LocalizationTest {
    private fun activity() = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test fun switchingLanguageReplacesDictionaryAndCachedTemplates() {
        val act = activity()
        val settings = mapOf("ar" to "الإعدادات", "de" to "Einstellungen", "es" to "Ajustes",
            "fr" to "Paramètres", "hi" to "सेटिंग्स", "bn" to "সেটিংস", "id" to "Pengaturan",
            "ja" to "設定", "pt" to "Configurações", "ru" to "Настройки", "zh" to "设置", "en" to "Settings")
        assertEquals(settings.keys + I18n.LANG_SYSTEM, I18n.languages.keys)
        val original = Locale.getDefault()
        try {
            for ((code, label) in settings) {
                I18n.setLanguage(act, code)
                val wrapped = I18n.wrap(act)
                assertEquals(code, I18n.getChoice())
                assertEquals(label, I18n.tr("Settings"))
                assertEquals(" $label ", I18n.tr(" Settings "))
                assertEquals(code == "ar", wrapped.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                assertTrue(I18n.tr("Error: 8096").contains("8096"))
                assertEquals("Stremio.example", I18n.tr("Stremio.example"))
            }
            I18n.setLanguage(act, "unsupported")
            assertEquals(I18n.LANG_SYSTEM, I18n.getChoice())
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun arabicIsolatesLatinValuesWithoutChangingInputOrTemplateArguments() {
        val act = activity()
        I18n.setLanguage(act, "ar")
        val mixed = "الخادم Jellyfin 12.4.0 على 192.168.1.4:8096 في /storage/Movies"
        val shown = I18n.displayText(mixed)
        for (value in listOf("Jellyfin 12.4.0", "192.168.1.4:8096", "/storage/Movies")) {
            assertTrue(shown.contains("\u2066$value\u2069"))
        }
        assertEquals(shown, I18n.displayText(shown))
        assertEquals("خطأ: \u2066FFmpeg 7.1\u2069", F.tf("Error: {0}", "FFmpeg 7.1"))
        val field = EditText(act).apply { setText(mixed) }
        I18n.attach(field)
        assertEquals(mixed, field.text.toString())
        val label = TextView(act).apply { text = "About Aurel Server"; letterSpacing = 0.08f }
        I18n.attach(label)
        assertEquals("حول \u2066Aurel Server\u2069", label.text.toString())
        assertEquals(0f, label.letterSpacing, 0f)
    }

    /** A sentence without a translation stays whole: no Arabic word in the middle of English text. */
    @Test fun anEnglishSentenceIsNeverHalfTranslated() {
        I18n.setLanguage(activity(), "ar")
        for (s in listOf(
            "Turns on 3 of the 5 lamps", "The best of them all", "Start the car before the rain comes", "Some socks went missing",
            "Your garden needs more files", "The seats are free", "A new set of releases", "A museum", "Stream them",
            "It left. Nobody came back later", "Bring the rest of it")) {
            val shown = I18n.tr(s)
            assertFalse("$s -> $shown", shown.any { it in '\u0600'..'\u06FF' })
        }
    }

    @Test fun shortTemplatesStillTranslateNumbersNamesAndLabels() {
        I18n.setLanguage(activity(), "ar")
        for (s in listOf("5m", "2h 5m", "2 missing", "0 of 1", "Start Radarr", "Start qBittorrent", "Error: could not open the file",
            "Season 3", "Page 2 of 9", "12 files", "1.2 GB free")) {
            val shown = I18n.tr(s)
            assertTrue("$s -> $shown", shown.any { it in '\u0600'..'\u06FF' })
        }
        // Two texts joined by a dot are translated one by one.
        assertEquals("Radarr · " + I18n.tr("5 missing"), I18n.tr("Radarr · 5 missing"))
        assertEquals(I18n.tr("Running") + " · " + I18n.tr("Season 3"), I18n.tr("Running · Season 3"))
    }

    @Test fun joinedPartsKeepTheirOrderInArabic() {
        val act = activity()
        I18n.setLanguage(act, "ar")
        assertEquals("\u2066Radarr\u2069 · يعمل", F.joinDot("Radarr", null, " ", "يعمل"))
        assertEquals("\u2066A24\u2069 · متبقٍ \u206620\u2069 د", F.joinDot("\u2066A24\u2069", "متبقٍ 20 د"))
        assertEquals("Radarr", F.joinDot("Radarr", ""))
        I18n.setLanguage(act, "en")
        assertEquals("Radarr · running", F.joinDot("Radarr", "running"))
    }

    @Test fun aboutShowsTheVersionsAndUnfoldsTheLicences() {
        val act = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        AppTheme.init(act)
        I18n.setLanguage(act, "en")
        val page = AboutSettings(SettingsKit(act)).build()
        act.setContentView(page)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(ScreenText.has(page, com.termux.BuildConfig.VERSION_NAME))
        for (service in listOf("Jellyfin", "Radarr", "Sonarr", "Prowlarr")) assertTrue(service, ScreenText.has(page, service))
        assertFalse(ScreenText.has(page, "GPL 3.0"))
        ScreenText.press(page, "Open source parts")
        assertTrue(ScreenText.has(page, "GPL 3.0"))
        assertTrue("the versions stay on screen", ScreenText.has(page, "Radarr"))
        ScreenText.press(page, "Open source parts")
        assertFalse(ScreenText.has(page, "GPL 3.0"))
    }
}
