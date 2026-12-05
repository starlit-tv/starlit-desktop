#pragma once

#include <string_view>
#include <initializer_list>

namespace starlit {

// Only recognize FFmpeg's explicit status messages. Do not copy raw log text,
// which may contain a signed URL, a cookie, or an authorization header, to Java.
inline int mpvHttpStatus(std::string_view prefix, std::string_view text) {
    if (prefix != "ffmpeg" && prefix.substr(0, 7) != "ffmpeg/") return 0;
    for (const std::string_view marker : {"HTTP error ", "Server returned "}) {
        const auto start = text.find(marker);
        if (start == std::string_view::npos) continue;
        const auto code = start + marker.size();
        if (code + 3 > text.size()) continue;
        if (text[code] < '4' || text[code] > '5' ||
            text[code + 1] < '0' || text[code + 1] > '9' ||
            text[code + 2] < '0' || text[code + 2] > '9') continue;
        if (code + 3 < text.size() && text[code + 3] >= '0' && text[code + 3] <= '9') continue;
        return (text[code] - '0') * 100 + (text[code + 1] - '0') * 10 + text[code + 2] - '0';
    }
    return 0;
}

}
