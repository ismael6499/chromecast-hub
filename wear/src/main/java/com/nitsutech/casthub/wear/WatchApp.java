package com.nitsutech.casthub.wear;

import android.app.Application;

import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.protocol.RemoteSessionPool;
import com.nitsutech.casthub.core.storage.TvProfileStore;
import com.nitsutech.casthub.wear.data.WatchBridgeClient;

import java.io.File;

/**
 * Watch application container holding synced TV certs/profiles, Wi-Fi fallback pool, and DataLayer bridge.
 */
public class WatchApp extends Application {
    private TvCertificateManager certificateManager;
    private TvProfileStore profileStore;
    private RemoteSessionPool sessionPool;
    private WatchBridgeClient bridgeClient;

    @Override
    public void onCreate() {
        super.onCreate();
        File certsDir = new File(getFilesDir(), "tv_certs");
        File dataDir = new File(getFilesDir(), "tv_data");

        certificateManager = new TvCertificateManager(certsDir);
        profileStore = new TvProfileStore(dataDir, certificateManager);
        sessionPool = new RemoteSessionPool(certificateManager);
        bridgeClient = new WatchBridgeClient(this, profileStore, certificateManager, sessionPool);
    }

    public TvCertificateManager getCertificateManager() {
        return certificateManager;
    }

    public TvProfileStore getProfileStore() {
        return profileStore;
    }

    public RemoteSessionPool getSessionPool() {
        return sessionPool;
    }

    public WatchBridgeClient getBridgeClient() {
        return bridgeClient;
    }
}
