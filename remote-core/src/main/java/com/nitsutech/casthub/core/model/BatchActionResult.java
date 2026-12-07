package com.nitsutech.casthub.core.model;

/**
 * Outcome of executing a concurrent batch remote command on a single TV.
 */
public final class BatchActionResult {
    private final String tvId;
    private final String tvName;
    private final boolean success;
    private final String errorCode;

    public BatchActionResult(String tvId, String tvName, boolean success, String errorCode) {
        this.tvId = tvId;
        this.tvName = tvName;
        this.success = success;
        this.errorCode = errorCode;
    }

    public String getTvId() {
        return tvId;
    }

    public String getTvName() {
        return tvName;
    }

    public boolean isSuccess() {
        return success;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
