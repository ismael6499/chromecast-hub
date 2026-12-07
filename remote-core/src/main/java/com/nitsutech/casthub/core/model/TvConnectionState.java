package com.nitsutech.casthub.core.model;

/**
 * Live connection lifecycle state for a paired TV session.
 */
public enum TvConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    PAIRING_NEEDED,
    OFFLINE
}
