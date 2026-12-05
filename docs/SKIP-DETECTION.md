# Episode skip detection

The player combines supported title and anime timestamp services with chapters from the active media file. Provider coverage varies by episode and edition; a missing timestamp does not imply that an episode has no opening or ending.

- Use the media duration when querying duration-aware services and reject incompatible results.
- Keep alternative provider candidates until file-specific validation. Valid embedded chapters take precedence.
- Cache complete lookups for up to 30 minutes and incomplete results for 30 seconds; failed lookups are not cached. Transient request failures receive one bounded retry.
- Resolve anime identifiers and episode numbering before requesting timestamps. Ambiguous season mappings are not guessed.
- Publish provider candidates independently, but wait for the lookup to settle before automatic provider-based skips.
- Resolve an open-ended credit marker only when the release duration matches and an explicit preview boundary supplies the end. Never skip an unknown tail. The external-player lookup does not assume a media duration.

These rules complement local media detection. They do not guarantee coverage for episodes without reliable provider timestamps or identifiable chapters.

## Audio fingerprint fallback (desktop)

- The player first checks a verified fingerprint runtime in its packaged application resources, then checks absolute PATH directories for FFmpeg with Chromaprint support and FFprobe together. An incomplete pair or a build without the Chromaprint muxer is skipped. If no suitable runtime is available, the player retains its ordinary skip providers.
- Linux DEB packages declare the distribution's FFmpeg package as a runtime dependency; distro updates supply the actual version. Windows release installers, Linux RPM/AppImage/Flatpak and macOS still require a compatible external pair in the application's PATH. Windows app-image qualification can stage a pinned runtime for local testing only; see [runtime qualification](FINGERPRINT-RUNTIME.md).
- With intro skipping enabled, non-private series playback of episodes at least ten minutes long can learn the opening and ending windows for the selected audio track. Completed downloads are compared with nearby episodes of the same season and profile. Previously learned fingerprints survive restarts.
- Direct HTTP(S) media must provide a strong ETag and byte ranges, retain the same edition, and have sufficient playback buffer. Redirects, adaptive playlists, separate audio streams and unsupported formats are not scanned. An isolated loopback relay limits a scan to 96 MiB and 24 reads; no provider credentials are passed to the decoder.
- Torrent analysis reads only already hash-verified ranges from the active Starlit Engine route (next release). It never requests additional pieces from peers. Incomplete or evicted pieces may prevent detection.
- Fingerprints are stored locally under opaque account, profile, season, episode, source and audio-track keys. The cache holds at most 64 windows for up to 90 days; profile deletion and account cleanup invalidate pending work. Private playback is excluded. No audio, source URLs, headers or fingerprints are uploaded.
- Matching regions must agree across available independent references. Uncertain results and stream/torrent results are manual-only. Automatic skipping is allowed only for a completed download with two separate trusted timestamp references, strong audio agreement, conservative boundary margins and the user's corresponding auto-skip setting enabled. Detected credits do not trigger automatic next-episode playback or post-credits jumps.
- There is no guarantee of a marker on the first episode or when themes change. Analysis stops when its source becomes stale, the playback buffer becomes too small or its time or byte budget is exhausted.

## Transfer learned references between desktops

Use the same signed-in account, account server and profile on both devices. Guest and unverified profiles cannot transfer references.

1. On the first desktop, open **Settings → Playback → Skip Segments → Transfer skip references**. Select **Export encrypted file**, then choose the folder for the file.
2. Keep the displayed transfer key separate from the encrypted JSON file. Copy the file to the other desktop using a transfer method you trust.
3. On the other desktop, open the same setting, enter the transfer key, choose **Import**, and select the file within 24 hours of export.

The export contains up to 12 recent audio fingerprint windows, hashed series and profile scope, and timing and track metadata. It uses AES-256-GCM with a new random key for every export. It does not contain raw audio, file paths, URLs, source identities or trusted timestamps. Imported references are held in memory only, expire at the original 90-day age limit, and are cleared when changing profiles or exiting the app. Imported data cannot be exported again or reused as an exact edition match. It must match local audio before it can suggest a manual skip, and can never trigger automatic seeking or change a trusted local result.

If import fails, check that the file, key, account server and profile are correct, or make a fresh export. Files are limited to 256 KiB. No transfer occurs automatically or through account settings sync. The format is versioned for Chromaprint algorithm 1 (raw 32-bit points, 1365 samples per hop at 11025 Hz). Mobile and TV are not supported by this transfer format.
