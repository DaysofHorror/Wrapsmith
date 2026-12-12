#!/usr/bin/env python3
"""Creates the binary files the build needs, using only the standard library.

- shell/src/main/res/drawable-nodpi/ic_launcher_{background,foreground}.png
  (placeholders: Wrapsmith replaces both for every app it builds)
"""
import os
import struct
import zlib


def png(path, w, h, pixel):
    rows = b"".join(b"\x00" + b"".join(pixel(x, y) for x in range(w)) for y in range(h))

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    data = (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows, 9))
            + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)
    print("wrote", path)


S = 432
res = "shell/src/main/res/drawable-nodpi/"
bg, dot = bytes([42, 46, 63, 255]), bytes([255, 176, 59, 255])
png(res + "ic_launcher_background.png", S, S,
    lambda x, y: dot if (x - S / 2) ** 2 + (y - S / 2) ** 2 < 80 ** 2 else bg)
png(res + "ic_launcher_foreground.png", S, S, lambda x, y: b"\x00\x00\x00\x00")
