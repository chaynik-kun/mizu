<p align="center">
  <img src="assets/mizu-original.svg" width="140" alt="Mizu logo">
</p>

<h1 align="center">Mizu</h1>

**A fast, modern and customizable music client for [Navidrome](https://github.com/navidrome/navidrome), Jellyfin and OpenSubsonic-compatible servers.**

Based on **[Navic](https://github.com/ssalggnikool/Navic)**

Mizu is an open-source music player for Android, focused on a clean interface, responsive playback, customization and a great self-hosted music experience.

Discord server: https://discord.gg/yMjXp6x4E5

## Features

* 🎵 Navidrome / OpenSubsonic-compatible server support
* ▶️ Fast and responsive music playback
* 🔀 Queue, shuffle and repeat
* 📝 Synchronized lyrics with tap-to-seek
* 🎚️ Built-in Android equalizer
* 📡 Cast support
* 📺 DLNA / UPnP playback
* 🚗 Android Auto support
* 📥 Music downloads and offline playback
* 💾 Automatic music caching for faster repeat playback
* ⚡ Pre-buffering for smoother track transitions
* ❌ Automatic offline mode when the connection is lost
* 🎨 Material You dynamic colors (Android 12+)
* 🖌️ Multiple built-in Mizu color styles
* 📱 Adaptive launcher icon with multiple note styles
* ⏱️ Sleep timer
* 🎧 Audio Offload support
* 📊 Scrobbling support
* 🌍 Extensive localization
* ↔️ Full RTL support, including Arabic and Hebrew

## Screenshots

<p align="center">
  <img src="assets/screenshots/home.png" width="19%" />
  <img src="assets/screenshots/now-playing.png" width="19%" />
  <img src="assets/screenshots/lyrics.png" width="19%" />
  <img src="assets/screenshots/artist.png" width="19%" />
  <img src="assets/screenshots/settings.png" width="19%" />
</p>

<p align="center">
  <sub>Home · Now Playing · Lyrics · Artist Page · Settings</sub>
</p>

## Languages

Mizu includes localization support for:

Arabic, Belarusian, Bengali, Chinese (Simplified), Dutch, English, French, German, German (Switzerland), Hebrew, Hindi, Indonesian, Italian, Japanese, Kazakh, Korean, Norwegian Bokmål, Polish, Portuguese, Portuguese (Brazil), Russian, Spanish, Turkish, Ukrainian and Vietnamese.

Some regional locales use Android's standard locale fallback where appropriate.

Translations are continuously reviewed and improvements are welcome.

## Server Compatibility

Mizu is designed primarily for **[Navidrome](https://github.com/navidrome/navidrome)** and uses the OpenSubsonic/Subsonic ecosystem.

Jellyfin is supported for library browsing, audio streaming, favorites, playlists and lyrics where the server exposes them. Jellyfin-specific features that have no equivalent API are reported as unsupported instead of being emulated.

For a Jellyfin reverse proxy, use the final HTTPS base URL, including its mount path. API redirects are rejected rather than forwarding credentials to a new location. Configure proxy authentication in **Custom headers** before logging in. If the proxy uses `Authorization: Basic …`, Mizu keeps that header and sends Jellyfin client authentication in `X-Emby-Authorization` and the session token in `X-Emby-Token`. Without a proxy Authorization header, Mizu uses the standard `Authorization: MediaBrowser …` header. The proxy must forward the Jellyfin headers to its upstream and must not replace them with its own credentials. Custom headers are limited to that account, origin and mount path.

DLNA renderers fetch audio directly and cannot use Mizu's custom proxy headers. Use a renderer-reachable stream URL that does not require those headers. An Android build or host test does not verify a particular proxy or renderer configuration.

Compatibility with other OpenSubsonic-compatible servers may vary.

## Customization

Mizu is designed to feel at home on Android while still letting you make it yours.

You can customize:

* Application color style
* Material You dynamic colors (Android 12+)
* Light / dark appearance
* Launcher icon style
* Player appearance

Material You and launcher icon customization are independent, so you can use Android system colors without giving up your preferred Mizu icon.

## Discord Rich Presence (optional)

Install and sign in to the Discord app on the same Android device. In Mizu, turn on **Settings → Playback → Discord Rich Presence**. Builds with the SDK already include Mizu's public Application ID. Mizu shares the current track, artist, album, and playback timing. It does not need a Discord password, token, or client secret.

To build with [Discord Social SDK 1.10 or later](https://docs.discord.com/developers/discord-social-sdk/development-guides/setting-rich-presence), download and extract the official C++ SDK. Point Gradle at the directory containing `lib/release/discord_partner_sdk.aar` and `License-Notices.txt`. The native bridge uses Android NDK `27.3.13750724` and CMake `3.22.1`.

```sh
./gradlew :androidApp:assembleDebug -PmizuDiscordSdkDir=/path/to/discord_social_sdk
```

On Windows, use `gradlew.bat` and a path such as `C:/sdk/discord_social_sdk`. To use a different application, override the built-in ID with `-PmizuDiscordApplicationId=<public ID>`. Without `mizuDiscordSdkDir`, the build does not include the Discord SDK or native bridge. The download remains outside this repository.

## Contributing

Contributions are welcome.

If you find a bug, have an idea, want to improve a translation or would like to contribute code, feel free to open an Issue or Pull Request.

Before making large architectural changes, please open an Issue first so the approach can be discussed.

## Bug Reports

When reporting a playback-related bug, please include, when possible:

* Android version
* Device model
* Mizu version
* Server and server version
* Steps to reproduce
* Whether the issue occurs consistently
* Relevant logs without passwords, tokens or authenticated URLs

For UI and localization issues, screenshots are especially helpful.

## Roadmap

Mizu 1.0 focuses on delivering a stable, fast and polished music experience.

Future development will focus on improving Mizu while keeping it fast, simple and easy to contribute to.

Planned improvements include:

* More modular architecture
* Plugin and extension support
* More lyrics and metadata providers
* Performance and memory optimizations
* Better caching and offline playback
* Advanced download manager
* Playback improvements
* Improved Android Auto support
* Cast, DLNA and UPnP improvements
* More customization options
* Accessibility improvements
* More languages and localization improvements
* Better documentation for contributors

> The roadmap may change as Mizu evolves.

## Credits

Mizu is based on **[Navic](https://github.com/ssalggnikool/Navic)** and builds upon the work of its original developers and contributors.

The project has since been expanded with additional playback functionality, customization, casting, equalizer support, Android Auto integration, localization improvements and other features.

See [ACKNOWLEDGEMENTS.md](ACKNOWLEDGEMENTS.md) for additional attribution and project history.

## License

Mizu is free and open-source software licensed under the **GNU General Public License v3.0 (GPL-3.0)**.

See [LICENSE](LICENSE) for the full license text.
