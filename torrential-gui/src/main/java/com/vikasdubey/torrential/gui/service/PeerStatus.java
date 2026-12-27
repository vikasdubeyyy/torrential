package com.vikasdubey.torrential.gui.service;

/** One connected peer. */
public record PeerStatus(String address, String client, double progress, long downRate, long upRate) {
}
