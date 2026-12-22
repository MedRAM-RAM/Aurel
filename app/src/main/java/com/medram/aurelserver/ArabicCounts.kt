package com.medram.aurelserver

/**
 * Counted things in Arabic. The dictionary holds one form ("{0} فيلم"), but the noun changes with its number:
 * فيلم واحد, فيلمان, 3 أفلام, 12 فيلمًا, 100 فيلم. [fix] puts the right one after every number of a finished text.
 */
internal object ArabicCounts {
    /** [twoInside]: two of them after a verb or a preposition, فيلمين. */
    private class Noun(val one: String, val two: String, val few: String, val many: String, val twoInside: String = two.dropLast(2) + "ين")

    private fun m(word: String, few: String, many: String = word + "ًا") = Noun("$word واحد", word + "ان", few, many)
    private fun f(word: String, few: String) = Noun("$word واحدة", word.dropLast(1) + "تان", few, word)

    private val NOUNS = mapOf(
        "فيلم" to m("فيلم", "أفلام"), "مسلسل" to m("مسلسل", "مسلسلات"), "موسم" to m("موسم", "مواسم"), "ملف" to m("ملف", "ملفات"),
        "تنزيل" to m("تنزيل", "تنزيلات"), "عنصر" to m("عنصر", "عناصر"), "سطر" to m("سطر", "أسطر"), "يوم" to m("يوم", "أيام"),
        "موقع" to m("موقع", "مواقع"), "إصدار" to m("إصدار", "إصدارات"), "تطبيق" to m("تطبيق", "تطبيقات"), "حدث" to m("حدث", "أحداث"),
        "مجلد" to m("مجلد", "مجلدات"), "تعريف" to m("تعريف", "تعريفات"), "استعلام" to m("استعلام", "استعلامات"), "مشارك" to m("مشارك", "مشاركين"),
        "نظير" to m("نظير", "نظراء"), "حلقة" to f("حلقة", "حلقات"), "نتيجة" to f("نتيجة", "نتائج"), "ساعة" to f("ساعة", "ساعات"),
        "دقيقة" to f("دقيقة", "دقائق"), "ترجمة" to f("ترجمة", "ترجمات"), "مكتبة" to f("مكتبة", "مكتبات"), "خدمة" to f("خدمة", "خدمات"),
        "حزمة" to f("حزمة", "حزم"), "قاعدة" to f("قاعدة", "قواعد"),
        "موقع بحث" to Noun("موقع بحث واحد", "موقعا بحث", "مواقع بحث", "موقع بحث", "موقعي بحث"),
    )

    /** A whole number (isolated or not), a space and a word. "1.5 ساعة" and "20:15" are not counts. */
    private val COUNT = Regex("""(?<![\d.,:/\u2066])(\u2066?(\d+)\u2069?) (موقع بحث|[\u0621-\u064A]+)(?![\u064B-\u065F\u0621-\u064A])""")

    fun fix(s: String): String {
        if (s.none { it.isDigit() }) return s
        return COUNT.replace(s) { c ->
            val noun = NOUNS[c.groupValues[3]] ?: return@replace c.value
            val number = c.groupValues[1]
            val n = c.groupValues[2].toLongOrNull() ?: return@replace c.value
            val label = c.range.first == 0 || s.substring(0, c.range.first).trimEnd().lastOrNull().let { it == null || it in "·:(\n" }
            when {
                n == 1L -> noun.one
                n == 2L -> if (label) noun.two else noun.twoInside
                n % 100 in 3..10 -> "$number ${noun.few}"
                n % 100 in 11..99 -> "$number ${noun.many}"
                else -> c.value
            }
        }
    }
}
