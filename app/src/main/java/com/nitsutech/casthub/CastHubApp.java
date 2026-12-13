package com.nitsutech.casthub;

import android.app.Application;

import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.protocol.RemoteSession;
import com.nitsutech.casthub.core.protocol.RemoteSessionPool;
import com.nitsutech.casthub.core.storage.TvProfileStore;
import com.nitsutech.casthub.discovery.NsdDiscoveryManager;
import com.nitsutech.casthub.wear.WearDataSyncManager;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Application-scoped container holding isolated per-TV cert storage, session pool, and mDNS discovery.
 */
public class CastHubApp extends Application {
    private final ExecutorService omniFlushExecutor = Executors.newSingleThreadExecutor();
    private TvCertificateManager certificateManager;
    private TvProfileStore profileStore;
    private RemoteSessionPool sessionPool;
    private NsdDiscoveryManager discoveryManager;
    private CompanionClient companionClient;
    private OmniTvClient omniTvClient;

    @Override
    public void onCreate() {
        super.onCreate();
        File certsDir = new File(getFilesDir(), "tv_certs");
        File dataDir = new File(getFilesDir(), "tv_data");

        certificateManager = new TvCertificateManager(certsDir);
        profileStore = new TvProfileStore(dataDir, certificateManager);
        sessionPool = new RemoteSessionPool(certificateManager);
        discoveryManager = new NsdDiscoveryManager(this);
        companionClient = new CompanionClient();
        omniTvClient = new OmniTvClient();

        sessionPool.addListener(new RemoteSession.Listener() {
            @Override
            public void onStateChanged(String tvId, TvConnectionState state, String errorMessage) {
                TvProfile active = profileStore.getActiveOrFirstTv();
                if (active != null && active.getId().equals(tvId)) {
                    WearDataSyncManager.pushConnectionStateToWatch(CastHubApp.this, active, state);
                }
                if (state == TvConnectionState.CONNECTED) {
                    TvProfile connectedTv = profileStore.getTvById(tvId);
                    if (connectedTv != null && connectedTv.hasOmniTvToken()
                            && omniTvClient.hasPendingActions(CastHubApp.this, tvId)) {
                        omniFlushExecutor.execute(() -> {
                            OmniTvClient.OmniState flushed = omniTvClient.flushPendingActions(
                                    CastHubApp.this,
                                    connectedTv.getId(),
                                    connectedTv.getEffectiveOmniTvHost(),
                                    connectedTv.getOmnitvPort(),
                                    connectedTv.getOmnitvToken());
                            if (flushed != null) {
                                TvProfile cur = profileStore.getActiveOrFirstTv();
                                if (cur != null && cur.getId().equals(tvId)) {
                                    WearDataSyncManager.pushLiveStateToWatch(
                                            CastHubApp.this, cur, sessionPool.getState(tvId), null, flushed);
                                }
                            }
                        });
                    }
                }
            }

            @Override
            public void onLiveStatusChanged(String tvId, TvLiveStatus status) {
            }
        });

        discoveryManager.addListener(services -> {
            for (NsdDiscoveryManager.DiscoveredTv discovered : services) {
                TvProfile saved = profileStore.findByMdnsOrHost(
                        discovered.serviceName, discovered.host);
                if (saved != null) {
                    boolean changed = profileStore.updateEndpointIfChanged(
                            saved.getId(), discovered.host, discovered.port);
                    if (changed) {
                        sessionPool.updateProfileIfPresent(profileStore.getTvById(saved.getId()));
                    }
                }
            }
        });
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

    public NsdDiscoveryManager getDiscoveryManager() {
        return discoveryManager;
    }

    public CompanionClient getCompanionClient() {
        return companionClient;
    }

    public OmniTvClient getOmniTvClient() {
        return omniTvClient;
    }
}
