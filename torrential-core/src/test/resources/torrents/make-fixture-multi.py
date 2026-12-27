"""Writes a small multi-file .torrent for the Java tests, plus its expected values.

Payload is deterministic so the piece hashes are reproducible. Piece length 16
over 40 bytes gives three pieces: 16, 16 and 8 bytes long.
"""
import hashlib
import sys


def enc(v):
    if isinstance(v, int):
        return b"i" + str(v).encode() + b"e"
    if isinstance(v, str):
        v = v.encode("utf-8")
    if isinstance(v, bytes):
        return str(len(v)).encode() + b":" + v
    if isinstance(v, list):
        return b"l" + b"".join(enc(x) for x in v) + b"e"
    if isinstance(v, dict):
        out = b"d"
        for k in sorted(v, key=lambda s: s.encode() if isinstance(s, str) else s):
            out += enc(k) + enc(v[k])
        return out + b"e"
    raise TypeError(type(v))


FILES = [
    (["readme.txt"], 10),
    (["dir", "data.bin"], 25),
    (["dir", "empty.txt"], 0),
    (["dir", "sub", "last.txt"], 5),
]
PIECE_LENGTH = 16

total = sum(length for _, length in FILES)
payload = bytes((i * 7 + 3) & 0xFF for i in range(total))
pieces = b"".join(
    hashlib.sha1(payload[i:i + PIECE_LENGTH]).digest()
    for i in range(0, total, PIECE_LENGTH)
)

info = {
    "name": "fixture-multi",
    "piece length": PIECE_LENGTH,
    "pieces": pieces,
    "files": [{"length": length, "path": path} for path, length in FILES],
}
torrent = {
    "announce": "http://tracker.example.test/announce",
    "creation date": 1700000000,
    "created by": "Torrential fixture generator",
    "info": info,
}

out_path = sys.argv[1]
with open(out_path, "wb") as f:
    f.write(enc(torrent))

print("info_hash:", hashlib.sha1(enc(info)).hexdigest())
print("total length:", total)
print("piece count:", len(pieces) // 20)
