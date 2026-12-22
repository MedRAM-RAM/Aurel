package com.medram.aurelserver

import java.util.Locale

/**
 * Picks the release asset an update should download for a phone: the APK built for the phone's own CPU, else the
 * universal APK, and never one that cannot run on it. Names look like `AurelServer-v5.0.0-arm64-v8a.apk` (older builds: `Jellyarr-v4.50.0-debug-arm64-v8a.apk`),
 * `...-armeabi-v7a.apk`, `...-x86_64.apk` and `...-universal.apk`, each with a `<name>.sha256` beside it.
 * Aurel Player names its files the same way (`AurelPlayer-2.11.0-arm64-v8a.apk`).
 */
object ApkAssets {
    class Pick(val apk: String, val sha256: String?)

    private val ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    private fun isApk(n: String) = n.endsWith(".apk") && !n.contains("indices") &&
        (n.startsWith("AurelServer") || n.startsWith("AurelPlayer") || n.startsWith("Jellyarr") || n.startsWith("Fishbowl"))

    /** The ABI an APK name is built for: an [ABIS] entry, "universal", or null for the old un-tagged names. */
    private fun abiOf(name: String): String? {
        val base = name.removeSuffix(".apk").lowercase(Locale.ROOT)
        if (base.endsWith("-universal")) return "universal"
        return ABIS.firstOrNull { base.endsWith("-$it") }
    }

    /** [names]: the release's asset names; [deviceAbis]: Build.SUPPORTED_ABIS (most preferred first). */
    @JvmStatic
    fun pick(names: List<String>, deviceAbis: List<String>): Pick? {
        val apks = names.filter(::isApk)
        val tagged = apks.mapNotNull { n -> abiOf(n)?.let { it to n } }.toMap()
        val abis = deviceAbis.map { it.lowercase(Locale.ROOT) }
        val chosen: String? = if (tagged.isEmpty()) {
            // An old release with a single un-tagged APK: it is the arm64 build.
            apks.firstOrNull()?.takeIf { abis.any { it == "arm64-v8a" } }
        } else {
            abis.firstOrNull()?.let { tagged[it] }
                ?: tagged["universal"]
                ?: abis.drop(1).firstNotNullOfOrNull { tagged[it] }
        }
        if (chosen == null) return null
        val shas = names.filter { it.endsWith(".sha256") }
        val sha = shas.firstOrNull { it == "$chosen.sha256" } ?: shas.singleOrNull()
        return Pick(chosen, sha)
    }
}
