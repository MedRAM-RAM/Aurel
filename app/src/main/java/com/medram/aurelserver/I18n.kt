package com.medram.aurelserver

import android.content.Context
import android.content.res.Configuration
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.json.JSONObject
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Runtime English -> Arabic localisation for the programmatic UI.
 *
 * The UI is built in code with English literals, so instead of thousands of R.string lookups the app
 * ships a dictionary (`assets/i18n_ar.json`: exact strings + templates with {0},{1} placeholders)
 * and this object translates text when it is shown:
 *  - [attach] translates a view tree, and keeps translating views added later and text
 *    that is changed later (via a TextWatcher), so dynamic status text is covered too;
 *  - [tr] translates a string directly (Toasts, AlertDialog texts).
 * Anything without a translation stays English. Language choice: System / English / Arabic.
 * [wrap] also sets the layout direction (RTL for Arabic).
 */
object I18n {
    const val LANG_SYSTEM = "system"
    const val LANG_EN = "en"
    const val LANG_AR = "ar"

    private const val PREFS = "fishbowl_settings"
    private const val KEY_LANG = "app_language"

    @Volatile private var arabic = false
    private var choice = LANG_SYSTEM
    private var loaded = false
    private val EXACT = HashMap<String, String>()
    private val TEMPLATES = ArrayList<Template>()
    private val CACHE = HashMap<String, String>()
    private val LATIN = Pattern.compile("[A-Za-z]{2,}")
    private val PLACEHOLDER = Pattern.compile("\\{(\\d+)\\}")

    private val HIER: MutableMap<View, Boolean> = Collections.synchronizedMap(WeakHashMap())
    private val WATCHED: MutableMap<View, Boolean> = Collections.synchronizedMap(WeakHashMap())
    private var guard = false

    private class Template(val pattern: Pattern, val ar: String, val prefix: String, val groups: Int)

    // ---- language choice -----------------------------------------------------------------

    /** Reads the saved language and (if Arabic) loads the dictionary. Cheap after the first call. */
    @JvmStatic
    @Synchronized
    fun init(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        var c = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LANG, LANG_SYSTEM)
        if (c != LANG_EN && c != LANG_AR) c = LANG_SYSTEM
        choice = c
        arabic = when (c) {
            LANG_AR -> true
            LANG_EN -> false
            else -> Locale.getDefault().language == "ar"
        }
        if (arabic) load(app)
    }

    @JvmStatic fun getChoice(): String = choice

    @JvmStatic fun isArabic(): Boolean = arabic

    @JvmStatic
    fun setLanguage(ctx: Context, value: String) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LANG, value).apply()
        init(ctx)
    }

    /**
     * Use from Activity.attachBaseContext(): forces the locale (and layout direction) of the chosen
     * language so RTL mirroring works. With "System" the context is returned untouched.
     */
    @JvmStatic
    fun wrap(base: Context): Context {
        init(base)
        if (choice == LANG_SYSTEM) return base
        return try {
            val loc = if (arabic) Locale("ar") else Locale.ENGLISH
            Locale.setDefault(loc)
            val c = Configuration(base.resources.configuration)
            c.setLocale(loc)
            c.setLayoutDirection(loc)
            base.createConfigurationContext(c)
        } catch (_: Throwable) {
            base
        }
    }

    // ---- dictionary ----------------------------------------------------------------------

    @Synchronized
    private fun load(app: Context) {
        if (loaded) return
        try {
            val text = app.assets.open("i18n_ar.json").use { String(it.readBytes(), Charsets.UTF_8) }
            val root = JSONObject(text)
            root.optJSONObject("exact")?.let { ex ->
                for (k in ex.keys()) EXACT[k] = ex.getString(k)
            }
            root.optJSONObject("templates")?.let { tp ->
                for (k in tp.keys()) compile(k, tp.getString(k))?.let { TEMPLATES.add(it) }
                // Longest literal part first so specific templates win over generic ones.
                TEMPLATES.sortByDescending { it.pattern.pattern().length }
            }
            loaded = true
        } catch (_: Throwable) {
            // No dictionary -> everything stays English.
        }
    }

    private fun compile(en: String, ar: String): Template? {
        val m = PLACEHOLDER.matcher(en)
        val rx = StringBuilder("^")
        var last = 0
        var groups = 0
        var prefix: String? = null
        while (m.find()) {
            val lit = en.substring(last, m.start())
            if (prefix == null) prefix = lit
            rx.append(Pattern.quote(lit)).append("(.*?)")
            last = m.end()
            groups++
        }
        if (groups == 0) return null
        rx.append(Pattern.quote(en.substring(last))).append("$")
        return try {
            Template(Pattern.compile(rx.toString(), Pattern.DOTALL), ar, prefix ?: "", groups)
        } catch (_: Throwable) {
            null
        }
    }

    // ---- translation ---------------------------------------------------------------------

    /** Translates a string; returns the input unchanged when not Arabic or no translation exists. */
    @JvmStatic
    fun tr(en: CharSequence?): String {
        if (en == null) return ""
        val s = en.toString()
        if (!arabic) return s
        return translate(s, 0) ?: s
    }

    /** Returns the translation or null when nothing matched. */
    private fun translate(s: String?, depth: Int): String? {
        if (s == null || s.length < 2 || depth > 3) return null
        if (!LATIN.matcher(s).find()) return null
        synchronized(I18n::class.java) {
            EXACT[s]?.let { return it }
            CACHE[s]?.let { return it.ifEmpty { null } }
        }
        val out = translateUncached(s, depth)
        synchronized(I18n::class.java) {
            if (CACHE.size > 600) CACHE.clear()
            CACHE[s] = out ?: ""
        }
        return out
    }

    private fun translateUncached(s: String, depth: Int): String? {
        // 1) same text without surrounding whitespace
        val trimmed = s.trim()
        if (trimmed != s && trimmed.isNotEmpty()) {
            val a = s.indexOf(trimmed)
            val t = translate(trimmed, depth + 1)
            if (t != null) return s.substring(0, a) + t + s.substring(a + trimmed.length)
        }
        // 2) templates ("Error: {0}")
        for (tp in TEMPLATES) {
            if (tp.prefix.isNotEmpty() && !s.startsWith(tp.prefix)) continue
            val m = tp.pattern.matcher(s)
            if (!m.matches()) continue
            val vals = Array(tp.groups) { i ->
                val g = m.group(i + 1)
                (if (g == null) null else translate(g, depth + 1)) ?: g
            }
            val pm = PLACEHOLDER.matcher(tp.ar)
            val sb = StringBuffer()
            while (pm.find()) {
                val idx = pm.group(1)!!.toInt()
                pm.appendReplacement(sb, Matcher.quoteReplacement(vals.getOrNull(idx) ?: ""))
            }
            pm.appendTail(sb)
            return sb.toString()
        }
        // 3) multi-line text: translate line by line
        if (s.indexOf('\n') >= 0) {
            var any = false
            val out = s.split("\n").joinToString("\n") { line ->
                val t = translate(line, depth + 1)
                if (t != null) any = true
                t ?: line
            }
            return if (any) out else null
        }
        return null
    }

    // ---- view trees ----------------------------------------------------------------------

    private val ADDED = object : ViewGroup.OnHierarchyChangeListener {
        override fun onChildViewAdded(parent: View, child: View) = process(child)
        override fun onChildViewRemoved(parent: View, child: View) {}
    }

    /** Translates [root] now and keeps translating views/text added or changed later. */
    @JvmStatic
    fun <T : View> attach(root: T): T {
        if (arabic) {
            try {
                process(root)
            } catch (_: Throwable) {
            }
        }
        return root
    }

    private fun process(v: View) {
        if (v is TextView) translateTextView(v) else translateDescription(v)
        if (v is ViewGroup) {
            if (HIER.put(v, true) == null) v.setOnHierarchyChangeListener(ADDED)
            for (i in 0 until v.childCount) process(v.getChildAt(i))
        }
    }

    private fun translateDescription(v: View) {
        val d = v.contentDescription ?: return
        translate(d.toString(), 0)?.let { v.contentDescription = it }
    }

    private fun isPlain(cs: CharSequence): Boolean {
        if (cs !is Spanned) return true
        return cs.getSpans(0, cs.length, Any::class.java).isEmpty()
    }

    /**
     * In an RTL layout, Latin text (service names, versions, paths) is aligned left by the text engine while Arabic
     * text sits right, so rows look ragged. Align every normally-aligned text to the view's start edge instead.
     * Centered / end-gravity texts and buttons are left alone.
     */
    private fun alignToViewStart(tv: TextView) {
        if (!arabic || tv is EditText) return
        val g = tv.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK
        if ((g == 0 || g == Gravity.START) && tv.textAlignment == View.TEXT_ALIGNMENT_GRAVITY) {
            tv.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
    }

    private fun translateTextView(tv: TextView) {
        alignToViewStart(tv)
        translateDescription(tv)
        val hint = tv.hint
        if (hint != null && isPlain(hint)) translate(hint.toString(), 0)?.let { tv.hint = it }
        if (tv is EditText) return // never touch what the user types
        applyText(tv)
        if (WATCHED.put(tv, true) == null) {
            tv.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) = applyText(tv)
            })
        }
    }

    private fun applyText(tv: TextView) {
        if (guard) return
        val cs = tv.text
        if (cs == null || cs.length < 2 || cs.length > 4000 || !isPlain(cs)) return
        val s = cs.toString()
        val t = translate(s, 0)
        if (t != null && t != s) {
            guard = true
            try {
                tv.text = t
            } finally {
                guard = false
            }
        }
        // Letter spacing (used by the uppercase section labels) pulls Arabic letters apart and breaks their joining.
        if (tv.letterSpacing != 0f && hasArabic(t ?: s)) tv.letterSpacing = 0f
    }

    private fun hasArabic(s: String): Boolean = s.any { it in '؀'..'ۿ' }
}
