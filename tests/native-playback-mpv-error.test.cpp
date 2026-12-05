#include "../composeApp/src/desktopMain/native/mpv_load_error.h"
#include <cassert>

int main() {
    assert(starlit::mpvHttpStatus("ffmpeg", "HTTP error 403 Forbidden") == 403);
    assert(starlit::mpvHttpStatus("ffmpeg/demuxer", "Server returned 428 Precondition Required") == 428);
    assert(starlit::mpvHttpStatus("ffmpeg", "HTTP error 503") == 503);
    assert(starlit::mpvHttpStatus("ffmpeg", "HTTP error 4030") == 0);
    assert(starlit::mpvHttpStatus("ffmpeg", "HTTP error 40") == 0);
    assert(starlit::mpvHttpStatus("ffmpeg", "HTTP error 200") == 0);
    assert(starlit::mpvHttpStatus("ytdl_hook", "HTTP error 403") == 0);
    assert(starlit::mpvHttpStatus("ffmpeg", "Unable to decode 403 frames") == 0);
}
