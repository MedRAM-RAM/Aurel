package com.medram.aurelserver.settings

/**
 * The names of the settings sections: the title shown in the menu and the key they are opened by. [find] also knows
 * the names of 5.1.73 and older, which saved notifications and restored screens may still carry.
 */
object SettingsPages {
    const val APPEARANCE = "Appearance & language"
    const val STARTUP = "Startup & permissions"
    const val STORAGE = "Storage & backup"
    const val SERVICES = "Start & stop services"
    const val ACCOUNT = "Account & linking"
    const val DOWNLOADS = "Downloads & search sites"
    const val SUBTITLES = "Languages & subtitles"
    const val APPS = "Watch in other apps"
    const val TRAKT = "Trakt"
    const val UPDATES = "Updates"
    const val HELP = "Check & help"
    const val ABOUT = "About the app"

    /** A section, and the tab inside it when it has several. */
    class Target(val section: String, val page: Int = 0)

    private val OLD = mapOf(
        "Appearance" to Target(APPEARANCE),
        "General & Startup" to Target(STARTUP, 0),
        "Permissions & Health" to Target(STARTUP, 1),
        "Automation" to Target(STARTUP, 2),
        "Storage" to Target(STORAGE, 0),
        "Backup & Restore" to Target(STORAGE, 1),
        "Companion services" to Target(SERVICES),
        "Security & Identity" to Target(ACCOUNT, 0),
        "Sync" to Target(ACCOUNT, 1),
        "Trackers" to Target(DOWNLOADS, 0),
        "Indexers" to Target(DOWNLOADS, 1),
        "Addons & Subtitles" to Target(SUBTITLES, 0),
        "Watch links" to Target(APPS, 0),
        "Stremio & Nuvio" to Target(APPS, 1),
        "Software Updates" to Target(UPDATES),
        "Diagnostics" to Target(HELP, 0),
        "Playback & Streaming" to Target(HELP, 1),
        "About Aurel Server" to Target(ABOUT),
    )

    internal fun path(tab: String, name: String, page: String?): List<String> =
        listOfNotNull(tab, find(name).section, page)

    fun find(name: String): Target = OLD[name] ?: Target(name, -1)
}
