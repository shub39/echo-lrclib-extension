package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.Lyrics

internal fun parseSyncedLyrics(lyrics: String?, cleanHeaders: Boolean): Lyrics.Line? {
    if (lyrics.isNullOrBlank()) return null

    val parsed = mutableListOf<Pair<Long, String>>()
    for (rawLine in lyrics.lines()) {
        val line = rawLine.trim()
        if (line.isEmpty() || METADATA_TAG_REGEX.matches(line)) continue

        val matches = TIMESTAMP_REGEX.findAll(line).toList()
        if (matches.isEmpty()) continue

        var text = line.substring(matches.last().range.last + 1).trim()
        if (cleanHeaders && SECTION_HEADER_REGEX.matches(text)) text = ""
        val lyricText = text.ifBlank { "♪" }

        for (match in matches) {
            val (minutes, seconds, fraction) = match.destructured
            val millis = when (fraction.length) {
                1 -> fraction.toLong() * 100
                2 -> fraction.toLong() * 10
                3 -> fraction.toLong()
                else -> 0L
            }
            parsed.add(minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + millis to lyricText)
        }
    }
    if (parsed.isEmpty()) return null

    parsed.sortBy { it.first }
    return Lyrics.Line(
        parsed.mapIndexed { index, (start, text) ->
            val next = parsed.getOrNull(index + 1)?.first
            val end = when {
                next == null -> start + 4_000
                next > start -> next
                else -> start + 1_000
            }
            Lyrics.LineLyric(start, end, text)
        }
    )
}

internal fun parsePlainLyrics(lyrics: String, cleanHeaders: Boolean): Lyrics.Simple? {
    var lines = lyrics.trim().lines().map { it.trim() }
    if (cleanHeaders) {
        lines = lines.filterNot {
            SECTION_HEADER_REGEX.matches(it) || METADATA_TAG_REGEX.matches(it)
        }
    }
    val text = lines.joinToString("\n").trim()
    return if (text.isNotEmpty()) Lyrics.Simple(text) else null
}

internal fun cleanTrackTitle(title: String): String = title
    .replace(NOISE_REGEX, "")
    .replace(FEATURE_REGEX, "")
    .trim()
    .removeSuffix("()")
    .removeSuffix("[]")
    .trim()

private val NOISE_REGEX = Regex(
    "(?i)\\s*[\\[(](?:official\\s*(?:video|audio|music\\s*video|lyric\\s*video|visualizer)?|remastered(?:\\s*\\d{4})?|remaster|hd|4k|audio|lyrics|mv|m/v|live|bonus\\s*track)[\\])]"
)
private val FEATURE_REGEX = Regex(
    "(?i)\\s*(?:[\\(\\[]\\s*)?(?:feat|ft|featuring)\\.?\\s+.*?(?:[\\]\\)]|$)"
)
private val METADATA_TAG_REGEX = Regex(
    "^\\[(ti|ar|al|by|offset|re|ve|length):.*?\\]$",
    RegexOption.IGNORE_CASE
)
private val SECTION_HEADER_REGEX = Regex(
    "^\\[(Verse|Chorus|Bridge|Outro|Intro|Pre-Chorus|Hook|Interlude|Refrain|Solo|Drop).*?\\]$",
    RegexOption.IGNORE_CASE
)
private val TIMESTAMP_REGEX = Regex(
    "\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?\\]"
)
