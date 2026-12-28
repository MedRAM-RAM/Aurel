package com.medram.aurelserver

import android.app.Activity
import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.discover.DiscoverQuality
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.QualityRecommendation
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import com.medram.aurelserver.services.StackPresets
import com.medram.aurelserver.services.Wait1080
import com.medram.aurelserver.settings.CheckLine
import com.medram.aurelserver.settings.FoldLine
import com.medram.aurelserver.settings.Group
import com.medram.aurelserver.settings.Inside
import com.medram.aurelserver.settings.LinesPage
import com.medram.aurelserver.settings.PickLine
import com.medram.aurelserver.settings.ResultLine
import com.medram.aurelserver.settings.SwitchLine
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.SegmentedTabs
import com.medram.aurelserver.ui.design.dot
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr

/**
 * Download quality, the whole of it on one screen: what each service gives new titles right now, the resolution and
 * size everything new should use, and, folded away, the filters, the exact size limits and the extra ready-made
 * profiles. One Apply writes all of it, through [DownloadQuality]; nothing is sent to a service before that.
 *
 * Titles already in the library keep the profile they have. The choice applies to what is added afterwards, from
 * Discover, from Trakt lists or by hand in Radarr / Sonarr.
 */
class DownloadQualityView(private val act: Activity) {

    /** What a service said about its profiles: nothing yet, a [problem], or the [loaded] list. */
    private class Answer(val loaded: DiscoverQuality.Loaded? = null, val problem: String? = null)

    private val services = listOf("radarr", "sonarr")
    private val sizeNames = listOf("Smaller downloads", "Medium downloads", "Larger downloads")
    private val presets = StackPresets.load(act)
    private val sel = StackPresets.Selection()

    private val answers = mutableStateMapOf<String, Answer>()
    private val rounds = HashMap<String, Int>()
    private var edits by mutableIntStateOf(0)   // [sel] is a plain object: this has the screen read it again
    private val typed = mutableStateMapOf<String, String>()   // "radarr/2" -> the limit being typed
    private var wrongSizes by mutableStateOf<String?>(null)
    private var unfolded by mutableStateOf<String?>(null)
    private var advanced by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var note by mutableStateOf<String?>(null)
    private var failures by mutableStateOf<List<String>>(emptyList())

    init {
        StackPresets.lastSelection(act)?.let { saved ->
            try { sel.restore(saved) } catch (_: Exception) { /* keep the defaults if unreadable */ }
        }
        if (sel.filterKeys.isEmpty()) for (f in presets.formats) if (f.defaultOn) sel.filterKeys.add(f.key)
        sel.indexerIds.clear()
        sel.ownProfile = true
    }

    private val page = LinesPage(act) {
        edits
        Group("In use now") { for (service in services) Now(service) }

        SectionLabel(tr("New downloads"))
        SegmentedTabs(StackPresets.RESOLUTIONS.map(::label), StackPresets.RESOLUTIONS.indexOf(sel.resolution), {
            choose { sel.resolution = StackPresets.RESOLUTIONS[it] }
        })
        Spacer(Modifier.height(8.dp))
        SegmentedTabs(listOf(tr("Smaller"), tr("Medium"), tr("Larger")), sel.level, { choose { sel.level = it } })
        Text(F.tf("Up to {0} for a movie and {1} for an episode", most("radarr"), most("sonarr")), color = Jx.text, fontSize = 15.sp,
            fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp))
        PillButton(tr("Suggest settings for my device"), ::suggest, enabled = !busy, compact = true)

        Group("Use it for", "Titles already in the library keep their own profile; this is for what is added from now on.") {
            CheckLine(ServiceLooks.fullName("radarr"), null, sel.radarr) { edit { sel.radarr = it } }
            CheckLine(ServiceLooks.fullName("sonarr"), null, sel.sonarr) { edit { sel.sonarr = it } }
        }
        Group { FoldLine("Advanced", "Filters, upgrades and exact sizes", advanced) { advanced = !advanced } }
        if (advanced) Advanced()

        Spacer(Modifier.height(16.dp))
        PillButton(tr("Apply"), ::apply, Modifier.fillMaxWidth(), style = PillStyle.PRIMARY, busy = busy)
        note?.let { Text(tr(it), color = Jx.text2, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)) }
        for (line in failures) Text(tr(line), color = Jx.bad, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
    }

    fun view(): View {
        if (answers.isEmpty()) reload()
        return page.build()
    }

    /** The screen was opened again: read what the services report now. */
    fun reload() = services.forEach(::load)

    // ---- what is in use now

    private fun load(service: String) {
        val round = (rounds[service] ?: 0) + 1
        rounds[service] = round
        if (answers[service]?.loaded == null) answers[service] = Answer()   // else what is known stays until the new answer
        Thread({
            val answer = try {
                val loaded = if (service == "radarr") {
                    val api = RadarrApi.get(act)
                    DiscoverQuality.load({ api.qualityProfiles() }, { api.movies() }, runCatching { api.qualityDefinitions() }.getOrNull())
                } else {
                    val api = SonarrApi.get(act)
                    DiscoverQuality.load({ api.qualityProfiles() }, { api.series() }, runCatching { api.qualityDefinitions() }.getOrNull())
                }
                if (loaded.profiles.isEmpty()) Answer(problem = "It has no quality profiles.") else Answer(loaded)
            } catch (error: Exception) {
                Answer(problem = reason(error))
            }
            act.runOnUiThread { if (round == rounds[service]) answers[service] = answer }
        }, "quality-profiles-$service").start()
    }

    private fun reason(error: Exception): String = when {
        SonarrApi.isNoKey(error) || error is RadarrApi.ApiException && error.status == 0 && error.message?.contains("key", true) == true -> "It is not set up yet."
        SonarrApi.isAuthError(error) || RadarrApi.statusOf(error) == 401 || RadarrApi.statusOf(error) == 403 -> "It rejected its API key. Restart it, then try again."
        SonarrApi.isNotRunning(error) || RadarrApi.isOffline(error) -> "It does not answer. It may be off or still starting."
        error is SonarrApi.ApiException && error.kind == SonarrApi.ApiException.TIMEOUT -> "It took too long to answer."
        else -> "Its quality profiles could not be read."
    }

    /** One service: the profile new titles get, and a tap shows its other profiles. */
    @Composable
    private fun Now(service: String) {
        val name = ServiceLooks.fullName(service)
        val answer = answers[service]
        val loaded = answer?.loaded
        if (loaded == null) {
            if (answer?.problem != null) ResultLine(name, answer.problem, false, "Try again") { load(service) }
            else FoldLine(name, "Loading…", false) {}
            return
        }
        val selected = DiscoverQuality.selected(act, service)
        val active = if (selected == 0) loaded.profiles.first() else loaded.profiles.firstOrNull { it.id == selected }
        val choice = DownloadQuality.lastChoice(act, service)
        val open = unfolded == service
        FoldLine(name, when {
            active == null -> "The chosen profile no longer exists"
            choice != null -> dot(label(choice.resolution), tr(sizeNames[choice.level]))
            else -> ltr(active.name)
        }, open) { unfolded = if (open) null else service }
        if (open) for (p in loaded.profiles) {
            val inLibrary = if (p.titleCount > 0) F.tf("{0} in the library", p.titleCount) else null
            PickLine(ltr(p.name), listOfNotNull(inLibrary, p.details.ifEmpty { null }?.let(::ltr)).joinToString("\n"), p.id == active?.id) {
                edit { DiscoverQuality.select(act, service, p.id) }
                unfolded = null
            }
        }
    }

    // ---- the choice itself

    private fun label(resolution: String): String = if (resolution == "2160p") "4K" else resolution

    /** The largest download the choice allows, e.g. "2.4 GB". */
    private fun most(service: String) = presets.effectiveSize(service, sel.resolution, sel)?.let { StackPresets.human(it[2]) } ?: "—"

    private fun edit(change: () -> Unit) {
        change()
        note = null
        failures = emptyList()
        edits++
    }

    /** Another resolution or size: limits written by hand belonged to the old one. */
    private fun choose(change: () -> Unit) = edit {
        change()
        sel.customSizes.clear()
        typed.clear()
        wrongSizes = null
    }

    private fun suggest() {
        busy = true
        Thread({
            val choice = runCatching { QualityRecommendation.forDevice(act.applicationContext) }.getOrNull()
            act.runOnUiThread {
                busy = false
                if (choice != null) choose {
                    sel.resolution = choice.resolution
                    sel.level = choice.level
                }
                note = if (choice == null) "The screen and the storage of this phone could not be read." else "Look at the suggestion above, then tap Apply."
            }
        }, "quality-suggestion").start()
    }

    // ---- advanced

    @Composable
    private fun Advanced() {
        Group("Filters", "Blocked releases are never downloaded. Preferred ones are chosen first when there are several.") {
            for (f in presets.formats) SwitchLine(f.name, f.description, f.key in sel.filterKeys) { on ->
                edit { if (on) sel.filterKeys.add(f.key) else sel.filterKeys.remove(f.key) }
            }
        }
        Group("Options") {
            SwitchLine("Take 720p when there is no 1080p", F.tf("720p is the last choice: it is downloaded only when no 1080p release comes within {0} hours.", Wait1080.HOURS),
                sel.fallback720) { edit { sel.fallback720 = it } }
            SwitchLine("Allow quality upgrades", "Download a better version later, up to the profile cutoff. This uses extra data and storage.",
                sel.upgrades) { edit { sel.upgrades = it } }
            SwitchLine("Apply to titles already in the library", "Move every movie and series onto this profile, and download again what is coming in a quality it does not allow.",
                sel.existingTitles) { edit { sel.existingTitles = it } }
            SwitchLine("Set download size limits", "Write the limits below into the service. They apply to every profile of that resolution, including your own.",
                sel.sizeLimits) { edit { sel.sizeLimits = it } }
        }
        if (sel.sizeLimits) Group("Size limits", "In MB, for a video of that length: a longer one may be larger. A new resolution or size sets them again.") {
            for (service in services) Limits(service)
            if (typed.isNotEmpty() || sel.customSizes.isNotEmpty()) Inside {
                PillButton(tr("Back to the size level"), { choose {} }, compact = true)
            }
        }
        Group("Extra profiles", "Created next to your own profile, for you to pick above. They do not change what is active.") {
            for (p in presets.profiles) SwitchLine(ltr(presets.fullName(p.name)), p.summary, p.id in sel.profileIds) { on ->
                edit { if (on) sel.profileIds.add(p.id) else sel.profileIds.remove(p.id) }
            }
        }
    }

    /** The exact limits of the chosen resolution for a movie or an episode: smallest, preferred, largest. */
    @Composable
    private fun Limits(service: String) = Inside {
        val values = presets.effectiveSize(service, sel.resolution, sel) ?: return@Inside
        val minutes = presets.runtime[service] ?: 60
        Text(dot(tr(if (service == "radarr") "Movie" else "Episode"), F.tf("{0} min", minutes), label(sel.resolution)), color = Jx.text2, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Smallest", "Preferred", "Largest").forEachIndexed { i, name ->
                val key = "$service/$i"
                Mb(name, typed[key] ?: plain(values[i]), wrongSizes == service) { typed[key] = it; wrongSizes = null }
            }
        }
        if (wrongSizes == service) Text(tr("Smallest, then preferred, then largest: each one at least as big as the one before."), color = Jx.bad, fontSize = 13.sp)
    }

    @Composable
    private fun RowScope.Mb(name: String, value: String, wrong: Boolean, onChange: (String) -> Unit) = OutlinedTextField(
        value, onChange, Modifier.weight(1f), singleLine = true, isError = wrong, label = { Text(tr(name), maxLines = 1) },
        textStyle = LocalTextStyle.current.copy(fontSize = 15.sp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )

    private fun plain(value: Double): String = if (value == Math.floor(value)) value.toInt().toString() else value.toString()

    /** Takes over the limits typed by hand; false when they make no sense. */
    private fun readSizes(): Boolean {
        for (service in services) if (typed.keys.any { it.startsWith("$service/") }) {
            val now = presets.effectiveSize(service, sel.resolution, sel) ?: continue
            val values = DoubleArray(3) { i -> typed["$service/$i"]?.let { F.decimal(it) ?: Double.NaN } ?: now[i] }
            if (!StackPresets.validSizes(values)) {
                wrongSizes = service
                return false
            }
            val key = "$service/${sel.resolution}"
            if (values.contentEquals(presets.sizeForLevel(service, sel.resolution, sel.level))) sel.customSizes.remove(key) else sel.customSizes[key] = values
        }
        return true
    }

    // ---- apply

    private fun apply() {
        failures = emptyList()
        note = when {
            !sel.radarr && !sel.sonarr -> "Choose movies, series or both."
            !readSizes() -> "The size limits are not right."
            else -> null
        }
        if (note != null) return
        typed.clear()
        busy = true
        note = "Applying…"
        val asked = StackPresets.Selection().apply { restore(sel.encode()) }   // the switches stay usable meanwhile
        Thread({
            val lines = ArrayList<String>()
            val ok = try {
                DownloadQuality.apply(act.applicationContext, presets, asked) { lines.add(it.trim()) }
            } catch (error: Throwable) {
                lines.add("✖ " + (error.message ?: error.javaClass.simpleName))
                false
            }
            act.runOnUiThread {
                busy = false
                note = if (ok) "Done. What you add from now on uses it." else "Not everything was saved. Start the service that is off, then tap Apply again."
                failures = lines.filter { it.startsWith("✖") }.map { it.removePrefix("✖").trim() }
                reload()
            }
        }, "download-quality").start()
    }
}
