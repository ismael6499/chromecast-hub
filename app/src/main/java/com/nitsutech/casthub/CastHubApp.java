package com.nitsutech.casthub;

import android.app.Application;

import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.protocol.RemoteSessionPool;
import com.nitsutech.casthub.core.storage.TvProfileStore;
import com.nitsutech.casthub.discovery.NsdDiscoveryManager;

import java.io.File;

/**
 * Application-scoped container holding isolated per-TV cert storage, session pool, and mDNS discovery.
 */
public class CastHubApp extends Application {
    private TvCertificateManager certificateManager;
    private TvProfileStore profileStore;
    private RemoteSessionPool sessionPool;
    private NsdDiscoveryManager discoveryManager;
    private CompanionClient companionClient;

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
}
