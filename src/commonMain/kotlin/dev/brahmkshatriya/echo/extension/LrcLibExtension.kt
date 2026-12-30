package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.Extension
import dev.brahmkshatriya.echo.dsl.extension
import dev.brahmkshatriya.echo.extension.lyricsfile.LyricsfileParser
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.toFeedPage
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json

/**
 * LRCLIB lyrics extension for Echo.
 *
 * The `@Extension` identifier must match the `extension("lrclib_lyrics")` entry in `build.gradle.kts`.
 */
@Extension("lrclib_lyrics")
val lrcLib = extension {
    val cleanHeaders by settings.switch(
        key = SETTING_CLEAN_HEADERS,
        title = "Strip LRC Metadata Tags",
        default = SETTING_CLEAN_HEADERS_DEFAULT,
        summary = "Removes [ti:], [ar:], [al:], [by:] tags and section headers from lyrics.",
    )
    val preferSynced by settings.switch(
        key = SETTING_PREFER_SYNCED,
        title = "Prefer Synced Lyrics",
        default = SETTING_PREFER_SYNCED_DEFAULT,
        summary = "Prefer time-synced lyrics over plain text when available.",
    )
    val preferSyllableSync by settings.switch(
        key = SETTING_PREFER_SYLLABLE_SYNC,
        title = "Prefer Syllable Sync",
        default = SETTING_PREFER_SYLLABLE_SYNC_DEFAULT,
        summary = "Use word/syllable-synced lyrics when LRCLIB provides them.",
    )
    val showInstrumental by settings.switch(
        key = SETTING_SHOW_INSTRUMENTAL,
        title = "Show Instrumental Notice",
        default = SETTING_SHOW_INSTRUMENTAL_DEFAULT,
        summary = "Display ♪ Instrumental ♪ for instrumental tracks.",
    )
    val customInstance by settings.text(
        key = SETTING_CUSTOM_INSTANCE,
        title = "Custom LRCLIB Instance",
        default = "",
        hint = DEFAULT_BASE_URL,
        summary = "Optional: Custom self-hosted LRCLIB instance URL (defaults to https://lrclib.net).",
    )

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun baseUrl(): String =
        customInstance.value.trim().ifBlank { DEFAULT_BASE_URL }.trimEnd('/')

    suspend fun getLyrics(params: List<Pair<String, String>>): LrcGetDto? = runCatching<LrcGetDto?> {
        val response = http.get("${baseUrl()}/api/get") {
            header(USER_AGENT_HEADER, USER_AGENT)
            header(ACCEPT_HEADER, ACCEPT_JSON)
            for ((name, value) in params) parameter(name, value)
        }
        if (response.status.value !in 200..299) return@runCatching null
        json.decodeFromString<LrcGetDto>(response.bodyAsText())
    }.getOrNull()

    suspend fun getLyricsById(id: Long): LrcGetDto? = runCatching<LrcGetDto?> {
        val response = http.get("${baseUrl()}/api/get/$id") {
            header(USER_AGENT_HEADER, USER_AGENT)
            header(ACCEPT_HEADER, ACCEPT_JSON)
        }
        if (response.status.value !in 200..299) return@runCatching null
        json.decodeFromString<LrcGetDto>(response.bodyAsText())
    }.getOrNull()

    suspend fun searchLyrics(params: List<Pair<String, String>>): List<LrcGetDto> = runCatching {
        val response = http.get("${baseUrl()}/api/search") {
            header(USER_AGENT_HEADER, USER_AGENT)
            header(ACCEPT_HEADER, ACCEPT_JSON)
            for ((name, value) in params) parameter(name, value)
        }
        if (response.status.value !in 200..299) return@runCatching emptyList<LrcGetDto>()
        json.decodeFromString<List<LrcGetDto>>(response.bodyAsText())
    }.getOrElse { emptyList() }

    suspend fun getExactLyrics(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSeconds: Int?,
    ): LrcGetDto? {
        val params = buildList {
            add("track_name" to trackName)
            add("artist_name" to artistName)
            if (!albumName.isNullOrBlank()) add("album_name" to albumName)
            if (durationSeconds != null && durationSeconds > 0) {
                add("duration" to durationSeconds.toString())
            }
        }
        return getLyrics(params)
    }

    fun toLyrics(dto: LrcGetDto): Lyrics? = dtoToLyrics(
        dto = dto,
        cleanHeaders = cleanHeaders.value,
        preferSynced = preferSynced.value,
        preferSyllableSync = preferSyllableSync.value,
        showInstrumental = showInstrumental.value,
    )

    suspend fun findTrackLyrics(track: Track): List<Lyrics> {
        val rawTitle = track.title.trim()
        val cleanTitle = cleanTrackTitle(rawTitle)
        val artist = track.artists.firstOrNull()?.name?.trim().orEmpty()
        val album = track.album?.title?.trim()
        val durationSeconds = track.durationMs?.takeIf { it > 0 }?.let { (it / 1000).toInt() }

        val collected = mutableListOf<LrcGetDto>()
        val seenIds = mutableSetOf<Long>()

        fun add(dto: LrcGetDto?) {
            if (dto != null && seenIds.add(dto.id)) collected.add(dto)
        }

        fun addAll(dtos: List<LrcGetDto>) {
            for (dto in dtos) add(dto)
        }

        // Tier 1: Exact match lookup via /api/get with clean metadata and duration
        if (cleanTitle.isNotBlank() && artist.isNotBlank()) {
            add(getExactLyrics(cleanTitle, artist, album, durationSeconds))

            // Tier 2: If not found with duration, try without duration/album
            if (collected.isEmpty() && durationSeconds != null) {
                add(getExactLyrics(cleanTitle, artist, null, null))
            }
        }

        // Tier 3: If clean metadata differed from raw title, try raw title exact lookup
        if (collected.isEmpty() && rawTitle.isNotBlank() && rawTitle != cleanTitle && artist.isNotBlank()) {
            add(getExactLyrics(rawTitle, artist, album, durationSeconds))
        }

        // Tier 4: Targeted search by track_name and artist_name
        if (collected.isEmpty() && cleanTitle.isNotBlank()) {
            val params = buildList {
                add("track_name" to cleanTitle)
                if (artist.isNotBlank()) add("artist_name" to artist)
            }
            addAll(searchLyrics(params))
        }

        // Tier 5: General query search fallback
        if (collected.isEmpty()) {
            val query = if (artist.isNotBlank()) "$cleanTitle $artist" else cleanTitle
            if (query.isNotBlank()) addAll(searchLyrics(listOf("q" to query)))
        }

        // Tier 6: Fallback to raw title search if clean search was empty
        if (collected.isEmpty() && rawTitle != cleanTitle) {
            val query = if (artist.isNotBlank()) "$rawTitle $artist" else rawTitle
            if (query.isNotBlank()) addAll(searchLyrics(listOf("q" to query)))
        }

        return collected.mapNotNull { toLyrics(it) }
    }

    lyrics {
        forTrack { track, _ ->
            findTrackLyrics(track).toFeedPage()
        }

        search { query, _ ->
            val trimmedQuery = query.trim()
            if (trimmedQuery.isEmpty()) return@search emptyList<Lyrics>().toFeedPage()

            val results = searchLyrics(listOf("q" to trimmedQuery))
            val found = results.mapNotNull { toLyrics(it) }

            if (found.isEmpty()) {
                val cleanedQuery = cleanTrackTitle(trimmedQuery)
                if (cleanedQuery.isNotBlank() && cleanedQuery != trimmedQuery) {
                    return@search searchLyrics(listOf("q" to cleanedQuery))
                        .mapNotNull { toLyrics(it) }
                        .toFeedPage()
                }
            }

            found.toFeedPage()
        }

        load { lyrics ->
            if (lyrics.content != null) return@load lyrics
            val id = lyrics.id.toLongOrNull() ?: return@load lyrics
            val dto = getLyricsById(id) ?: return@load lyrics
            val content = resolveContent(
                dto = dto,
                cleanHeaders = cleanHeaders.value,
                preferSynced = preferSynced.value,
                preferSyllableSync = preferSyllableSync.value,
                showInstrumental = showInstrumental.value,
            ) ?: return@load lyrics
            lyrics.copy(content = content)
        }
    }
}

internal fun dtoToLyrics(
    dto: LrcGetDto,
    cleanHeaders: Boolean,
    preferSynced: Boolean,
    preferSyllableSync: Boolean,
    showInstrumental: Boolean,
): Lyrics? {
    val title = dto.trackName?.takeIf { it.isNotBlank() }
        ?: dto.name?.takeIf { it.isNotBlank() }
        ?: return null

    val subtitle = listOfNotNull(
        dto.artistName?.takeIf { it.isNotBlank() },
        dto.albumName?.takeIf { it.isNotBlank() },
    ).joinToString(" • ")

    val content = resolveContent(
        dto = dto,
        cleanHeaders = cleanHeaders,
        preferSynced = preferSynced,
        preferSyllableSync = preferSyllableSync,
        showInstrumental = showInstrumental,
    ) ?: return null

    return Lyrics(
        id = dto.id.toString(),
        title = title,
        subtitle = subtitle.ifBlank { null },
        content = content,
    )
}

/**
 * Picks the best available lyrics payload: word/syllable sync from the Lyricsfile 1.0
 * `lyricsfile` field, then LRC line sync, then plain text, mirroring the legacy preference order.
 */
internal fun resolveContent(
    dto: LrcGetDto,
    cleanHeaders: Boolean,
    preferSynced: Boolean,
    preferSyllableSync: Boolean,
    showInstrumental: Boolean,
): Lyrics.Content? {
    if (dto.instrumental) {
        return if (showInstrumental) Lyrics.Simple(INSTRUMENTAL_TEXT) else null
    }

    val wordSync = dto.lyricsfile
        ?.takeIf { it.isNotBlank() }
        ?.let { LyricsfileParser.parseLyricsfile(it) }
        ?.let { Lyrics.Word(it) }
    val lineSync = dto.syncedLyrics
        ?.takeIf { it.isNotBlank() }
        ?.let { parseSyncedLyrics(it, cleanHeaders) }
    val plain = dto.plainLyrics
        ?.takeIf { it.isNotBlank() }
        ?.let { parsePlainLyrics(it, cleanHeaders) }

    return when {
        preferSyllableSync && wordSync != null -> wordSync
        preferSynced && lineSync != null -> lineSync
        plain != null -> plain
        lineSync != null -> lineSync
        wordSync != null -> wordSync
        else -> null
    }
}

internal fun parseSyncedLyrics(lyricsString: String, cleanHeaders: Boolean): Lyrics.Line? {
    if (lyricsString.isBlank()) return null

    val parsed = mutableListOf<Pair<Long, String>>()

    for (rawLine in lyricsString.lines()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        if (METADATA_TAG_REGEX.matches(line)) continue

        val lineTimestamps = mutableListOf<Long>()
        var lastMatchEnd = 0
        for (match in TIMESTAMP_REGEX.findAll(line)) {
            val minutes = match.groupValues[1].toLongOrNull() ?: 0L
            val seconds = match.groupValues[2].toLongOrNull() ?: 0L
            val fraction = match.groupValues[3]
            val millis = when (fraction.length) {
                1 -> fraction.toLong() * 100L
                2 -> fraction.toLong() * 10L
                3 -> fraction.toLong()
                else -> 0L
            }
            lineTimestamps.add(minutes * 60_000L + seconds * 1_000L + millis)
            lastMatchEnd = match.range.last + 1
        }
        if (lineTimestamps.isEmpty()) continue

        var text = line.substring(lastMatchEnd).trim()
        if (cleanHeaders && SECTION_HEADER_REGEX.matches(text)) text = ""

        val lyricText = text.ifBlank { "♪" }
        for (time in lineTimestamps) parsed.add(time to lyricText)
    }

    if (parsed.isEmpty()) return null

    parsed.sortBy { it.first }

    val lines = parsed.mapIndexed { index, (startTime, text) ->
        val endTime = if (index < parsed.size - 1) {
            val nextStart = parsed[index + 1].first
            if (nextStart > startTime) nextStart else startTime + 1_000L
        } else {
            startTime + 4_000L
        }
        Lyrics.LineLyric(startMs = startTime, endMs = endTime, text = text)
    }
    return Lyrics.Line(lines)
}

internal fun parsePlainLyrics(plainLyrics: String, cleanHeaders: Boolean): Lyrics.Simple? {
    val trimmed = plainLyrics.trim()
    if (trimmed.isEmpty()) return null

    val lines = trimmed.lines().map { it.trim() }
    val filtered = if (cleanHeaders) {
        lines.filterNot { line ->
            SECTION_HEADER_REGEX.matches(line) || METADATA_TAG_REGEX.matches(line)
        }
    } else {
        lines
    }

    val text = filtered.joinToString("\n").trim()
    return if (text.isNotEmpty()) Lyrics.Simple(text) else null
}

internal fun cleanTrackTitle(title: String): String =
    title
        .replace(NOISE_REGEX, "")
        .replace(FEATURE_REGEX, "")
        .trim()
        .removeSuffix("()")
        .removeSuffix("[]")
        .trim()

internal const val SETTING_CLEAN_HEADERS = "clean_headers"
internal const val SETTING_CLEAN_HEADERS_DEFAULT = true

internal const val SETTING_PREFER_SYNCED = "prefer_synced"
internal const val SETTING_PREFER_SYNCED_DEFAULT = true

internal const val SETTING_PREFER_SYLLABLE_SYNC = "prefer_syllable_sync"
internal const val SETTING_PREFER_SYLLABLE_SYNC_DEFAULT = true

internal const val SETTING_SHOW_INSTRUMENTAL = "show_instrumental"
internal const val SETTING_SHOW_INSTRUMENTAL_DEFAULT = true

internal const val SETTING_CUSTOM_INSTANCE = "custom_instance"

internal const val DEFAULT_BASE_URL = "https://lrclib.net"
internal const val USER_AGENT =
    "Echo-LrcLib-Extension/1.0.0 (https://github.com/shub39/echo-lrclib-extension)"
internal const val INSTRUMENTAL_TEXT = "♪ Instrumental ♪"

private const val USER_AGENT_HEADER = "User-Agent"
private const val ACCEPT_HEADER = "Accept"
private const val ACCEPT_JSON = "application/json"

private val NOISE_REGEX = Regex(
    """(?i)\s*[\[(](?:official\s*(?:video|audio|music\s*video|lyric\s*video|visualizer)?|remastered(?:\s*\d{4})?|remaster|hd|4k|audio|lyrics|mv|m/v|live|bonus\s*track)[\])]"""
)
private val FEATURE_REGEX = Regex(
    """(?i)\s*(?:[\(\[]\s*)?(?:feat|ft|featuring)\.?\s+.*?(?:[\]\)]|$)"""
)
private val METADATA_TAG_REGEX = Regex(
    """^\[(ti|ar|al|by|offset|re|ve|length):.*?\]$""",
    RegexOption.IGNORE_CASE,
)
private val SECTION_HEADER_REGEX = Regex(
    """^\[(Verse|Chorus|Bridge|Outro|Intro|Pre-Chorus|Hook|Interlude|Refrain|Solo|Drop).*?\]$""",
    RegexOption.IGNORE_CASE,
)
private val TIMESTAMP_REGEX = Regex(
    """\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]"""
)
