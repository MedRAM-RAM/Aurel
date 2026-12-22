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
 * Runtime localisation for the programmatic UI.
 *
 * The UI is built in code with English literals, so instead of thousands of R.string lookups the app
 * ships a dictionary (`assets/i18n_<language>.json`: exact strings + templates with {0},{1} placeholders)
 * and this object translates text when it is shown:
 *  - [attach] translates a view tree, and keeps translating views added later and text
 *    that is changed later (via a TextWatcher), so dynamic status text is covered too;
 *  - [tr] translates a string directly (Toasts, AlertDialog texts).
 * Anything without a translation stays English.
 * [wrap] also sets the layout direction (RTL for Arabic).
 */
object I18n {
    const val LANG_SYSTEM = "system"
    const val LANG_EN = "en"
    const val LANG_AR = "ar"

    private const val PREFS = "fishbowl_settings"
    private const val KEY_LANG = "app_language"

    // Keep native names readable even if the user accidentally selects an unfamiliar language.
    val languages: Map<String, String> = linkedMapOf(
        LANG_SYSTEM to "System", LANG_EN to "English", LANG_AR to "العربية",
        "de" to "Deutsch", "es" to "Español", "fr" to "Français", "hi" to "हिन्दी",
        "bn" to "বাংলা", "id" to "Bahasa Indonesia", "ja" to "日本語",
        "pt" to "Português", "ru" to "Русский", "zh" to "简体中文",
    )

    @Volatile private var language = LANG_EN
    private var choice = LANG_SYSTEM
    private val EXACT = HashMap<String, String>()
    private val TEMPLATES = ArrayList<Template>()
    private val CACHE = HashMap<String, String>()
    private val LATIN = Pattern.compile("[A-Za-z]{2,}")
    private val DURATION: Pattern = Pattern.compile("(\\{\\d\\}[dhms] ?)+")
    /** "2h 5m": too few letters for [LATIN], but its units are translated all the same. */
    private val DURATION_TEXT = Regex("""(\d+[dhms] ?)+""")
    private val PLACEHOLDER = Pattern.compile("\\{(\\d+)\\}")
    private const val DOT = " · "

    private val HIER: MutableMap<View, Boolean> = Collections.synchronizedMap(WeakHashMap())
    private val WATCHED: MutableMap<View, Boolean> = Collections.synchronizedMap(WeakHashMap())
    private var guard = false

    /**
     * [short]: hardly any words of its own ("{0} files", "Start {0}"), so it would match pieces of ordinary sentences.
     * [labels]: placeholders that follow a label ("Error: {0}"), where any text may stand.
     */
    private class Template(val pattern: Pattern, val translated: String, val prefix: String, val labels: BooleanArray, val short: Boolean) {
        val groups get() = labels.size
    }

    /** Words that never begin or end a name: a placeholder that does so caught a piece of an English sentence. */
    private val SENTENCE_WORDS = ("a an the and or of to in on at by for from with without into over about after before between is are was were be " +
        "been has have had do does did will would can cannot could should may must it its this that these those you your they their " +
        "them we our not no if when while but so as than then other another every each all any some more most only also again still " +
        "yet up down off out &").split(" ").toHashSet()
    private val SENTENCE_BREAK = Regex("""[a-z]{2,}[.!?;] +\p{L}""")
    private val WORDS = Regex("""\s+""")
    private val LETTERS = Regex("[A-Za-z]")
    private val NAMES = setOf("Jellyfin", "Radarr", "Sonarr", "Prowlarr", "Transmission", "Trakt", "Stremio", "Nuvio", "Aurel", "Jellyseerr")

    // ---- language choice -----------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun systemLocale(): Locale = android.content.res.Resources.getSystem().configuration.locale

    @JvmStatic
    fun init(ctx: Context) = loadLanguage(ctx)

    @Synchronized
    private fun loadLanguage(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        val saved = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LANG, LANG_SYSTEM)
        choice = saved?.takeIf { it in languages } ?: LANG_SYSTEM
        val code = if (choice == LANG_SYSTEM) systemLocale().language else choice
        // Android versions before 15 may report the historical Indonesian code.
        val next = when (code) {
            "in" -> "id"
            in languages -> code
            else -> LANG_EN
        }
        if (language == next) return
        EXACT.clear()
        TEMPLATES.clear()
        CACHE.clear()
        language = if (next != LANG_EN && load(app, next)) next else LANG_EN
    }

    @JvmStatic fun getChoice(): String = choice

    /** The language the app's texts are shown in ("en", "ar", ...). */
    @JvmStatic fun currentLanguage(): String = language

    @JvmStatic fun isArabic(): Boolean = language == LANG_AR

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
        if (choice == LANG_SYSTEM) {
            Locale.setDefault(systemLocale())
            return base
        }
        return try {
            val loc = if (choice == "zh") Locale.SIMPLIFIED_CHINESE else Locale(choice)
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

    private fun load(app: Context, code: String): Boolean {
        try {
            val text = app.assets.open("i18n_$code.json").use { String(it.readBytes(), Charsets.UTF_8) }
            val root = JSONObject(text)
            root.optJSONObject("exact")?.let { ex ->
                for (k in ex.keys()) EXACT[k] = ex.getString(k)
            }
            root.optJSONObject("templates")?.let { tp ->
                for (k in tp.keys()) compile(k, tp.getString(k))?.let { TEMPLATES.add(it) }
                // Longest literal part first so specific templates win over generic ones.
                TEMPLATES.sortByDescending { it.pattern.pattern().length }
            }
            return true
        } catch (_: Exception) {
            EXACT.clear()
            TEMPLATES.clear()
            return false
        }
    }

    private fun compile(en: String, translated: String): Template? {
        val m = PLACEHOLDER.matcher(en)
        val rx = StringBuilder("^")
        var last = 0
        var prefix: String? = null
        val labels = ArrayList<Boolean>()
        val words = StringBuilder()
        // "{0}m", "{0}h {1}m": durations only, or every English text that ends in m would lose its last letter.
        val group = if (DURATION.matcher(en).matches()) "(\\d+)" else "(.*?)"
        while (m.find()) {
            val lit = en.substring(last, m.start())
            if (prefix == null) prefix = lit
            labels.add(lit.trimEnd().let { it.isNotEmpty() && it.last() in ":(→·" } || lit.endsWith('\n'))
            words.append(lit)
            rx.append(Pattern.quote(lit)).append(group)
            last = m.end()
        }
        if (labels.isEmpty()) return null
        words.append(en.substring(last))
        rx.append(Pattern.quote(en.substring(last))).append("$")
        return try {
            Template(Pattern.compile(rx.toString(), Pattern.DOTALL), translated, prefix ?: "", labels.toBooleanArray(),
                LETTERS.findAll(words).count() < 10)
        } catch (_: Throwable) {
            null
        }
    }

    /** Whether [v] can stand for a placeholder: a number, a name or a title, not a piece of an English sentence. */
    private fun isValue(v: String, tp: Template): Boolean {
        if (!LATIN.matcher(v).find()) return true
        val words = v.trim().split(WORDS)
        val sentence = words.any { it in SENTENCE_WORDS }
        fun named(w: String) = w.any { it.isDigit() || it in "/_@~" } || w.drop(1).any { it.isUpperCase() || it == '.' } || w.trim(',', ':', '(', ')') in NAMES
        if (words.first() in SENTENCE_WORDS || words.last() in SENTENCE_WORDS || SENTENCE_BREAK.containsMatchIn(v)) return false
        if (sentence && words.none { it[0].isUpperCase() || it[0].isDigit() }) return false
        if (!tp.short) return true
        // "{0} files" counts something, "Start {0}" names something
        return if (tp.prefix.isEmpty()) words.any(::named) && words.all { named(it) || it[0].isUpperCase() || !LATIN.matcher(it).find() }
        else words.size == 1 || words.all { named(it) || it[0].isUpperCase() || !LATIN.matcher(it).find() }
    }

    // ---- translation ---------------------------------------------------------------------

    /** Translates a string; returns the input unchanged when no translation exists. */
    @JvmStatic
    fun tr(en: CharSequence?): String {
        if (en == null) return ""
        val s = en.toString()
        if (language == LANG_EN) return s
        return translate(s, 0) ?: s
    }

    /** Returns the translation or null when nothing matched. */
    @Synchronized
    private fun translate(s: String?, depth: Int): String? {
        if (s == null || s.length < 2 || depth > 3) return null
        if (s[0] == '\u2066' && s.indexOf('\u2069') == s.length - 1) return null   // isolated as a whole: a name or a value
        if (!LATIN.matcher(s).find() && !DURATION_TEXT.matches(s)) return null
        EXACT[s]?.let { return it }
        CACHE[s]?.let { return it.ifEmpty { null } }
        val out = translateUncached(s, depth)
        if (CACHE.size > 600) CACHE.clear()
        CACHE[s] = out ?: ""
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
            val vals = arrayOfNulls<String>(tp.groups)
            val fits = vals.indices.all { i ->
                val g = m.group(i + 1) ?: ""
                val t = translate(g, depth + 1)
                vals[i] = t ?: g
                t != null || tp.labels[i] || isValue(g, tp)
            }
            // "Films · 5 missing" is two texts, not one number of missing things
            if (!fits || (tp.prefix.isEmpty() && DOT in m.group(1).orEmpty())) continue
            val pm = PLACEHOLDER.matcher(tp.translated)
            val sb = StringBuffer()
            while (pm.find()) {
                val idx = pm.group(1)!!.toInt()
                pm.appendReplacement(sb, Matcher.quoteReplacement(vals.getOrNull(idx) ?: ""))
            }
            pm.appendTail(sb)
            return if (isArabic()) ArabicCounts.fix(sb.toString()) else sb.toString()
        }
        // 3) several texts in one: line by line, then between the dots of "Radarr · running"
        for (sep in arrayOf("\n", DOT)) if (sep in s) {
            var any = false
            val out = s.split(sep).joinToString(sep) { part ->
                val t = translate(part, depth + 1)
                if (t != null) any = true
                t ?: part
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
        if (language != LANG_EN) {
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
        if (!isArabic() || tv is EditText) return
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
        val translated = translate(s, 0) ?: s
        val t = if (tv.isTextSelectable) translated else displayText(translated)
        if (t != s) {
            guard = true
            try {
                tv.text = t
            } finally {
                guard = false
            }
        }
        // Letter spacing (used by the uppercase section labels) pulls Arabic letters apart and breaks their joining.
        if (tv.letterSpacing != 0f && (hasArabic(t) || language == "hi" || language == "bn")) tv.letterSpacing = 0f
    }

    // Isolate whole LTR runs, including units, paths and version punctuation. Never add
    // formatting characters to stored values, editable fields or accessibility labels.
    private val ltrRun = Regex("""[A-Za-z0-9/][A-Za-z0-9 .:/_@%+#?&=~°-]*[A-Za-z0-9/%+#°]|[A-Za-z0-9]""")

    fun displayText(text: String): String {
        if ('{' in text && PLACEHOLDER.matcher(text).find()) return text
        if (!hasArabic(text) || '\u2066' in text || '\u2067' in text || '\u2068' in text) return text
        return ltrRun.replace(text) { "\u2066${it.value}\u2069" }
    }

    /** One value of a line in the Arabic UI: a Latin one keeps its own order, an Arabic one flows with the line. */
    fun isolate(s: String): String = when {
        hasArabic(s) -> displayText(s)
        s.isEmpty() || s[0] == '\u2066' && s.indexOf('\u2069') == s.length - 1 -> s
        else -> "\u2066" + unmarked(s) + "\u2069"   // one level: Android draws isolates inside isolates in the wrong order
    }

    /** [s] without the isolates it carries. */
    private fun unmarked(s: String): String = if ('\u2066' in s) s.replace("\u2066", "").replace("\u2069", "") else s

    private fun hasArabic(s: String): Boolean = s.any { it in '؀'..'ۿ' }
}
