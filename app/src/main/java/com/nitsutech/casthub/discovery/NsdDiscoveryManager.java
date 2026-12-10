package com.nitsutech.casthub.discovery;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dual-service mDNS discovery (_androidtvremote2._tcp. + _googlecast._tcp. fallback with TCP 6466 probe)
 * plus a stabilization cache so transient mDNS drops don't hide TVs like Google TV Streamer.
 */
public final class NsdDiscoveryManager {
    public static final String SERVICE_TYPE_REMOTE = "_androidtvremote2._tcp.";
    public static final String SERVICE_TYPE_CAST = "_googlecast._tcp.";
    public static final String SERVICE_TYPE_OMNITV = "_omnitv._tcp.";
    private static final int DEFAULT_REMOTE_PORT = 6466;
    private static final long LOST_GRACE_MS = 45_000L;

    public static final class DiscoveredTv {
        public final String serviceName;
        public final String host;
        public final int port;
        public final boolean fromNativeRemote;
        public final long lastSeenMs;

        public DiscoveredTv(
                String serviceName,
                String host,
                int port,
                boolean fromNativeRemote,
                long lastSeenMs) {
            this.serviceName = serviceName;
            this.host = host;
            this.port = port;
            this.fromNativeRemote = fromNativeRemote;
            this.lastSeenMs = lastSeenMs;
        }
    }

    public static final class DiscoveredOmniTv {
        public final String serviceName;
        public final String host;
        public final int port;
        public final long lastSeenMs;

        public DiscoveredOmniTv(String serviceName, String host, int port, long lastSeenMs) {
            this.serviceName = serviceName;
            this.host = host;
            this.port = port;
            this.lastSeenMs = lastSeenMs;
        }
    }

    public interface Listener {
        void onDiscoveredUpdated(List<DiscoveredTv> services);
    }

    private final NsdManager nsdManager;
    private final WifiManager wifiManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private final Map<String, DiscoveredTv> discoveredByHost = new LinkedHashMap<>();
    private final Map<String, DiscoveredOmniTv> discoveredOmniTvByHost = new LinkedHashMap<>();
    private final Queue<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private final ExecutorService probeExecutor = Executors.newCachedThreadPool();

    private WifiManager.MulticastLock multicastLock;
    private NsdManager.DiscoveryListener remoteDiscoveryListener;
    private NsdManager.DiscoveryListener castDiscoveryListener;
    private NsdManager.DiscoveryListener omniTvDiscoveryListener;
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
        long now = System.currentTimeMillis();
        discoveredByHost.values().removeIf(tv -> now - tv.lastSeenMs > 180_000L);
        return Collections.unmodifiableList(new ArrayList<>(discoveredByHost.values()));
    }

    public synchronized List<DiscoveredOmniTv> getDiscoveredOmniTvs() {
        long now = System.currentTimeMillis();
        discoveredOmniTvByHost.values().removeIf(tv -> now - tv.lastSeenMs > 180_000L);
        return Collections.unmodifiableList(new ArrayList<>(discoveredOmniTvByHost.values()));
    }

    public synchronized DiscoveredOmniTv getDiscoveredOmniTvForHost(String host) {
        if (host == null || host.isEmpty()) return null;
        return discoveredOmniTvByHost.get(host);
    }

    public synchronized void startDiscovery() {
        if (scanning || nsdManager == null) {
            return;
        }
        acquireMulticastLock();
        scanning = true;

        remoteDiscoveryListener = createDiscoveryListener(SERVICE_TYPE_REMOTE);
        castDiscoveryListener = createDiscoveryListener(SERVICE_TYPE_CAST);
        omniTvDiscoveryListener = createDiscoveryListener(SERVICE_TYPE_OMNITV);

        try {
            nsdManager.discoverServices(SERVICE_TYPE_REMOTE, NsdManager.PROTOCOL_DNS_SD, remoteDiscoveryListener);
        } catch (Exception ignored) {
        }
        try {
            nsdManager.discoverServices(SERVICE_TYPE_CAST, NsdManager.PROTOCOL_DNS_SD, castDiscoveryListener);
        } catch (Exception ignored) {
        }
        try {
            nsdManager.discoverServices(SERVICE_TYPE_OMNITV, NsdManager.PROTOCOL_DNS_SD, omniTvDiscoveryListener);
        } catch (Exception ignored) {
        }
    }

    public synchronized void restartDiscovery() {
        stopDiscovery();
        startDiscovery();
    }

    public synchronized void stopDiscovery() {
        if (!scanning) {
            return;
        }
        scanning = false;
        resolveQueue.clear();
        resolving = false;
        stopListener(remoteDiscoveryListener);
        stopListener(castDiscoveryListener);
        stopListener(omniTvDiscoveryListener);
        remoteDiscoveryListener = null;
        castDiscoveryListener = null;
        omniTvDiscoveryListener = null;
        releaseMulticastLock();
    }

    private void stopListener(NsdManager.DiscoveryListener l) {
        if (nsdManager != null && l != null) {
            try {
                nsdManager.stopServiceDiscovery(l);
            } catch (Exception ignored) {
            }
        }
    }

    private NsdManager.DiscoveryListener createDiscoveryListener(String expectedType) {
        return new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String regType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                String type = serviceInfo.getServiceType();
                if (type != null && (type.contains("androidtvremote2") || type.contains("googlecast") || type.contains("omnitv"))) {
                    enqueueResolve(serviceInfo);
                }
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
                // Keep stabilized cache; verify via TCP 6466 before dropping after grace window.
                String lostName = serviceInfo.getServiceName();
                if (lostName == null) return;
                DiscoveredTv candidate = null;
                synchronized (NsdDiscoveryManager.this) {
                    for (DiscoveredTv tv : discoveredByHost.values()) {
                        if (lostName.equals(tv.serviceName)) {
                            candidate = tv;
                            break;
                        }
                    }
                }
                if (candidate != null) {
                    DiscoveredTv target = candidate;
                    probeExecutor.execute(() -> {
                        if (!isTcpPortOpen(target.host, target.port, 900)
                                && System.currentTimeMillis() - target.lastSeenMs > LOST_GRACE_MS) {
                            synchronized (NsdDiscoveryManager.this) {
                                discoveredByHost.remove(target.host);
                            }
                            notifyListeners();
                        }
                    });
                }
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                if (SERVICE_TYPE_REMOTE.equals(expectedType)) {
                    stopListener(remoteDiscoveryListener);
                } else if (SERVICE_TYPE_OMNITV.equals(expectedType)) {
                    stopListener(omniTvDiscoveryListener);
                } else {
                    stopListener(castDiscoveryListener);
                }
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }
        };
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
                    handleResolvedService(serviceInfo);
                    synchronized (NsdDiscoveryManager.this) {
                        resolveNext();
                    }
                }
            });
        } catch (Exception e) {
            resolving = false;
        }
    }

    private void handleResolvedService(NsdServiceInfo serviceInfo) {
        String host = extractIpv4Host(serviceInfo);
        if (host == null || host.isEmpty()) {
            return;
        }
        String type = serviceInfo.getServiceType();
        if (type != null && type.contains("omnitv")) {
            int p = serviceInfo.getPort() > 0 ? serviceInfo.getPort() : 8788;
            synchronized (this) {
                discoveredOmniTvByHost.put(host, new DiscoveredOmniTv(
                        serviceInfo.getServiceName(), host, p, System.currentTimeMillis()));
            }
            return;
        }
        boolean isRemote = type != null && type.contains("androidtvremote2");
        if (isRemote) {
            upsertDiscovered(new DiscoveredTv(
                    serviceInfo.getServiceName(),
                    host,
                    serviceInfo.getPort() > 0 ? serviceInfo.getPort() : DEFAULT_REMOTE_PORT,
                    true,
                    System.currentTimeMillis()));
            return;
        }

        // _googlecast._tcp. fallback: ignore speaker groups and verify TCP 6466 (Android TV Remote v2)
        String friendlyName = readAttribute(serviceInfo, "fn");
        String model = readAttribute(serviceInfo, "md");
        String svcName = serviceInfo.getServiceName() != null ? serviceInfo.getServiceName() : "";
        if (svcName.startsWith("Google-Cast-Group") || "Google Cast Group".equalsIgnoreCase(model)) {
            return;
        }
        String displayName = (friendlyName != null && !friendlyName.isEmpty()) ? friendlyName : svcName;

        probeExecutor.execute(() -> {
            if (isTcpPortOpen(host, DEFAULT_REMOTE_PORT, 1000)) {
                upsertDiscovered(new DiscoveredTv(
                        displayName,
                        host,
                        DEFAULT_REMOTE_PORT,
                        false,
                        System.currentTimeMillis()));
            }
        });
    }

    private void upsertDiscovered(DiscoveredTv tv) {
        synchronized (this) {
            DiscoveredTv existing = discoveredByHost.get(tv.host);
            if (existing != null && existing.fromNativeRemote && !tv.fromNativeRemote) {
                // Keep native _androidtvremote2._tcp. name, refresh timestamp
                discoveredByHost.put(tv.host, new DiscoveredTv(
                        existing.serviceName, existing.host, existing.port, true, tv.lastSeenMs));
            } else {
                discoveredByHost.put(tv.host, tv);
            }
        }
        notifyListeners();
    }

    private static boolean isTcpPortOpen(String host, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String readAttribute(NsdServiceInfo info, String key) {
        try {
            Map<String, byte[]> attrs = info.getAttributes();
            if (attrs == null) return null;
            byte[] val = attrs.get(key);
            return val != null ? new String(val, StandardCharsets.UTF_8) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractIpv4Host(NsdServiceInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            List<InetAddress> addrs = info.getHostAddresses();
            for (InetAddress addr : addrs) {
                if (addr instanceof Inet4Address) {
                    return addr.getHostAddress();
                }
            }
            if (!addrs.isEmpty()) {
                return addrs.get(0).getHostAddress();
            }
        }
        InetAddress addr = info.getHost();
        return addr != null ? addr.getHostAddress() : null;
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
        if (wifiManager == null) return;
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
