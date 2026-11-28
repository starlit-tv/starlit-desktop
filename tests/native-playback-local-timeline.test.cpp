#include <cassert>
#include <iostream>
#include <limits>
#include <string_view>
#include "../composeApp/src/desktopMain/native/windows/local_playback_timeline.h"

int main() {
    using namespace starlit;
    for (auto source : {"F:\\downloads\\episode.mkv", "e:/downloads/video.mp4",
                        "\\\\server\\share\\video.mkv", "\\\\?\\C:\\video.mkv",
                        "file:///C:/video.mkv", "//server/share/video.mkv"}) {
        assert(isWindowsFilePlaybackSource(source));
        assert(std::string_view(windowsRelativeSeekMode(true)) == "relative+exact");
        assert(std::string_view(windowsSeekableCacheMode(true)) == "auto");
    }
    for (auto source : {"https://example.invalid/video.mkv", "http://127.0.0.1:8090/stream",
                        "rtsp://example.invalid/video", "C:relative.mkv", ""}) {
        assert(!isWindowsFilePlaybackSource(source));
        assert(std::string_view(windowsRelativeSeekMode(false)) == "relative+keyframes");
        assert(std::string_view(windowsSeekableCacheMode(false)) == "yes");
    }
    const auto unavailable = std::numeric_limits<double>::quiet_NaN();
    assert(retainValidPlaybackPosition(240.0, unavailable) == 240.0);
    assert(retainValidPlaybackPosition(240.0, -1.0) == 240.0);
    assert(retainValidPlaybackPosition(240.0, std::numeric_limits<double>::infinity()) == 240.0);
    assert(retainValidPlaybackPosition(240.0, 230.0) == 230.0);
    assert(retainValidPlaybackPosition(240.0, 0.0) == 0.0); // Intentional rewind remains valid.
    assert(retainValidPlaybackPosition(240.0, 370.0) == 370.0);
    std::cout << "Windows local playback timeline policy passed\n";
}
