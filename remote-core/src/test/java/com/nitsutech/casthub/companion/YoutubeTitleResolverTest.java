package com.nitsutech.casthub.companion;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class YoutubeTitleResolverTest {

    @After
    public void tearDown() {
        YoutubeTitleResolver.clearCacheForTests();
    }

    @Test
    public void detectsPlaceholderAndShortTitles() {
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle(null));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle(""));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("   "));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("OK"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("ok"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("A"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("ab"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("null"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("unknown"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("YouTube"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("SmartTube"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("Video"));
        assertTrue(YoutubeTitleResolver.isPlaceholderTitle("..."));

        assertFalse(YoutubeTitleResolver.isPlaceholderTitle("Real Video Title"));
        assertFalse(YoutubeTitleResolver.isPlaceholderTitle("abc"));
        assertEquals("", YoutubeTitleResolver.sanitizeTitle("OK"));
        assertEquals("Real Video Title", YoutubeTitleResolver.sanitizeTitle("  Real Video Title  "));
    }

    @Test
    public void picksFirstNonPlaceholderTitleInPriorityOrder() {
        assertEquals("Display Title", YoutubeTitleResolver.pickFirstNonPlaceholderTitle(
                "Display Title", "Title", "Album", "DescTitle", "DescBody"));
        assertEquals("Fallback Album", YoutubeTitleResolver.pickFirstNonPlaceholderTitle(
                "OK", "SmartTube", "Fallback Album", "DescTitle", "DescBody"));
        assertEquals("DescBody Title", YoutubeTitleResolver.pickFirstNonPlaceholderTitle(
                "OK", "OK", null, "OK", "DescBody Title"));
        assertEquals("", YoutubeTitleResolver.pickFirstNonPlaceholderTitle(
                "OK", "null", "unknown", "OK", null));
    }

    @Test
    public void validatesElevenCharYoutubeVideoIds() {
        assertTrue(YoutubeTitleResolver.isValidVideoId("Kpn3AVM7Zqc"));
        assertTrue(YoutubeTitleResolver.isValidVideoId("OuEuFgLPgmo"));
        assertTrue(YoutubeTitleResolver.isValidVideoId("a_b-C123456"));

        assertFalse(YoutubeTitleResolver.isValidVideoId(null));
        assertFalse(YoutubeTitleResolver.isValidVideoId(""));
        assertFalse(YoutubeTitleResolver.isValidVideoId("short"));
        assertFalse(YoutubeTitleResolver.isValidVideoId("123456789012"));
        assertFalse(YoutubeTitleResolver.isValidVideoId("bad!char123"));

        assertEquals("OuEuFgLPgmo", YoutubeTitleResolver.extractValidVideoId("invalid", "OuEuFgLPgmo"));
        assertEquals("", YoutubeTitleResolver.extractValidVideoId("invalid", null));
    }

    @Test
    public void isSameVideoNeverConflatesDistinctIdsOrPlaceholders() {
        assertFalse(YoutubeTitleResolver.isSameVideo("Kpn3AVM7Zqc", "OK", "OuEuFgLPgmo", "OK"));
        assertFalse(YoutubeTitleResolver.isSameVideo("Kpn3AVM7Zqc", "Same", "OuEuFgLPgmo", "Same"));
        assertTrue(YoutubeTitleResolver.isSameVideo("Kpn3AVM7Zqc", "OK", "Kpn3AVM7Zqc", "Real Title"));
        assertFalse(YoutubeTitleResolver.isSameVideo("", "OK", "", "OK"));
        assertTrue(YoutubeTitleResolver.isSameVideo("", "Real Title", "", "real title..."));
    }

    @Test
    public void clearsPreviousMediaIdWhenTitleChangesWithoutNewMediaId() {
        YoutubeTitleResolver.MetadataTrackState state = new YoutubeTitleResolver.MetadataTrackState();

        String title1 = state.update(
                "org.smarttube.stable",
                "OK",
                "OK",
                null,
                "OK",
                null,
                "Kpn3AVM7Zqc",
                null);
        assertEquals("", title1);
        assertEquals("Kpn3AVM7Zqc", state.getTrackedVideoId());

        // Same title without mediaId in a partial metadata callback preserves mediaId
        state.update("org.smarttube.stable", "OK", "OK", null, "OK", null, null, null);
        assertEquals("Kpn3AVM7Zqc", state.getTrackedVideoId());

        // Title changed and new metadata has no mediaId -> must clear previous mediaId
        String title2 = state.update(
                "org.smarttube.stable",
                "Another Video Title",
                "Another Video Title",
                null,
                null,
                null,
                null,
                null);
        assertEquals("Another Video Title", title2);
        assertEquals("", state.getTrackedVideoId());
    }

    @Test
    public void parsesOembedAndInnerTubePlayerJsonRejectingPlaceholders() {
        YoutubeTitleResolver.ResolvedMeta oembed = YoutubeTitleResolver.parseOembedJson(
                "Kpn3AVM7Zqc",
                "{\"title\":\"Misterios del Universo\",\"author_name\":\"Vm granmisterio\"}");
        assertNotNull(oembed);
        assertEquals("Misterios del Universo", oembed.title);
        assertEquals("Vm granmisterio", oembed.author);

        assertNull(YoutubeTitleResolver.parseOembedJson(
                "Kpn3AVM7Zqc", "{\"title\":\"OK\",\"author_name\":\"Chan\"}"));

        YoutubeTitleResolver.ResolvedMeta innertube = YoutubeTitleResolver.parseInnerTubePlayerJson(
                "OuEuFgLPgmo",
                "{\"videoDetails\":{\"videoId\":\"OuEuFgLPgmo\",\"title\":\"Video Real\",\"author\":\"Canal\"}}");
        assertNotNull(innertube);
        assertEquals("Video Real", innertube.title);
        assertEquals("Canal", innertube.author);
    }

    @Test
    public void queueMatchingAndSearchIgnorePlaceholdersAndRespectVideoIds() throws Exception {
        List<YoutubeQueueClient.QueueItem> items = new ArrayList<>();
        YoutubeQueueClient.QueueItem q1 = new YoutubeQueueClient.QueueItem();
        q1.videoId = "Kpn3AVM7Zqc";
        q1.title = "First Real Title";
        q1.channel = "Chan A";
        items.add(q1);

        YoutubeQueueClient.QueueItem q2 = new YoutubeQueueClient.QueueItem();
        q2.videoId = "OuEuFgLPgmo";
        q2.title = "Second Real Title";
        q2.channel = "Chan B";
        items.add(q2);

        // Placeholder title without videoId must never match
        assertEquals(-1, YoutubeQueueClient.matchAndMarkCurrent(items, "", "OK", "Chan A"));

        // Valid videoId matches even when title is "OK"
        assertEquals(1, YoutubeQueueClient.matchAndMarkCurrent(items, "OuEuFgLPgmo", "OK", ""));
        assertFalse(q1.current);
        assertTrue(q2.current);

        // Distinct valid videoIds must NEVER match by title even if titles are identical
        assertEquals(-1, YoutubeQueueClient.matchAndMarkCurrent(
                items, "ZZZ99988877", "First Real Title", "Chan A"));

        // Search by placeholder title returns empty immediately
        YoutubeQueueClient client = new YoutubeQueueClient();
        YoutubeQueueClient.QueueSnapshot searchSnap = client.fetchQueueBySearch("OK", "Vm granmisterio");
        assertTrue(searchSnap.items.isEmpty());
    }
}
