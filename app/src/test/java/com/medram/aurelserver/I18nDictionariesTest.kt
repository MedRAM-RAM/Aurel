package com.medram.aurelserver

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every language file must cover the same strings as the Arabic one, with the same {0} placeholders. */
class I18nDictionariesTest {
    private val langs = listOf("bn", "de", "es", "fr", "hi", "id", "ja", "pt", "ru", "zh")
    private val ph = Regex("\\{\\d+\\}")

    private fun load(code: String): Map<String, String> {
        val f = File("src/main/assets/i18n_$code.json")
        val root = JSONObject(f.readText(Charsets.UTF_8))
        val out = HashMap<String, String>()
        for (sec in listOf("exact", "templates")) {
            val o = root.optJSONObject(sec) ?: continue
            for (k in o.keys()) out[k] = o.getString(k)
        }
        return out
    }

    @Test fun everyLanguageHasEveryArabicKey() {
        val ar = load("ar")
        for (c in langs) {
            val d = load(c)
            val missing = ar.keys.filter { it !in d }
            assertTrue("$c misses ${missing.size} keys, e.g. ${missing.take(3)}", missing.isEmpty())
        }
    }

    @Test fun placeholdersAndTextAreKept() {
        val ar = load("ar")
        for (c in langs + "ar") {
            for ((k, v) in load(c)) {
                assertTrue("$c: empty translation for '$k'", v.isNotBlank())
                assertEquals("$c: placeholders differ for '$k'", ph.findAll(k).map { it.value }.sorted().toList(), ph.findAll(v).map { it.value }.sorted().toList())
            }
        }
        assertTrue(ar.isNotEmpty())
    }
}
