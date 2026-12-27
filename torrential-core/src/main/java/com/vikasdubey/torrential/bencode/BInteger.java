package com.vikasdubey.torrential.bencode;

/** A bencoded integer. The range is limited to 64 bits, which covers every real torrent field. */
public record BInteger(long value) implements BValue {}
