package com.jellyarr.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Orphan media folder auto-cleanup and metadata purging. */
class OrphanMediaCleanupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun File.write(content: String): File {
        parentFile?.mkdirs()
        writeText(content)
        return this
    }

    private fun File.dir(): File = also { assertTrue(it.mkdirs()) }

    @Test
    fun folderWithVideoAndNfoIsPreserved() {
        val moviesDir = tempFolder.newFolder("Movies")
        val movieFolder = File(moviesDir, "Inception (2010)").dir()
        val files = listOf(
            File(movieFolder, "Inception (2010).mkv").write("dummy video bytes"),
            File(movieFolder, "Inception (2010).nfo").write("<movie><title>Inception</title></movie>"),
            File(movieFolder, "poster.jpg").write("dummy image bytes"),
        )

        val report = MediaStorageManager.cleanMediaSubfolders(moviesDir, false)

        assertEquals(0, report.foldersDeleted)
        assertEquals(0, report.filesDeleted)
        assertTrue(movieFolder.exists())
        files.forEach { assertTrue(it.exists()) }
    }

    @Test
    fun folderWithOnlyNfoAndImagesIsDeleted() {
        val moviesDir = tempFolder.newFolder("Movies")
        val movieFolder = File(moviesDir, "DeletedMovie (2020)").dir()
        // The video was deleted in Jellyfin; only metadata and the poster remain.
        val files = listOf(
            File(movieFolder, "DeletedMovie (2020).nfo").write("<movie><title>Deleted Movie</title></movie>"),
            File(movieFolder, "poster.jpg").write("dummy poster data"),
            File(movieFolder, "DeletedMovie (2020).en.srt").write("1\n00:00:01,000 --> 00:00:04,000\nHello"),
        )

        val report = MediaStorageManager.cleanMediaSubfolders(moviesDir, false)

        assertEquals(1, report.foldersDeleted)
        assertEquals(3, report.filesDeleted)
        assertFalse(movieFolder.exists())
        files.forEach { assertFalse(it.exists()) }
    }

    @Test
    fun completelyEmptyFolderIsDeleted() {
        val moviesDir = tempFolder.newFolder("Movies")
        val emptyFolder = File(moviesDir, "EmptyMovieFolder").dir()

        val report = MediaStorageManager.cleanMediaSubfolders(moviesDir, false)

        assertEquals(1, report.foldersDeleted)
        assertEquals(0, report.filesDeleted)
        assertFalse(emptyFolder.exists())
    }

    @Test
    fun tvShowsNestedSeasonCleanup() {
        val tvDir = tempFolder.newFolder("TV")
        val showFolder = File(tvDir, "Breaking Bad")
        val season1 = File(showFolder, "Season 01").dir()
        val season2 = File(showFolder, "Season 02").dir()

        val ep1 = File(season1, "Breaking Bad S01E01.mp4").write("video stream")
        File(season1, "Breaking Bad S01E01.nfo").write("<nfo/>")
        // Season 2 episodes were deleted; only the .nfo remains.
        File(season2, "season.nfo").write("<season/>")

        val report = MediaStorageManager.cleanMediaSubfolders(tvDir, false)

        assertEquals(1, report.foldersDeleted)
        assertTrue(showFolder.exists())
        assertTrue(season1.exists())
        assertTrue(ep1.exists())
        assertFalse(season2.exists())
    }

    @Test
    fun tvShowFullyDeletedWhenAllSeasonsAreOrphaned() {
        val tvDir = tempFolder.newFolder("TV")
        val showFolder = File(tvDir, "Finished Show")
        val season1 = File(showFolder, "Season 01").dir()
        File(season1, "season.nfo").write("<season/>")

        val report = MediaStorageManager.cleanMediaSubfolders(tvDir, false)

        assertEquals("Season 01 and the emptied show folder", 2, report.foldersDeleted)
        assertFalse(showFolder.exists())
        assertFalse(season1.exists())
    }

    @Test
    fun cleanupOrphanMediaFoldersWithMultipleLibraries() {
        val root = tempFolder.newFolder("JellyarrMedia")
        val movies = File(root, "Movies").dir()
        val tv = File(root, "TV").dir()
        val radarrDownloads = File(root, "Downloads/radarr").dir()

        val goodMovie = File(movies, "Good (2024)").dir()
        File(goodMovie, "Good.mkv").write("video")

        val badMovie = File(movies, "Bad (2024)").dir()
        File(badMovie, "Bad.nfo").write("metadata")

        val orphanStaging = File(radarrDownloads, "FinishedTorrentStaging").dir()
        File(orphanStaging, "release.nfo").write("sample")

        val report = MediaStorageManager.cleanupOrphanMediaFolders(root)

        assertEquals(2, report.foldersDeleted)
        assertTrue(goodMovie.exists())
        assertFalse(badMovie.exists())
        assertFalse(orphanStaging.exists())
        assertTrue("Root directories must never be deleted", movies.exists() && tv.exists() && radarrDownloads.exists())
    }

    @Test
    fun activeDownloadsExcludedFromCleanup() {
        val moviesDir = tempFolder.newFolder("ActiveDownloadsTest")
        val downloadingMovie = File(moviesDir, "Dune.Part.Two (2024)").dir()
        val partFile = File(downloadingMovie, "Dune.Part.Two.mkv.part").write("download in progress...")
        val nfoFile = File(downloadingMovie, "Dune.Part.Two.nfo").write("<movie/>")

        assertTrue(MediaStorageManager.hasActiveDownloadArtifacts(downloadingMovie))

        val report = MediaStorageManager.cleanMediaSubfolders(moviesDir, false)

        assertEquals("Folder with an active .part file must not be deleted", 0, report.foldersDeleted)
        assertTrue(downloadingMovie.exists() && partFile.exists() && nfoFile.exists())
    }

    @Test
    fun previewOrphanMediaFoldersDoesNotDelete() {
        val root = tempFolder.newFolder("PreviewRoot")
        val movies = File(root, "Movies").dir()
        val orphanMovie = File(movies, "Orphan (2015)").dir()
        File(orphanMovie, "poster.jpg").write("fake jpg")
        File(orphanMovie, "movie.nfo").write("fake nfo")

        val preview = MediaStorageManager.previewOrphanMediaFolders(root)

        val candidate = preview.firstOrNull { it.folderPath.contains("Orphan (2015)") }
        assertTrue("Candidate should match orphan folder", candidate != null)
        assertEquals(2, candidate!!.fileCount)
        assertTrue("Folder must not be moved or deleted during preview", orphanMovie.exists())
    }
}
