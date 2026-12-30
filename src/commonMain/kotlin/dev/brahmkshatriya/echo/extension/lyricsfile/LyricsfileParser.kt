/*
 * Copyright (C) 2026 Shubham Gorai
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package dev.brahmkshatriya.echo.extension.lyricsfile

import dev.brahmkshatriya.echo.models.Lyrics

/**
 * Parser for Lyricsfile 1.0 documents, the YAML format LRCLIB serves in its `lyricsfile` field.
 *
 * Ported from Rush (`com.shub39.rush.shared.core.util.LyricsfileParser`) and mapped onto Echo's
 * word/syllable-synced model: every `lines[]` entry becomes a [Lyrics.WordsLyric] whose
 * [Lyrics.WordsLyric.tokens] are the timed `words[]` segments. Segment text carries the spacing
 * allowed by the specification, so each token keeps its text minus trailing whitespace and stores
 * that whitespace in [Lyrics.TimedToken.trailingSpace]; `Hel`, `lo ` and `world` therefore become
 * the three tokens `Hel`, `lo ` and `world` and highlight syllable by syllable.
 *
 * Documents that are malformed, use an unknown version, are marked instrumental, or carry no word
 * timings yield null.
 */
object LyricsfileParser {
    private const val SUPPORTED_VERSION = "1.0"

    fun isValidLyricsfile(raw: String): Boolean = parseLyricsfile(raw) != null

    fun parseLyricsfile(raw: String): List<Lyrics.WordsLyric>? {
        val document = MiniYaml.parse(raw) as? YamlValue.Mapping ?: return null
        val version = document.entries["version"] as? YamlValue.Text ?: return null
        if (version.value != SUPPORTED_VERSION) return null

        val metadata = document.entries["metadata"] as? YamlValue.Mapping
        val instrumental = (metadata?.entries?.get("instrumental") as? YamlValue.Flag)?.value ?: false
        if (instrumental) return null

        val lines = document.entries["lines"] as? YamlValue.Sequence ?: return null
        val parsed = lines.items.mapNotNull { it.toRawLine() }.sortedBy { it.startMs }
        if (parsed.isEmpty()) return null
        if (parsed.none { it.segments.isNotEmpty() }) return null

        val wordLines = parsed.mapIndexed { index, line ->
            line.toWordsLyric(parsed.getOrNull(index + 1)?.startMs)
        }.filter { it.tokens.isNotEmpty() }
        return wordLines.ifEmpty { null }
    }

    private fun YamlValue.toRawLine(): RawLine? {
        val mapping = this as? YamlValue.Mapping ?: return null
        val text = (mapping.entries["text"] as? YamlValue.Text)?.value ?: return null
        val startMs = (mapping.entries["start_ms"] as? YamlValue.Integer)?.value ?: return null
        if (startMs < 0) return null
        val endMs = (mapping.entries["end_ms"] as? YamlValue.Integer)?.value?.takeIf { it >= startMs }
        val segments = (mapping.entries["words"] as? YamlValue.Sequence)
            ?.items
            ?.mapNotNull { it.toRawSegment() }
            .orEmpty()
        return RawLine(text = text, startMs = startMs, endMs = endMs, segments = segments)
    }

    private fun YamlValue.toRawSegment(): RawSegment? {
        val mapping = this as? YamlValue.Mapping ?: return null
        val text = (mapping.entries["text"] as? YamlValue.Text)?.value ?: return null
        val startMs = (mapping.entries["start_ms"] as? YamlValue.Integer)?.value ?: return null
        if (startMs < 0) return null
        val endMs = (mapping.entries["end_ms"] as? YamlValue.Integer)?.value?.takeIf { it >= startMs }
        return RawSegment(text = text, startMs = startMs, endMs = endMs)
    }

    private data class RawSegment(val text: String, val startMs: Long, val endMs: Long?)

    private data class RawLine(
        val text: String,
        val startMs: Long,
        val endMs: Long?,
        val segments: List<RawSegment>,
    )

    private data class TimedText(
        val text: String,
        val trailingSpace: String,
        val startMs: Long,
        val endMs: Long?,
    )

    private fun RawLine.toWordsLyric(nextStartMs: Long?): Lyrics.WordsLyric {
        val timed = buildTimedTokens(nextStartMs)
        val tokens = timed.mapIndexed { index, token ->
            val tokenEnd = token.endMs
                ?: timed.getOrNull(index + 1)?.startMs
                ?: endMs
                ?: token.startMs
            Lyrics.TimedToken(
                text = token.text,
                startMs = token.startMs,
                endMs = maxOf(tokenEnd, token.startMs),
                trailingSpace = token.trailingSpace,
            )
        }
        val maxTokenEnd = tokens.maxOfOrNull { it.endMs } ?: startMs
        return Lyrics.WordsLyric(
            startMs = startMs,
            endMs = maxOf(endMs ?: maxTokenEnd, maxTokenEnd, startMs),
            tokens = tokens,
        )
    }

    private fun RawLine.buildTimedTokens(nextStartMs: Long?): List<TimedText> {
        if (segments.isEmpty()) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return emptyList()
            val fallbackEnd = endMs ?: nextStartMs ?: startMs
            return listOf(
                TimedText(
                    text = trimmed,
                    trailingSpace = "",
                    startMs = startMs,
                    endMs = maxOf(fallbackEnd, startMs),
                )
            )
        }

        // Segment text carries the spacing, so only split by segment when it reconstructs the line.
        val reconstructed = segments.joinToString("") { it.text }.trim()
        return if (reconstructed == text.trim()) tokenizeSegments(segments) else tokenizeWords(segments)
    }

    /** Keeps the specification's segment granularity (syllables when the file provides them). */
    private fun tokenizeSegments(segments: List<RawSegment>): List<TimedText> {
        val tokens = mutableListOf<TimedText>()
        for (segment in segments) {
            val trimmedEnd = segment.text.trimEnd()
            if (trimmedEnd.isEmpty()) {
                // Whitespace-only segment: fold its spacing into the previous token.
                val lastIndex = tokens.lastIndex
                if (lastIndex >= 0) {
                    val previous = tokens[lastIndex]
                    tokens[lastIndex] = previous.copy(trailingSpace = previous.trailingSpace + segment.text)
                }
                continue
            }
            tokens.add(
                TimedText(
                    text = trimmedEnd,
                    trailingSpace = segment.text.substring(trimmedEnd.length),
                    startMs = segment.startMs,
                    endMs = segment.endMs,
                )
            )
        }
        return tokens
    }

    /**
     * Fallback when the segments do not reconstruct the line text: merges segments into words,
     * breaking on the whitespace the format keeps in segment text, so `Hel`, `lo ` and `world`
     * become the words `Hello` and `world`.
     */
    private fun tokenizeWords(segments: List<RawSegment>): List<TimedText> {
        val words = mutableListOf<TimedText>()
        val builder = StringBuilder()
        var wordStartMs: Long? = null
        var wordEndMs: Long? = null

        fun flush() {
            val start = wordStartMs ?: return
            val word = builder.toString().trim()
            builder.clear()
            wordStartMs = null
            val end = wordEndMs
            wordEndMs = null
            if (word.isNotEmpty()) {
                words.add(TimedText(text = word, trailingSpace = " ", startMs = start, endMs = end))
            }
        }

        for (segment in segments) {
            if (segment.text.isBlank()) {
                flush()
                continue
            }
            if (wordStartMs == null) wordStartMs = segment.startMs
            builder.append(segment.text)
            val segmentEnd = segment.endMs
            if (segmentEnd != null) wordEndMs = maxOf(wordEndMs ?: segmentEnd, segmentEnd)
            if (segment.text.last().isWhitespace()) flush()
        }
        flush()

        // No trailing space after the final word so the line renders without a dangling space.
        return words.mapIndexed { index, word ->
            if (index == words.lastIndex) word.copy(trailingSpace = "") else word
        }
    }
}
