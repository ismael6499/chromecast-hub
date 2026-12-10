package com.nitsutech.casthub.core.protocol;

import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.BatchActionResult;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
import com.nitsutech.casthub.core.model.TvProfile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Manages isolated RemoteSession instances keyed by tvId, on-demand fast switching, and concurrent batch actions.
 */
public final class RemoteSessionPool implements RemoteSession.Listener {
    private static final long BATCH_CONNECT_TIMEOUT_MS = 4500L;

    private final TvCertificateManager certManager;
    private final Map<String, RemoteSession> sessions = new ConcurrentHashMap<>();
    private final ExecutorService batchExecutor = Executors.newCachedThreadPool();
    private final CopyOnWriteArraySet<RemoteSession.Listener> observers = new CopyOnWriteArraySet<>();
    private volatile RemoteSession.Listener externalListener;

    public RemoteSessionPool(TvCertificateManager certManager) {
        this.certManager = certManager;
    }

    public void setListener(RemoteSession.Listener listener) {
        this.externalListener = listener;
    }

    public void addListener(RemoteSession.Listener listener) {
        if (listener != null) {
            observers.add(listener);
        }
    }

    public void removeListener(RemoteSession.Listener listener) {
        if (listener != null) {
            observers.remove(listener);
        }
    }

    public RemoteSession getOrCreateSession(TvProfile profile) {
        return sessions.compute(profile.getId(), (id, existing) -> {
            if (existing == null) {
                return new RemoteSession(profile, certManager, this);
            }
            existing.updateProfile(profile);
            return existing;
        });
    }

    public void connectActiveTv(TvProfile profile) {
        RemoteSession session = getOrCreateSession(profile);
        session.connectAsync();
    }

    public void reconnectIfKnown(TvProfile profile) {
        RemoteSession session = sessions.get(profile.getId());
        if (session != null) {
            session.updateProfile(profile);
            session.reconnectAsync();
        }
    }

    public void updateProfileIfPresent(TvProfile profile) {
        RemoteSession session = sessions.get(profile.getId());
        if (session != null) {
            String previousHost = session.getProfile().getHost();
            int previousPort = session.getProfile().getRemotePort();
            boolean previousIme = session.getProfile().isImeEnabled();
            session.updateProfile(profile);
            if (!previousHost.equals(profile.getHost())
                    || previousPort != profile.getRemotePort()
                    || previousIme != profile.isImeEnabled()) {
                session.reconnectAsync();
            }
        }
    }

    public void removeSession(String tvId) {
        RemoteSession session = sessions.remove(tvId);
        if (session != null) {
            session.disconnect();
        }
    }

    public TvConnectionState getState(String tvId) {
        RemoteSession session = sessions.get(tvId);
        return session != null ? session.getState() : TvConnectionState.DISCONNECTED;
    }

    public TvLiveStatus getLiveStatus(String tvId) {
        RemoteSession session = sessions.get(tvId);
        return session != null ? session.getLiveStatus() : TvLiveStatus.empty();
    }

    public void disconnectAll() {
        for (RemoteSession session : sessions.values()) {
            session.disconnect();
        }
    }

    /**
     * Fans out a remote key command concurrently across all saved TVs, connecting lazily if needed.
     */
    public List<BatchActionResult> executeBatchKeyAction(List<TvProfile> tvs, int keyCode) {
        List<Callable<BatchActionResult>> tasks = new ArrayList<>(tvs.size());
        for (TvProfile tv : tvs) {
            tasks.add(() -> {
                RemoteSession session = getOrCreateSession(tv);
                boolean connected = session.ensureConnected(BATCH_CONNECT_TIMEOUT_MS);
                if (!connected) {
                    TvConnectionState state = session.getState();
                    String err = state == TvConnectionState.PAIRING_NEEDED ? "PAIRING_NEEDED" : "OFFLINE";
                    return new BatchActionResult(tv.getId(), tv.getName(), false, err);
                }
                boolean sent = session.sendShortKey(keyCode);
                return new BatchActionResult(tv.getId(), tv.getName(), sent, sent ? null : "SEND_FAILED");
            });
        }

        List<BatchActionResult> results = new ArrayList<>(tvs.size());
        try {
            List<Future<BatchActionResult>> futures = batchExecutor.invokeAll(tasks);
            for (int i = 0; i < futures.size(); i++) {
                try {
                    results.add(futures.get(i).get());
                } catch (Exception e) {
                    TvProfile tv = tvs.get(i);
                    results.add(new BatchActionResult(tv.getId(), tv.getName(), false, "ERROR"));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return results;
    }

    @Override
    public void onStateChanged(String tvId, TvConnectionState state, String errorMessage) {
        RemoteSession.Listener l = externalListener;
        if (l != null) {
            l.onStateChanged(tvId, state, errorMessage);
        }
        for (RemoteSession.Listener observer : observers) {
            observer.onStateChanged(tvId, state, errorMessage);
        }
    }

    @Override
    public void onLiveStatusChanged(String tvId, TvLiveStatus status) {
        RemoteSession.Listener l = externalListener;
        if (l != null) {
            l.onLiveStatusChanged(tvId, status);
        }
        for (RemoteSession.Listener observer : observers) {
            observer.onLiveStatusChanged(tvId, status);
        }
    }
}
