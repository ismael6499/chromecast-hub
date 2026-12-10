package com.nitsutech.casthub.companion;

import com.google.gson.JsonObject;

import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies OmniTvClient GET/POST HTTP ordering, auth header, and config/action JSON payloads.
 */
public class OmniTvClientTest {

    @Test
    public void postActionAndUpdateConfigSucceedOverHttp() throws Exception {
        AtomicInteger postCount = new AtomicInteger();
        AtomicReference<String> lastPath = new AtomicReference<>();
        AtomicReference<String> lastToken = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();

        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket s = server.accept()) {
                        InputStream in = new BufferedInputStream(s.getInputStream());
                        String reqLine = readLine(in);
                        if (reqLine == null) continue;
                        String[] parts = reqLine.split(" ");
                        String method = parts[0];
                        String path = parts[1];
                        int contentLen = 0;
                        String token = "";
                        String line;
                        while ((line = readLine(in)) != null && !line.isEmpty()) {
                            int idx = line.indexOf(':');
                            if (idx > 0) {
                                String k = line.substring(0, idx).trim().toLowerCase();
                                String v = line.substring(idx + 1).trim();
                                if ("content-length".equals(k)) contentLen = Integer.parseInt(v);
                                if ("x-omnitv-token".equals(k)) token = v;
                            }
                        }
                        String body = "";
                        if (contentLen > 0) {
                            byte[] buf = new byte[contentLen];
                            int r = 0;
                            while (r < contentLen) {
                                int n = in.read(buf, r, contentLen - r);
                                if (n < 0) break;
                                r += n;
                            }
                            body = new String(buf, 0, r, StandardCharsets.UTF_8);
                        }
                        if ("POST".equals(method)) {
                            postCount.incrementAndGet();
                            lastPath.set(path);
                            lastToken.set(token);
                            lastBody.set(body);
                        }
                        String json = "{\"ok\":true,\"model\":\"Chromecast\",\"dimmerPct\":80,"
                                + "\"prefs\":{\"still_watching\":true}}";
                        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
                        OutputStream out = s.getOutputStream();
                        String hdr = "HTTP/1.1 200 OK\r\n"
                                + "Content-Type: application/json\r\n"
                                + "Content-Length: " + payload.length + "\r\n"
                                + "Connection: close\r\n\r\n";
                        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                        out.write(payload);
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();

            OmniTvClient client = new OmniTvClient();
            OmniTvClient.OmniState state = client.fetchConfig("127.0.0.1", port, "6499test");
            assertNotNull(state);
            assertTrue(state.ok);
            assertEquals("Chromecast", state.model);
            assertTrue(state.prefs.get("still_watching").getAsBoolean());

            OmniTvClient.OmniState afterAction = client.sendAction("127.0.0.1", port, "6499test", "toggle_dimmer");
            assertNotNull(afterAction);
            assertEquals("/api/action", lastPath.get());
            assertEquals("6499test", lastToken.get());
            assertTrue(lastBody.get().contains("\"toggle_dimmer\""));

            JsonObject cfg = new JsonObject();
            cfg.addProperty("language", "es");
            OmniTvClient.OmniState afterCfg = client.updateConfig("127.0.0.1", port, "6499test", cfg);
            assertNotNull(afterCfg);
            assertEquals("/api/config", lastPath.get());
            assertEquals(2, postCount.get());
        }
    }

    @Test
    public void supportsRemoteFinderDetectsStreamerAndExcludesStandardChromecast() {
        OmniTvClient.OmniState chromecast = new OmniTvClient.OmniState();
        chromecast.model = "Chromecast";
        chromecast.device = "sabrina";
        chromecast.remoteFinderSupported = false;
        assertFalse(chromecast.supportsRemoteFinder());

        OmniTvClient.OmniState streamerFlag = new OmniTvClient.OmniState();
        streamerFlag.model = "Google TV Streamer";
        streamerFlag.device = "kirkwood";
        streamerFlag.remoteFinderSupported = true;
        assertTrue(streamerFlag.supportsRemoteFinder());

        OmniTvClient.OmniState streamerFallback = new OmniTvClient.OmniState();
        streamerFallback.model = "Google TV Streamer";
        streamerFallback.device = "";
        streamerFallback.remoteFinderSupported = false;
        assertTrue(streamerFallback.supportsRemoteFinder());
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') sb.append((char) b);
        }
        return (b == -1 && sb.length() == 0) ? null : sb.toString();
    }
}
