package com.nitsutech.casthub.core.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Full snapshot synced from phone to Wear OS via Wearable DataLayer.
 */
public class WearSyncPayload {
    public String activeTvId;
    public List<TvProfile> savedTvs = new ArrayList<>();
    public Map<String, String> certBase64ByTvId = new LinkedHashMap<>();
    public WearLayoutConfig layoutConfig = WearLayoutConfig.createDefault();
    public long syncedAtMs;
}
