package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Test

class ArrMessagesTest {
    @Test fun whyAReleaseIsSkipped() {
        for ((said, plain) in listOf(
            "WEBDL-2160p is not wanted in profile" to "WEBDL-2160p is not in your download quality.",
            "9.4 GB is larger than maximum allowed 3.1 GB (for 1h 58min)" to "Too big: 9.4 GB, at most 3.1 GB.",
            "120.0 MB is smaller than minimum allowed 0.5 GB" to "Too small: 120.0 MB, at least 0.5 GB.",
            "Not enough seeders: 0. Minimum seeders: 1" to "Not enough seeders: 0, at least 1.",
            "Existing file meets cutoff: WEBDL-1080p" to "You already have it in this quality or a better one.",
            "Existing file on disk is of equal or higher preference: WEBDL-1080p v1" to "You already have it in this quality or a better one.",
            "Not an upgrade for existing episode file(s)" to "You already have it in this quality or a better one.",
            "Release in queue already meets cutoff: WEBDL-1080p" to "It is already being downloaded.",
            "Custom Formats [CAM, x265] have score -10000 below Movie's profile minimum 0" to "Your filters exclude it: [CAM, x265]",
            "Release is blocklisted" to "This release is on the blocklist.",
            "Contains these ignored terms: cam" to "It contains a word you excluded: cam",
            "English is wanted, but found French" to "It is in another language: French",
            "Wrong season" to "This is another season.", "Episode wasn't requested: 1x02" to "This is another episode.",
            "Full season pack" to "It is a whole season, not one episode.",
            "Series is not monitored" to "This title is not monitored.",
        )) assertEquals(plain, ArrMessages.plain(said))
    }

    @Test fun whyAFileWaits() {
        assertEquals("It is a short sample, not the whole video.", ArrMessages.plain("Sample"))
        assertEquals("The name does not show which movie or episode it is.", ArrMessages.plain("Unable to parse file"))
        assertEquals("No video in this folder can be imported.", ArrMessages.plain("No files found are eligible for import in /sdcard/x"))
        assertEquals("Nobody shares it at the moment.", ArrMessages.plain("The download is stalled with no connections"))
        assertEquals("It contains a program, not a video. It may be harmful.", ArrMessages.plain("Caution: Found executable file with extension: '.exe'"))
    }

    @Test fun whatIsWrongWithTheService() {
        assertEquals("These search sites are failing now: 1337x, EZTV", ArrMessages.plain("Indexers unavailable due to failures for more than 6 hours: 1337x, EZTV"))
        assertEquals("No search site works, so nothing can be found. Add one.",
            ArrMessages.plain("No indexers available with RSS sync enabled, Sonarr will not grab new releases automatically"))
        assertEquals("The download program does not answer. Start Downloads.", ArrMessages.plain("Unable to communicate with Transmission. Connection refused"))
        assertEquals("A folder of the library is missing: /sdcard/Movies", ArrMessages.plain("Missing root folder: /sdcard/Movies"))
        assertEquals("The site blocks apps (Cloudflare).", ArrMessages.plain("Unable to access 1337x.to, blocked by CloudFlare Protection."))
    }

    @Test fun anUnknownMessageStaysAsItCame() = assertEquals("Something nobody knows", ArrMessages.plain(" Something nobody knows "))
}
