package com.medram.aurelserver.settings

import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.services.AddonUpdater
import com.medram.aurelserver.services.AutoSubtitles
import com.medram.aurelserver.services.JellyfinMediaSetup
import com.medram.aurelserver.services.SeekPictures
import com.medram.aurelserver.services.JellyfinSubtitlesPlugin
import com.medram.aurelserver.services.MediaLanguages
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.tr
import com.termux.R
import java.util.Locale

/**
 * Settings > Languages & subtitles: the languages of the library (titles, sound, subtitles), automatic subtitles,
 * intro skipping and the subtitle search inside Jellyfin. Every choice is applied by [JellyfinMediaSetup].
 */
class SubtitlesSettings(private val kit: SettingsKit, private val host: Host) {
    interface Host {
        fun restartJellyfin()
        /** The page of the addon that finds the subtitles. */
        fun openAddon()
    }

    private val act = kit.act
    private val languages = LinesPage(act) { Languages() }
    private val subtitles = LinesPage(act) { Subtitles() }

    fun build(): View = kit.pages(SettingsPages.SUBTITLES,
        "Languages" to { languages.build() },
        "Subtitles" to { subtitles.build() },
    )

    fun refresh() {
        languages.refresh()
        subtitles.refresh()
    }

    // ---- languages ------------------------------------------------------------------------------

    /** A list of names; picking one calls [onPick] with its index. */
    private fun pick(title: String, labels: List<String>, onPick: (Int) -> Unit) {
        val d = ThemedAlert(act).setTitle(I18n.tr(title))
            .setItems(labels.toTypedArray()) { _, which -> onPick(which) }
            .setNegativeButton(I18n.tr("Cancel"), null)
        kit.safeShow(d.create())
    }

    @Composable
    private fun Languages() {
        val ui = Locale.forLanguageTag(I18n.currentLanguage())
        val titles = MediaLanguages.metadataByTag(JellyfinMediaSetup.metadataLanguage(act))?.name(ui) ?: "Not chosen (English)"
        val sound = MediaLanguages.byCode(JellyfinMediaSetup.audioLanguage(act))?.name(ui) ?: "The video's own track"
        Group("Titles and sound", "A new language for the titles also changes the ones already in the library. This takes a while.") {
            OpenLine("Titles, descriptions and posters", titles, R.drawable.ic_movie) {
                val all = MediaLanguages.sortedForMetadata(ui)
                pick("Titles, descriptions and posters", all.map { it.name(ui) }) { i ->
                    JellyfinMediaSetup.setMetadataLanguage(act, all[i].tag)
                    kit.toast(I18n.tr("Saved. The library is changing to the new language."), false)
                    refresh()
                }
            }
            OpenLine("Sound, when a video has several tracks", sound, R.drawable.ic_play) {
                val all = MediaLanguages.sorted(ui)
                pick("Sound, when a video has several tracks", listOf(I18n.tr("The video's own track")) + all.map { it.name(ui) }) { i ->
                    JellyfinMediaSetup.setAudioLanguage(act, if (i == 0) "" else all[i - 1].code)
                    refresh()
                }
            }
        }

        val chosen = JellyfinMediaSetup.subtitleLanguages(act)
        fun save(list: List<String>) {
            JellyfinMediaSetup.setSubtitleLanguages(act, list)
            refresh()
        }
        Group("Subtitle languages", "The first one is shown by itself when a video has it. Subtitles are looked for in every language of the list.") {
            chosen.forEachIndexed { i, code ->
                val name = MediaLanguages.byCode(code)?.name(ui) ?: code
                EditLine(name) {
                    if (i == 0) Badge(tr("First"), Jx.accent)
                    else RoundIconButton(R.drawable.ic_arrow_up, F.tf("Put {0} first", name), { save(listOf(code) + chosen.filter { it != code }) })
                    if (chosen.size > 1) RoundIconButton(R.drawable.ic_close, F.tf("Remove {0}", name), { save(chosen.filter { it != code }) })
                }
            }
            Inside {
                PillButton(tr("Add a language"), {
                    val rest = MediaLanguages.sorted(ui).filter { it.code !in chosen }
                    pick("Add a language", rest.map { it.name(ui) }) { i -> save(chosen + rest[i].code) }
                }, Modifier.fillMaxWidth(), icon = R.drawable.ic_add)
            }
        }
        if (JellyfinMediaSetup.languageStatus(act).startsWith("Could not")) {
            Text(tr("Saved. The library takes the languages the next time the server is on."), color = Jx.warn, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
        }
    }

    // ---- subtitles ------------------------------------------------------------------------------

    @Composable
    private fun Subtitles() {
        var auto by remember { mutableStateOf(JellyfinMediaSetup.isAutoSubtitles(act)) }
        Group("Automatic subtitles") {
            SwitchLine("Look for subtitles by itself", "For every movie and episode: up to 5 in each language, the best timed first.", auto) {
                auto = it
                JellyfinMediaSetup.setAutoSubtitles(act, it)
            }
            if (auto) {
                val s = AutoSubtitles.summary(act)
                val problem = s.optString("problem")
                val added = s.optInt("added")
                when {
                    problem.isNotEmpty() -> ResultLine("Subtitles are waiting", problem, false, "Open") { host.openAddon() }
                    added == 0 -> ResultLine("Ready", "The first subtitles appear when a title reaches the library.", true)
                    else -> ResultLine(F.tf("{0} subtitles added for {1} titles", added, s.optInt("titles")), F.tf("Last: {0}", s.optString("last")), true)
                }
                Inside {
                    PillButton(tr("Look again now"), {
                        kit.runBg { AutoSubtitles.retryAll(act) }
                        kit.toast(I18n.tr("Looking for subtitles in the background."), false)
                    }, Modifier.fillMaxWidth(), icon = R.drawable.ic_search)
                }
            }
        }
        Group("Intros") {
            var skip by remember { mutableStateOf(JellyfinMediaSetup.isIntroSkip(act)) }
            SwitchLine("Show a button that skips the intro", "Finds the intro of every episode that is added. Works in Jellyfin's own apps.", skip) {
                skip = it
                JellyfinMediaSetup.setIntroSkip(act, it)
            }
            val st = JellyfinMediaSetup.introStatus(act)
            if (skip && st.isNotEmpty() && st != "Off") ResultLine(if (st.startsWith("Active")) "On" else "Not ready yet", st, st.startsWith("Active"))
        }
        Group("Timeline") {
            var pictures by remember { mutableStateOf(SeekPictures.isOn(act)) }
            SwitchLine("Pictures while seeking", "Jellyfin makes small pictures of every film and episode, and players show them on the timeline. The first time can take hours, and they need some storage.", pictures) {
                pictures = it
                SeekPictures.setOn(act, it)
            }
        }
        SearchInJellyfin()
    }

    /** The plugin that adds the app's own subtitle sources to Jellyfin's "Search for subtitles". */
    @Composable
    private fun SearchInJellyfin() {
        var version by remember { mutableIntStateOf(0) }
        var loaded by remember { mutableStateOf<String?>(null) }
        val bundled = remember(version) { JellyfinSubtitlesPlugin.bundledVersion(act) }
        val have = remember(version) { JellyfinSubtitlesPlugin.installedVersion() }
        val pending = remember(version) { JellyfinSubtitlesPlugin.isRestartPending(act) }
        LaunchedEffect(version) {
            if (have != null && !pending) kit.runBg {
                val st = JellyfinSubtitlesPlugin.loadedStatus(act)
                kit.ui { loaded = st }
            }
        }
        // a newer plugin may be waiting in the addons repository (asked at most every 12 hours)
        LaunchedEffect(Unit) { AddonUpdater.checkInBackground(act, false) { kit.ui { if (kit.isUiAlive) version++ } } }

        fun install() {
            val err = JellyfinSubtitlesPlugin.install(act)
            if (err == null) JellyfinSubtitlesPlugin.setAutoInstall(act, true)
            kit.toast(I18n.tr(err ?: "Installed. Restart Jellyfin to load it."))
            version++
        }
        fun restart() {
            host.restartJellyfin()
            kit.toast(I18n.tr("Restarting Jellyfin..."), false)
        }

        Group("Search for subtitles inside Jellyfin", "Adds the same subtitles to Jellyfin's own search. The Stremio & Nuvio addon must be on.") {
            if (bundled == null) {
                ResultLine("Not available", "This version of the app does not include it.", false)
                return@Group
            }
            when {
                have == null -> ResultLine("Not installed", "", false, "Install") { install() }
                pending || loaded == "NotLoaded" -> ResultLine("Restart Jellyfin to use it", "", false, "Restart") { restart() }
                JellyfinSubtitlesPlugin.compare(have, bundled) != 0 -> ResultLine("A newer version is ready", "", false, "Update") { install() }
                loaded == null || loaded == "Active" -> ResultLine("Installed", "", true)
                else -> ResultLine("Jellyfin could not start it", loaded.orEmpty(), false, "Reinstall") { install() }
            }
            var keep by remember { mutableStateOf(JellyfinSubtitlesPlugin.isAutoInstall(act)) }
            SwitchLine("Install and update it by itself", "Each time the server starts.", keep) {
                keep = it
                JellyfinSubtitlesPlugin.setAutoInstall(act, it)
            }
            if (have != null) Inside {
                PillButton(tr("Remove"), {
                    val err = JellyfinSubtitlesPlugin.remove(act)
                    kit.toast(I18n.tr(err ?: "Removed. Restart Jellyfin to finish."))
                    version++
                }, Modifier.fillMaxWidth(), style = PillStyle.OUTLINE)
            }
        }
    }

    companion object {
        /** "العربية, English": the subtitle languages in the order they are preferred. */
        fun summary(c: android.content.Context): String {
            val ui = Locale.forLanguageTag(I18n.currentLanguage())
            val names = JellyfinMediaSetup.subtitleLanguages(c).mapNotNull { MediaLanguages.byCode(it)?.name(ui) }
            return if (names.isEmpty()) F.tr("Not chosen") else F.tf("Subtitles: {0}", names.joinToString(if (ui.language == "ar") "، " else ", "))
        }
    }
}
