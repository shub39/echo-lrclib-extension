package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.Album
import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.Capability
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.testing.EchoTestConfig
import dev.brahmkshatriya.echo.testing.EchoTestHttpRequest
import dev.brahmkshatriya.echo.testing.EchoTestHttpResponse
import dev.brahmkshatriya.echo.testing.jsonResponse
import dev.brahmkshatriya.echo.testing.test
import dev.brahmkshatriya.echo.testing.textResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val LYRICSFILE = """
version: '1.0'

metadata:
  title: 'Bohemian Rhapsody'
  artist: 'Queen'
  language: 'en'
  instrumental: false

lines:
  - text: 'Is this the real life'
    start_ms: 1000
    end_ms: 3000
    words:
      - text: 'Is '
        start_ms: 1000
        end_ms: 1200
      - text: 'this '
        start_ms: 1200
        end_ms: 1500
      - text: 'the '
        start_ms: 1500
        end_ms: 1700
      - text: 'real '
        start_ms: 1700
        end_ms: 2200
      - text: 'life'
        start_ms: 2200
        end_ms: 3000
"""

private const val SYNCED_LRC = """
[ti:Test Title]
[ar:Test Artist]
[00:10.50]First line
[00:15.500]Second line with 3 digits
[00:20.10]Third line without space
[00:25.00][00:30.00]Multi-timestamp chorus
[00:35.00]
[00:40.00]Last line
"""

private const val PLAIN_LYRICS = """
[Verse 1]
Is this the real life?
[Chorus]
Mama, just killed a man
"""

private fun dtoJson(
    id: Long = 18238251L,
    trackName: String = "Bohemian Rhapsody",
    artistName: String = "Queen",
    albumName: String? = "A Night at the Opera",
    duration: Double = 354.0,
    instrumental: Boolean = false,
    hasWordSync: Boolean = false,
    plainLyrics: String? = null,
    syncedLyrics: String? = null,
    lyricsfile: String? = null,
): String = buildJsonObject {
    put("id", id)
    put("trackName", trackName)
    put("artistName", artistName)
    if (albumName != null) put("albumName", albumName)
    put("duration", duration)
    put("instrumental", instrumental)
    put("hasWordSync", hasWordSync)
    if (plainLyrics != null) put("plainLyrics", plainLyrics)
    if (syncedLyrics != null) put("syncedLyrics", syncedLyrics)
    if (lyricsfile != null) put("lyricsfile", lyricsfile)
}.toString()

private fun EchoTestConfig.configureLrcLib(
    handler: suspend (EchoTestHttpRequest) -> EchoTestHttpResponse = { request ->
        when {
            request.url.contains("/api/search") ->
                jsonResponse("[${dtoJson(plainLyrics = PLAIN_LYRICS)}]")
            request.url.contains("/api/get") ->
                jsonResponse(dtoJson(plainLyrics = PLAIN_LYRICS))
            else -> textResponse("not found", statusCode = 404)
        }
    },
) {
    id = "lrclib_lyrics"
    packageId = "dev.brahmkshatriya.echo.extension.lrclib_lyrics"
    name = "LrcLib"
    version = "1.0.0"

    permissions {
        http("lrclib.net", "lr.example.com")
    }

    http { request -> handler(request) }
}

private fun rhapsodyTrack(
    title: String = "Bohemian Rhapsody",
    withAlbum: Boolean = true,
) = Track(
    id = "track-1",
    title = title,
    artists = listOf(Artist("artist-1", "Queen")),
    album = if (withAlbum) Album("album-1", "A Night at the Opera") else null,
    durationMs = 354_000L,
)

class LrcLibExtensionTest {

    @Test
    fun registersCapabilitiesAndSettings() = runTest(timeout = 30.seconds) {
        lrcLib.test(start = true, configure = { configureLrcLib() }) {
            assertTrue(Capability.LyricsForTrack in extension.capabilities)
            assertTrue(Capability.LyricsSearch in extension.capabilities)
            assertEquals(
                setOf(
                    SETTING_CLEAN_HEADERS,
                    SETTING_PREFER_SYNCED,
                    SETTING_PREFER_SYLLABLE_SYNC,
                    SETTING_SHOW_INSTRUMENTAL,
                    SETTING_CUSTOM_INSTANCE,
                ),
                extension.settingsSchema.map { it.key }.toSet(),
            )
        }
    }

    @Test
    fun lyricsForTrackReturnsSyllableSyncFromLyricsfile() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") -> jsonResponse(
                            dtoJson(
                                hasWordSync = true,
                                lyricsfile = LYRICSFILE,
                                syncedLyrics = SYNCED_LRC,
                                plainLyrics = PLAIN_LYRICS,
                            )
                        )
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
            },
        ) {
            val page = extension.lyricsForTrack(rhapsodyTrack())
            assertEquals(1, page.items.size)

            val lyrics = page.items.first()
            assertEquals("18238251", lyrics.id)
            assertEquals("Bohemian Rhapsody", lyrics.title)
            assertEquals("Queen • A Night at the Opera", lyrics.subtitle)

            val wordSync = assertIs<Lyrics.Word>(lyrics.content)
            val line = wordSync.lines.single()
            assertEquals(1000L, line.startMs)
            assertEquals(3000L, line.endMs)
            assertEquals(
                listOf("Is", "this", "the", "real", "life"),
                line.tokens.map { it.text },
            )
            assertEquals(
                listOf(" ", " ", " ", " ", ""),
                line.tokens.map { it.trailingSpace },
            )
            assertEquals(1000L, line.tokens.first().startMs)
            assertEquals(3000L, line.tokens.last().endMs)

            assertTrue(httpRequests.isNotEmpty())
            assertTrue(httpRequests.all { it.url.startsWith("https://lrclib.net/api/") })
            assertNotNull(httpRequests.first().header("User-Agent"))
        }
    }

    @Test
    fun syllableSyncCanBeDisabled() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") -> jsonResponse(
                            dtoJson(
                                hasWordSync = true,
                                lyricsfile = LYRICSFILE,
                                syncedLyrics = SYNCED_LRC,
                                plainLyrics = PLAIN_LYRICS,
                            )
                        )
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
                setting(SETTING_PREFER_SYLLABLE_SYNC, false)
            },
        ) {
            val lyrics = extension.lyricsForTrack(rhapsodyTrack()).items.first()
            val lineSync = assertIs<Lyrics.Line>(lyrics.content)
            assertEquals(
                "First line",
                lineSync.lines.first { it.startMs == 10500L }.text,
            )
        }
    }

    @Test
    fun syncedLyricsParsedToTimedLines() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") ->
                            jsonResponse(dtoJson(syncedLyrics = SYNCED_LRC))
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
            },
        ) {
            val lyrics = extension.lyricsForTrack(rhapsodyTrack()).items.first()
            val lineSync = assertIs<Lyrics.Line>(lyrics.content)
            val items = lineSync.lines
            assertTrue(items.isNotEmpty())

            // Metadata tags were skipped
            assertFalse(items.any { it.text.contains("Test Title") || it.text.contains("Test Artist") })

            // 10.50 s = 10,500 ms, ending at the next line
            val first = items.first { it.startMs == 10500L }
            assertEquals("First line", first.text)
            assertEquals(15500L, first.endMs)

            // 3-digit milliseconds: 15.500 s = 15,500 ms
            assertEquals("Second line with 3 digits", items.first { it.startMs == 15500L }.text)

            // Multi-timestamp line expanded to two entries
            assertTrue(items.any { it.startMs == 25000L && it.text == "Multi-timestamp chorus" })
            assertTrue(items.any { it.startMs == 30000L && it.text == "Multi-timestamp chorus" })

            // Empty line converted to a pause marker
            assertEquals("♪", items.first { it.startMs == 35000L }.text)

            // Last line gets a 4 s tail
            val last = items.first { it.startMs == 40000L }
            assertEquals("Last line", last.text)
            assertEquals(44000L, last.endMs)
        }
    }

    @Test
    fun plainLyricsCleaningRespectsSetting() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") ->
                            jsonResponse(dtoJson(plainLyrics = PLAIN_LYRICS))
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
            },
        ) {
            val lyrics = extension.lyricsForTrack(rhapsodyTrack()).items.first()
            val plain = assertIs<Lyrics.Simple>(lyrics.content)
            assertFalse(plain.text.contains("[Verse 1]"))
            assertFalse(plain.text.contains("[Chorus]"))
            assertTrue(plain.text.contains("Is this the real life?"))
            assertTrue(plain.text.contains("Mama, just killed a man"))
        }

        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") ->
                            jsonResponse(dtoJson(plainLyrics = PLAIN_LYRICS))
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
                setting(SETTING_CLEAN_HEADERS, false)
            },
        ) {
            val lyrics = extension.lyricsForTrack(rhapsodyTrack()).items.first()
            val plain = assertIs<Lyrics.Simple>(lyrics.content)
            assertTrue(plain.text.contains("[Verse 1]"))
        }
    }

    @Test
    fun instrumentalRespectsSetting() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") ->
                            jsonResponse(dtoJson(instrumental = true))
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
            },
        ) {
            val lyrics = extension.lyricsForTrack(rhapsodyTrack()).items.first()
            val plain = assertIs<Lyrics.Simple>(lyrics.content)
            assertEquals(INSTRUMENTAL_TEXT, plain.text)
        }

        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") ->
                            jsonResponse(dtoJson(instrumental = true))
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
                setting(SETTING_SHOW_INSTRUMENTAL, false)
            },
        ) {
            assertTrue(extension.lyricsForTrack(rhapsodyTrack()).items.isEmpty())
        }
    }

    @Test
    fun lyricsForTrackCleansDirtyTitleForExactLookup() = runTest(timeout = 30.seconds) {
        lrcLib.test(start = true, configure = { configureLrcLib() }) {
            val track = rhapsodyTrack(title = "Bohemian Rhapsody (Official Video) [Remastered]")
            val page = extension.lyricsForTrack(track)

            assertTrue(page.items.isNotEmpty())
            val request = httpRequests.first()
            assertTrue(request.url.startsWith("https://lrclib.net/api/get"), request.url)
            assertTrue(request.url.contains("Bohemian"), request.url)
            assertFalse(request.url.contains("Official"), request.url)
            assertFalse(request.url.contains("Remastered"), request.url)
            assertTrue(request.url.contains("artist_name=Queen"), request.url)
            assertTrue(request.url.contains("duration=354"), request.url)
        }
    }

    @Test
    fun searchLyricsFallsBackToCleanedQuery() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("Official") -> jsonResponse("[]")
                        request.url.contains("/api/search") ->
                            jsonResponse("[${dtoJson(plainLyrics = PLAIN_LYRICS)}]")
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
            },
        ) {
            val page = extension.searchLyrics("Bohemian Rhapsody (Official Video)")

            assertEquals(1, page.items.size)
            assertEquals(2, httpRequests.size)
            assertFalse(httpRequests.last().url.contains("Official"), httpRequests.last().url)
            assertTrue(httpRequests.last().url.contains("Bohemian"), httpRequests.last().url)
        }
    }

    @Test
    fun searchLyricsIgnoresBlankQuery() = runTest(timeout = 30.seconds) {
        lrcLib.test(start = true, configure = { configureLrcLib() }) {
            val page = extension.searchLyrics("   ")

            assertTrue(page.items.isEmpty())
            assertTrue(httpRequests.isEmpty())
        }
    }

    @Test
    fun loadLyricsFetchesByIdWhenContentMissing() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.endsWith("/api/get/18238251") ->
                            jsonResponse(dtoJson(hasWordSync = true, lyricsfile = LYRICSFILE))
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
            },
        ) {
            val deferred = Lyrics(
                id = "18238251",
                title = "Bohemian Rhapsody",
                subtitle = "Queen",
            )

            val loaded = extension.loadLyrics(deferred)
            assertIs<Lyrics.Word>(loaded.content)
            assertEquals("18238251", loaded.id)
            assertTrue(httpRequests.any { it.url.endsWith("/api/get/18238251") })
        }
    }

    @Test
    fun loadLyricsKeepsAlreadyLoadedContent() = runTest(timeout = 30.seconds) {
        lrcLib.test(start = true, configure = { configureLrcLib() }) {
            val preloaded = Lyrics(
                id = "1",
                title = "Song",
                content = Lyrics.Simple("hello"),
            )

            assertEquals(preloaded, extension.loadLyrics(preloaded))
            assertTrue(httpRequests.isEmpty())
        }
    }

    @Test
    fun customInstanceRoutesRequestsToConfiguredHost() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { request ->
                    when {
                        request.url.contains("/api/get") ->
                            jsonResponse(dtoJson(plainLyrics = PLAIN_LYRICS))
                        else -> textResponse("not found", statusCode = 404)
                    }
                }
                setting(SETTING_CUSTOM_INSTANCE, "https://lr.example.com/")
            },
        ) {
            val page = extension.lyricsForTrack(rhapsodyTrack())

            assertTrue(page.items.isNotEmpty())
            assertTrue(httpRequests.isNotEmpty())
            assertTrue(httpRequests.all { it.url.startsWith("https://lr.example.com/api/") })
        }
    }

    @Test
    fun httpErrorsDegradeGracefully() = runTest(timeout = 30.seconds) {
        lrcLib.test(
            start = true,
            configure = {
                configureLrcLib { textResponse("boom", statusCode = 500) }
            },
        ) {
            assertTrue(extension.lyricsForTrack(rhapsodyTrack()).items.isEmpty())
            assertTrue(extension.searchLyrics("Bohemian Rhapsody").items.isEmpty())

            val deferred = Lyrics(id = "5", title = "Song")
            assertEquals(deferred, extension.loadLyrics(deferred))
        }
    }

    @Test
    fun cleansTrackTitles() {
        assertEquals("Song Name", cleanTrackTitle("Song Name (Official Video)"))
        assertEquals("Song Name", cleanTrackTitle("Song Name [Official Music Video]"))
        assertEquals("Song Name", cleanTrackTitle("Song Name (Remastered 2021)"))
        assertEquals("Song Name", cleanTrackTitle("Song Name [MV]"))
        assertEquals("Song Name", cleanTrackTitle("Song Name [4K]"))
        assertEquals("Song Name", cleanTrackTitle("Song Name feat. Someone"))
        assertEquals("Song Name", cleanTrackTitle("Song Name ft. Someone Else"))
        assertEquals("Song Name", cleanTrackTitle("Song Name (feat. Someone)"))
        assertEquals("Song Name", cleanTrackTitle("  Song Name  "))
    }
}
