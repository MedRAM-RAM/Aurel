package com.medram.aurelserver.services

/**
 * The name a phone is sold under ("Redmi Note 13 Pro+") instead of its model code ("23117RA68G").
 * Most makers keep it in a system property; the lists below are read from `getprop` output.
 */
object DeviceName {

    /** Properties that hold the marketing name, best first. Nothing else is read from the system. */
    val KEYS = listOf(
        "ro.product.marketname",
        "ro.vendor.oplus.market.name",
        "ro.vendor.oplus.market.enname",
        "ro.config.marketing_name",
        "ro.vivo.market.name",
        "ro.product.vendor.marketname",
        "ro.product.odm.marketname",
        "ro.product.system.marketname",
        "ro.semc.product.name",
    )

    /** Parses the output of `getprop` (`[key]: [value]` per line), keeping only [KEYS]. */
    fun parseProps(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (line in text.lineSequence()) {
            val sep = line.indexOf("]: [")
            if (!line.startsWith("[") || sep < 0 || !line.endsWith("]")) continue
            val key = line.substring(1, sep)
            if (key in KEYS) out[key] = line.substring(sep + 4, line.length - 1)
        }
        return out
    }

    /** The first usable marketing name, or "" when the phone does not publish one. */
    fun pick(props: Map<String, String>, model: String): String {
        for (k in KEYS) {
            val v = props[k]?.trim().orEmpty()
            if (v.isEmpty() || v.equals(model, true) || v.equals("unknown", true)) continue
            return v.take(60)
        }
        return ""
    }
}
