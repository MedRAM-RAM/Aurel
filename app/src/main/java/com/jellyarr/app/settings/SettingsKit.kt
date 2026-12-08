package com.jellyarr.app.settings

import com.jellyarr.app.Retheme
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.UiKit
import com.jellyarr.app.UiStyle
import com.termux.R
import java.util.Locale
import java.util.concurrent.Executors

/** The building blocks every settings section uses: section headers, cards, switch rows, text settings, copy rows. */
class SettingsKit(@JvmField val act: Activity) {

    fun dp(v: Int): Int = UiKit.dp(act, v.toFloat())

    val isUiAlive: Boolean get() = !act.isFinishing && !act.isDestroyed

    /** Runs [r] off the UI thread. */
    fun runBg(r: Runnable) {
        BG.execute(r)
    }

    fun ui(r: Runnable) = act.runOnUiThread(r)

    fun toast(text: String, long: Boolean = true) =
        Toast.makeText(act, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    /** Shows a dialog unless the activity is finishing. */
    fun safeShow(d: Dialog?): Boolean {
        if (d == null || !isUiAlive) return false
        return try {
            d.show()
            true
        } catch (t: Throwable) {
            Log.w("SettingsKit", "dialog show failed: " + t.message)
            false
        }
    }

    fun applyDialogWindow(d: Dialog, widthFraction: Float) {
        val w = d.window ?: return
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.setDimAmount(if (AppTheme.isDark()) 0.85f else 0.5f)
        val lp = WindowManager.LayoutParams()
        lp.copyFrom(w.attributes)
        lp.width = (act.resources.displayMetrics.widthPixels * widthFraction).toInt()
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        w.attributes = lp
    }

    fun sectionCard(): LinearLayout = UiKit.card(act)

    fun sectionHeader(title: String): TextView = TextView(act).apply {
        text = title
        textSize = 11f
        typeface = UiKit.BOLD
        letterSpacing = 0.08f
        setTextColor(AppTheme.textMuted())
        setPaddingRelative(dp(4), dp(6), 0, dp(6))
    }

    fun divider(): View = View(act).apply {
        setBackgroundColor(AppTheme.outline())
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(10)
            bottomMargin = dp(10)
        }
    }

    /** Bold sub-heading inside a card. */
    fun subtitle(text: String): TextView = UiKit.text(act, I18n.tr(text), 13.5f, AppTheme.text(), UiKit.BOLD)

    fun caption(text: CharSequence, top: Int = 0, bottom: Int = 0): TextView =
        UiKit.caption(act, text).apply { setPadding(0, dp(top), 0, dp(bottom)) }

    /** Title + hint on the start side, switch on the end side (correct in LTR and RTL). */
    fun switchRow(title: String, hint: String?, checked: Boolean, l: CompoundButton.OnCheckedChangeListener): LinearLayout {
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(8), 0, dp(8))
        val text = UiKit.column(act)
        text.addView(UiKit.text(act, I18n.tr(title), 13.5f, AppTheme.text(), UiKit.BOLD))
        if (!hint.isNullOrEmpty()) {
            text.addView(UiKit.caption(act, I18n.tr(hint)).apply { setPaddingRelative(0, dp(2), dp(8), 0) })
        }
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = UiStyle.newSwitch(act)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener(l)
        row.addView(sw)
        return row
    }

    /**
     * A titled text field with SAVE (optionally multi-line or masked); [saver] returns false for invalid input.
     * With [tester], a TEST button runs it on what is typed (off the UI thread) and shows the verdict
     * (a verdict starting with "OK" is a success).
     */
    @JvmOverloads
    fun textSetting(
        card: LinearLayout, title: String, hint: String,
        getter: () -> String?, saver: (String) -> Boolean,
        multiline: Boolean = false, secret: Boolean = false, savedToast: String = "Saved.",
        tester: ((String) -> String)? = null,
    ) {
        card.addView(UiKit.text(act, I18n.tr(title), 12.5f, AppTheme.text(), UiKit.MEDIUM).apply { setPadding(0, dp(12), 0, dp(2)) })
        val input = EditText(act).apply {
            setText(getter())
            setTextColor(AppTheme.text())
            textSize = 12.5f
            textDirection = View.TEXT_DIRECTION_LTR
            if (multiline) {
                isSingleLine = false
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
            } else {
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
            }
        }
        card.addView(input, LinearLayout.LayoutParams(-1, -2))
        val save = UiKit.tonal(act, buttonLabel("SAVE"), null).apply {
            textSize = 11f
            setPadding(dp(12), 0, dp(12), 0)
        }
        val verdict = UiKit.caption(act, "").apply { visibility = View.GONE }
        val row = UiKit.row(act).apply { gravity = Gravity.END }
        if (tester != null) {
            val test = UiKit.outline(act, buttonLabel("TEST"), null).apply {
                textSize = 11f
                setPadding(dp(12), 0, dp(12), 0)
            }
            test.setOnClickListener {
                val typed = input.text.toString()
                test.isEnabled = false
                verdict.visibility = View.VISIBLE
                verdict.setTextColor(AppTheme.textMuted())
                verdict.text = I18n.tr("Testing…")
                runBg {
                    val r = tester(typed)
                    ui {
                        test.isEnabled = true
                        verdict.text = I18n.tr(r)
                        verdict.setTextColor(if (r.startsWith("OK")) AppTheme.success() else AppTheme.danger())
                    }
                }
            }
            row.addView(test, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        }
        row.addView(save, LinearLayout.LayoutParams(-2, dp(34)))
        card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        card.addView(verdict)
        val dirty = UiStyle.bindDirty(save, input) { getter() ?: "" }
        save.setOnClickListener {
            if (!saver(input.text.toString())) {
                toast(I18n.tr("Invalid value. Check the address or key and try again."))
                return@setOnClickListener
            }
            input.setText(getter())
            dirty.run()
            toast(I18n.tr(savedToast))
        }
        card.addView(UiKit.caption(act, I18n.tr(hint)).apply { setPadding(0, dp(2), 0, dp(4)) })
    }

    /** A value (optionally with a small label badge) and a copy button. */
    fun copyRow(label: String?, value: String, mono: Boolean, copyLabel: String, copyValue: String): View {
        val row = UiKit.row(act)
        row.setPadding(0, dp(2), 0, dp(2))
        if (!label.isNullOrEmpty()) {
            val b = UiKit.text(act, label, 10.5f, AppTheme.onAccentContainer(), UiKit.BOLD).apply {
                isAllCaps = true
                isSingleLine = true
                setPadding(dp(8), dp(2), dp(8), dp(2))
                background = UiKit.shape(act, AppTheme.accentContainer(), 0, UiKit.R_PILL)
            }
            row.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        val v = UiKit.text(act, value, if (mono) 12.5f else 13f, AppTheme.text(), if (mono) Typeface.MONOSPACE else null).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            if (mono) textDirection = View.TEXT_DIRECTION_LTR
        }
        row.addView(v, LinearLayout.LayoutParams(0, -2, 1f))
        val copy = ImageView(act).apply {
            setImageResource(R.drawable.ic_copy)
            Retheme.tint(this) { AppTheme.textSecondary() }
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = UiKit.rowRipple(act)
            contentDescription = I18n.tr("Copy")
            setOnClickListener { copyToClipboard(copyLabel, copyValue) }
        }
        row.addView(copy, LinearLayout.LayoutParams(dp(36), dp(36)))
        return row
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(I18n.tr("Copied $label to clipboard"), false)
    }

    /** Selectable monospace text in a dialog (reports, logs). */
    fun showTextDialog(title: String, text: String) {
        val tv = UiKit.mono(act, text).apply {
            setTextIsSelectable(true)
            textDirection = View.TEXT_DIRECTION_LTR
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val sv = ScrollView(act).apply { addView(tv) }
        AlertDialog.Builder(act).setTitle(title).setView(sv).setPositiveButton(I18n.tr("OK"), null).show()
    }


    /** "Label ........ value" on one line. */
    fun specRow(label: String, value: String): View {
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(4), 0, dp(4))
        row.addView(UiKit.text(act, label, 13f, AppTheme.textSecondary(), null), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(UiKit.text(act, value, 13f, AppTheme.text(), UiKit.BOLD))
        return row
    }

    /** Title and hint on the start side, [action] on the end side. */
    fun actionRow(title: String, hint: String, action: View, actionWidthDp: Int): View {
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(4), 0, dp(2))
        val texts = UiKit.column(act)
        texts.addView(UiKit.text(act, title, 13f, AppTheme.text(), UiKit.BOLD))
        texts.addView(UiKit.text(act, hint, 10.5f, AppTheme.textMuted(), null).apply { setPadding(0, dp(1), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(action, LinearLayout.LayoutParams(dp(actionWidthDp), dp(32)))
        return row
    }

    companion object {
        private val BG = Executors.newCachedThreadPool()

        private val ACRONYMS = setOf(
            "OK", "API", "URL", "URLS", "LAN", "IP", "UI", "PIN", "DB", "TV", "USB", "OTG", "OTA", "SHA", "HTTP",
            "CPU", "GPU", "RAM", "ID", "AAC", "NEON", "TXT", "VPN", "TMDB", "JF", "SAF", "POSIX",
            "KB", "MB", "GB", "TB", "SQL", "DNS", "SMB", "NFS", "SSL", "TLS",
        )
        private val SMALL_WORDS = setOf("a", "an", "and", "as", "at", "by", "for", "in", "of", "on", "or", "the", "to", "vs")

        /**
         * Button text: the translation when there is one, else an ALL-CAPS label in title case
         * ("SIGN IN WITH A CODE" -> "Sign in with a Code"), keeping acronyms.
         */
        @JvmStatic
        fun buttonLabel(label: String?): String? {
            if (label == null) return null
            val tr = I18n.tr(label)
            if (tr != null && tr != label) return tr
            if (label != label.uppercase(Locale.ROOT) || !label.any { it in 'A'..'Z' }) return label
            return label.split(" ").mapIndexed { i, w ->
                val core = w.replace(Regex("[^A-Za-z0-9]"), "")
                val lower = w.lowercase(Locale.ROOT)
                when {
                    core.isEmpty() || core in ACRONYMS || core.any { it.isDigit() } || w.startsWith(".") -> w
                    i > 0 && lower in SMALL_WORDS -> lower
                    else -> {
                        val k = lower.indexOfFirst { it.isLetter() }.let { if (it < 0) lower.length else it }
                        lower.substring(0, k) + (if (k < lower.length) lower[k].uppercaseChar() + lower.substring(k + 1) else "")
                    }
                }
            }.joinToString(" ")
        }
    }
}
