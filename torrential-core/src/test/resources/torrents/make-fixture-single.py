"""Writes a single-file .torrent for the Java tests.

The payload is deterministic: byte i is (i * 7 + 3) mod 256. That matches
Torrents.payload() in the Java tests, so the tests can check the downloaded
file byte for byte. 50000 bytes in 16384-byte pieces gives four pieces, and
the last one is short (1808 bytes).

Usage: python make-fixture-single.py fixture-single.torrent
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
    if isinstance(v, dict):
        out = b"d"
        for k in sorted(v, key=lambda s: s.encode() if isinstance(s, str) else s):
            out += enc(k) + enc(v[k])
        return out + b"e"
    raise TypeError(type(v))


LENGTH = 50000
PIECE_LENGTH = 16384
NAME = "fixture-single.bin"

payload = bytes((i * 7 + 3) & 0xFF for i in range(LENGTH))
pieces = b"".join(
    hashlib.sha1(payload[i:i + PIECE_LENGTH]).digest()
    for i in range(0, LENGTH, PIECE_LENGTH)
)

torrent = {
    "announce": "http://tracker.example.test/announce",
    "creation date": 1700000000,
    "created by": "Torrential fixture generator",
    "info": {
        "name": NAME,
        "length": LENGTH,
        "piece length": PIECE_LENGTH,
        "pieces": pieces,
    },
}

with open(sys.argv[1], "wb") as f:
    f.write(enc(torrent))

print("info_hash:", hashlib.sha1(enc(torrent["info"])).hexdigest())
print("pieces:", len(pieces) // 20)
