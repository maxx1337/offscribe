#!/usr/bin/env python3
"""Creates the synthetic Ogg test files in testdata/opus/ (no recordings, only generated tones).

- tone.opus:       2 s, 16 kHz mono input, 32 kbit/s (Plaud's rate per [OP] in docs/plaud-protokoll.md), 20 ms frames
                   (Plaud's frame length and channel count: unbestätigt): 1 s 440 Hz, then 1 s 1000 Hz.
- tone-plaud.opus: the same Opus stream plus an extra non-Opus logical stream, like the one in Plaud files
                   that Android's MediaExtractor rejects ([OP] in docs/plaud-protokoll.md).
- tone-vorbis.ogg: 1 s 440 Hz as Ogg Vorbis, to check that Ogg files without Opus still reach the platform reader.

Needs ffmpeg with libopus. Run from the repository root: scripts/make-opus-testdata.py
"""
import struct
import subprocess
import sys
from pathlib import Path

OUT = Path("testdata/opus")


def ogg_crc(data: bytes) -> int:
    crc = 0
    for byte in data:
        crc ^= byte << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7) if crc & 0x80000000 else (crc << 1)
            crc &= 0xFFFFFFFF
    return crc


def page(serial: int, sequence: int, granule: int, flags: int, payload: bytes) -> bytes:
    assert len(payload) < 255
    header = b"OggS" + bytes([0, flags]) + struct.pack("<qII", granule, serial, sequence) + b"\0\0\0\0"
    data = bytearray(header + bytes([1, len(payload)]) + payload)
    data[22:26] = struct.pack("<I", ogg_crc(bytes(data)))
    return bytes(data)


def split_pages(data: bytes):
    offset = 0
    while offset < len(data):
        assert data[offset:offset + 4] == b"OggS"
        segments = data[offset + 26]
        size = 27 + segments + sum(data[offset + 27:offset + 27 + segments])
        yield data[offset:offset + size]
        offset += size


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    tone = OUT / "tone.opus"
    subprocess.run([
        "ffmpeg", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=16000:duration=1",
        "-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=16000:duration=1",
        "-filter_complex", "[0][1]concat=n=2:v=0:a=1,volume=0.5",
        "-ac", "1", "-c:a", "libopus", "-b:a", "32k", "-frame_duration", "20", "-application", "audio",
        "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact",
        str(tone),
    ], check=True)

    pages = list(split_pages(tone.read_bytes()))
    extra = 0x504C4155  # "PLAU"
    out = [pages[0], page(extra, 0, 0, 0x02, b"PLAUD-TEST-META")]
    middle = len(pages) // 2
    for index, p in enumerate(pages[1:], start=1):
        out.append(p)
        if index == middle:
            out.append(page(extra, 1, 0, 0, b"\x01\x02\x03"))
    out.append(page(extra, 2, 0, 0x04, b"\x04"))
    (OUT / "tone-plaud.opus").write_bytes(b"".join(out))

    subprocess.run([
        "ffmpeg", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=16000:duration=1",
        "-ac", "1", "-c:a", "libvorbis", "-q:a", "0", "-map_metadata", "-1",
        "-fflags", "+bitexact", "-flags:a", "+bitexact",
        str(OUT / "tone-vorbis.ogg"),
    ], check=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
