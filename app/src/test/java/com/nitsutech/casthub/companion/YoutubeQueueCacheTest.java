package com.nitsutech.casthub.companion;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class YoutubeQueueCacheTest {

    private static YoutubeQueueClient.QueueItem item(String id, String title, String channel, boolean current) {
        YoutubeQueueClient.QueueItem q = new YoutubeQueueClient.QueueItem();
        q.videoId = id;
        q.title = title;
        q.channel = channel;
        q.current = current;
        return q;
    }

    @Test
    public void matchesCurrentVideoByTitleAndUpdatesFlag() {
        List<YoutubeQueueClient.QueueItem> list = new ArrayList<>();
        list.add(item("v1", "First Video", "Chan A", true));
        list.add(item("v2", "Gastando $5 MIL pesos en el supermercado", "Emily", false));
        list.add(item("v3", "Third Video", "Chan C", false));

        int idx = YoutubeQueueCache.matchAndMarkCurrent(
                list,
                "Gastando $5 MIL pesos en el supermercado",
                "Emily");
        assertEquals(1, idx);
        assertFalse(list.get(0).current);
        assertTrue(list.get(1).current);
        assertFalse(list.get(2).current);
    }

    @Test
    public void matchesTruncatedTitleWithEllipsis() {
        List<YoutubeQueueClient.QueueItem> list = new ArrayList<>();
        list.add(item("v1", "Very Long YouTube Video Title That Exceeds Media Session", "Creator", false));

        int idx = YoutubeQueueCache.matchAndMarkCurrent(
                list,
                "Very Long YouTube Video Title...",
                "Creator");
        assertEquals(0, idx);
        assertTrue(list.get(0).current);
    }

    @Test
    public void returnsMinusOneWhenPlayingVideoIsNotInQueue() {
        List<YoutubeQueueClient.QueueItem> list = new ArrayList<>();
        list.add(item("v1", "Playlist Item One", "Chan A", true));

        int idx = YoutubeQueueCache.matchAndMarkCurrent(list, "Completely Different Video", "Other");
        assertEquals(-1, idx);
        assertTrue(list.get(0).current);
    }

    @Test
    public void tracksToastSuppressionWindowPerTv() {
        String tvId = "test-tv-toast";
        assertTrue(YoutubeQueueCache.willLikelyShowToast(null, tvId));
        YoutubeQueueCache.recordLoungeConnected(null, tvId);
        assertFalse(YoutubeQueueCache.willLikelyShowToast(null, tvId));

        YoutubeQueueCache.onForegroundPackageObserved(null, tvId, "com.google.android.youtube.tv");
        assertFalse(YoutubeQueueCache.willLikelyShowToast(null, tvId));

        YoutubeQueueCache.onForegroundPackageObserved(null, tvId, "com.netflix.ninja");
        assertTrue(YoutubeQueueCache.willLikelyShowToast(null, tvId));
    }

    @Test
    public void ignoresOverlayForegroundWhenYoutubeMediaIsActive() {
        String tvId = "test-tv-overlay";
        YoutubeQueueCache.recordLoungeConnected(null, tvId);
        assertFalse(YoutubeQueueCache.willLikelyShowToast(null, tvId));

        YoutubeQueueCache.onCompanionPackagesObserved(
                null, tvId, "com.nitsutech.omnitv", "com.google.android.youtube.tv");
        assertFalse(YoutubeQueueCache.willLikelyShowToast(null, tvId));

        // Single transient non-YouTube poll should not break the session yet
        YoutubeQueueCache.onCompanionPackagesObserved(
                null, tvId, "com.google.android.tvlauncher", "");
        assertFalse(YoutubeQueueCache.willLikelyShowToast(null, tvId));

        // Second consecutive non-YouTube poll breaks the session
        YoutubeQueueCache.onCompanionPackagesObserved(
                null, tvId, "com.netflix.ninja", "com.netflix.ninja");
        assertTrue(YoutubeQueueCache.willLikelyShowToast(null, tvId));
    }
}
