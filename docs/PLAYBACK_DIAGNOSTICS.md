# Playback diagnostics

Starlit offers on-device playback diagnostics on mobile and, with the desktop
native player, in its video-control overlay. Open the **Playback diagnostics**
button in the desktop player header to see live measurements. The displayed
measurements are not uploaded. Desktop diagnostic-only mpv property reads run
only while the panel is open; closing it stops sampling and clears its measurements
and counters. Reopening starts a fresh diagnostic session.

## Desktop fields

- State: paused, buffering, or playing, based on the native mpv state.
- Resolution: video-frame width and height reported by mpv.
- Position, duration, buffer-ahead, playback speed: measured from mpv. Invalid
  and missing values are shown as unavailable rather than estimated.
- Rebuffer events: a local count of transitions back into buffering after playback
  starts while the panel is open. Native seek and paused transitions are excluded.
- Decoder: mpv's active decoder type, reported as hardware/software/unknown.
  Hardware mode alone does not imply a particular codec or RTX filter.
- Source throughput: unavailable until a reliable platform measurement exists.
  Do not estimate it from media bitrate or claim internet speed.
- Network connection hint: the passive browser/OS `navigator.onLine` flag,
  when available. This is **not** a check that the internet, stream host or
  receiver can be reached. No extra network requests or trackers are issued.
- Troubleshooting: bounded, fixed advice for an offline link hint, buffering,
  low buffer-ahead seconds or high-resolution software decoding. If the hints
  are inconclusive, compare an authorized direct stream.

The **Copy sanitized report** action emits only a fixed set of numeric
measurements and state labels. The report does not include media URLs, query
strings, source/header credentials, local file paths, titles or account data.
The desktop WebView additionally validates copied values against an explicit
allowlist of numeric measurements and fixed labels/advice even if a caller
supplies unexpected properties.

## Desktop playback failures

The native player reports terminal MPV load failures on Windows, Linux and
macOS. When MPV identifies an HTTP failure, the localized playback error
includes the numeric HTTP status; recognized media failures can include a
technical MPV error identifier. Raw MPV network log messages are not forwarded
to the UI.

Before a file has loaded, an HTTP 403 or 428 can trigger one automatic retry
with a Starlit User-Agent when the source explicitly supplied a browser
User-Agent. The retry preserves sanitized headers and existing proxy policy;
local sources, sources without an eligible User-Agent and subsequent failures
are not automatically retried.

## Mobile fields

The mobile panel reads the existing playback snapshot without extra network work.
On Android, Media3's active video-decoder initialization is classified using the
actual platform codec's hardware/software flags (API 29+), and the mpv engine uses
its active `hwdec-current` mode. Raw codec names are never copied. An unsupported
platform/codec, including the current iOS decoder integration, reports unavailable.
The Media3 listener is removed with its player. No codec list is polled per frame.

The mobile buffering counter starts when the panel opens, excludes startup, counts
each observed buffering transition once, and resets on close or source change.
It includes buffering caused by seeks, as stated in the panel/report; it is not a
network failure counter. Invalid playback speeds are unavailable. Throughput remains
unavailable until a trustworthy platform metric exists. Existing network checks are
observed without initiating new probes. The fixed troubleshooting text explains
buffer/source/network and decoder checks without exposing source metadata.

## Validation

Run `node --test tests/native-player-diagnostics.test.cjs` and
`node --check composeApp/src/desktopMain/resources/player-ui/controls.js`.
The playback-diagnostics workflow compiles Linux and macOS native sources, builds
the Windows bridge, and runs native missing-value/disabled-sampling tests, JavaScript
redaction/session tests, and common Kotlin/player lifecycle tests. Compilation and
automated transition tests do not replace device playback checks. Record actual
playback/buffering observations separately and identify platforms not exercised.

For an isolated real Windows decode smoke, generate a synthetic fixture and compile
the harness from a Visual Studio developer prompt (output paths may be adjusted):

```bat
ffmpeg -f lavfi -i testsrc2=size=320x180:rate=24 -t 12 -c:v libx264 -pix_fmt yuv420p fixture.mp4
cl /EHsc /std:c++17 tests\native-playback-metrics-smoke.windows.cpp /Fe:metrics-smoke.exe
metrics-smoke.exe composeApp\src\desktopMain\native\windows\runtime\libmpv-2.dll fixture.mp4
```

This uses real libmpv with null video/audio outputs and no app profile or network.
It checks decoded resolution, advancing position, software decoder, a measured
speed change, opt-out clearing, and pause/seek acceptance. It does not validate
WebView rendering, hardware acceleration, or audible/visible presentation.

## Desktop torrent startup

If the network drops while Starlit is fetching a torrent's file list, the
player shows that it's waiting for the network. After the connection settles,
Starlit cancels the outdated lookup and retries on the new connection.

Selecting the same torrent again during startup reuses the active lookup and
its peer discovery.

## Desktop torrent seek recovery

If a seek stalls without buffering progress for 12 seconds, Starlit reconnects
the torrent once and starts playback at the requested position. This requires
the selected bytes to be available from the torrent. Each new seek can request
its own recovery. The deadline resets when the buffer grows beyond its previous
maximum for that seek. Repeated fluctuations between the same two estimates
do not keep a stalled seek alive.

## Windows local-file seeking

The Windows player uses exact relative seeks for file-backed playback, including
downloads, rather than rounding each seek to a video keyframe. Streaming sources
keep the existing fast relative-seek and network-cache behavior. Local files use
mpv's automatic seek-cache policy. Unavailable timestamps retain the last valid
position, while an actual seek to zero remains valid; seeking is reported as
loading rather than completed playback.

A malformed container or discontinuous source timestamps can still cause
decoder-level timeline jumps. To distinguish these from application-controlled
seeks, compare the same authorized local file in another player and retain it
for a source-specific reproduction. Do not automatically rewrite downloads.

Regression fixture: tests/fixtures/sparse-keyframes.mkv (synthetic black video,
1 frame/s, keyframes at 0, 240 and 480 seconds). Regenerate with:

```bash
ffmpeg -f lavfi -i color=c=black:s=64x64:r=1 -t 720 -c:v libx264 \
  -preset ultrafast -x264-params keyint=240:min-keyint=240:scenecut=0 \
  -bf 0 -pix_fmt yuv420p tests/fixtures/sparse-keyframes.mkv
```

The pinned Windows libmpv probe
(tests/native-local-playback-seek-probe.windows.py) verifies that a ten-second
rewind from 240 seconds lands at 230, a ten-second forward seek from 360 lands
at 370, and an explicit seek to zero still works. The C++ timeline-policy test
also verifies file/stream separation and unavailable position handling.
