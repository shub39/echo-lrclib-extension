package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.Extension
import dev.brahmkshatriya.echo.dsl.extension
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.toFeedPage
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json

@Extension("lrclib_lyrics")
val lrclib = extension {
    val cleanHeaders by settings.switch(
        key = "clean_headers",
        title = "Strip LRC Metadata Tags",
        default = true,
        summary = "Removes [ti:], [ar:], [al:], [by:] tags and section headers from lyrics",
    )
    val preferSynced by settings.switch(
        key = "prefer_synced",
        title = "Prefer Synced Lyrics",
        default = true,
        summary = "Prefer time-synced lyrics over plain text when available",
    )
    val showInstrumental by settings.switch(
        key = "show_instrumental",
        title = "Show Instrumental Notice",
        default = true,
        summary = "Display ♪ Instrumental ♪ for instrumental tracks",
    )
    val customInstance by settings.text(
        key = "custom_instance",
        title = "Custom LRCLIB Instance",
        hint = DEFAULT_BASE_URL,
        summary = "Optional: self-hosted LRCLIB instance URL",
    )

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // Returns null on any failure so that the next fallback tier can run.
    suspend fun httpGet(path: String, vararg params: Pair<String, String?>): String? {
        val baseUrl = customInstance.value.trim().removeSuffix("/").ifBlank { DEFAULT_BASE_URL }
        return try {
            val response = http.get("$baseUrl/$path") {
                header("User-Agent", USER_AGENT)
                header("Accept", "application/json")
                params.forEach { (name, value) -> if (value != null) parameter(name, value) }
            }
            if (response.status.value in 200..299) response.bodyAsText() else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun decodeDto(body: String?): LrcGetDto? =
        body?.let { runCatching { json.decodeFromString<LrcGetDto>(it) }.getOrNull() }

    suspend fun getExact(
        title: String,
        artist: String,
        album: String?,
        duration: Long?,
    ): LrcGetDto? = decodeDto(
        httpGet(
            "api/get",
            "track_name" to title,
            "artist_name" to artist,
            "album_name" to album?.ifBlank { null },
            "duration" to duration?.toString(),
        )
    )

    suspend fun searchApi(vararg params: Pair<String, String?>): List<LrcGetDto> {
        val body = httpGet("api/search", *params) ?: return emptyList()
        return runCatching { json.decodeFromString<List<LrcGetDto>>(body) }
            .getOrDefault(emptyList())
    }

    fun toLyrics(dto: LrcGetDto): Lyrics? {
        val title = dto.trackName?.ifBlank { null }
            ?: dto.name?.ifBlank { null }
            ?: return null

        val clean = cleanHeaders.value
        val synced = { parseSyncedLyrics(dto.syncedLyrics, clean) }
        val plain = { dto.plainLyrics?.let { parsePlainLyrics(it, clean) } }
        val content = when {
            dto.instrumental ->
                if (showInstrumental.value) Lyrics.Simple("♪ Instrumental ♪") else null
            preferSynced.value -> synced() ?: plain()
            else -> plain() ?: synced()
        }
        if (content == null && !dto.instrumental) return null

        return Lyrics(
            id = dto.id.toString(),
            title = title,
            subtitle = listOfNotNull(
                dto.artistName?.ifBlank { null },
                dto.albumName?.ifBlank { null },
            ).joinToString(" • ").ifBlank { null },
            content = content,
        )
    }

    // Echo needs unique ids in a lyrics list.
    fun toLyricsList(dtos: List<LrcGetDto>): List<Lyrics> =
        dtos.distinctBy { it.id }.mapNotNull { toLyrics(it) }

    suspend fun findTrack(track: Track): List<LrcGetDto> {
        val rawTitle = track.title.trim()
        val title = cleanTrackTitle(rawTitle)
        val artist = track.artists.firstOrNull()?.name?.trim().orEmpty()
        val album = track.album?.title?.trim()
        val duration = track.durationMs?.takeIf { it > 0 }?.let { it / 1000 }

        // Exact lookups: full metadata, then without album and duration, then raw title.
        if (title.isNotBlank() && artist.isNotBlank()) {
            getExact(title, artist, album, duration)?.let { return listOf(it) }
            if (duration != null) {
                getExact(title, artist, null, null)?.let { return listOf(it) }
            }
        }
        if (rawTitle.isNotBlank() && rawTitle != title && artist.isNotBlank()) {
            getExact(rawTitle, artist, album, duration)?.let { return listOf(it) }
        }

        // Searches: by field, then free text, then free text with the raw title.
        if (title.isNotBlank()) {
            val results = searchApi("track_name" to title, "artist_name" to artist.ifBlank { null })
            if (results.isNotEmpty()) return results
        }
        val query = "$title $artist".trim()
        if (query.isNotBlank()) {
            val results = searchApi("q" to query)
            if (results.isNotEmpty()) return results
        }
        return if (rawTitle != title) searchApi("q" to "$rawTitle $artist".trim()) else emptyList()
    }

    lyrics {
        forTrack { track, _ ->
            toLyricsList(findTrack(track)).toFeedPage()
        }

        search { query, _ ->
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@search emptyList<Lyrics>().toFeedPage()

            var results = toLyricsList(searchApi("q" to trimmed))
            val cleaned = cleanTrackTitle(trimmed)
            if (results.isEmpty() && cleaned.isNotBlank() && cleaned != trimmed) {
                results = toLyricsList(searchApi("q" to cleaned))
            }
            results.toFeedPage()
        }

        load { lyrics ->
            if (lyrics.content != null) return@load lyrics
            val id = lyrics.id.toLongOrNull() ?: return@load lyrics
            decodeDto(httpGet("api/get/$id"))?.let { toLyrics(it) } ?: lyrics
        }
    }
}

private const val DEFAULT_BASE_URL = "https://lrclib.net"
private const val USER_AGENT =
    "Echo-LrcLib-Extension/1.0.0 (https://github.com/shub39/echo-lrclib-extension)"
