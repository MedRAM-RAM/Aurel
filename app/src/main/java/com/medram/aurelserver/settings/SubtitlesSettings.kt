package com.medram.aurelserver.settings

import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.widget.ImageView
import androidx.appcompat.widget.TooltipCompat
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.termux.R
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.services.AutoSubtitles
import com.medram.aurelserver.services.JellyfinMediaSetup
import com.medram.aurelserver.services.MediaLanguages
import com.medram.aurelserver.settings.SettingsKit.Companion.buttonLabel
import com.medram.aurelserver.ui.ThemedAlert
import java.util.Locale

/**
 * Settings > Addons & Subtitles, top part: the languages Jellyfin uses (metadata, audio, subtitles), automatic
 * subtitles and intro skipping. Every choice is applied to Jellyfin at once by [JellyfinMediaSetup].
 */
class SubtitlesSettings(private val kit: SettingsKit) {
    private val act = kit.act
    private var redraw: Runnable? = null

    private fun dp(v: Int) = kit.dp(v)
    private fun ui(): Locale = Locale.forLanguageTag(I18n.currentLanguage())

    fun refresh() {
        redraw?.run()
    }

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.sectionHeader(I18n.tr("LANGUAGES")))
        val langs = kit.sectionCard()
        section.addView(langs)
        section.addView(kit.sectionHeader(I18n.tr("AUTOMATIC SUBTITLES")))
        val subs = kit.sectionCard()
        section.addView(subs)
        section.addView(kit.sectionHeader(I18n.tr("SKIP INTRO")))
        val intro = kit.sectionCard()
        section.addView(intro)
        redraw = Runnable {
            drawLanguages(langs)
            drawAutoSubtitles(subs)
            drawIntro(intro)
        }
        redraw?.run()
        return section
    }

    /** A list of languages sorted by name; picking one calls [onPick] with its index. */
    private fun pick(title: String, labels: List<String>, onPick: (Int) -> Unit) {
        val d = ThemedAlert(act).setTitle(I18n.tr(title))
            .setItems(labels.toTypedArray()) { _, which -> onPick(which) }
            .setNegativeButton(I18n.tr("Cancel"), null)
        kit.safeShow(d.create())
    }

    /** An icon alone, no frame: 48 dp to tap, a round ripple when pressed. */
    private fun bareIcon(res: Int, label: String, tint: Int, onClick: () -> Unit): View = ImageView(act).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(13), dp(13), dp(13), dp(13))
        background = RippleDrawable(ColorStateList.valueOf((AppTheme.accent() and 0x00FFFFFF) or 0x33000000), null, null)
        contentDescription = label
        TooltipCompat.setTooltipText(this, label)
        setOnClickListener { onClick() }
    }

    private fun chooserButton(label: String, onClick: () -> Unit): View =
        UiKit.outline(act, "$label  ▾", null).apply {
            setOnClickListener { onClick() }
            contentDescription = label
        }

    private fun drawLanguages(card: LinearLayout) {
        card.removeAllViews()
        val ui = ui()

        // metadata
        card.addView(kit.subtitle("Jellyfin language"))
        card.addView(kit.caption(I18n.tr("Titles, descriptions and artwork of the whole library. Changing it updates the titles already there (this takes a while)."), 2, 6))
        val meta = JellyfinMediaSetup.metadataLanguage(c = act)
        val metaName = MediaLanguages.metadataByTag(meta)?.name(ui) ?: I18n.tr("Not chosen (English)")
        card.addView(chooserButton(metaName) {
            val all = MediaLanguages.sortedForMetadata(ui)
            pick("Jellyfin language", all.map { it.name(ui) }) { i ->
                JellyfinMediaSetup.setMetadataLanguage(act, all[i].tag)
                kit.toast(I18n.tr("Saved. Jellyfin is updating the library in the new language."), false)
                redraw?.run()
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))

        // audio
        card.addView(kit.divider())
        card.addView(kit.subtitle("Audio language"))
        card.addView(kit.caption(I18n.tr("The audio track Jellyfin plays when a video has several."), 2, 6))
        val audio = JellyfinMediaSetup.audioLanguage(act)
        val audioName = MediaLanguages.byCode(audio)?.name(ui) ?: I18n.tr("The video's default track")
        card.addView(chooserButton(audioName) {
            val all = MediaLanguages.sorted(ui)
            pick("Audio language", listOf(I18n.tr("The video's default track")) + all.map { it.name(ui) }) { i ->
                JellyfinMediaSetup.setAudioLanguage(act, if (i == 0) "" else all[i - 1].code)
                redraw?.run()
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))

        // subtitles
        card.addView(kit.divider())
        card.addView(kit.subtitle("Subtitle languages"))
        card.addView(kit.caption(I18n.tr("The first one is your preferred language: Jellyfin always shows it when the video has it. Subtitles are downloaded in every language of the list."), 2, 6))
        val chosen = JellyfinMediaSetup.subtitleLanguages(act)
        chosen.forEachIndexed { i, code ->
            val row = UiKit.row(act).apply { gravity = Gravity.CENTER_VERTICAL }
            val name = MediaLanguages.byCode(code)?.name(ui) ?: code
            row.addView(UiKit.text(act, name, 14f, AppTheme.text(), UiKit.MEDIUM), LinearLayout.LayoutParams(0, -2, 1f))
            if (i == 0) {
                row.addView(UiKit.chip(act, I18n.tr("Preferred"), true))
            } else {
                row.addView(bareIcon(R.drawable.ic_arrow_up, I18n.tr("Make preferred"), AppTheme.accent()) {
                    JellyfinMediaSetup.setSubtitleLanguages(act, listOf(code) + chosen.filter { it != code })
                    redraw?.run()
                }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
            }
            if (chosen.size > 1) {
                row.addView(bareIcon(R.drawable.ic_close, I18n.tr("Remove") + " " + name, AppTheme.textSecondary()) {
                    JellyfinMediaSetup.setSubtitleLanguages(act, chosen.filter { it != code })
                    redraw?.run()
                }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
            }
            card.addView(row, LinearLayout.LayoutParams(-1, dp(52)))
        }
        val add = UiKit.iconTonal(act, R.drawable.ic_add, buttonLabel("ADD LANGUAGE")) {
            val rest = MediaLanguages.sorted(ui).filter { it.code !in chosen }
            pick("Add a subtitle language", rest.map { it.name(ui) }) { i ->
                JellyfinMediaSetup.setSubtitleLanguages(act, chosen + rest[i].code)
                redraw?.run()
            }
        }
        add.text = buttonLabel("ADD LANGUAGE")
        card.addView(add, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        val st = JellyfinMediaSetup.languageStatus(act)
        if (st.isNotEmpty()) card.addView(kit.caption(I18n.tr(st), 8))
    }

    private fun drawAutoSubtitles(card: LinearLayout) {
        card.removeAllViews()
        card.addView(kit.switchRow(
            "Download subtitles automatically",
            "Up to 5 per language for every movie and episode, the best timed first. New titles as soon as they reach Jellyfin, the rest of the library in the background.",
            JellyfinMediaSetup.isAutoSubtitles(act),
        ) { _, on ->
            JellyfinMediaSetup.setAutoSubtitles(act, on)
            redraw?.run()
        })
        val s = AutoSubtitles.summary(act)
        val problem = s.optString("problem")
        val text: String = when {
            !JellyfinMediaSetup.isAutoSubtitles(act) -> ""
            problem.isNotEmpty() -> I18n.tr(problem)
            s.optInt("added") == 0 -> I18n.tr("Waiting for the first titles. Subtitles come from the Stremio & Nuvio addon, which must be turned on.")
            else -> I18n.tr("Subtitles added:") + " " + s.optInt("added") + " · " + I18n.tr("titles:") + " " + s.optInt("titles") +
                "\n" + I18n.tr("Last:") + " " + s.optString("last")
        }
        if (text.isNotEmpty()) {
            card.addView(kit.caption(text, 6).apply {
                setTextColor(if (problem.isNotEmpty()) AppTheme.danger() else AppTheme.textSecondary())
            })
        }
        if (JellyfinMediaSetup.isAutoSubtitles(act)) {
            card.addView(UiKit.outline(act, buttonLabel("LOOK AGAIN NOW")) {
                kit.runBg { AutoSubtitles.retryAll(act) }
                kit.toast(I18n.tr("Looking for subtitles in the background."), false)
            }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        }
    }

    private fun drawIntro(card: LinearLayout) {
        card.removeAllViews()
        card.addView(kit.switchRow(
            "Skip intros",
            "Finds the intro of every episode when it is added; Jellyfin's apps then show a Skip intro button. Uses the open-source Intro Skipper plugin, installed and set up by the app.",
            JellyfinMediaSetup.isIntroSkip(act),
        ) { _, on ->
            JellyfinMediaSetup.setIntroSkip(act, on)
            redraw?.run()
        })
        val st = JellyfinMediaSetup.introStatus(act)
        if (st.isNotEmpty()) {
            val t: TextView = kit.caption(I18n.tr(st), 6)
            if (st.startsWith("Could not")) t.setTextColor(AppTheme.danger())
            card.addView(t)
        }
    }
}
