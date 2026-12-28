package com.vikasdubey.torrential.tracker;

/**
 * The outcome of the last announce to one tracker.
 *
 * @param status "Not contacted yet", "Working", or "Failed: " and the reason
 * @param seeds seeds the tracker reported, or -1 if unknown
 * @param peers other downloaders the tracker reported, or -1 if unknown
 */
public record TrackerState(String url, String status, int seeds, int peers) {
}
