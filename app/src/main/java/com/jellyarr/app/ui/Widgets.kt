package com.jellyarr.app.ui

import com.jellyarr.app.Retheme
import com.jellyarr.app.ThemedGradient
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.UiKit
import com.jellyarr.app.UiTheme
import com.jellyarr.app.settings.SettingsKit
import java.io.File

/**
 * The app's classic View widgets, shared by the activity and the Kotlin screens: themed buttons, rounded
 * backgrounds, the standard dialog (title, subtitle, content, actions) and a few helpers.
 */
object Widgets {
    private fun dp(c: Context, v: Int) = UiKit.dp(c, v.toFloat())

    @JvmStatic
    fun withAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /**
     * Maps a caller's (fill, text) colours to the theme: {fill, text, stroke, strokeWidthPx}. Neutral fills become
     * outlined (or tonal for accent text), containers / translucent fills keep their text colour, filled buttons
     * get a readable label.
     */
    private fun resolve(c: Context, bgIn: Int, fgIn: Int): IntArray {
        var bg = bgIn
        var fg = fgIn
        if (bg == Color.WHITE) bg = AppTheme.accent() // legacy "primary" white button
        if (bg == Color.BLACK) bg = AppTheme.card()
        if (fg == Color.WHITE) fg = AppTheme.text()
        if (fg == Color.BLACK) fg = AppTheme.onAccent()
        val neutral = bg == AppTheme.card() || bg == AppTheme.inner() || bg == AppTheme.bg() ||
            bg == AppTheme.outline() || bg == Color.TRANSPARENT
        val container = bg == AppTheme.accentContainer() || bg == AppTheme.dangerContainer() ||
            bg == AppTheme.successContainer() || bg == AppTheme.warningContainer()
        return when {
            neutral && fg == AppTheme.accent() -> intArrayOf(AppTheme.accentContainer(), AppTheme.onAccentContainer(), 0, 0)
            neutral -> intArrayOf(Color.TRANSPARENT, fg, AppTheme.outlineStrong(), maxOf(1, dp(c, 1)))
            container || Color.alpha(bg) < 255 -> intArrayOf(bg, fg, 0, 0)
            else -> intArrayOf(bg, AppTheme.contrastOn(bg), 0, 0)
        }
    }

    /** Button shape shared with UiKit: 12dp radius, ripple masked to the full shape (outlined buttons included). */
    @JvmStatic
    fun buttonBackground(c: Context, fill: Int, stroke: Int, strokeWidthPx: Int, rippleColor: Int): Drawable {
        val r = UiKit.dp(c, AppTheme.radius(UiKit.R_INNER.toFloat())).toFloat()
        val shape = ThemedGradient().apply {
            setColor(fill)
            cornerRadius = r
            if (strokeWidthPx > 0) setStroke(strokeWidthPx, stroke)
        }
        val mask = ThemedGradient().apply {
            setColor(AppTheme.text())
            cornerRadius = r
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), shape, mask)
    }

    @JvmStatic
    fun applyColors(b: Button, bg: Int, fg: Int) {
        val st = resolve(b.context, bg, fg)
        b.setTextColor(st[1])
        b.background = buttonBackground(b.context, st[0], st[2], st[3], withAlpha(st[1], 40))
    }

    /** A slight press-down scale; never swallows the click. */
    @JvmStatic
    fun attachPressMotion(b: View) {
        b.setOnTouchListener { v, e ->
            if (!v.isEnabled) return@setOnTouchListener false
            when (e.action) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(70)
                    .setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(140)
                    .setInterpolator(OvershootInterpolator(1.6f)).start()
            }
            false
        }
    }

    @JvmStatic
    fun baseMetrics(b: Button, sizeSp: Float, letterSpacing: Float) {
        b.textSize = sizeSp
        b.letterSpacing = letterSpacing
        b.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        b.minHeight = 0
        b.minimumHeight = 0
        b.minWidth = 0
        b.minimumWidth = 0
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        b.stateListAnimator = null
    }

    /** Full-width 40dp button; [bg] / [fg] go through the theme mapping (neutral fill = outlined...). */
    @JvmStatic
    fun button(c: Context, text: String, bg: Int, fg: Int): Button = Button(c).apply {
        this.text = SettingsKit.buttonLabel(text)
        isAllCaps = false
        baseMetrics(this, 12f, 0.02f)
        setPadding(dp(c, 14), 0, dp(c, 14), 0)
        applyColors(this, bg, fg)
        layoutParams = LinearLayout.LayoutParams(-1, dp(c, 40)).apply { topMargin = dp(c, 6) }
        attachPressMotion(this)
    }

    @JvmStatic
    fun outlineButton(c: Context, text: String, outlineColor: Int, textColor: Int): Button = Button(c).apply {
        this.text = SettingsKit.buttonLabel(text)
        isAllCaps = false
        baseMetrics(this, 11.5f, 0.02f)
        setPadding(dp(c, 14), 0, dp(c, 14), 0)
        applyOutline(this, outlineColor, textColor)
        layoutParams = LinearLayout.LayoutParams(-1, dp(c, 36))
        attachPressMotion(this)
    }

    @JvmStatic
    fun applyOutline(b: Button, outlineIn: Int, textIn: Int) {
        val outline = if (outlineIn == Color.WHITE) AppTheme.outlineStrong() else outlineIn
        val text = if (textIn == Color.WHITE) AppTheme.text() else textIn
        b.setTextColor(text)
        b.background = buttonBackground(b.context, Color.TRANSPARENT, outline, maxOf(1, dp(b.context, 1)), withAlpha(outline, 60))
    }

    @JvmStatic
    fun applyStyle(b: Button?, text: String, bg: Int, fg: Int, enabled: Boolean) {
        if (b == null) return
        b.text = SettingsKit.buttonLabel(text)
        b.isEnabled = enabled
        b.alpha = 1f
        b.isAllCaps = false
        baseMetrics(b, 13.5f, 0.01f)
        b.typeface = UiKit.BOLD
        b.setPadding(0, 0, 0, 0)
        applyColors(b, bg, fg)
    }

    @JvmStatic
    fun rounded(c: Context, color: Int, radius: Int): GradientDrawable = ThemedGradient().apply {
        setColor(UiTheme.normalizeFill(color))
        cornerRadius = UiTheme.normalizeRadius(radius, c.resources.displayMetrics.density)
    }

    @JvmStatic
    fun roundedBordered(c: Context, bg: Int, border: Int, strokeWidthPx: Int, radius: Int): GradientDrawable =
        ThemedGradient().apply {
            setColor(UiTheme.normalizeFill(bg))
            setStroke(strokeWidthPx, UiTheme.normalizeBorder(border))
            cornerRadius = UiTheme.normalizeRadius(radius, c.resources.displayMetrics.density)
        }

    /** A plain card around [content] (the old collapsible cards are always open). */
    @JvmStatic
    fun card(c: Context, content: View): LinearLayout = UiKit.card(c).apply {
        setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16))
        content.visibility = View.VISIBLE
        addView(content)
    }

    @JvmStatic
    fun applyDialogWindow(d: Dialog, widthFraction: Float) {
        val w = d.window ?: return
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.setDimAmount(if (AppTheme.isDark()) 0.85f else 0.5f)
        val lp = WindowManager.LayoutParams()
        lp.copyFrom(w.attributes)
        lp.width = (d.context.resources.displayMetrics.widthPixels * widthFraction).toInt()
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        w.attributes = lp
    }

    /** Shows [d] unless the activity is finishing (avoids WindowManager$BadTokenException). */
    @JvmStatic
    fun safeShow(act: Activity, d: Dialog?): Boolean {
        if (d == null || act.isFinishing || act.isDestroyed) return false
        return try {
            d.show()
            true
        } catch (t: Throwable) {
            Log.w("Widgets", "dialog show failed: " + t.message)
            false
        }
    }

    /**
     * The app's standard dialog: title, optional subtitle and content, then actions at the end
     * (secondary outlined, primary filled in [posColor] or the accent).
     */
    @JvmStatic
    fun dialog(
        act: Activity, title: String, subtitle: String?, content: View?,
        posText: String?, posColor: Int, onPos: Runnable?, negText: String?, onNeg: Runnable?,
    ): Dialog {
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = UiKit.column(act)
        root.setPadding(dp(act, 20), dp(act, 20), dp(act, 20), dp(act, 16))
        root.background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
        root.addView(UiKit.title(act, title))
        if (!subtitle.isNullOrEmpty()) {
            root.addView(UiKit.caption(act, subtitle).apply { setPadding(0, dp(act, 4), 0, 0) })
        }
        if (content != null) {
            val clp = when (val given = content.layoutParams) {
                is LinearLayout.LayoutParams -> given
                null -> LinearLayout.LayoutParams(-1, -2)
                else -> LinearLayout.LayoutParams(given)
            }
            clp.topMargin = maxOf(clp.topMargin, dp(act, 14))
            root.addView(content, clp)
        }
        val row = UiKit.row(act)
        row.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(act, 18) }
        if (negText != null) {
            val neg = UiKit.outline(act, SettingsKit.buttonLabel(negText)) {
                d.dismiss()
                onNeg?.run()
            }
            neg.textSize = 13f
            row.addView(neg, LinearLayout.LayoutParams(-2, dp(act, 40)))
        }
        if (posText != null) {
            val fill = if (posColor == 0) AppTheme.accent() else posColor
            val pos = UiKit.button(act, SettingsKit.buttonLabel(posText), fill, AppTheme.contrastOn(fill), 0) {
                d.dismiss()
                onPos?.run()
            }
            pos.textSize = 13f
            row.addView(pos, LinearLayout.LayoutParams(-2, dp(act, 40)).apply { if (negText != null) marginStart = dp(act, 8) })
        }
        if (negText != null || posText != null) root.addView(row)
        d.setContentView(I18n.attach(root))
        applyDialogWindow(d, 0.90f)
        safeShow(act, d)
        return d
    }

    /** [content] in a scrolling dialog with CLOSE. */
    @JvmStatic
    fun dialogWithView(act: Activity, title: String, content: View) {
        (content.parent as? ViewGroup)?.removeView(content)
        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            setPadding(0, dp(act, 4), 0, 0)
            addView(content)
        }
        dialog(act, title, null, scroll, "CLOSE", AppTheme.accent(), null, null, null)
    }

    /** Section label inside a dialog sheet (overline with the 16dp section gap above). */
    @JvmStatic
    fun sheetLabel(c: Context, text: String): TextView = UiKit.overline(c, text).apply { setPadding(0, dp(c, 16), 0, dp(c, 6)) }

    /** Key / value line inside an inset box; returns the value view so it can be updated later. */
    @JvmStatic
    fun kv(parent: LinearLayout, key: String, value: String, mono: Boolean): TextView {
        val c = parent.context
        val r = UiKit.row(c)
        r.setPadding(0, dp(c, 3), 0, dp(c, 3))
        r.addView(UiKit.caption(c, key), LinearLayout.LayoutParams(0, -2, 1f))
        val v = UiKit.text(c, value, 13f, AppTheme.text(), if (mono) android.graphics.Typeface.MONOSPACE else UiKit.MEDIUM)
        r.addView(v)
        parent.addView(r)
        return v
    }

    /** One value (URL, key, login) with an optional small label pill and a copy button. */
    @JvmStatic
    fun copyRow(c: Context, label: String?, value: String, mono: Boolean, copyLabel: String, copyValue: String): View {
        val row = UiKit.row(c)
        row.setPadding(0, dp(c, 2), 0, dp(c, 2))
        if (!label.isNullOrEmpty()) {
            row.addView(UiKit.text(c, label, 10.5f, AppTheme.onAccentContainer(), UiKit.BOLD).apply {
                isAllCaps = true
                isSingleLine = true
                setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 2))
                background = UiKit.shape(c, AppTheme.accentContainer(), 0, UiKit.R_PILL)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(c, 8) })
        }
        row.addView(UiKit.text(c, value, if (mono) 12.5f else 13f, AppTheme.text(), if (mono) android.graphics.Typeface.MONOSPACE else null).apply {
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            if (mono) textDirection = View.TEXT_DIRECTION_LTR
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(android.widget.ImageView(c).apply {
            setImageResource(com.termux.R.drawable.ic_copy)
            Retheme.tint(this) { AppTheme.textSecondary() }
            setPadding(dp(c, 9), dp(c, 9), dp(c, 9), dp(c, 9))
            background = UiKit.rowRipple(c)
            contentDescription = "Copy"
            setOnClickListener { copy(c, copyLabel, copyValue) }
        }, LinearLayout.LayoutParams(dp(c, 36), dp(c, 36)))
        return row
    }

    /** Copies [text] and says so. */
    @JvmStatic
    fun copy(c: Context, label: String, text: String) {
        val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        android.widget.Toast.makeText(c, I18n.tr("Copied $label to clipboard"), android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Compact "✕" icon button that dismisses [d]. */
    @JvmStatic
    fun closeButton(d: Dialog): View = UiKit.text(d.context, "✕", 16f, AppTheme.textSecondary(), UiKit.MEDIUM).apply {
        gravity = Gravity.CENTER
        contentDescription = "Close"
        isClickable = true
        isFocusable = true
        background = UiKit.rowRipple(context)
        setOnClickListener { d.dismiss() }
        layoutParams = LinearLayout.LayoutParams(dp(context, 36), dp(context, 36))
    }

    /** Size of a folder of the app (links and media folders are not followed). */
    @JvmStatic
    fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0
        fun isLink(f: File) = Build.VERSION.SDK_INT >= 26 && runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)
        fun isMedia(p: String) = p.startsWith("/storage") || p.startsWith("/mnt") || p.contains("/JellyarrMedia") || p.contains("/FishbowlMedia")
        if (isLink(dir)) return 0
        if (dir.isFile) return dir.length()
        if (isMedia(dir.absolutePath)) return 0
        var size = 0L
        for (f in dir.listFiles() ?: return 0) {
            if (isLink(f) || isMedia(f.absolutePath) || f.name == "storage" || f.name == "JellyarrMedia") continue
            size += if (f.isFile) f.length() else if (f.isDirectory) dirSize(f) else 0
        }
        return size
    }
}
