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
- Torrent analysis reads only existing complete disk-cache pieces for the active TorrServer file. It never requests additional pieces from peers. Incomplete or evicted pieces may prevent detection.
- Fingerprints are stored locally under opaque account, profile, season, episode, source and audio-track keys. The cache holds at most 64 windows for up to 90 days; profile deletion and account cleanup invalidate pending work. Private playback is excluded. No audio, source URLs, headers or fingerprints are uploaded.
- Matching regions must agree across available independent references. Uncertain results and stream/torrent results are manual-only. Automatic skipping is allowed only for a completed download with two separate trusted timestamp references, strong audio agreement, conservative boundary margins and the user's corresponding auto-skip setting enabled. Detected credits do not trigger automatic next-episode playback or post-credits jumps.
- There is no guarantee of a marker on the first episode or when themes change. Analysis stops when its source becomes stale, the playback buffer becomes too small or its time or byte budget is exhausted. This feature does not yet synchronize fingerprints between devices.
