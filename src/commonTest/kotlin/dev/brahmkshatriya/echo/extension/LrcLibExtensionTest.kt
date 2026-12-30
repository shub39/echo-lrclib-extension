package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.testing.jsonResponse
import dev.brahmkshatriya.echo.testing.test
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class LrcLibExtensionTest {

    @Test
    fun cleansTitles() {
        listOf(
            "Song Name (Official Video)",
            "Song Name [MV]",
            "Song Name (Remastered 2021)",
            "Song Name feat. Someone",
            "Song Name (ft. Someone)",
        ).forEach { assertEquals("Song Name", cleanTrackTitle(it)) }
    }

    @Test
    fun parsesSyncedLyrics() {
        val parsed = assertNotNull(
            parseSyncedLyrics("[ti:Title]\n[00:10.50]First\n[00:15.500][00:20.00]", true)
        )

        assertEquals(listOf(10_500L, 15_500L, 20_000L), parsed.lines.map { it.startMs })
        assertEquals(listOf("First", "♪", "♪"), parsed.lines.map { it.text })
        assertEquals(24_000L, parsed.lines.last().endMs)
    }

    @Test
    fun cleansPlainLyrics() {
        assertEquals("Hello", parsePlainLyrics("[Verse 1]\nHello", true)?.text)
        assertEquals("[Verse 1]\nHello", parsePlainLyrics("[Verse 1]\nHello", false)?.text)
    }

    @Test
    fun searchRemovesDuplicateIds() = runTest {
        lrclib.test(
            start = true,
            configure = {
                id = "lrclib_lyrics"
                packageId = "dev.brahmkshatriya.echo.extension.lrclib_lyrics"
                name = "LrcLib"
                version = "1.0.0"
                permissions { http("lrclib.net") }
                http { jsonResponse("[$SONG,$SONG]") }
            },
        ) {
            val items = extension.searchLyrics("Song").items

            assertEquals(listOf("1"), items.map { it.id })
            assertIs<Lyrics.Line>(items.first().content)
        }
    }

    @Test
    fun findsExactTrack() = runTest {
        lrclib.test(
            start = true,
            configure = {
                id = "lrclib_lyrics"
                packageId = "dev.brahmkshatriya.echo.extension.lrclib_lyrics"
                name = "LrcLib"
                version = "1.0.0"
                permissions { http("lrclib.net") }
                http { jsonResponse(SONG) }
            },
        ) {
            val track = Track(
                id = "track",
                title = "Song",
                artists = listOf(Artist("artist", "Artist")),
                durationMs = 200_000L,
            )

            assertEquals(listOf("1"), extension.lyricsForTrack(track).items.map { it.id })
        }
    }

    private companion object {
        const val SONG =
            """{"id":1,"trackName":"Song","artistName":"Artist","syncedLyrics":"[00:01.00]Hi"}"""
    }
}
