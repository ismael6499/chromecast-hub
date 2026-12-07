package com.nitsutech.casthub.core.model;

/**
 * Persistent configuration and isolated TLS identity metadata for a saved Android TV / Chromecast.
 */
public class TvProfile {
    public static final int DEFAULT_PAIRING_PORT = 6467;
    public static final int DEFAULT_REMOTE_PORT = 6466;

    private String id;
    private String name;
    private String mdnsServiceName;
    private String host;
    private int pairingPort = DEFAULT_PAIRING_PORT;
    private int remotePort = DEFAULT_REMOTE_PORT;
    private String certFileName;
    private String serverCertSha256;
    private boolean imeEnabled = true;
    private long lastUsedAtMs;

    public TvProfile() {
    }

    public TvProfile(
            String id,
            String name,
            String mdnsServiceName,
            String host,
            int pairingPort,
            int remotePort,
            String certFileName,
            String serverCertSha256,
            boolean imeEnabled,
            long lastUsedAtMs) {
        this.id = id;
        this.name = name;
        this.mdnsServiceName = mdnsServiceName;
        this.host = host;
        this.pairingPort = pairingPort > 0 ? pairingPort : DEFAULT_PAIRING_PORT;
        this.remotePort = remotePort > 0 ? remotePort : DEFAULT_REMOTE_PORT;
        this.certFileName = certFileName;
        this.serverCertSha256 = serverCertSha256;
        this.imeEnabled = imeEnabled;
        this.lastUsedAtMs = lastUsedAtMs;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getMdnsServiceName() {
        return mdnsServiceName;
    }

    public void setMdnsServiceName(String mdnsServiceName) {
        this.mdnsServiceName = mdnsServiceName;
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPairingPort() {
        return pairingPort > 0 ? pairingPort : DEFAULT_PAIRING_PORT;
    }

    public void setPairingPort(int pairingPort) {
        this.pairingPort = pairingPort > 0 ? pairingPort : DEFAULT_PAIRING_PORT;
    }

    public int getRemotePort() {
        return remotePort > 0 ? remotePort : DEFAULT_REMOTE_PORT;
    }

    public void setRemotePort(int remotePort) {
        this.remotePort = remotePort > 0 ? remotePort : DEFAULT_REMOTE_PORT;
    }

    public String getCertFileName() {
        return certFileName;
    }

    public void setCertFileName(String certFileName) {
        this.certFileName = certFileName;
    }

    public String getServerCertSha256() {
        return serverCertSha256;
    }

    public void setServerCertSha256(String serverCertSha256) {
        this.serverCertSha256 = serverCertSha256;
    }

    public boolean isImeEnabled() {
        return imeEnabled;
    }

    public void setImeEnabled(boolean imeEnabled) {
        this.imeEnabled = imeEnabled;
    }

    public long getLastUsedAtMs() {
        return lastUsedAtMs;
    }

    public void setLastUsedAtMs(long lastUsedAtMs) {
        this.lastUsedAtMs = lastUsedAtMs;
    }
}
