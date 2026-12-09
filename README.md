<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="branding/readme/starlit-wordmark-dark.png">
  <img src="branding/readme/starlit-wordmark-light.png" alt="Starlit" width="340">
</picture>

<h3>Anime and TV on your desktop: streams, schedules and offline downloads in one app.</h3>

Made by [Beelzebub2](https://github.com/Beelzebub2) · Based on [Nuvio](https://github.com/NuvioMedia/NuvioDesktop) by Tapframe and friends

[![Windows 10 and 11](https://img.shields.io/badge/Windows-10%20%7C%2011-3965D4?style=flat-square)](https://github.com/starlit-tv/starlit-desktop/releases/latest)
[![Linux x86-64](https://img.shields.io/badge/Linux-x86--64-3965D4?style=flat-square)](https://github.com/starlit-tv/starlit-desktop/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-B250EF?style=flat-square)](LICENSE)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-45D6EB?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/docs/multiplatform.html)
[![Compose Multiplatform](https://img.shields.io/badge/Compose-Multiplatform-3965D4?style=flat-square&logo=jetpackcompose&logoColor=white)](https://www.jetbrains.com/compose-multiplatform/)

**[Download for Windows and Linux](https://github.com/starlit-tv/starlit-desktop/releases/latest)** · [What's new](docs/RELEASE-NOTES.md) · [Install and build guide](docs/PRIVATE-WINDOWS-BUILD.md)

</div>

> [!NOTE]
> Starlit is a personal build of Nuvio, maintained by Beelzebub2. It isn't an official Nuvio release, so please report Starlit problems here rather than to the Nuvio team. Up to version 1.0.14 it was called Nuvio Native.

## Highlights

### Watch

- **A player built on mpv**, with a side panel for subtitle tracks, style and timing, and intro, recap and credits skipping from IntroDB.
- **Streams from your add-ons and plugins**, cloud playback through Premiumize and TorBox, and torrent streaming through bundled Starlit Engine (next release).
- **Continue Watching, Watch Later and collections.** Middle-click any title card to save it for later, and keep separate libraries per profile.
- **Episode calendar.** See dated releases for saved series in your profile in month and agenda views. [Calendar behavior and limits](docs/EPISODE-CALENDAR.md).

### Anime

- **Airing Now, built in.** Today's and upcoming episodes from AniList, Sub and Dub schedules from Tsuzuki, your own time zone, and a filter for adult titles.
- **Tracking** with MyAnimeList, Trakt, Simkl and MDBList, right from the details page. The MyAnimeList status menu also supports removing an existing list entry after confirmation.
- **Correct anime episode numbering**, using Fribb's anime ID mappings so seasons from other databases don't scramble it.

### Offline

- **Download whole seasons ahead of time** and play them from disk instead of waiting for a stream.
- **Local opening and ending detection** learns recurring audio from nearby episodes using [Intro Skipper](https://github.com/intro-skipper/intro-skipper)-derived fingerprint matching. Completed downloads, supported direct HTTP media and already-verified Starlit Engine cache ranges can provide fingerprints. Two independent trusted timestamp references are required before automatic skipping of a completed download is permitted. Optional encrypted desktop-to-desktop reference transfer supports manual skip suggestions after local audio matching. Requires FFmpeg with Chromaprint support and FFprobe together (installed as a distro dependency with Linux DEB packages). See [detection requirements and limits](docs/SKIP-DETECTION.md).
- Each episode finds its own source. Starlit picks the highest quality available by default, saves to a folder you choose, and resumes unfinished downloads after a restart.
- Library → Downloads shows a filterable queue, progress, speed and storage use, with Pause all and Resume all. Open an active download's details for its transfer statistics and source information. Use Download settings to change the folder and parallel download limit; storage controls are available on the Downloads page.

### On Windows

- **Starlit's own installer.** Installs for the current user without administrator rights and keeps your data when you update.
- **In-app updates** verified against each release's SHA-256 checksum, with the installer removed afterwards.
- Six app icon colourways, Discord Rich Presence, and a searchable Settings sidebar.

## Install

The desktop source is now maintained independently in this repository. Version
2.0.0 starts the independent release line; Windows and Linux remain the published
package targets, and macOS build support is retained without claiming a
notarized public release. Existing 1.x installations must install the first
verified desktop release over their existing application once, without deleting
their saved data, to switch the update feed.

Android and Smart TV downloads have separate repositories:
[Android](https://github.com/starlit-tv/starlit-android) and
[Smart TV](https://github.com/starlit-tv/starlit-tv).

Starlit runs on Windows 10 and 11 (64-bit).

1. Download `Starlit-Windows-x64-<version>.exe` from [Releases](https://github.com/starlit-tv/starlit-desktop/releases/latest).
2. Run it. Setup installs to `%LOCALAPPDATA%\Starlit` and lets you choose the folder and shortcuts.
3. Starlit checks public GitHub releases for updates at startup, every six hours, and from Settings → About. GitHub CLI sign-in is not needed.

Settings, profiles and your library live in `%APPDATA%\NuvioNative` and are kept across updates. The [install and build guide](docs/PRIVATE-WINDOWS-BUILD.md) covers silent installs, update verification, and moving over from Nuvio Native.

### Linux desktop (x86_64)

Starting with the first release that includes Linux binaries, the same [GitHub Releases](https://github.com/starlit-tv/starlit-desktop/releases/latest) page provides four packages named `Starlit-Linux-x86_64-<version>`:

- **.deb** for Debian/Ubuntu derivatives (`sudo apt install ./Starlit-Linux-x86_64-<version>.deb`).
- **.rpm** for RPM-based distributions (`sudo dnf install ./Starlit-Linux-x86_64-<version>.rpm`).
- **.AppImage** for direct launch (mark executable before running); system libmpv and desktop graphics libraries may still be required.
- **.flatpak** for a sandboxed installation (`flatpak install --user ./Starlit-Linux-x86_64-<version>.flatpak`). The GNOME runtime is downloaded by Flatpak if absent. Bundles installed from GitHub must be updated manually unless a Flatpak repository is configured. Starlit uses its own Flatpak app ID so the original Nuvio installation is not replaced.

The native Linux player embeds libmpv through X11; Wayland sessions need working XWayland support. These are **x86_64 packages only**. Check the assets of a particular release before installing; older releases remain Windows/Android-only.

## Build from source

You need JDK 21. Starlit uses pinned libmpv and Starlit Engine runtimes. Fetch libmpv and the legacy test fixture from Git LFS first:

```bash
git lfs fetch origin HEAD --include='composeApp/src/desktopMain/native/windows/runtime/**,composeApp/src/desktopMain/resources/torrserver/windows-amd64/TorrServer.exe' --exclude=''
git lfs checkout
python -B scripts/prepare-starlit-engine.py --stage-resources build/starlit-engine/resources
```

Run the app, or run the desktop tests:

```powershell
.\gradlew.bat :composeApp:run
.\gradlew.bat :composeApp:desktopTest
```

Building the installer also needs the Visual Studio C++ Build Tools and the [Microsoft.Web.WebView2](https://www.nuget.org/packages/Microsoft.Web.WebView2) NuGet SDK:

```powershell
.\gradlew.bat :composeApp:packageReleaseInstaller "-Pnuvio.webview2.dir=<path to Microsoft.Web.WebView2>" --no-configuration-cache
```

The installer is written to `composeApp/build/compose/binaries/main-release/installer/`. Run it with `--sandbox` to try it without touching an existing install: it uses a separate name, folder and Installed apps entry.

### Other clients

The [Android client](https://github.com/starlit-tv/starlit-android) and
[Smart TV client](https://github.com/starlit-tv/starlit-tv) release independently.
Account synchronization remains compatible with the same supported account server.

### Releasing

Follow the [desktop release guide](docs/RELEASING.md). The release workflow
builds and tests Windows, creates the four Linux package formats, and verifies
checksums before publication. The gateway service is maintained separately.

## Project layout

| Path | What's there |
| --- | --- |
| `composeApp/src/commonMain` | Shared UI, features and data needed by desktop |
| `composeApp/src/desktopMain` | Desktop player, downloads, P2P, airing schedules, updater and installer |
| `composeApp/src/desktopMain/installer/windows` | Starlit's Windows setup (C++ with a WebView2 interface) |
| `branding/` | The Starlit logo source and the script that renders every icon and wordmark |
| `docs/` | Install guide, release notes and the MyAnimeList setup guide |

## Credits

Starlit stands on other people's work, and they deserve the credit.

**Nuvio, by Tapframe and friends.** Starlit is based on [Nuvio Desktop](https://github.com/NuvioMedia/NuvioDesktop) and derives shared code from [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile). It started from Nuvio Desktop at commit [`25390de`](https://github.com/NuvioMedia/NuvioDesktop/commit/25390defed025a871f6a3239427b4507f2fafb35) and keeps Nuvio's GPLv3 license and copyright notices. Almost everything you see in Starlit began there. Thank you.

**Playback and streaming**

- [mpv / libmpv](https://github.com/mpv-player/mpv): desktop playback.
- [Starlit Engine](https://github.com/starlit-tv/starlit-engine): the native torrent streaming and download engine (GPL-3.0-or-later). TorrServer remains a legacy integration-test fixture.
- [MPVKit](https://github.com/mpvkit/MPVKit) and [AndroidX Media3 ExoPlayer](https://github.com/androidx/media): playback in the iOS and Android builds of the shared codebase.

**Libraries**

- [Kotlin Multiplatform](https://kotlinlang.org/docs/multiplatform.html) and [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) by JetBrains
- [Coil](https://github.com/coil-kt/coil), [Ktor](https://github.com/ktorio/ktor), [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) and [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines)
- [Haze](https://github.com/chrisbanes/haze) by Chris Banes, for background blur
- [QuickJS-KT](https://github.com/dokar3/quickjs-kt), [Ksoup](https://github.com/fleeksoft/ksoup), [kmpalette](https://github.com/jordond/kmpalette), [Kermit](https://github.com/touchlab/Kermit), [supabase-kt](https://github.com/supabase-community/supabase-kt) and [Sentry](https://github.com/getsentry/sentry-java)
- [Microsoft Edge WebView2](https://developer.microsoft.com/microsoft-edge/webview2/), for the installer's interface

Each project's license terms are in its repository, and Settings → Licenses & Attribution lists them in the app too.

**Data and services.** Starlit isn't affiliated with or endorsed by any of these.

- [The Movie Database (TMDB)](https://www.themoviedb.org/): movie and TV metadata, artwork and trailers. This product uses the TMDB API but is not endorsed or certified by TMDB.
- [IMDb Non-Commercial Datasets](https://developer.imdb.com/non-commercial-datasets/): ratings and vote counts. Information courtesy of IMDb (https://www.imdb.com), used with permission for personal and non-commercial use.
- [AniList](https://anilist.co/), [Tsuzuki](https://tsuzuki.top/), ani.zip and [Fribb's anime-lists](https://github.com/Fribb/anime-lists): airing schedules, episode details and anime ID mappings.
- [MyAnimeList](https://myanimelist.net/), [Trakt](https://trakt.tv/), [Simkl](https://simkl.com/) and [MDBList](https://mdblist.com/): tracking, lists and ratings.
- [IntroDB](https://introdb.app/): community intro, recap and credits timestamps. See [episode skip detection](docs/SKIP-DETECTION.md).
- [Premiumize](https://www.premiumize.me/) and [TorBox](https://torbox.app/): cloud playback.

## Legal

Starlit is a client. It browses metadata and plays media from add-ons, plugins and sources that you install or provide, and it is meant for content you own or are otherwise allowed to access. Starlit doesn't host, store or distribute media, and it isn't affiliated with any add-on, catalog, source or content provider.

## License

Starlit is licensed under the [GNU General Public License v3.0](LICENSE), like Nuvio. Nuvio's copyright notices are kept, and Starlit's source is available under the same terms.

The initial desktop snapshot derives from [Starlit 2a031634](https://github.com/Beelzebub2/starlit/commit/2a031634d8ff351bb85d0c9a7c3282a0e8518ec3). Earlier history is retained in the original repository. The shared Kotlin sources are temporarily maintained as a snapshot until a versioned shared library is extracted.
