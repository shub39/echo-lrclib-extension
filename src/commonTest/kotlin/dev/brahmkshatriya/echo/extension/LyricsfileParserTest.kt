package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.extension.lyricsfile.LyricsfileParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsfileParserTest {

    private val specExample = """
        version: '1.0'

        metadata:
          title: 'Example Song'
          artist: 'Example Artist'
          language: 'en'
          instrumental: false

        lines:
          - text: 'Hello world'
            start_ms: 1200
            end_ms: 2800
            words:
              - text: 'Hello '
                start_ms: 1200
                end_ms: 1900
              - text: 'world'
                start_ms: 1900
                end_ms: 2800

        plain: |
          Hello world
    """.trimIndent()

    @Test
    fun parsesSpecificationExample() {
        assertTrue(LyricsfileParser.isValidLyricsfile(specExample))

        val lines = assertNotNull(LyricsfileParser.parseLyricsfile(specExample))
        assertEquals(1, lines.size)

        val line = lines.first()
        assertEquals(1200L, line.startMs)
        assertEquals(2800L, line.endMs)
        assertEquals(2, line.tokens.size)

        val first = line.tokens[0]
        assertEquals("Hello", first.text)
        assertEquals(" ", first.trailingSpace)
        assertEquals(1200L, first.startMs)
        assertEquals(1900L, first.endMs)

        val second = line.tokens[1]
        assertEquals("world", second.text)
        assertEquals("", second.trailingSpace)
        assertEquals(1900L, second.startMs)
        assertEquals(2800L, second.endMs)
    }

    @Test
    fun acceptsWindowsLineEndings() {
        val lines = assertNotNull(
            LyricsfileParser.parseLyricsfile(specExample.replace("\n", "\r\n"))
        )
        assertEquals("Hello", lines.first().tokens.first().text)
    }

    @Test
    fun keepsSyllableSegmentsAsTokens() {
        val lines = assertNotNull(
            LyricsfileParser.parseLyricsfile(
                """
                version: '1.0'
                metadata:
                  title: 't'
                  artist: 'a'
                lines:
                  - text: 'Hello world'
                    start_ms: 1000
                    words:
                      - text: 'Hel'
                        start_ms: 1000
                        end_ms: 1200
                      - text: 'lo '
                        start_ms: 1200
                        end_ms: 1500
                      - text: 'world'
                        start_ms: 1500
                        end_ms: 2000
                """.trimIndent()
            )
        )

        assertEquals(1, lines.size)
        val line = lines.first()
        assertEquals(listOf("Hel", "lo", "world"), line.tokens.map { it.text })
        assertEquals(listOf("", " ", ""), line.tokens.map { it.trailingSpace })
        assertEquals(listOf(1000L, 1200L, 1500L), line.tokens.map { it.startMs })
        assertEquals(listOf(1200L, 1500L, 2000L), line.tokens.map { it.endMs })
        assertEquals(2000L, line.endMs)
    }

    @Test
    fun regroupsSegmentsIntoWordsWhenTheyDoNotRebuildTheLine() {
        val lines = assertNotNull(
            LyricsfileParser.parseLyricsfile(
                """
                version: '1.0'
                metadata:
                  title: 't'
                  artist: 'a'
                lines:
                  - text: 'Hello world'
                    start_ms: 1000
                    words:
                      - text: 'Hello '
                        start_ms: 1000
                        end_ms: 1200
                      - text: 'wrld'
                        start_ms: 1200
                        end_ms: 1400
                """.trimIndent()
            )
        )

        val tokens = lines.first().tokens
        assertEquals(listOf("Hello", "wrld"), tokens.map { it.text })
        assertEquals(listOf(" ", ""), tokens.map { it.trailingSpace })
        assertEquals(1000L, tokens[0].startMs)
        assertEquals(1400L, tokens[1].endMs)
    }

    @Test
    fun keepsCjkSegmentsWithoutSpaces() {
        val lines = assertNotNull(
            LyricsfileParser.parseLyricsfile(
                """
                version: '1.0'
                metadata:
                  title: 't'
                  artist: 'a'
                  language: 'ja'
                lines:
                  - text: 'こんにちは'
                    start_ms: 1000
                    words:
                      - text: 'こ'
                        start_ms: 1000
                      - text: 'ん'
                        start_ms: 1100
                      - text: 'に'
                        start_ms: 1200
                      - text: 'ち'
                        start_ms: 1300
                      - text: 'は'
                        start_ms: 1400
                """.trimIndent()
            )
        )

        val tokens = lines.first().tokens
        assertEquals(listOf("こ", "ん", "に", "ち", "は"), tokens.map { it.text })
        assertTrue(tokens.all { it.trailingSpace.isEmpty() })
        assertEquals(1100L, tokens[0].endMs)
        assertEquals(1400L, tokens[4].endMs)
    }

    @Test
    fun fallsBackWhenEndTimesAreMissing() {
        val lines = assertNotNull(
            LyricsfileParser.parseLyricsfile(
                """
                version: '1.0'
                metadata:
                  title: 't'
                  artist: 'a'
                lines:
                  - text: 'a b'
                    start_ms: 1000
                    words:
                      - text: 'a '
                        start_ms: 1000
                      - text: 'b'
                        start_ms: 1500
                """.trimIndent()
            )
        )

        val tokens = lines.first().tokens
        assertEquals(2, tokens.size)
        assertEquals(1500L, tokens[0].endMs)
        assertEquals(1500L, tokens[1].endMs)
    }

    @Test
    fun sortsLinesByStartTimeAndDoesNotInsertBlankGapLines() {
        val lines = assertNotNull(
            LyricsfileParser.parseLyricsfile(
                """
                version: '1.0'
                metadata:
                  title: 't'
                  artist: 'a'
                lines:
                  - text: 'two'
                    start_ms: 20000
                    words:
                      - text: 'two'
                        start_ms: 20000
                        end_ms: 21000
                  - text: 'one'
                    start_ms: 1000
                    words:
                      - text: 'one'
                        start_ms: 1000
                        end_ms: 2000
                """.trimIndent()
            )
        )

        assertEquals(2, lines.size)
        assertEquals(listOf("one", "two"), lines.map { it.tokens.single().text })
        assertEquals(listOf(1000L, 20000L), lines.map { it.startMs })
    }

    @Test
    fun lineWithoutWordsBecomesSingleToken() {
        val lines = assertNotNull(
            LyricsfileParser.parseLyricsfile(
                """
                version: '1.0'
                metadata:
                  title: 't'
                  artist: 'a'
                lines:
                  - text: 'instrumental break'
                    start_ms: 5000
                  - text: 'real'
                    start_ms: 9000
                    end_ms: 10000
                    words:
                      - text: 'real'
                        start_ms: 9000
                        end_ms: 10000
                """.trimIndent()
            )
        )

        assertEquals(2, lines.size)
        val breakLine = lines.first()
        val token = breakLine.tokens.single()
        assertEquals("instrumental break", token.text)
        assertEquals(5000L, token.startMs)
        assertEquals(9000L, token.endMs)
        assertEquals(9000L, breakLine.endMs)
    }

    @Test
    fun rejectsInvalidDocuments() {
        assertNull(LyricsfileParser.parseLyricsfile("not: [yaml"))
        assertNull(LyricsfileParser.parseLyricsfile(""))

        val unknownVersion = """
            version: '2.0'
            metadata:
              title: 't'
              artist: 'a'
            lines:
              - text: 'Hello'
                start_ms: 1000
                words:
                  - text: 'Hello'
                    start_ms: 1000
                    end_ms: 2000
        """.trimIndent()
        assertNull(LyricsfileParser.parseLyricsfile(unknownVersion))

        val instrumental = """
            version: '1.0'
            metadata:
              title: 't'
              artist: 'a'
              instrumental: true
            lines:
              - text: 'Hello'
                start_ms: 1000
                words:
                  - text: 'Hello'
                    start_ms: 1000
                    end_ms: 2000
        """.trimIndent()
        assertNull(LyricsfileParser.parseLyricsfile(instrumental))

        val noWordTimings = """
            version: '1.0'
            metadata:
              title: 't'
              artist: 'a'
            lines:
              - text: 'Hello'
                start_ms: 1000
              - text: 'world'
                start_ms: 2000
        """.trimIndent()
        assertNull(LyricsfileParser.parseLyricsfile(noWordTimings))
        assertFalse(LyricsfileParser.isValidLyricsfile(noWordTimings))
    }
}
