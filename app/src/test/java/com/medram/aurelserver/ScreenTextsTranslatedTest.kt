package com.medram.aurelserver

import com.medram.aurelserver.settings.SettingsPages
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The texts are written in English in the sources and translated when shown. One that is missing from the dictionary
 * leaves an English line in the middle of an Arabic page, so every text handed to a call that puts it on the screen
 * must come back translated. [I18nDictionariesTest] then makes the other languages follow the Arabic one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenTextsTranslatedTest {
    /** The calls whose first texts are shown: translation helpers, settings lines, blocks of the service pages, dialogs. */
    private val shown = Regex(
        """\b(?:tr|tf|buttonLabel|toast|Group|SwitchLine|OpenLine|FoldLine|StateLine|PickLine|CheckLine|FigureLine|ResultLine|CopyLine|EditLine|SpecLine|""" +
            """Act|IconAct|HeaderAction|Tag|Sheet|Rule|Toolbar|errorBlock|Block\.(?:KV|Panel|Toggle|Field|Body|Empty|Loading|Choice|Label|Failure|Option|Summary)|""" +
            """sectionHeader|switchRow|subtitle|textSetting|choiceRow|showEmpty|showLoading|actionButton|monitorToggle)\(\s*$LITERAL(?:\s*,\s*$LITERAL)?""",
    )

    /** Names of products, formats and protocols stay as they are in every language. */
    private val names = ("Aurel Server Player Jellyfin Radarr Sonarr Prowlarr Transmission qBittorrent Jellyseerr Trakt Stremio Nuvio TMDb TMDB TVDB IMDb " +
        "GitHub Telegram Ko-fi Usenet BitTorrent DHT PeX UPnP Wi-Fi HTTP HTTPS LAN API URL IP ID QR TV USB OK CPU Android MIT GPL LGPL Apache Readex Pro").split(" ").toSet()

    @Before fun arabic() = I18n.setLanguage(RuntimeEnvironment.getApplication(), I18n.LANG_AR)

    @After fun back() = I18n.setLanguage(RuntimeEnvironment.getApplication(), I18n.LANG_SYSTEM)

    @Test fun everyTextOnTheScreenHasAnArabicOne() {
        var checked = 0
        val missing = sources().flatMap { (file, text) ->
            shown.findAll(text).flatMap { m -> m.groupValues.drop(1).filter { it.isNotEmpty() }.map(::unescape) }
                .filter(::hasWords)
                .onEach { checked++ }
                .filterNot { translated(it) || translated(it.replace(PLACE, "7")) }
                .map { "$file: $it" }
        }
        assertTrue("only $checked texts were found: the pattern no longer fits the sources", checked > 1200)
        assertTrue("${missing.size} texts without a translation:\n${missing.joinToString("\n")}", missing.isEmpty())
    }

    /** A literal put straight into a view, a toast or a Compose text never passes the dictionary, even when that has it. */
    @Test fun noTextSkipsTheDictionary() {
        val any = "\"((?:[^\"\\\\\\n]|\\\\.)+)\"" // with a value inside too
        val raw = Regex("""(?:\.(?:text|hint|title)|contentDescription)\s*=\s*$any|\b(?:Text|setText|setTitle|setMessage)\(\s*$any|Toast\.makeText\([^,"]+,\s*$any""")
        val value = Regex("""\$\{[^}]*\}?\S*|\$\w+""")
        val found = sources().flatMap { (file, text) ->
            raw.findAll(text).flatMap { m -> m.groupValues.drop(1).filter { hasWords(it.replace(value, " ")) } }.map { "$file: $it" }.toList()
        }
        assertTrue("shown as they are, in English:\n${found.joinToString("\n")}", found.isEmpty())
    }

    /** Texts that reach the screen by another way: the names of the settings sections, and the notes of the presets file. */
    @Test fun namesAndPresetsHaveAnArabicOne() {
        val sections = SettingsPages::class.java.declaredFields.filter { it.type == String::class.java }.map { it.get(null) as String }
        assertTrue(sections.size >= 12)
        val presets = JSONObject(File("src/main/assets/stack_presets.json").readText())
        val notes = listOf("indexers" to "note", "qualityProfiles" to "summary", "customFormats" to "name", "customFormats" to "description")
            .flatMap { (list, field) -> presets.getJSONArray(list).let { a -> (0 until a.length()).map { a.getJSONObject(it).optString(field) } } }
        val missing = (sections + notes).filter { hasWords(it) && !translated(it) }
        assertTrue("no translation for $missing", missing.isEmpty())
    }

    private fun translated(s: String) = I18n.tr(s) != s

    private fun sources(): List<Pair<String, String>> =
        File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "I18n.kt" }.map { it.name to it.readText() }.toList()

    /** Something to translate: at least one word that is not a name, a unit or a placeholder. */
    private fun hasWords(s: String) = Regex("""[A-Za-z][A-Za-z-]+""").findAll(s.replace(PLACE, " "))
        .any { w -> w.value !in names && w.value.any { it.isLowerCase() } }

    private fun unescape(s: String) = s.replace("\\n", "\n").replace("\\\"", "\"").replace(Regex("""\\u([0-9a-fA-F]{4})""")) { it.groupValues[1].toInt(16).toChar().toString() }

    private companion object {
        val PLACE = Regex("""\{\d+\}""")

        /** A plain literal; one with a `$` inside depends on a value and is covered by the templates. */
        const val LITERAL = "\"((?:[^\"\\\\\$\\n]|\\\\.)+)\""
    }
}
