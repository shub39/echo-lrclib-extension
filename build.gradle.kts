plugins {
    id("dev.brahmkshatriya.echo.wasm") version "1.0.0"
}

echoExtensionRepo {
    packageId = "dev.brahmkshatriya.echo.extension.lrclib_lyrics"
    version = "1.0.0"
    versionCode = 1
    minEchoVersion = "0.1.0"

    author("shub39", "https://github.com/shub39")
    repoUrl = "https://github.com/shub39/echo-lrclib-extension"
    license = "GPL-3.0"

    extension("lrclib_lyrics") {
        name = "LrcLib"
        description = "LrcLib lyrics for Echo"
        icon = "icon.png"
        tags("lyrics", "lrclib")

        permissions {
            // "*" is only needed for the custom (self-hosted) instance setting.
            http("lrclib.net", "*")
        }
    }
}
