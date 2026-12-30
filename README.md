![](lrclib.png)
# [LrcLib](https://github.com/tranxuanthang/lrclib) extension for [Echo](https://github.com/brahmkshatriya/echo)
Synced, but sometimes inaccurate...

## Features
- **Track-matched lyrics** from LRCLIB (`/api/get` exact match with cleaned title/artist/album/duration, falling back to targeted and free-text search)
- **Lyrics search** from Echo's lyrics search screen
- **Word / syllable sync** — parses LRCLIB's `lyricsfile` (Lyricsfile 1.0) into Echo's karaoke-style word-sync lyrics, falling back to LRC line-sync and then plain text
- Settings: strip LRC metadata tags, prefer synced lyrics, prefer syllable sync, show instrumental notice, custom LRCLIB instance URL

## Format
This extension is a sandboxed Kotlin/Wasm Echo extension (`.ewasm`) built with `dev.brahmkshatriya.echo.wasm`.

## Building
```bash
./gradlew wasmWasiWasmtimeTest   # offline tests
./gradlew echoCheck              # DSL/manifest validation
./gradlew echoPackage            # -> build/echo/lrclib_lyrics-1.0.0.ewasm
```

Releases published from this repository contain the `.ewasm` package, which Echo can also use to check for updates (`updateUrl` in the manifest).
