#pragma once

#include <cmath>
#include <string_view>

namespace starlit {

inline bool isWindowsFilePlaybackSource(std::string_view source) {
    if (source.size() >= 3) {
        const char drive = source[0];
        const bool driveLetter = (drive >= 'A' && drive <= 'Z') ||
            (drive >= 'a' && drive <= 'z');
        if (driveLetter && source[1] == ':' &&
            (source[2] == '\\' || source[2] == '/')) return true;
    }
    // The JVM resolves file URIs to absolute paths before creating the player.
    // UNC and extended-length paths are file-backed too.
    return source.rfind("\\\\", 0) == 0 || source.rfind("//", 0) == 0 ||
        source.rfind("file:", 0) == 0;
}

inline const char *windowsRelativeSeekMode(bool fileBacked) {
    return fileBacked ? "relative+exact" : "relative+keyframes";
}

inline const char *windowsSeekableCacheMode(bool fileBacked) {
    // Let mpv use its normal cache heuristic for files. In particular, do not
    // force its network seek cache onto a local demuxer with irregular timestamps.
    return fileBacked ? "auto" : "yes";
}

inline double retainValidPlaybackPosition(double previous, double observed) {
    return std::isfinite(observed) && observed >= 0.0 ? observed : previous;
}

} // namespace starlit
