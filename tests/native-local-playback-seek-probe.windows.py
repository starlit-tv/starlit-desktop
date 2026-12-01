"""Regression probe for exact file-backed seeks in the pinned Windows libmpv.

The synthetic fixture contains sparse keyframes, so a keyframe-only ten-second
rewind at 4:00 can jump to 0:00. No user media or network is needed.
"""
import ctypes
import math
import sys
import time
from pathlib import Path


def bind(library, name, restype, argtypes):
    function = getattr(library, name)
    function.restype = restype
    function.argtypes = argtypes
    return function


class Event(ctypes.Structure):
    _fields_ = [
        ("event_id", ctypes.c_int),
        ("error", ctypes.c_int),
        ("reply_userdata", ctypes.c_uint64),
        ("data", ctypes.c_void_p),
    ]


class Player:
    def __init__(self, library):
        pointer, text, integer = ctypes.c_void_p, ctypes.c_char_p, ctypes.c_int
        self.create = bind(library, "mpv_create", pointer, [])
        self.option = bind(library, "mpv_set_option_string", integer, [pointer, text, text])
        self.initialize = bind(library, "mpv_initialize", integer, [pointer])
        self.command = bind(library, "mpv_command", integer, [pointer, ctypes.POINTER(text)])
        self.get = bind(library, "mpv_get_property_string", pointer, [pointer, text])
        self.free = bind(library, "mpv_free", None, [pointer])
        self.destroy = bind(library, "mpv_terminate_destroy", None, [pointer])
        self.wait = bind(library, "mpv_wait_event", ctypes.POINTER(Event), [pointer, ctypes.c_double])
        self.handle = self.create()
        if not self.handle:
            raise AssertionError("mpv_create failed")

    @staticmethod
    def check(result, operation):
        if result < 0:
            raise AssertionError(f"{operation} failed: {result}")

    def configure(self):
        for key, value in (
            ("config", "no"), ("vo", "null"), ("ao", "null"), ("pause", "yes"),
            ("keep-open", "yes"), ("hr-seek", "absolute"), ("hwdec", "no"),
            ("demuxer-seekable-cache", "auto"), ("cache-secs", "36000"),
        ):
            self.check(self.option(self.handle, key.encode(), value.encode()), key)
        self.check(self.initialize(self.handle), "initialize")

    def position(self):
        value = self.get(self.handle, b"time-pos")
        if not value:
            return None
        try:
            return float(ctypes.string_at(value).decode())
        finally:
            self.free(value)

    def execute(self, *arguments):
        values = (ctypes.c_char_p * (len(arguments) + 1))(
            *(str(argument).encode("utf-8") for argument in arguments), None
        )
        self.check(self.command(self.handle, values), arguments[0])
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            event = self.wait(self.handle, 0.1).contents
            if event.event_id == 21:  # MPV_EVENT_PLAYBACK_RESTART
                position = self.position()
                if position is not None:
                    return position
            if event.event_id == 7:  # MPV_EVENT_END_FILE
                raise AssertionError("Unexpected end of synthetic video")
        raise AssertionError("Playback restart timed out")

    def close(self):
        self.destroy(self.handle)


def assert_position(actual, expected):
    if not math.isclose(actual, expected, abs_tol=1.0):
        raise AssertionError(f"Expected {expected:.0f}s; got {actual:.3f}s")


def main():
    if sys.platform != "win32":
        raise SystemExit("This probe requires Windows libmpv")
    root = Path(__file__).resolve().parents[1]
    runtime = Path(sys.argv[1]) if len(sys.argv) > 1 else (
        root / "composeApp/src/desktopMain/native/windows/runtime/libmpv-2.dll"
    )
    fixture = root / "tests/fixtures/sparse-keyframes.mkv"
    player = Player(ctypes.CDLL(str(runtime)))
    try:
        player.configure()
        assert_position(player.execute("loadfile", fixture), 0)
        assert_position(player.execute("seek", 240, "absolute+exact"), 240)
        assert_position(player.execute("seek", -10, "relative+exact"), 230)
        assert_position(player.execute("seek", 360, "absolute+exact"), 360)
        assert_position(player.execute("seek", 10, "relative+exact"), 370)
        assert_position(player.execute("seek", 0, "absolute+exact"), 0)
        print("Windows libmpv exact local seek regression passed (240->230, 360->370, rewind to 0)")
    finally:
        player.close()


if __name__ == "__main__":
    main()
