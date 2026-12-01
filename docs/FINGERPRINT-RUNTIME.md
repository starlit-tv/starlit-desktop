# Qualify the desktop fingerprint runtime

Starlit only uses an FFmpeg build that exposes the Chromaprint muxer and has an executable FFprobe alongside it. The resolver prefers the Windows qualification app resource when every file matches the pinned manifest, then checks absolute directories on PATH. It does not download executables while the player is running.

## Windows x64 (local qualification only)

The upstream Windows shared archive is pinned by name and SHA-256 in [windows-x64.properties](../composeApp/src/desktopMain/resources/fingerprint-runtime/windows-x64.properties). It contains a GPLv3-licensed FFmpeg and FFprobe plus their shared FFmpeg DLLs. The preparation script verifies the archive, exact DLL and executable hashes, license, FFmpeg configuration and Chromaprint muxer before staging the files. It excludes FFplay, headers, import libraries and unrelated documentation.

1. Download the exact archive from the URL in the manifest, without using a mutable latest-release link.
2. Run the existing Windows desktop build prerequisites, including JDK 21, MSVC, WebView2 SDK and the pinned native player runtime.
3. Build a local application image:

   ```powershell
   .\gradlew.bat :composeApp:createDistributable "-Pstarlit.fingerprintQualificationArchive=C:\path\to\archive.zip" --no-configuration-cache
   ```

   Use a path in your own build workspace. The generated app resources contain `fingerprint-runtime` with FFmpeg, FFprobe, DLLs, LICENSE.txt and PROVENANCE.txt. This flag is rejected in GitHub Actions and by release/package tasks.

4. Verify the actual application's resource directory and run the real fingerprint extraction test without a PATH fallback:

   ```powershell
   $env:STARLIT_TEST_FFMPEG = '1'
   $env:STARLIT_TEST_FFMPEG_PACKAGE_DIR = '<actual app resource directory>'
   .\gradlew.bat :composeApp:desktopTest --tests '*FfmpegChromaprintTest' --no-configuration-cache
   ```

   The test checks FFprobe duration, raw fingerprints of synthetic audio, matching and loopback relay extraction. The app resource directory must contain the fingerprint-runtime folder.

## Distribution restrictions

This image is **for local qualification only**. Do not distribute it. The exact upstream FFmpeg source and build recipe revisions are recorded in the manifest; these links alone do not establish complete corresponding-source availability for all linked dependencies. Before enabling official Windows distribution, verify the corresponding source of FFmpeg and every non-system linked dependency, include the required licenses/notices and make the matching source available with equivalent access. Pin and verify the corresponding source artifact as part of the release gate. Do not copy an arbitrary system installation into an installer.

For ordinary Windows builds, install an FFmpeg distribution with Chromaprint enabled (the Gyan **full** build is one example) and ensure its FFmpeg and FFprobe share a PATH directory. Restart Starlit after changing PATH.

## Linux and macOS

- DEB installers depend on the distribution's FFmpeg package. Debian 13's FFmpeg 7.1.5 package includes the Chromaprint muxer. Version and security updates remain under the distro package manager's control.
- RPM, AppImage and macOS builds retain the external PATH fallback. The compatible package and supported architectures need separate qualification.
- Flatpak sandbox access to an FFmpeg executable with Chromaprint has not been qualified; host PATH alone may not expose it.

If neither a verified app resource nor a capable external pair can be used, local fingerprint detection is unavailable. Existing chapter and timestamp-provider behavior continues.
