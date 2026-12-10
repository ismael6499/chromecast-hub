package com.nitsutech.casthub.companion;

import com.google.gson.JsonParser;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class YoutubeQueueClientTest {

    @Test
    public void castMessageProtobufRoundTrip() throws Exception {
        String json = "{\"type\":\"getMdxSessionStatus\",\"data\":{}}";
        byte[] encoded = YoutubeQueueClient.encodeCastMessage(
                "sender-casthub",
                "transport-123",
                "urn:x-cast:com.google.youtube.mdx",
                json);

        YoutubeQueueClient.CastMessageData decoded = YoutubeQueueClient.decodeCastMessage(encoded);
        assertEquals("sender-casthub", decoded.sourceId);
        assertEquals("transport-123", decoded.destinationId);
        assertEquals("urn:x-cast:com.google.youtube.mdx", decoded.namespace);
        assertEquals(json, decoded.payloadUtf8);
    }

    @Test
    public void findsYouTubeTransportIdFromReceiverStatus() {
        String receiverJson = "{"
                + "\"type\":\"RECEIVER_STATUS\","
                + "\"status\":{\"applications\":[{"
                + "  \"appId\":\"2C6A6E3D\","
                + "  \"displayName\":\"YouTube\","
                + "  \"transportId\":\"yt-transport-9\""
                + "}]}}";
        String tid = YoutubeQueueClient.findYouTubeTransportId(
                JsonParser.parseString(receiverJson).getAsJsonObject());
        assertEquals("yt-transport-9", tid);
    }

    @Test
    public void parsesLoungeChunksForSidGsessionAndNowPlaying() {
        YoutubeQueueClient.LoungeSession session = new YoutubeQueueClient.LoungeSession();
        String raw = "45\n[[0,[\"c\",\"SID_ABC\"]],\n[1,[\"S\",\"GSESS_XYZ\"]]]\n"
                + "88\n[[5,[\"playlistModified\",{\"listId\":\"RD123\",\"firstVideoId\":\"vid1\"}]]]\n"
                + "64\n[[6,[\"nowPlaying\",{\"videoId\":\"vid2\",\"listId\":\"RD123\"}]]]\n";

        YoutubeQueueClient.applyLoungeChunks(session, raw);
        assertEquals("SID_ABC", session.sid);
        assertEquals("GSESS_XYZ", session.gsessionId);
        assertEquals(6, session.lastAid);
        assertEquals("RD123", session.listId);
        assertEquals("vid2", session.currentVideoId);
    }

    @Test
    public void extractsAndParsesPlaylistFromYtInitialDataHtml() {
        String html = "<html><script>var ytInitialData = {"
                + "\"contents\":{\"twoColumnWatchNextResults\":{\"playlist\":{\"playlist\":{"
                + "\"title\":\"Mix Chill\","
                + "\"contents\":["
                + "  {\"playlistPanelVideoRenderer\":{"
                + "    \"videoId\":\"aaa111\","
                + "    \"title\":{\"simpleText\":\"Track; One\"},"
                + "    \"shortBylineText\":{\"runs\":[{\"text\":\"Artist A\"}]},"
                + "    \"lengthText\":{\"simpleText\":\"3:45\"},"
                + "    \"selected\":false"
                + "  }},"
                + "  {\"playlistPanelVideoRenderer\":{"
                + "    \"videoId\":\"bbb222\","
                + "    \"title\":{\"runs\":[{\"text\":\"Track Two\"}]},"
                + "    \"longBylineText\":{\"runs\":[{\"text\":\"Artist B\"}]},"
                + "    \"lengthText\":{\"simpleText\":\"4:10\"},"
                + "    \"selected\":true"
                + "  }}"
                + "]}}}}};</script></html>";

        String extracted = YoutubeQueueClient.extractYtInitialDataJson(html);
        assertNotNull(extracted);

        YoutubeQueueClient.QueueSnapshot snap = YoutubeQueueClient.parseYtInitialData(extracted, "bbb222");
        assertFalse(snap.upNextRecommendations);
        assertEquals("Mix Chill", snap.playlistTitle);
        assertEquals(2, snap.items.size());

        assertEquals("aaa111", snap.items.get(0).videoId);
        assertEquals("Track; One", snap.items.get(0).title);
        assertEquals("Artist A", snap.items.get(0).channel);
        assertEquals("3:45", snap.items.get(0).duration);
        assertFalse(snap.items.get(0).current);

        assertEquals("bbb222", snap.items.get(1).videoId);
        assertEquals("Track Two", snap.items.get(1).title);
        assertEquals("Artist B", snap.items.get(1).channel);
        assertTrue(snap.items.get(1).current);
    }

    @Test
    public void buildsSetPlaylistBodyWithIncrementingOfs() {
        YoutubeQueueClient.LoungeSession session = new YoutubeQueueClient.LoungeSession();
        session.listId = "RD123";
        YoutubeQueueClient.QueueItem item = new YoutubeQueueClient.QueueItem();
        item.videoId = "xyz789";
        item.index = 4;

        String first = YoutubeQueueClient.buildSetPlaylistBody(session, item);
        String second = YoutubeQueueClient.buildSetPlaylistBody(session, item);

        assertTrue(first.contains("ofs=0"));
        assertTrue(first.contains("req0__sc=setPlaylist"));
        assertTrue(first.contains("req0_videoId=xyz789"));
        assertTrue(first.contains("req0_listId=RD123"));
        assertTrue(first.contains("req0_currentIndex=4"));
        assertTrue(second.contains("ofs=1"));
    }

    @Test
    public void buildsUpdatePlaylistBodyWithReorderedVideoIds() {
        YoutubeQueueClient.LoungeSession session = new YoutubeQueueClient.LoungeSession();
        session.listId = "PL999";
        java.util.List<YoutubeQueueClient.QueueItem> list = new java.util.ArrayList<>();
        YoutubeQueueClient.QueueItem a = new YoutubeQueueClient.QueueItem();
        a.videoId = "v2";
        YoutubeQueueClient.QueueItem b = new YoutubeQueueClient.QueueItem();
        b.videoId = "v1";
        list.add(a);
        list.add(b);

        String body = YoutubeQueueClient.buildUpdatePlaylistBody(session, list);
        assertTrue(body.contains("ofs=0"));
        assertTrue(body.contains("req0__sc=updatePlaylist"));
        assertTrue(body.contains("req0_videoIds=v2%2Cv1"));
        assertTrue(body.contains("req0_listId=PL999"));
        assertEquals(0, a.index);
        assertEquals(1, b.index);
    }

    @Test
    public void extractsSmartTubeScreenIdAndSearchVideoId() {
        String pairingJson = "{\"screen\":{\"screenId\":\"SCR_999\",\"name\":\"SmartTube\"}}";
        assertEquals("SCR_999", YoutubeQueueClient.extractScreenIdFromPairingJson(pairingJson));

        String searchInitial = "{\"contents\":{\"twoColumnSearchResultsRenderer\":{\"primaryContents\":{"
                + "\"sectionListRenderer\":{\"contents\":[{\"itemSectionRenderer\":{\"contents\":["
                + "{\"videoRenderer\":{\"videoId\":\"foundVid1\"}}"
                + "]}}]}}}}}";
        assertEquals("foundVid1", YoutubeQueueClient.extractFirstSearchVideoId(searchInitial));
    }

    @Test
    public void buildsSetSubtitlesBodyAndParsesPlayerCaptionTracks() {
        YoutubeQueueClient.LoungeSession session = new YoutubeQueueClient.LoungeSession();
        String enableBody = YoutubeQueueClient.buildSetSubtitlesBody(session, "es", "vid123");
        String disableBody = YoutubeQueueClient.buildSetSubtitlesBody(session, "", "vid123");
        assertTrue(enableBody.contains("ofs=0"));
        assertTrue(enableBody.contains("req0__sc=setSubtitlesTrack"));
        assertTrue(enableBody.contains("req0_languageCode=es"));
        assertTrue(enableBody.contains("req0_videoId=vid123"));
        assertTrue(disableBody.contains("ofs=1"));
        assertTrue(disableBody.contains("req0_languageCode="));

        YoutubeQueueClient.applyLoungeChunks(session, "[[9,[\"onSubtitlesTrackChanged\",{\"languageCode\":\"en\"}]]]");
        assertEquals("en", session.activeSubtitleLang);

        String html = "<script>var ytInitialPlayerResponse = {\"captions\":{\"playerCaptionsTracklistRenderer\":{"
                + "\"captionTracks\":["
                + "{\"languageCode\":\"es\",\"vssId\":\".es\",\"name\":{\"simpleText\":\"Spanish\"}},"
                + "{\"languageCode\":\"en\",\"vssId\":\"a.en\",\"name\":{\"runs\":[{\"text\":\"English (auto)\"}]}}"
                + "]}}};</script>";
        String json = YoutubeQueueClient.extractYtInitialPlayerResponseJson(html);
        assertNotNull(json);
        java.util.List<YoutubeQueueClient.SubtitleTrack> tracks =
                YoutubeQueueClient.parseCaptionTracksFromPlayerResponse(json);
        assertEquals(2, tracks.size());
        assertEquals("es", tracks.get(0).languageCode);
        assertEquals("Spanish", tracks.get(0).label);
        assertEquals("en", tracks.get(1).languageCode);
        assertEquals("English (auto)", tracks.get(1).label);
    }
}
