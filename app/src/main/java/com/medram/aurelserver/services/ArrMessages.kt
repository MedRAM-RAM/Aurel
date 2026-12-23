package com.medram.aurelserver.services

import com.medram.aurelserver.ui.F

/**
 * What Radarr, Sonarr and Prowlarr say about a release, a file or their own state, in plain words and in the app's
 * language. Their sentences are English and technical ("WEBDL-2160p is not wanted in profile"); one that is not known
 * here is shown as it came.
 */
object ArrMessages {
    /** [text] is shown when [pattern] is found; its placeholders take the [groups] of the pattern. */
    private class Rule(val text: String, pattern: String, vararg val groups: Int) {
        val regex = Regex(pattern, RegexOption.IGNORE_CASE)
    }

    private val RULES = listOf(
        // a release in the search
        Rule("{0} is not in your download quality.", """^(.+?) is not wanted in profile""", 1),
        Rule("Too big: {0}, at most {1}.", """^(.+?) is larger than maximum allowed (.+?)(?: \(.*)?\.?$""", 1, 2),
        Rule("Too small: {0}, at least {1}.", """^(.+?) is smaller than minimum allowed (.+?)(?: \(.*)?\.?$""", 1, 2),
        Rule("Not enough seeders: {0}, at least {1}.", """Not enough seeders: (\d+)\. Minimum seeders: (\d+)""", 1, 2),
        Rule("It is already being downloaded.", """Release in queue|Another release is queued"""),
        Rule("This release is on the blocklist.", """blocklisted"""),
        Rule("Your filters exclude it: {0}", """^Custom Formats? (.+?) have score .* below""", 1),
        Rule("It contains a word you excluded: {0}", """ignored terms: (.+)$""", 1),
        Rule("It lacks a word you require: {0}", """required terms: (.+)$""", 1),
        Rule("It is in another language: {0}", """ is wanted, but found (.+)$""", 1),
        Rule("This season has not finished airing yet.", """season pack.*air"""),
        Rule("It is a whole season, not one episode.", """season pack|Full season"""),
        Rule("It holds several seasons.", """Multi-?season"""),
        Rule("This is another season.", """Wrong season"""),
        Rule("This is another episode.", """Wrong episode|Episode wasn't requested"""),
        Rule("This title is not monitored.", """is not monitored"""),
        Rule("It is not released yet.", """considered available|not yet available"""),
        Rule("It was downloaded before.", """same torrent hash|as a grabbed|already imported"""),
        Rule("You already have it in this quality or a better one.",
            """Existing file|existing (?:movie|episode) file|same filesize|does not allow upgrades|meets cutoff"""),
        // a file to import
        Rule("It is a short sample, not the whole video.", """^Sample$|file is a sample"""),
        Rule("The name does not show which movie or episode it is.",
            """Unable to parse|Unable to identify|Invalid season or episode|absolute episode number"""),
        Rule("The name does not match the title. Choose it by hand.", """title mismatch|was matched to (?:movie|series) by ID"""),
        Rule("The file and its folder name different episodes.", """was unexpected considering"""),
        Rule("It is still being unpacked.", """being unpacked"""),
        Rule("No video in this folder can be imported.", """No files found are eligible"""),
        Rule("Not enough free space", """available disk space|minimum free|Not enough free space"""),
        // a download
        Rule("Nobody shares it at the moment.", """stalled with no connections"""),
        Rule("Waiting for its details from the people who share it.", """downloading metadata"""),
        Rule("It contains a program, not a video. It may be harmful.", """executable file|dangerous file"""),
        Rule("It is an archive that must be unpacked first.", """Found archive file"""),
        Rule("It was not started by this service.", """wasn't grabbed by"""),
        Rule("It could not be imported by itself.", """Unable to import automatically"""),
        // a test of a search site
        Rule("The site blocks apps (Cloudflare).", """Cloudflare"""),
        Rule("The site allows no more requests for now.", """Too ?Many ?Requests|limit reached|\b429\b"""),
        Rule("The site answered but found nothing.", """no results (?:were returned|in the configured)"""),
        Rule("The user name, the password or the key is wrong.", """Unauthorized|invalid (?:API ?key|credentials|username|login)|\b401\b"""),
        Rule("The site does not answer.", """Unable to connect to (?:the )?indexer"""),
        // the state of the service
        Rule("These search sites are failing now: {0}", """^Indexers unavailable due to failures[^:]*: (.+)$""", 1),
        Rule("All search sites are failing now.", """^All indexers are unavailable"""),
        Rule("No search site works, so nothing can be found. Add one.", """^No indexers (?:are )?(?:available|enabled)"""),
        Rule("The download program does not answer. Start Downloads.",
            """No download client is available|download clients (?:are )?unavailable|Unable to communicate with"""),
        Rule("A folder of the library is missing: {0}", """^(?:Missing root folder|Multiple root folders are missing)[^:]*: (.+)$""", 1),
        Rule("A newer version exists.", """^New update is available"""),
        Rule("The clock of this phone is wrong.", """System time is off"""),
        Rule("It cannot reach Movies and Series. Start them.", """applications (?:are )?unavailable"""),
    )

    private val TITLE = Regex("title mismatch|was matched to (?:movie|series) by ID|^Unknown (?:movie|series)", RegexOption.IGNORE_CASE)

    /** True for what the services say when they are not sure of the title: it is settled once one is chosen. */
    fun aboutTitle(message: String): Boolean = TITLE.containsMatchIn(message)

    @JvmStatic
    fun plain(message: String): String {
        val said = message.trim()
        for (r in RULES) {
            val hit = r.regex.find(said) ?: continue
            return F.tf(r.text, *Array(r.groups.size) { hit.groupValues[r.groups[it]].trim() })
        }
        return F.tr(said)
    }
}
