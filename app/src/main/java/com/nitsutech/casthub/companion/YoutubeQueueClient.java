package com.nitsutech.casthub.companion;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * On-demand YouTube TV queue / playlist inspector via Cast v2 TLS (:8009) MDX screenId lookup
 * paired with YouTube Lounge API (bc/bind) and public YouTube watch page playlist metadata.
 *
 * <p>Connecting triggers an ephemeral YouTube Lounge session, which causes YouTube TV to display a
 * brief "CastHub connected" toast on screen; callers must warn the user before opening.
 */
public final class YoutubeQueueClient {
    public static final int CAST_PORT = 8009;
    private static final String YOUTUBE_CAST_APP_ID = "2C6A6E3D";
    private static final String NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection";
    private static final String NS_RECEIVER = "urn:x-cast:com.google.cast.receiver";
    private static final String NS_YOUTUBE_MDX = "urn:x-cast:com.google.youtube.mdx";
    private static final String SOURCE_ID = "sender-casthub";
    private static final String LOUNGE_CLIENT_ID = "casthub-remote";
    private static final String LOUNGE_CLIENT_NAME = "CastHub";

    private static final Pattern CHUNK_LINE_ARRAY = Pattern.compile("^\\s*(\\[.*])\\s*$");

    public static final class YoutubeNotActiveException extends IOException {
        public YoutubeNotActiveException(String message) {
            super(message);
        }
    }

    public static final class CastMessageData {
        public final String sourceId;
        public final String destinationId;
        public final String namespace;
        public final String payloadUtf8;

        public CastMessageData(String sourceId, String destinationId, String namespace, String payloadUtf8) {
            this.sourceId = sourceId;
            this.destinationId = destinationId;
            this.namespace = namespace;
            this.payloadUtf8 = payloadUtf8;
        }
    }

    public static final class QueueItem {
        public String videoId = "";
        public String title = "";
        public String channel = "";
        public String duration = "";
        public String thumbnailUrl = "";
        public int index;
        public boolean current;
    }

    public static final class LoungeSession {
        public String screenId = "";
        public String loungeToken = "";
        public String sid = "";
        public String gsessionId = "";
        public int lastAid;
        public String currentVideoId = "";
        public String listId = "";
        public String activeSubtitleLang = "";
        public int ridCounter = 1;
        public int ofsCounter;
    }

    public static final class SubtitleTrack {
        public String languageCode = "";
        public String label = "";
        public String vssId = "";
    }

    public static final class SubtitleSessionInfo {
        public LoungeSession session;
        public String videoId = "";
        public String activeLang = "";
        public final List<SubtitleTrack> tracks = new ArrayList<>();
    }

    public static final class QueueSnapshot {
        public LoungeSession session;
        public String playlistTitle = "";
        public boolean upNextRecommendations;
        public final List<QueueItem> items = new ArrayList<>();
    }

    public QueueSnapshot connectAndFetchQueue(String tvHost) throws IOException {
        String screenId = fetchYouTubeScreenId(tvHost);
        return connectAndFetchWithScreenId(screenId);
    }

    public QueueSnapshot connectAndFetchWithScreenId(String screenId) throws IOException {
        LoungeSession session = openLoungeSessionForScreenId(screenId);

        if (session.currentVideoId.isEmpty() || session.listId.isEmpty()) {
            queryNowPlayingViaLongPoll(session);
        }

        QueueSnapshot snapshot;
        if (!session.currentVideoId.isEmpty() || !session.listId.isEmpty()) {
            snapshot = fetchWatchQueueMetadata(session.currentVideoId, session.listId);
        } else {
            snapshot = new QueueSnapshot();
        }
        snapshot.session = session;
        return snapshot;
    }

    public LoungeSession openLoungeSession(String tvHost) throws IOException {
        String screenId = fetchYouTubeScreenId(tvHost);
        return openLoungeSessionForScreenId(screenId);
    }

    public LoungeSession openLoungeSessionForScreenId(String screenId) throws IOException {
        String loungeToken = fetchLoungeToken(screenId);
        return bindLoungeSession(screenId, loungeToken);
    }

    public SubtitleSessionInfo connectAndFetchSubtitles(String tvHost) throws IOException {
        LoungeSession session = openLoungeSession(tvHost);
        queryNowPlayingViaLongPoll(session);
        SubtitleSessionInfo info = new SubtitleSessionInfo();
        info.session = session;
        info.videoId = session.currentVideoId != null ? session.currentVideoId : "";
        info.activeLang = session.activeSubtitleLang != null ? session.activeSubtitleLang : "";
        if (!info.videoId.isEmpty()) {
            try {
                String html = getYoutubeHtml("https://www.youtube.com/watch?v=" + enc(info.videoId));
                String playerJson = extractYtInitialPlayerResponseJson(html);
                if (playerJson != null && !playerJson.isEmpty()) {
                    info.tracks.addAll(parseCaptionTracksFromPlayerResponse(playerJson));
                }
            } catch (Exception ignored) {
            }
        }
        return info;
    }

    public void setSubtitlesTrack(LoungeSession session, String languageCode, String videoId) throws IOException {
        if (session == null) {
            return;
        }
        int rid = ++session.ridCounter;
        String url = "https://www.youtube.com/api/lounge/bc/bind"
                + "?RID=" + rid
                + "&VER=8&CVER=1"
                + "&SID=" + enc(session.sid)
                + "&gsessionid=" + enc(session.gsessionId)
                + "&loungeIdToken=" + enc(session.loungeToken)
                + "&device=REMOTE_CONTROL"
                + "&id=" + enc(LOUNGE_CLIENT_ID)
                + "&name=" + enc(LOUNGE_CLIENT_NAME)
                + "&app=youtube-desktop"
                + "&mdx-version=3";
        String body = buildSetSubtitlesBody(session, languageCode, videoId);
        postForm(url, body, 6000, session.loungeToken);
        session.activeSubtitleLang = languageCode != null ? languageCode : "";
    }

    static String buildSetSubtitlesBody(LoungeSession session, String languageCode, String videoId) {
        int ofs = session.ofsCounter++;
        return "count=1&ofs=" + ofs
                + "&req0__sc=setSubtitlesTrack"
                + "&req0_languageCode=" + enc(languageCode != null ? languageCode : "")
                + "&req0_videoId=" + enc(videoId != null ? videoId : "");
    }

    /** Resolves a SmartTube/YouTube TV link code (digits or XXX-XXX-XXX) into a persistent screenId. */
    public String resolveScreenIdFromPairingCode(String pairingCode) throws IOException {
        String digits = pairingCode != null ? pairingCode.replaceAll("[^0-9]", "") : "";
        if (digits.isEmpty()) {
            throw new IOException("Empty pairing code");
        }
        String url = "https://www.youtube.com/api/lounge/pairing/get_screen?pairing_code=" + enc(digits);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        int code = conn.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        String resp = stream != null ? readAllUtf8(stream) : "";
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new IOException("Pairing code HTTP " + code);
        }
        String screenId = extractScreenIdFromPairingJson(resp);
        if (screenId.isEmpty()) {
            throw new IOException("Invalid or expired TV pairing code");
        }
        return screenId;
    }

    static String extractScreenIdFromPairingJson(String json) {
        if (json == null || json.isEmpty()) return "";
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        if (root.has("screen") && root.get("screen").isJsonObject()) {
            return str(root.getAsJsonObject("screen"), "screenId");
        }
        return "";
    }

    /** Fallback read-only Up Next lookup when SmartTube is not yet paired with a TV link code. */
    public QueueSnapshot fetchQueueBySearch(String playingTitle, String playingChannel) throws IOException {
        String query = ((playingTitle != null ? playingTitle : "") + " "
                + (playingChannel != null ? playingChannel : "")).trim();
        if (query.isEmpty()) {
            return new QueueSnapshot();
        }
        String searchUrl = "https://www.youtube.com/results?search_query=" + enc(query);
        String html = getYoutubeHtml(searchUrl);
        String initialJson = extractYtInitialDataJson(html);
        String videoId = extractFirstSearchVideoId(initialJson);
        if (videoId.isEmpty()) {
            return new QueueSnapshot();
        }
        return fetchWatchQueueMetadata(videoId, null);
    }

    static String extractFirstSearchVideoId(String ytInitialJson) {
        if (ytInitialJson == null || ytInitialJson.isEmpty()) return "";
        try {
            JsonObject root = JsonParser.parseString(ytInitialJson).getAsJsonObject();
            JsonObject primary = objPath(root, "contents", "twoColumnSearchResultsRenderer", "primaryContents", "sectionListRenderer");
            if (primary == null || !primary.has("contents") || !primary.get("contents").isJsonArray()) {
                return "";
            }
            for (JsonElement secEl : primary.getAsJsonArray("contents")) {
                if (!secEl.isJsonObject()) continue;
                JsonObject secObj = secEl.getAsJsonObject();
                if (!secObj.has("itemSectionRenderer") || !secObj.get("itemSectionRenderer").isJsonObject()) continue;
                JsonObject isr = secObj.getAsJsonObject("itemSectionRenderer");
                if (!isr.has("contents") || !isr.get("contents").isJsonArray()) continue;
                for (JsonElement itemEl : isr.getAsJsonArray("contents")) {
                    if (!itemEl.isJsonObject()) continue;
                    JsonObject itemObj = itemEl.getAsJsonObject();
                    if (itemObj.has("videoRenderer") && itemObj.get("videoRenderer").isJsonObject()) {
                        String vid = str(itemObj.getAsJsonObject("videoRenderer"), "videoId");
                        if (!vid.isEmpty()) return vid;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    public void playQueueVideo(LoungeSession session, QueueItem item) throws IOException {
        if (session == null || item == null || item.videoId.isEmpty()) {
            return;
        }
        int rid = ++session.ridCounter;
        String url = "https://www.youtube.com/api/lounge/bc/bind"
                + "?RID=" + rid
                + "&VER=8&CVER=1"
                + "&SID=" + enc(session.sid)
                + "&gsessionid=" + enc(session.gsessionId)
                + "&loungeIdToken=" + enc(session.loungeToken)
                + "&device=REMOTE_CONTROL"
                + "&id=" + enc(LOUNGE_CLIENT_ID)
                + "&name=" + enc(LOUNGE_CLIENT_NAME)
                + "&app=youtube-desktop"
                + "&mdx-version=3";

        String body = buildSetPlaylistBody(session, item);
        postForm(url, body, 6000, session.loungeToken);
        session.currentVideoId = item.videoId;
    }

    public void updatePlaylistOrder(LoungeSession session, List<QueueItem> items) throws IOException {
        if (session == null || items == null || items.isEmpty()) {
            return;
        }
        int rid = ++session.ridCounter;
        String url = "https://www.youtube.com/api/lounge/bc/bind"
                + "?RID=" + rid
                + "&VER=8&CVER=1"
                + "&SID=" + enc(session.sid)
                + "&gsessionid=" + enc(session.gsessionId)
                + "&loungeIdToken=" + enc(session.loungeToken)
                + "&device=REMOTE_CONTROL"
                + "&id=" + enc(LOUNGE_CLIENT_ID)
                + "&name=" + enc(LOUNGE_CLIENT_NAME)
                + "&app=youtube-desktop"
                + "&mdx-version=3";
        String body = buildUpdatePlaylistBody(session, items);
        postForm(url, body, 6000, session.loungeToken);
    }

    static String buildUpdatePlaylistBody(LoungeSession session, List<QueueItem> items) {
        int ofs = session.ofsCounter++;
        StringBuilder videoIds = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            QueueItem q = items.get(i);
            q.index = i;
            if (q.videoId != null && !q.videoId.isEmpty()) {
                if (videoIds.length() > 0) videoIds.append(',');
                videoIds.append(q.videoId);
            }
        }
        StringBuilder body = new StringBuilder();
        body.append("count=1&ofs=").append(ofs);
        body.append("&req0__sc=updatePlaylist");
        body.append("&req0_videoIds=").append(enc(videoIds.toString()));
        if (session.listId != null && !session.listId.isEmpty()) {
            body.append("&req0_listId=").append(enc(session.listId));
        }
        return body.toString();
    }

    static String buildSetPlaylistBody(LoungeSession session, QueueItem item) {
        int ofs = session.ofsCounter++;
        StringBuilder body = new StringBuilder();
        body.append("count=1&ofs=").append(ofs);
        body.append("&req0__sc=setPlaylist");
        body.append("&req0_videoId=").append(enc(item.videoId));
        body.append("&req0_currentTime=0");
        if (session.listId != null && !session.listId.isEmpty()) {
            body.append("&req0_listId=").append(enc(session.listId));
            body.append("&req0_currentIndex=").append(Math.max(0, item.index));
        }
        return body.toString();
    }

    public void terminate(LoungeSession session) {
        if (session == null || session.sid.isEmpty() || session.gsessionId.isEmpty()) {
            return;
        }
        try {
            int rid = ++session.ridCounter;
            String url = "https://www.youtube.com/api/lounge/bc/bind"
                    + "?RID=" + rid
                    + "&VER=8&CVER=1"
                    + "&TYPE=terminate"
                    + "&SID=" + enc(session.sid)
                    + "&gsessionid=" + enc(session.gsessionId)
                    + "&loungeIdToken=" + enc(session.loungeToken)
                    + "&device=REMOTE_CONTROL"
                    + "&id=" + enc(LOUNGE_CLIENT_ID)
                    + "&name=" + enc(LOUNGE_CLIENT_NAME);
            postForm(url, "count=0", 2500);
        } catch (Exception ignored) {
        }
    }

    // --- Cast v2 (:8009) MDX screenId discovery ---

    public String fetchYouTubeScreenId(String tvHost) throws IOException {
        SSLSocket socket = openCastSslSocket(tvHost, CAST_PORT);
        String transportId = null;
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();

            sendCastJson(out, "receiver-0", NS_CONNECTION, "{\"type\":\"CONNECT\"}");
            sendCastJson(out, "receiver-0", NS_RECEIVER, "{\"type\":\"GET_STATUS\",\"requestId\":1}");

            long deadline = System.currentTimeMillis() + 4500L;
            while (System.currentTimeMillis() < deadline) {
                CastMessageData msg = readCastMessage(in);
                if (msg == null) break;
                if (NS_RECEIVER.equals(msg.namespace)) {
                    JsonObject obj = JsonParser.parseString(msg.payloadUtf8).getAsJsonObject();
                    if ("RECEIVER_STATUS".equals(str(obj, "type"))) {
                        transportId = findYouTubeTransportId(obj);
                        break;
                    }
                }
            }

            if (transportId == null || transportId.isEmpty()) {
                throw new YoutubeNotActiveException("YouTube app is not active on TV");
            }

            sendCastJson(out, transportId, NS_CONNECTION, "{\"type\":\"CONNECT\"}");
            sendCastJson(out, transportId, NS_YOUTUBE_MDX, "{\"type\":\"getMdxSessionStatus\",\"data\":{}}");

            long mdxDeadline = System.currentTimeMillis() + 4500L;
            while (System.currentTimeMillis() < mdxDeadline) {
                CastMessageData msg = readCastMessage(in);
                if (msg == null) break;
                if (NS_YOUTUBE_MDX.equals(msg.namespace)) {
                    JsonObject obj = JsonParser.parseString(msg.payloadUtf8).getAsJsonObject();
                    if ("mdxSessionStatus".equals(str(obj, "type")) && obj.has("data") && obj.get("data").isJsonObject()) {
                        String screenId = str(obj.getAsJsonObject("data"), "screenId");
                        if (!screenId.isEmpty()) {
                            return screenId;
                        }
                    }
                }
            }
            throw new YoutubeNotActiveException("YouTube MDX screenId unavailable");
        } finally {
            try {
                OutputStream out = socket.getOutputStream();
                if (transportId != null && !transportId.isEmpty()) {
                    sendCastJson(out, transportId, NS_CONNECTION, "{\"type\":\"CLOSE\"}");
                }
                sendCastJson(out, "receiver-0", NS_CONNECTION, "{\"type\":\"CLOSE\"}");
            } catch (Exception ignored) {
            }
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    static String findYouTubeTransportId(JsonObject receiverStatus) {
        if (receiverStatus == null || !receiverStatus.has("status") || !receiverStatus.get("status").isJsonObject()) {
            return null;
        }
        JsonObject status = receiverStatus.getAsJsonObject("status");
        if (!status.has("applications") || !status.get("applications").isJsonArray()) {
            return null;
        }
        JsonArray apps = status.getAsJsonArray("applications");
        for (JsonElement el : apps) {
            if (!el.isJsonObject()) continue;
            JsonObject app = el.getAsJsonObject();
            String appId = str(app, "appId");
            String transportId = str(app, "transportId");
            if (transportId.isEmpty()) continue;
            if (YOUTUBE_CAST_APP_ID.equals(appId)) {
                return transportId;
            }
            if (app.has("namespaces") && app.get("namespaces").isJsonArray()) {
                for (JsonElement nsEl : app.getAsJsonArray("namespaces")) {
                    if (nsEl.isJsonObject() && NS_YOUTUBE_MDX.equals(str(nsEl.getAsJsonObject(), "name"))) {
                        return transportId;
                    }
                }
            }
        }
        return null;
    }

    private static SSLSocket openCastSslSocket(String host, int port) throws IOException {
        try {
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }}, new SecureRandom());
            SSLSocket sock = (SSLSocket) sc.getSocketFactory().createSocket();
            sock.connect(new InetSocketAddress(host, port), 4000);
            sock.setSoTimeout(3500);
            sock.startHandshake();
            return sock;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Cast TLS handshake failed", e);
        }
    }

    private static void sendCastJson(OutputStream out, String destId, String namespace, String json) throws IOException {
        byte[] payload = encodeCastMessage(SOURCE_ID, destId, namespace, json);
        ByteBuffer hdr = ByteBuffer.allocate(4).putInt(payload.length);
        out.write(hdr.array());
        out.write(payload);
        out.flush();
    }

    private static CastMessageData readCastMessage(InputStream in) throws IOException {
        byte[] lenBuf = readFully(in, 4);
        if (lenBuf == null) return null;
        int len = ByteBuffer.wrap(lenBuf).getInt();
        if (len <= 0 || len > 1024 * 1024) {
            throw new IOException("Invalid Cast packet length: " + len);
        }
        byte[] body = readFully(in, len);
        if (body == null) return null;
        return decodeCastMessage(body);
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) {
                if (off == 0) return null;
                throw new EOFException("Unexpected EOF reading Cast frame");
            }
            off += n;
        }
        return buf;
    }

    /** Encodes a CastMessage proto2 payload (STRING payload_type=0, CASTV2_1_0=0). */
    public static byte[] encodeCastMessage(String sourceId, String destinationId, String namespace, String payloadUtf8) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        writeVarintField(baos, 1, 0);
        writeStringField(baos, 2, sourceId);
        writeStringField(baos, 3, destinationId);
        writeStringField(baos, 4, namespace);
        writeVarintField(baos, 5, 0);
        writeStringField(baos, 6, payloadUtf8);
        return baos.toByteArray();
    }

    /** Decodes a CastMessage proto2 packet into its UTF-8 string fields. */
    public static CastMessageData decodeCastMessage(byte[] data) throws IOException {
        String sourceId = "";
        String destinationId = "";
        String namespace = "";
        String payloadUtf8 = "";
        int pos = 0;
        while (pos < data.length) {
            long[] tagRes = readVarint(data, pos);
            int tag = (int) tagRes[0];
            pos = (int) tagRes[1];
            int field = tag >>> 3;
            int wireType = tag & 0x7;
            if (wireType == 0) {
                long[] valRes = readVarint(data, pos);
                pos = (int) valRes[1];
            } else if (wireType == 2) {
                long[] lenRes = readVarint(data, pos);
                int len = (int) lenRes[0];
                pos = (int) lenRes[1];
                if (len < 0 || pos + len > data.length) {
                    throw new IOException("Corrupt protobuf field length");
                }
                String val = new String(data, pos, len, StandardCharsets.UTF_8);
                pos += len;
                if (field == 2) sourceId = val;
                else if (field == 3) destinationId = val;
                else if (field == 4) namespace = val;
                else if (field == 6) payloadUtf8 = val;
            } else if (wireType == 1) {
                pos += 8;
            } else if (wireType == 5) {
                pos += 4;
            } else {
                throw new IOException("Unsupported protobuf wireType: " + wireType);
            }
        }
        return new CastMessageData(sourceId, destinationId, namespace, payloadUtf8);
    }

    private static void writeVarintField(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static void writeStringField(ByteArrayOutputStream out, int field, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static long[] readVarint(byte[] data, int pos) throws IOException {
        long res = 0L;
        int shift = 0;
        int p = pos;
        while (p < data.length && shift < 64) {
            int b = data[p++] & 0xFF;
            res |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return new long[]{res, p};
            }
            shift += 7;
        }
        throw new IOException("Truncated varint");
    }

    // --- YouTube Lounge API ---

    private String fetchLoungeToken(String screenId) throws IOException {
        String body = "screen_ids=" + enc(screenId);
        String resp = postForm("https://www.youtube.com/api/lounge/pairing/get_lounge_token_batch", body, 6000);
        JsonObject root = JsonParser.parseString(resp).getAsJsonObject();
        if (root.has("screens") && root.get("screens").isJsonArray()) {
            JsonArray screens = root.getAsJsonArray("screens");
            if (!screens.isEmpty() && screens.get(0).isJsonObject()) {
                String token = str(screens.get(0).getAsJsonObject(), "loungeToken");
                if (!token.isEmpty()) return token;
            }
        }
        throw new IOException("Failed to retrieve YouTube loungeToken");
    }

    private LoungeSession bindLoungeSession(String screenId, String loungeToken) throws IOException {
        LoungeSession session = new LoungeSession();
        session.screenId = screenId;
        session.loungeToken = loungeToken;

        String url = "https://www.youtube.com/api/lounge/bc/bind"
                + "?RID=1&VER=8&CVER=1"
                + "&device=REMOTE_CONTROL"
                + "&id=" + enc(LOUNGE_CLIENT_ID)
                + "&name=" + enc(LOUNGE_CLIENT_NAME)
                + "&app=youtube-desktop"
                + "&mdx-version=3"
                + "&loungeIdToken=" + enc(loungeToken)
                + "&count=0";

        String resp = postForm(url, "count=0", 7000, loungeToken);
        applyLoungeChunks(session, resp);
        if (session.sid.isEmpty() || session.gsessionId.isEmpty()) {
            throw new IOException("YouTube Lounge bind missing SID/gsessionid");
        }
        return session;
    }

    private void queryNowPlayingViaLongPoll(LoungeSession session) {
        AtomicReference<HttpURLConnection> connRef = new AtomicReference<>();
        CountDownLatch finished = new CountDownLatch(1);
        Thread pollThread = new Thread(() -> {
            try {
                String url = "https://www.youtube.com/api/lounge/bc/bind"
                        + "?RID=rpc&VER=8&CVER=1&CI=0&TYPE=xmlhttp"
                        + "&AID=" + session.lastAid
                        + "&SID=" + enc(session.sid)
                        + "&gsessionid=" + enc(session.gsessionId)
                        + "&loungeIdToken=" + enc(session.loungeToken)
                        + "&device=REMOTE_CONTROL"
                        + "&id=" + enc(LOUNGE_CLIENT_ID)
                        + "&name=" + enc(LOUNGE_CLIENT_NAME)
                        + "&app=youtube-desktop"
                        + "&mdx-version=3";
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(2200);
                conn.setRequestProperty("X-YouTube-LoungeId-Token", session.loungeToken);
                connRef.set(conn);
                if (conn.getResponseCode() == 200) {
                    InputStream in = conn.getInputStream();
                    StringBuilder acc = new StringBuilder();
                    byte[] buf = new byte[4096];
                    long deadline = System.currentTimeMillis() + 1800L;
                    while (System.currentTimeMillis() < deadline) {
                        int n = in.read(buf);
                        if (n <= 0) break;
                        acc.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                        applyLoungeChunks(session, acc.toString());
                        if (!session.currentVideoId.isEmpty() && !session.listId.isEmpty()) {
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                finished.countDown();
            }
        }, "yt-lounge-poll");
        pollThread.setDaemon(true);
        pollThread.start();

        try {
            Thread.sleep(150);
            int rid = ++session.ridCounter;
            int ofs = session.ofsCounter++;
            String postUrl = "https://www.youtube.com/api/lounge/bc/bind"
                    + "?RID=" + rid + "&VER=8&CVER=1"
                    + "&SID=" + enc(session.sid)
                    + "&gsessionid=" + enc(session.gsessionId)
                    + "&loungeIdToken=" + enc(session.loungeToken)
                    + "&device=REMOTE_CONTROL"
                    + "&id=" + enc(LOUNGE_CLIENT_ID)
                    + "&name=" + enc(LOUNGE_CLIENT_NAME)
                    + "&app=youtube-desktop"
                    + "&mdx-version=3";
            postForm(postUrl, "count=1&ofs=" + ofs + "&req0__sc=getNowPlaying", 4000, session.loungeToken);
            finished.await(1900, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        } finally {
            HttpURLConnection c = connRef.get();
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    static void applyLoungeChunks(LoungeSession session, String rawBody) {
        if (session == null || rawBody == null || rawBody.isEmpty()) return;
        // BrowserChannel wraps chunks in length lines + JSON arrays like [[0,["c","..."]],[1,["S","..."]]]
        int idx = 0;
        while (idx < rawBody.length()) {
            int bracket = rawBody.indexOf('[', idx);
            if (bracket < 0) break;
            String candidate = extractBalancedBracketed(rawBody, bracket, '[', ']');
            if (candidate == null) break;
            idx = bracket + candidate.length();
            try {
                JsonArray outer = JsonParser.parseString(candidate).getAsJsonArray();
                for (JsonElement chunkEl : outer) {
                    if (!chunkEl.isJsonArray()) continue;
                    JsonArray chunk = chunkEl.getAsJsonArray();
                    if (chunk.size() < 2) continue;
                    if (chunk.get(0).isJsonPrimitive() && chunk.get(0).getAsJsonPrimitive().isNumber()) {
                        session.lastAid = Math.max(session.lastAid, chunk.get(0).getAsInt());
                    }
                    if (!chunk.get(1).isJsonArray()) continue;
                    JsonArray payload = chunk.get(1).getAsJsonArray();
                    if (payload.isEmpty()) continue;
                    String eventType = payload.get(0).getAsString();
                    if ("c".equals(eventType) && payload.size() >= 2 && payload.get(1).isJsonPrimitive()) {
                        session.sid = payload.get(1).getAsString();
                    } else if ("S".equals(eventType) && payload.size() >= 2 && payload.get(1).isJsonPrimitive()) {
                        session.gsessionId = payload.get(1).getAsString();
                    } else if (("nowPlaying".equals(eventType) || "playlistModified".equals(eventType))
                            && payload.size() >= 2 && payload.get(1).isJsonObject()) {
                        JsonObject data = payload.get(1).getAsJsonObject();
                        String vId = str(data, "videoId");
                        if (vId.isEmpty()) vId = str(data, "firstVideoId");
                        if (!vId.isEmpty()) session.currentVideoId = vId;
                        String lId = str(data, "listId");
                        if (!lId.isEmpty()) session.listId = lId;
                    } else if ("onSubtitlesTrackChanged".equals(eventType)
                            && payload.size() >= 2 && payload.get(1).isJsonObject()) {
                        JsonObject data = payload.get(1).getAsJsonObject();
                        session.activeSubtitleLang = str(data, "languageCode");
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    // --- YouTube Watch HTML & ytInitialData parser ---

    public QueueSnapshot fetchWatchQueueMetadata(String videoId, String listId) throws IOException {
        StringBuilder url = new StringBuilder("https://www.youtube.com/watch?");
        boolean hasParam = false;
        if (videoId != null && !videoId.isEmpty()) {
            url.append("v=").append(enc(videoId));
            hasParam = true;
        }
        if (listId != null && !listId.isEmpty()) {
            if (hasParam) url.append('&');
            url.append("list=").append(enc(listId));
        }

        String html = getYoutubeHtml(url.toString());

        String initialJson = extractYtInitialDataJson(html);
        if (initialJson == null || initialJson.isEmpty()) {
            return new QueueSnapshot();
        }
        return parseYtInitialData(initialJson, videoId);
    }

    private static String getYoutubeHtml(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36");
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        conn.setRequestProperty("Cookie", "CONSENT=YES+cb;");

        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IOException("YouTube watch page HTTP " + code);
        }
        String html = readAllUtf8(conn.getInputStream());
        conn.disconnect();
        return html;
    }

    public static String extractYtInitialDataJson(String html) {
        return extractJsonAfterMarkers(html, new String[]{
                "var ytInitialData = ",
                "window[\"ytInitialData\"] = ",
                "ytInitialData = "
        });
    }

    public static String extractYtInitialPlayerResponseJson(String html) {
        return extractJsonAfterMarkers(html, new String[]{
                "var ytInitialPlayerResponse = ",
                "window[\"ytInitialPlayerResponse\"] = ",
                "ytInitialPlayerResponse = "
        });
    }

    private static String extractJsonAfterMarkers(String html, String[] markers) {
        if (html == null || html.isEmpty()) return null;
        for (String marker : markers) {
            int idx = html.indexOf(marker);
            if (idx >= 0) {
                int braceStart = html.indexOf('{', idx + marker.length());
                if (braceStart >= 0) {
                    String json = extractBalancedBracketed(html, braceStart, '{', '}');
                    if (json != null) return json;
                }
            }
        }
        return null;
    }

    public static List<SubtitleTrack> parseCaptionTracksFromPlayerResponse(String playerJson) {
        List<SubtitleTrack> tracks = new ArrayList<>();
        if (playerJson == null || playerJson.isEmpty()) return tracks;
        JsonObject root = JsonParser.parseString(playerJson).getAsJsonObject();
        JsonObject renderer = objPath(root, "captions", "playerCaptionsTracklistRenderer");
        if (renderer == null || !renderer.has("captionTracks") || !renderer.get("captionTracks").isJsonArray()) {
            return tracks;
        }
        for (JsonElement el : renderer.getAsJsonArray("captionTracks")) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            String lang = str(obj, "languageCode");
            if (lang.isEmpty()) continue;
            SubtitleTrack track = new SubtitleTrack();
            track.languageCode = lang;
            track.vssId = str(obj, "vssId");
            String name = extractText(obj.get("name"));
            track.label = !name.isEmpty() ? name : lang;
            tracks.add(track);
        }
        return tracks;
    }

    public static QueueSnapshot parseYtInitialData(String jsonStr, String activeVideoId) {
        QueueSnapshot out = new QueueSnapshot();
        if (jsonStr == null || jsonStr.isEmpty()) return out;
        JsonObject root = JsonParser.parseString(jsonStr).getAsJsonObject();
        JsonObject twoCol = objPath(root, "contents", "twoColumnWatchNextResults");
        if (twoCol == null) return out;

        JsonObject playlistObj = objPath(twoCol, "playlist", "playlist");
        if (playlistObj != null && playlistObj.has("contents") && playlistObj.get("contents").isJsonArray()) {
            out.playlistTitle = extractText(playlistObj.get("title"));
            JsonArray arr = playlistObj.getAsJsonArray("contents");
            int idx = 0;
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject renderer = el.getAsJsonObject().has("playlistPanelVideoRenderer")
                        ? el.getAsJsonObject().getAsJsonObject("playlistPanelVideoRenderer")
                        : null;
                if (renderer == null) continue;
                QueueItem item = parseRendererItem(renderer, activeVideoId, idx);
                if (item != null) {
                    out.items.add(item);
                    idx++;
                }
            }
        }

        if (out.items.isEmpty()) {
            JsonObject secondary = objPath(twoCol, "secondaryResults", "secondaryResults");
            if (secondary != null && secondary.has("results") && secondary.get("results").isJsonArray()) {
                out.upNextRecommendations = true;
                int idx = 0;
                for (JsonElement el : secondary.getAsJsonArray("results")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject obj = el.getAsJsonObject();
                    if (obj.has("compactVideoRenderer") && obj.get("compactVideoRenderer").isJsonObject()) {
                        QueueItem item = parseRendererItem(obj.getAsJsonObject("compactVideoRenderer"), activeVideoId, idx);
                        if (item != null) {
                            out.items.add(item);
                            idx++;
                        }
                    }
                }
            }
        }
        return out;
    }

    private static QueueItem parseRendererItem(JsonObject renderer, String activeVideoId, int index) {
        String videoId = str(renderer, "videoId");
        if (videoId.isEmpty()) return null;
        QueueItem item = new QueueItem();
        item.videoId = videoId;
        item.title = extractText(renderer.get("title"));
        String channel = extractText(renderer.get("shortBylineText"));
        if (channel.isEmpty()) channel = extractText(renderer.get("longBylineText"));
        item.channel = channel;
        item.duration = extractText(renderer.get("lengthText"));
        item.index = index;
        boolean selected = renderer.has("selected") && renderer.get("selected").isJsonPrimitive()
                && renderer.get("selected").getAsBoolean();
        item.current = selected || (activeVideoId != null && !activeVideoId.isEmpty() && activeVideoId.equals(videoId));
        item.thumbnailUrl = extractThumbnailUrl(renderer.get("thumbnail"), videoId);
        return item;
    }

    private static String extractThumbnailUrl(JsonElement thumbEl, String videoId) {
        if (thumbEl != null && thumbEl.isJsonObject()) {
            JsonObject obj = thumbEl.getAsJsonObject();
            if (obj.has("thumbnails") && obj.get("thumbnails").isJsonArray()) {
                JsonArray arr = obj.getAsJsonArray("thumbnails");
                String chosen = "";
                for (JsonElement t : arr) {
                    if (!t.isJsonObject()) continue;
                    String u = str(t.getAsJsonObject(), "url");
                    if (!u.isEmpty()) chosen = u;
                }
                if (!chosen.isEmpty()) {
                    return chosen.startsWith("//") ? "https:" + chosen : chosen;
                }
            }
        }
        return "https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg";
    }

    private static String extractText(JsonElement el) {
        if (el == null || el.isJsonNull()) return "";
        if (el.isJsonPrimitive()) return el.getAsString();
        if (!el.isJsonObject()) return "";
        JsonObject obj = el.getAsJsonObject();
        String simple = str(obj, "simpleText");
        if (!simple.isEmpty()) return simple;
        if (obj.has("runs") && obj.get("runs").isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement r : obj.getAsJsonArray("runs")) {
                if (r.isJsonObject()) sb.append(str(r.getAsJsonObject(), "text"));
            }
            return sb.toString();
        }
        return "";
    }

    private static JsonObject objPath(JsonObject root, String... keys) {
        JsonObject cur = root;
        for (String key : keys) {
            if (cur == null || !cur.has(key) || !cur.get(key).isJsonObject()) return null;
            cur = cur.getAsJsonObject(key);
        }
        return cur;
    }

    private static String extractBalancedBracketed(String src, int startIdx, char openCh, char closeCh) {
        if (startIdx < 0 || startIdx >= src.length() || src.charAt(startIdx) != openCh) return null;
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = startIdx; i < src.length(); i++) {
            char c = src.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == openCh) {
                depth++;
            } else if (c == closeCh) {
                depth--;
                if (depth == 0) {
                    return src.substring(startIdx, i + 1);
                }
            }
        }
        return null;
    }

    private static String postForm(String url, String formBody, int timeoutMs) throws IOException {
        return postForm(url, formBody, timeoutMs, null);
    }

    private static String postForm(String url, String formBody, int timeoutMs, String loungeToken) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        conn.setRequestProperty("Origin", "https://www.youtube.com");
        if (loungeToken != null && !loungeToken.isEmpty()) {
            conn.setRequestProperty("X-YouTube-LoungeId-Token", loungeToken);
        }
        byte[] bytes = formBody.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        int code = conn.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        String resp = stream != null ? readAllUtf8(stream) : "";
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code + " from " + url);
        }
        return resp;
    }

    private static String readAllUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toString(StandardCharsets.UTF_8.name());
    }

    private static String str(JsonObject obj, String key) {
        return obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()
                ? obj.get(key).getAsString()
                : "";
    }

    private static String enc(String val) {
        try {
            return URLEncoder.encode(val != null ? val : "", "UTF-8");
        } catch (Exception e) {
            return val != null ? val : "";
        }
    }
}
