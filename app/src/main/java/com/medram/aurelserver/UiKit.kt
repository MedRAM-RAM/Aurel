package com.medram.aurelserver

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.Spanned
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.DynamicDrawableSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.termux.R

/**
 * Shared design system for every screen (Material 3 roles from [AppTheme]).
 *
 * Scale: page gutter 16dp, card padding 16dp, gap 12dp; radii 16 (cards / dialogs), 12 (inner boxes,
 * inputs, buttons), full (chips / pills). Type: display 22sp, title 17sp, subtitle 14sp, body 13.5sp,
 * caption 12sp, overline 11sp. Monospace only for paths, keys and URLs.
 */
object UiKit {

    const val R_CARD = 16
    const val R_INNER = 12
    const val R_PILL = 999

    /** Button corner radius: the pill of the Compose screens. */
    const val BTN_R = 22

    @JvmField val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /**
     * A real bold face. Typeface.create("sans-serif-medium", BOLD) asks for bold on a family that has none, so the
     * text engine fakes it; with mixed Arabic and Latin text that made the last Latin letter draw as a wrong (Arabic)
     * glyph ("English" showed as "Englis" plus an Arabic letter). Weight 700 picks the font's own bold files.
     */
    @JvmField val BOLD: Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 700, false) else Typeface.create("sans-serif", Typeface.BOLD)

    @JvmStatic
    fun dp(c: Context, v: Float): Int =
        Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.resources.displayMetrics))

    private fun dpi(c: Context, v: Int): Int = dp(c, v.toFloat())

    // ------------------------------------------------------------------ backgrounds

    @JvmStatic
    fun shape(c: Context, fill: Int, stroke: Int, radiusDp: Int): GradientDrawable {
        val g = ThemedGradient()
        g.setColor(fill)
        // Corners follow Settings > Appearance > Corners; pills stay pills.
        g.cornerRadius = (if (radiusDp >= R_PILL) dpi(c, 200) else dp(c, AppTheme.radius(radiusDp.toFloat()))).toFloat()
        if (stroke != 0) g.setStroke(maxOf(1, dpi(c, 1)), stroke)
        return g
    }

    /** Shape with a touch ripple. */
    @JvmStatic
    fun pressable(c: Context, fill: Int, stroke: Int, radiusDp: Int): Drawable {
        val base = shape(c, fill, stroke, radiusDp)
        val mask = shape(c, -0x1, 0, radiusDp)
        return RippleDrawable(ColorStateList.valueOf(AppTheme.withAlpha(AppTheme.text(), 0x22)), base, mask)
    }

    /** Transparent ripple for list rows. */
    @JvmStatic
    fun rowRipple(c: Context): Drawable {
        val mask = shape(c, -0x1, 0, R_INNER)
        return RippleDrawable(ColorStateList.valueOf(AppTheme.withAlpha(AppTheme.text(), 0x18)), null, mask)
    }

    // ------------------------------------------------------------------ containers

    @JvmStatic
    fun column(c: Context): LinearLayout = LinearLayout(c).also { it.orientation = LinearLayout.VERTICAL }

    @JvmStatic
    fun row(c: Context): LinearLayout = LinearLayout(c).also {
        it.orientation = LinearLayout.HORIZONTAL
        it.gravity = Gravity.CENTER_VERTICAL
    }

    /** Elevated surface card with 16dp padding and a 12dp gap below. */
    @JvmStatic
    fun card(c: Context): LinearLayout {
        val l = column(c)
        l.setPadding(dpi(c, 16), dpi(c, 14), dpi(c, 16), dpi(c, 14))
        l.background = shape(c, AppTheme.card(), AppTheme.outline(), R_CARD)
        l.layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dpi(c, 12) }
        return l
    }

    /** Recessed inner box (stats, code, file info). */
    @JvmStatic
    fun inset(c: Context): LinearLayout {
        val l = column(c)
        l.setPadding(dpi(c, 12), dpi(c, 10), dpi(c, 12), dpi(c, 10))
        l.background = shape(c, AppTheme.inner(), 0, R_INNER)
        return l
    }

    @JvmStatic
    fun divider(c: Context): View {
        val v = View(c)
        v.setBackgroundColor(AppTheme.outline())
        v.layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dpi(c, 1))).also {
            it.topMargin = dpi(c, 8)
            it.bottomMargin = dpi(c, 8)
        }
        return v
    }

    @JvmStatic
    fun space(c: Context, heightDp: Int): View = View(c).also { it.layoutParams = LinearLayout.LayoutParams(1, dpi(c, heightDp)) }

    // ------------------------------------------------------------------ text

    @JvmStatic
    fun text(c: Context, s: CharSequence?, sp: Float, color: Int, tf: Typeface?): TextView {
        val t = TextView(c)
        t.text = s
        t.textSize = sp
        t.setTextColor(color)
        if (tf != null) t.typeface = tf
        t.includeFontPadding = true
        return t
    }

    @JvmStatic
    fun display(c: Context, s: CharSequence?): TextView {
        val t = text(c, s, 22f, AppTheme.text(), BOLD)
        if (!I18n.isArabic()) t.letterSpacing = -0.01f
        return t
    }

    @JvmStatic fun title(c: Context, s: CharSequence?): TextView = text(c, s, 17f, AppTheme.text(), BOLD)

    @JvmStatic fun subtitle(c: Context, s: CharSequence?): TextView = text(c, s, 14f, AppTheme.text(), MEDIUM)

    @JvmStatic
    fun body(c: Context, s: CharSequence?): TextView {
        val t = text(c, s, 13.5f, AppTheme.textSecondary(), null)
        t.setLineSpacing(0f, 1.15f)
        return t
    }

    @JvmStatic fun caption(c: Context, s: CharSequence?): TextView = text(c, s, 12f, AppTheme.textMuted(), null)

    /** Small uppercase section header. */
    @JvmStatic
    fun overline(c: Context, s: CharSequence?): TextView {
        val t = text(c, s, 11f, AppTheme.textMuted(), BOLD)
        if (!I18n.isArabic()) t.letterSpacing = 0.08f // spacing breaks the joining of Arabic letters
        t.isAllCaps = true
        t.setPadding(0, dpi(c, 4), 0, dpi(c, 8))
        return t
    }

    @JvmStatic
    fun mono(c: Context, s: CharSequence?): TextView {
        val t = text(c, s, 12f, AppTheme.text(), Typeface.MONOSPACE)
        t.setTextIsSelectable(true)
        return t
    }

    @JvmStatic
    fun singleLine(t: TextView): TextView {
        t.isSingleLine = true
        t.ellipsize = TextUtils.TruncateAt.END
        return t
    }

    // ------------------------------------------------------------------ controls

    /** Filled primary button (accent). */
    @JvmStatic
    fun primary(c: Context, label: CharSequence?, l: View.OnClickListener?): Button =
        button(c, label, AppTheme.accent(), AppTheme.onAccent(), 0, l)

    /** Tonal button (accent container). */
    @JvmStatic
    fun tonal(c: Context, label: CharSequence?, l: View.OnClickListener?): Button =
        button(c, label, AppTheme.accentContainer(), AppTheme.onAccentContainer(), 0, l)

    /** Outlined secondary button. */
    @JvmStatic
    fun outline(c: Context, label: CharSequence?, l: View.OnClickListener?): Button =
        button(c, label, AppTheme.card(), AppTheme.text(), AppTheme.outlineStrong(), l)

    /** Destructive outlined button. */
    @JvmStatic
    fun danger(c: Context, label: CharSequence?, l: View.OnClickListener?): Button =
        button(c, label, AppTheme.card(), AppTheme.danger(), AppTheme.withAlpha(AppTheme.danger(), 0x99), l)

    @JvmStatic
    fun button(c: Context, label: CharSequence?, fill: Int, fg: Int, stroke: Int, l: View.OnClickListener?): Button =
        style(Button(c), label, fill, fg, stroke, l)

    private fun <B : Button> style(b: B, label: CharSequence?, fill: Int, fg: Int, stroke: Int, l: View.OnClickListener?): B {
        val c = b.context
        b.text = label
        b.isAllCaps = false
        b.textSize = 14f
        b.typeface = BOLD
        // Disabled buttons look disabled on their own (callers no longer need to fade them by hand).
        b.setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(AppTheme.withAlpha(fg, 0x70), fg),
            ),
        )
        b.minHeight = dpi(c, 44)
        b.minimumHeight = dpi(c, 44)
        b.minWidth = 0
        b.minimumWidth = 0
        b.setPadding(dpi(c, 14), 0, dpi(c, 14), 0)
        b.isSingleLine = true
        b.ellipsize = TextUtils.TruncateAt.END
        val bg = StateListDrawable()
        bg.addState(
            intArrayOf(-android.R.attr.state_enabled),
            shape(
                c,
                if (fill == AppTheme.card()) fill else AppTheme.mix(AppTheme.card(), fill, 0.45f),
                if (stroke == 0) 0 else AppTheme.withAlpha(stroke, 0x60),
                BTN_R,
            ),
        )
        bg.addState(intArrayOf(), pressable(c, fill, stroke, BTN_R))
        b.background = bg
        b.stateListAnimator = null
        if (l != null) b.setOnClickListener(l)
        return b
    }

    /**
     * Icon button: the icon alone (the label is the accessible name and the long-press tooltip), or the icon beside a
     * short label when [showLabel]. Fill / text colours as for [button]. [mirror] flips the icon in
     * right-to-left layouts (arrows).
     */
    @JvmStatic
    fun icon(
        c: Context, iconRes: Int, label: CharSequence?, showLabel: Boolean,
        fill: Int, fg: Int, stroke: Int, mirror: Boolean, l: View.OnClickListener?,
    ): IconButton {
        val b = style(IconButton(c, fg, mirror), "", fill, fg, stroke, l)
        b.set(iconRes, if (showLabel) label else "")
        if (!showLabel) {
            b.setPadding(0, 0, 0, 0)
            b.minWidth = dpi(c, 48)
            b.minimumWidth = dpi(c, 48)
        }
        b.setLabel(label)
        return b
    }

    /**
     * A button whose icon is part of its text (an image span), so the system draws it with the label, centred, in
     * either layout direction. The label is also its accessible name and tooltip.
     */
    class IconButton internal constructor(c: Context, private val fg: Int, private val mirror: Boolean) : Button(c) {

        /** Icon (before the text) and text; an empty text gives an icon-only button. */
        fun set(iconRes: Int, text: CharSequence?) {
            val d = context.resources.getDrawable(iconRes, null).mutate()
            d.setTint(fg)
            val size = dpi(context, 20)
            d.setBounds(0, 0, size, size)
            if (mirror) {
                d.isAutoMirrored = true
                d.layoutDirection = resources.configuration.layoutDirection
            }
            val sb = SpannableStringBuilder("￼")
            if (!text.isNullOrEmpty()) sb.append("  ").append(text)
            sb.setSpan(CenteredIconSpan(d), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setText(sb)
        }

        fun setLabel(label: CharSequence?) {
            contentDescription = label
            androidx.core.view.ViewCompat.setTooltipText(this, label)
        }
    }

    /** An inline icon centred on its text line. */
    private class CenteredIconSpan(private val d: Drawable) : DynamicDrawableSpan() {
        override fun getDrawable(): Drawable = d

        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
            d.bounds.width()

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            canvas.save()
            canvas.translate(x, top + (bottom - top - d.bounds.height()) / 2f)
            d.draw(canvas)
            canvas.restore()
        }
    }

    /** Icon-only outlined button (secondary actions). */
    @JvmStatic
    fun iconOutline(c: Context, iconRes: Int, label: CharSequence?, l: View.OnClickListener?): IconButton =
        icon(c, iconRes, label, false, AppTheme.card(), AppTheme.text(), AppTheme.outlineStrong(), false, l)

    /** Icon-only tonal button. */
    @JvmStatic
    fun iconTonal(c: Context, iconRes: Int, label: CharSequence?, l: View.OnClickListener?): IconButton =
        icon(c, iconRes, label, false, AppTheme.accentContainer(), AppTheme.onAccentContainer(), 0, false, l)

    /** Filled primary button with an icon and a short label. */
    @JvmStatic
    fun iconPrimary(c: Context, iconRes: Int, label: CharSequence?, l: View.OnClickListener?): IconButton =
        icon(c, iconRes, label, true, AppTheme.accent(), AppTheme.onAccent(), 0, false, l)

    /**
     * Action row: the main button takes the free width, the icon buttons after it are square (48 dp, the Android
     * touch-target minimum).
     */
    @JvmStatic
    fun actionRow(c: Context, main: View?, vararg icons: View): LinearLayout {
        val r = row(c)
        if (main != null) r.addView(main, LinearLayout.LayoutParams(0, dpi(c, 48), 1f))
        for ((i, v) in icons.withIndex()) {
            val lp = LinearLayout.LayoutParams(dpi(c, 48), dpi(c, 48))
            if (main != null || i > 0) lp.marginStart = dpi(c, 8)
            r.addView(v, lp)
        }
        r.layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dpi(c, 12) }
        return r
    }

    /** "More" as an icon (⋮): the same menu as [more]. */
    @JvmStatic
    fun moreIcon(c: Context, moreLabel: String?, labels: Array<String>, actions: Array<Runnable>): Button {
        val b = iconOutline(c, R.drawable.ic_more_vert, moreLabel, null)
        b.setOnClickListener { v -> showMenu(c, v, labels, actions) }
        return b
    }

    private fun showMenu(c: Context, v: View, labels: Array<String>, actions: Array<Runnable>) {
        val pm = PopupMenu(c, v)
        for ((i, label) in labels.withIndex()) {
            val danger = label.startsWith("!")
            val t = if (danger) label.substring(1) else label
            val ss = SpannableString(t)
            if (danger) ss.setSpan(ForegroundColorSpan(AppTheme.danger()), 0, t.length, 0)
            pm.menu.add(0, i, i, ss)
        }
        pm.setOnMenuItemClickListener { item ->
            actions[item.itemId].run()
            true
        }
        pm.show()
    }

    /** Equal-width button row; pass buttons in reading order. */
    @JvmStatic
    fun buttonRow(c: Context, vararg buttons: View): LinearLayout {
        val r = row(c)
        for ((i, b) in buttons.withIndex()) {
            val lp = LinearLayout.LayoutParams(0, dpi(c, 42), 1f)
            if (i > 0) lp.marginStart = dpi(c, 8)
            r.addView(b, lp)
        }
        r.layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dpi(c, 10) }
        return r
    }

    /**
     * "More" overflow button: opens a small menu with the secondary actions, so a screen shows one or two real
     * buttons instead of a pile of them. A label starting with "!" is a destructive action (shown in red).
     */
    @JvmStatic
    fun more(c: Context, moreLabel: String, labels: Array<String>, actions: Array<Runnable>): Button {
        val b = outline(c, "$moreLabel ⋯", null)
        b.setOnClickListener { v -> showMenu(c, v, labels, actions) }
        return b
    }

    /** Chip / segmented pill. */
    @JvmStatic
    fun chip(c: Context, label: CharSequence?, selected: Boolean): TextView {
        val t = text(c, label, 12.5f, 0, MEDIUM)
        t.gravity = Gravity.CENTER
        t.setPadding(dpi(c, 14), dpi(c, 7), dpi(c, 14), dpi(c, 7))
        styleChip(c, t, selected)
        return t
    }

    @JvmStatic
    fun styleChip(c: Context, t: TextView, selected: Boolean) {
        t.setTextColor(if (selected) AppTheme.onAccentContainer() else AppTheme.textSecondary())
        t.typeface = if (selected) BOLD else MEDIUM
        t.background = pressable(c, if (selected) AppTheme.accentContainer() else AppTheme.card(), if (selected) 0 else AppTheme.outline(), R_PILL)
    }

    /** One cell of a segmented section bar (equal widths, squared like the Downloads filter). */
    @JvmStatic
    fun segment(c: Context, label: CharSequence?, selected: Boolean): TextView {
        val t = text(c, label, 12.5f, 0, MEDIUM)
        t.gravity = Gravity.CENTER
        t.isSingleLine = true
        t.ellipsize = TextUtils.TruncateAt.END
        t.setPadding(dpi(c, 8), 0, dpi(c, 8), 0)
        styleSegment(c, t, selected)
        return t
    }

    @JvmStatic
    fun styleSegment(c: Context, t: TextView, selected: Boolean) {
        t.setTextColor(if (selected) AppTheme.onAccentContainer() else AppTheme.textSecondary())
        t.typeface = if (selected) BOLD else MEDIUM
        t.background = pressable(c, if (selected) AppTheme.accentContainer() else AppTheme.card(),
            if (selected) AppTheme.accent() else AppTheme.outline(), R_INNER)
    }

    /** Horizontally scrolling row of chips (tag the scroller so swipe gestures leave it alone). */
    @JvmStatic
    fun chipScroller(c: Context, chips: LinearLayout): HorizontalScrollView {
        val h = HorizontalScrollView(c)
        h.isHorizontalScrollBarEnabled = false
        h.overScrollMode = View.OVER_SCROLL_NEVER
        h.tag = "h-scroll"
        h.addView(chips)
        return h
    }

    @JvmStatic
    fun chipLp(c: Context): LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -2).also { it.marginEnd = dpi(c, 8) }

    /** Small status badge (dot + label). */
    @JvmStatic
    fun badge(c: Context, label: CharSequence?, color: Int): TextView {
        val t = text(c, "●  $label", 11f, color, BOLD)
        t.setPadding(dpi(c, 10), dpi(c, 4), dpi(c, 10), dpi(c, 4))
        t.background = shape(c, AppTheme.withAlpha(color, 0x22), 0, R_PILL)
        return t
    }

    @JvmStatic
    fun input(c: Context, hint: CharSequence?): EditText {
        val e = EditText(c)
        e.hint = hint
        e.isSingleLine = true
        e.textSize = 14f
        e.setTextColor(AppTheme.text())
        e.setHintTextColor(AppTheme.textMuted())
        e.setPadding(dpi(c, 14), dpi(c, 11), dpi(c, 14), dpi(c, 11))
        e.background = shape(c, AppTheme.inner(), AppTheme.outline(), R_INNER)
        return e
    }

    /** Thin progress bar (0..100). */
    @JvmStatic
    fun progress(c: Context, percent: Int, color: Int): View {
        val track = row(c)
        track.background = shape(c, AppTheme.inner(), 0, R_PILL)
        val p = percent.coerceIn(0, 100)
        val fill = View(c)
        fill.background = shape(c, color, 0, R_PILL)
        track.addView(fill, LinearLayout.LayoutParams(0, -1, maxOf(p.toFloat(), 0.001f)))
        track.addView(View(c), LinearLayout.LayoutParams(0, -1, maxOf((100 - p).toFloat(), 0.001f)))
        track.layoutParams = LinearLayout.LayoutParams(-1, dpi(c, 5)).also { it.topMargin = dpi(c, 6) }
        return track
    }

    // ------------------------------------------------------------------ states

    @JvmStatic
    fun loading(c: Context, message: CharSequence?): View {
        val l = column(c)
        l.gravity = Gravity.CENTER
        l.setPadding(0, dpi(c, 40), 0, dpi(c, 40))
        val pb = ProgressBar(c)
        pb.indeterminateTintList = ColorStateList.valueOf(AppTheme.accent())
        l.addView(pb, LinearLayout.LayoutParams(dpi(c, 32), dpi(c, 32)))
        val t = caption(c, message)
        t.gravity = Gravity.CENTER
        t.setPadding(0, dpi(c, 12), 0, 0)
        l.addView(t)
        return l
    }

    @JvmStatic
    fun empty(c: Context, titleText: CharSequence?, message: CharSequence?): View {
        val l = column(c)
        l.gravity = Gravity.CENTER
        l.setPadding(dpi(c, 24), dpi(c, 40), dpi(c, 24), dpi(c, 40))
        val t = subtitle(c, titleText)
        t.gravity = Gravity.CENTER
        l.addView(t)
        if (!message.isNullOrEmpty()) {
            val m = caption(c, message)
            m.gravity = Gravity.CENTER
            m.setPadding(0, dpi(c, 6), 0, 0)
            l.addView(m)
        }
        return l
    }

    /** Error / service-offline card with an optional retry action. */
    @JvmStatic
    fun error(c: Context, titleText: CharSequence?, message: CharSequence?, retryLabel: CharSequence?, retry: View.OnClickListener?): View {
        val l = column(c)
        l.setPadding(dpi(c, 16), dpi(c, 16), dpi(c, 16), dpi(c, 16))
        l.background = shape(c, AppTheme.dangerContainer(), 0, R_CARD)
        l.addView(text(c, titleText, 14.5f, AppTheme.text(), BOLD))
        if (!message.isNullOrEmpty()) {
            val m = body(c, message)
            m.setPadding(0, dpi(c, 4), 0, 0)
            l.addView(m)
        }
        if (retry != null) {
            val b = outline(c, retryLabel, retry)
            l.addView(b, LinearLayout.LayoutParams(-2, dpi(c, 40)).also { it.topMargin = dpi(c, 12) })
        }
        l.layoutParams = LinearLayout.LayoutParams(-1, -2).also {
            it.topMargin = dpi(c, 8)
            it.bottomMargin = dpi(c, 12)
        }
        return l
    }

    /** Label / value row for detail screens. */
    @JvmStatic
    fun kv(c: Context, key: CharSequence?, value: CharSequence?): View {
        val r = row(c)
        r.gravity = Gravity.TOP
        r.setPadding(0, dpi(c, 5), 0, dpi(c, 5))
        r.addView(caption(c, key), LinearLayout.LayoutParams(0, -2, 0.42f))
        val v = text(c, value, 13f, AppTheme.text(), null)
        v.gravity = Gravity.END
        r.addView(v, LinearLayout.LayoutParams(0, -2, 0.58f))
        return r
    }

    /** Standard page header: big title, one-line subtitle, optional trailing view. */
    @JvmStatic
    fun header(c: Context, titleText: CharSequence?, sub: CharSequence?, trailing: View?): LinearLayout {
        val r = row(c)
        r.setPadding(0, dpi(c, 4), 0, dpi(c, 12))
        val col = column(c)
        col.addView(display(c, titleText))
        if (!sub.isNullOrEmpty()) {
            val s = caption(c, sub)
            s.setPadding(0, dpi(c, 2), 0, 0)
            col.addView(s)
        }
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) r.addView(trailing)
        return r
    }

    /** Page padding (16dp gutter) applied to a root column. */
    @JvmStatic
    fun pagePadding(v: View) {
        val c = v.context
        v.setPadding(dpi(c, 16), dpi(c, 12), dpi(c, 16), dpi(c, 24))
    }

    @JvmStatic
    fun matchWrap(): ViewGroup.LayoutParams = ViewGroup.LayoutParams(-1, -2)
}
