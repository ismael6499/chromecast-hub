package com.nitsutech.casthub.discovery;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Discovers Google TV / Android TV devices advertising _androidtvremote2._tcp. via NsdManager.
 */
public final class NsdDiscoveryManager {
    public static final String SERVICE_TYPE = "_androidtvremote2._tcp.";

    public static final class DiscoveredTv {
        public final String serviceName;
        public final String host;
        public final int port;

        public DiscoveredTv(String serviceName, String host, int port) {
            this.serviceName = serviceName;
            this.host = host;
            this.port = port;
        }
    }

    public interface Listener {
        void onDiscoveredUpdated(List<DiscoveredTv> services);
    }

    private final NsdManager nsdManager;
    private final WifiManager wifiManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private final Map<String, DiscoveredTv> discoveredMap = new LinkedHashMap<>();
    private final Queue<NsdServiceInfo> resolveQueue = new ArrayDeque<>();

    private WifiManager.MulticastLock multicastLock;
    private NsdManager.DiscoveryListener activeDiscoveryListener;
    private boolean resolving;
    private boolean scanning;

    public NsdDiscoveryManager(Context context) {
        this.nsdManager = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        this.wifiManager = (WifiManager) context.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
        listener.onDiscoveredUpdated(getDiscoveredTvs());
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized List<DiscoveredTv> getDiscoveredTvs() {
        return Collections.unmodifiableList(new ArrayList<>(discoveredMap.values()));
    }

    public synchronized void startDiscovery() {
        if (scanning || nsdManager == null) {
            return;
        }
        acquireMulticastLock();
        scanning = true;

        activeDiscoveryListener = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String regType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (SERVICE_TYPE.equals(serviceInfo.getServiceType())
                        || "_androidtvremote2._tcp".equals(serviceInfo.getServiceType())) {
                    enqueueResolve(serviceInfo);
                }
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
                synchronized (NsdDiscoveryManager.this) {
                    discoveredMap.remove(serviceInfo.getServiceName());
                }
                notifyListeners();
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                stopDiscovery();
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }
        };

        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, activeDiscoveryListener);
        } catch (Exception e) {
            scanning = false;
            releaseMulticastLock();
        }
    }

    public synchronized void stopDiscovery() {
        if (!scanning) {
            return;
        }
        scanning = false;
        resolveQueue.clear();
        resolving = false;
        if (nsdManager != null && activeDiscoveryListener != null) {
            try {
                nsdManager.stopServiceDiscovery(activeDiscoveryListener);
            } catch (Exception ignored) {
            }
        }
        activeDiscoveryListener = null;
        releaseMulticastLock();
    }

    private synchronized void enqueueResolve(NsdServiceInfo info) {
        resolveQueue.add(info);
        if (!resolving) {
            resolveNext();
        }
    }

    private synchronized void resolveNext() {
        if (!scanning || resolveQueue.isEmpty()) {
            resolving = false;
            return;
        }
        resolving = true;
        NsdServiceInfo next = resolveQueue.poll();
        if (next == null || nsdManager == null) {
            resolving = false;
            return;
        }
        try {
            nsdManager.resolveService(next, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    synchronized (NsdDiscoveryManager.this) {
                        resolveNext();
                    }
                }

                @Override
                public void onServiceResolved(NsdServiceInfo serviceInfo) {
                    String host = extractHostAddress(serviceInfo);
                    if (host != null && !host.isEmpty()) {
                        DiscoveredTv tv = new DiscoveredTv(
                                serviceInfo.getServiceName(), host, serviceInfo.getPort());
                        synchronized (NsdDiscoveryManager.this) {
                            discoveredMap.put(tv.serviceName, tv);
                        }
                        notifyListeners();
                    }
                    synchronized (NsdDiscoveryManager.this) {
                        resolveNext();
                    }
                }
            });
        } catch (Exception e) {
            resolving = false;
        }
    }

    private static String extractHostAddress(NsdServiceInfo info) {
        InetAddress addr = info.getHost();
        if (addr == null) {
            return null;
        }
        if (addr instanceof Inet4Address) {
            return addr.getHostAddress();
        }
        return addr.getHostAddress();
    }

    private void notifyListeners() {
        List<DiscoveredTv> snapshot = getDiscoveredTvs();
        mainHandler.post(() -> {
            for (Listener listener : listeners) {
                listener.onDiscoveredUpdated(snapshot);
            }
        });
    }

    private void acquireMulticastLock() {
        if (wifiManager == null) {
            return;
        }
        if (multicastLock == null) {
            multicastLock = wifiManager.createMulticastLock("CastHubMdnsLock");
            multicastLock.setReferenceCounted(false);
        }
        if (!multicastLock.isHeld()) {
            try {
                multicastLock.acquire();
            } catch (Exception ignored) {
            }
        }
    }

    private void releaseMulticastLock() {
        if (multicastLock != null && multicastLock.isHeld()) {
            try {
                multicastLock.release();
            } catch (Exception ignored) {
            }
        }
    }
}
