package com.medram.aurelserver

import android.app.Activity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.settings.AboutSettings
import com.medram.aurelserver.settings.SettingsKit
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

    @Test fun aboutKeepsRuntimeVisibleAndOpensEachSectionIndependently() {
        val act = activity()
        AppTheme.init(act)
        I18n.setLanguage(act, "en")
        val runtime = View(act)
        val page = AboutSettings(SettingsKit(act)) { runtime }.build() as LinearLayout
        assertSame(runtime, page.getChildAt(1))
        for (index in 2..4) {
            val card = page.getChildAt(index) as LinearLayout
            val toggle = card.getChildAt(0) as Button
            val rows = card.getChildAt(1) as LinearLayout
            assertEquals(View.GONE, rows.visibility)
            toggle.performClick()
            assertEquals(View.VISIBLE, rows.visibility)
            assertTrue(rows.childCount > 0)
            toggle.performClick()
            assertEquals(View.GONE, rows.visibility)
            assertEquals(View.VISIBLE, runtime.visibility)
        }
    }
}
