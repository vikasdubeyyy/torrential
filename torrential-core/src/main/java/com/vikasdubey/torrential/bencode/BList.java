package com.vikasdubey.torrential.bencode;

import java.util.List;

/** A bencoded list. The list is copied and cannot be modified after construction. */
public record BList(List<BValue> items) implements BValue {

    public BList {
        items = List.copyOf(items);
    }
}
