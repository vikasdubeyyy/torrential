package com.vikasdubey.torrential.gui.service;

/** One tracker and the outcome of the last announce. Seeds/peers are -1 when it did not say. */
public record TrackerStatus(String url, String status, int seeds, int peers) {
}
