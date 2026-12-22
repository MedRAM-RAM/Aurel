package com.medram.aurelserver

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.core.content.res.ResourcesCompat
import com.termux.R

/**
 * The app's one text face: Readex Pro (OFL), drawn with one hand for Arabic and Latin, so a line that holds both
 * ("Radarr · يعمل") looks like one sentence. Languages whose letters it does not have (Russian, Hindi, Bengali,
 * Japanese, Chinese) keep the system face for everything rather than mix two.
 */
@SuppressLint("StaticFieldLeak") // the application context
object AppFonts {
    private var app: Context? = null
    private val cache = HashMap<Int, Typeface>()

    fun init(appContext: Context) {
        app = appContext
    }

    /** False when the current language is written with letters the face does not have. */
    fun ownFace(): Boolean = I18n.currentLanguage() !in setOf("ru", "hi", "bn", "ja", "zh")

    @Synchronized
    private fun own(id: Int): Typeface? {
        if (!ownFace()) return null
        cache[id]?.let { return it }
        val c = app ?: return null
        return try {
            ResourcesCompat.getFont(c, id)?.also { cache[id] = it }
        } catch (_: Throwable) {
            null
        }
    }

    val regular: Typeface get() = own(R.font.readex_pro_regular) ?: Typeface.DEFAULT
    val medium: Typeface get() = own(R.font.readex_pro_medium) ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /**
     * A real bold face. Typeface.create("sans-serif-medium", BOLD) asks for bold on a family that has none, so the
     * text engine fakes it; with mixed Arabic and Latin text that made the last Latin letter draw as a wrong (Arabic)
     * glyph ("English" showed as "Englis" plus an Arabic letter). Weight 700 picks the font's own bold files.
     */
    val bold: Typeface
        get() = own(R.font.readex_pro_semibold)
            ?: if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 700, false) else Typeface.create("sans-serif", Typeface.BOLD)

    /** For big titles only. */
    val heavy: Typeface get() = own(R.font.readex_pro_bold) ?: bold
}
