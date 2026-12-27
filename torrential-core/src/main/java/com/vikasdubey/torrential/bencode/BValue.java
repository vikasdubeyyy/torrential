package com.vikasdubey.torrential.bencode;

/** A decoded bencode value: a byte string, integer, list, or dictionary. */
public sealed interface BValue permits BString, BInteger, BList, BDict {}
