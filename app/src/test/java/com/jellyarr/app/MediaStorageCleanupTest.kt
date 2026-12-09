package com.jellyarr.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Duplicate cleanup and staging safety of the media storage manager:
 * partial downloads are protected, a hash mismatch keeps the source, deletion stays inside
 * the approved staging roots, and a file is never deleted against itself.
 */
class MediaStorageCleanupTest {

    private lateinit var testRoot: File
    private lateinit var mediaRoot: File
    private lateinit var stagingRadarr: File
    private lateinit var stagingSonarr: File
    private lateinit var stagingTorrents: File
    private lateinit var libraryMovies: File
    private lateinit var libraryTv: File
    private lateinit var externalDir: File

    private fun dir(parent: File, name: String) = File(parent, name).also { it.mkdirs() }

    private fun File.write(content: String): File {
        parentFile?.mkdirs()
        writeText(content)
        return this
    }

    @Before
    fun setUp() {
        testRoot = File(System.getProperty("java.io.tmpdir"), "jellyarr_storage_test_${System.nanoTime()}")
        mediaRoot = dir(testRoot, "JellyarrMedia")
        stagingRadarr = dir(mediaRoot, MediaStorageManager.SUB_DOWNLOADS_RADARR)
        stagingSonarr = dir(mediaRoot, MediaStorageManager.SUB_DOWNLOADS_SONARR)
        stagingTorrents = dir(mediaRoot, MediaStorageManager.SUB_DOWNLOADS_TORRENTS)
        libraryMovies = dir(mediaRoot, MediaStorageManager.SUB_MOVIES)
        libraryTv = dir(mediaRoot, MediaStorageManager.SUB_TV)
        externalDir = dir(testRoot, "system_or_external_folder")
    }

    @After
    fun tearDown() {
        testRoot.deleteRecursively()
    }

    @Test
    fun interruptedAndPartialDownloadsNeverPrematurelyCleaned() {
        val inFlight = dir(stagingRadarr, "InFlightMovie (2024)")
        listOf(
            "movie.mkv.part" to "Partial stream bytes 0..1024",
            "movie.mkv.aria2" to "Aria2 state metadata",
            "sample.tmp" to "Temporary buffer data",
            "video.crdownload" to "Chrome incomplete download",
            "movie.part01.rar" to "Rar archive part 1",
        ).forEach { (name, body) -> File(inFlight, name).write(body) }
        assertTrue(MediaStorageManager.dirContainsMediaFiles(inFlight))

        val singlePart = dir(stagingSonarr, "SinglePartSeries")
        File(singlePart, "episode.mkv.part").write("data")
        assertTrue("Single .part file must protect folder from deletion", MediaStorageManager.dirContainsMediaFiles(singlePart))

        val singleArchive = dir(stagingTorrents, "SingleArchive")
        File(singleArchive, "release.zip").write("data")
        assertTrue("Single archive must protect folder from deletion", MediaStorageManager.dirContainsMediaFiles(singleArchive))
    }

    @Test
    fun hashMismatchPreservesSourceFile() {
        val staging = File(stagingRadarr, "Blockbuster.2024.1080p.mkv").write("Original Download Content SHA256_AAA")
        val library = File(libraryMovies, "Blockbuster (2024)/Blockbuster.2024.mkv")
            .write("Corrupted Or Different Destination Content SHA256_BBB")

        assertFalse("Mismatched content must return false", MediaStorageManager.verifyFileContentMatch(staging, library))

        assertTrue("Source staging file must remain intact", staging.exists())
        assertEquals("Original Download Content SHA256_AAA", BackupRestoreManager.readFileToString(staging))
    }

    @Test
    fun approvedStagingBoundaryEnforcement() {
        val radarr = File(stagingRadarr, "movie.mkv").write("data")
        val sonarr = File(stagingSonarr, "show.mkv").write("data")
        val torrents = File(stagingTorrents, "torrent_data.iso").write("data")
        val libMovie = File(libraryMovies, "Avatar (2009)/Avatar.mkv").write("data")
        val libTv = File(libraryTv, "Breaking Bad/Season 01/S01E01.mkv").write("data")
        val external = File(externalDir, "system_file.conf").write("data")

        listOf(radarr, sonarr, torrents).forEach {
            assertTrue("${it.name} is in an approved staging path", MediaStorageManager.isPathInStagingRoots(it, mediaRoot))
        }
        listOf(libMovie, libTv, external).forEach {
            assertFalse("${it.name} is not an approved staging path", MediaStorageManager.isPathInStagingRoots(it, mediaRoot))
        }
    }

    @Test
    fun identicalCanonicalPathProtection() {
        val target = File(stagingRadarr, "SingleOriginalFile.mkv").write("Exact single file byte stream")

        assertFalse(
            "Same canonical file must be rejected to prevent self-deletion",
            MediaStorageManager.verifyFileContentMatch(target, target),
        )
        assertTrue("File is preserved and not deleted", target.exists())
    }
}
