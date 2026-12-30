plugins { id("dev.brahmkshatriya.echo.wasm") version "1.0.0" }

echoExtensionRepo {
    packageId = "dev.brahmkshatriya.echo.extension.lrclib_lyrics"
    version = "1.0.0"
    versionCode = 1
    minEchoVersion = "0.1.0"

    author("shub39", "https://github.com/shub39")
    repoUrl = "https://github.com/shub39/echo-lrclib-extension"
    updateUrl = "https://api.github.com/repos/shub39/echo-lrclib-extension/releases"
    license = "GPL-3.0"

    extension("lrclib_lyrics") {
        name = "LrcLib"
        description = "LrcLib lyrics for Echo"
        icon = "icon.png"
        tags("lyrics", "lrclib", "synced", "karaoke")

        permissions {
            // The LRCLIB instance is user-configurable (custom_instance setting), so the host is
            // only known at runtime; the extension never calls anything but that base URL.
            http("*")
        }
    }
}
