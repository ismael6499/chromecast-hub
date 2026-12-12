package com.nitsutech.casthub.wear.service;

import androidx.annotation.NonNull;

import com.google.android.gms.wearable.DataEvent;
import com.google.android.gms.wearable.DataEventBuffer;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.WearableListenerService;
import com.nitsutech.casthub.wear.WatchApp;
import com.nitsutech.casthub.wear.data.WatchBridgeClient;

import java.nio.charset.StandardCharsets;

/**
 * Receives DataLayer layout/TV sync snapshots and live state messages from the phone app.
 */
public class WatchWearListenerService extends WearableListenerService {
    @Override
    public void onDataChanged(@NonNull DataEventBuffer dataEvents) {
        WatchApp app = (WatchApp) getApplication();
        for (DataEvent event : dataEvents) {
            if (event.getType() == DataEvent.TYPE_CHANGED
                    && WatchBridgeClient.DATA_PATH_SYNC.equals(event.getDataItem().getUri().getPath())) {
                String json = DataMapItem.fromDataItem(event.getDataItem())
                        .getDataMap()
                        .getString("payload_json");
                if (json != null) {
                    app.getBridgeClient().applySyncPayloadJson(json);
                }
            }
        }
    }

    @Override
    public void onMessageReceived(@NonNull MessageEvent messageEvent) {
        WatchApp app = (WatchApp) getApplication();
        String path = messageEvent.getPath();
        String json = new String(messageEvent.getData(), StandardCharsets.UTF_8);

        if (WatchBridgeClient.DATA_PATH_SYNC.equals(path)) {
            app.getBridgeClient().applySyncPayloadJson(json);
        } else if (WatchBridgeClient.MSG_PATH_STATE.equals(path)) {
            app.getBridgeClient().applyLiveStateJson(json);
        } else if (WatchBridgeClient.MSG_PATH_YT_QUEUE.equals(path)) {
            app.getBridgeClient().applyYoutubeQueueResponseJson(json);
        }
    }
}
