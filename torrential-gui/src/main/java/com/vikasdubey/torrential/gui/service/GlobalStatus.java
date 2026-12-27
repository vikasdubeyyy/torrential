package com.vikasdubey.torrential.gui.service;

/** Totals across all torrents, in bytes per second. */
public record GlobalStatus(long downRate, long upRate) {
}
