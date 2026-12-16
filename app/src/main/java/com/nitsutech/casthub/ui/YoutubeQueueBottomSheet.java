package com.nitsutech.casthub.ui;

import android.app.Dialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.YoutubeQueueCache;
import com.nitsutech.casthub.companion.YoutubeQueueClient;
import com.nitsutech.casthub.companion.YoutubeTitleResolver;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Displays the YouTube TV or SmartTube playlist / Up Next queue with smart caching, live active
 * item highlighting, optional drag-to-reorder sync on official YouTube TV, and TV-code pairing for SmartTube.
 */
public class YoutubeQueueBottomSheet extends BottomSheetDialogFragment {
    private static final String ARG_TV_ID = "tv_id";
    private static final String ARG_TV_HOST = "tv_host";
    private static final String ARG_MEDIA_VIDEO_ID = "media_video_id";
    private static final String ARG_MEDIA_TITLE = "media_title";
    private static final String ARG_MEDIA_CHANNEL = "media_channel";
    private static final String ARG_FORCE_FETCH = "force_fetch";
    private static final String ARG_SMARTTUBE_MODE = "smarttube_mode";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final YoutubeQueueClient queueClient = new YoutubeQueueClient();

    private String tvId = "";
    private String tvHost = "";
    private String playingVideoId = "";
    private String playingTitle = "";
    private String playingChannel = "";
    private boolean forceFetch;
    private boolean smartTubeMode;
    private String cachedListId = "";
    private YoutubeQueueClient.QueueSnapshot currentSnapshot;
    private YoutubeQueueAdapter adapter;
    private ItemTouchHelper touchHelper;

    private TextView tvSubtitle;
    private LinearLayout layoutSmartTubeBanner;
    private TextView tvSmartTubeBannerMsg;
    private MaterialButton btnLinkSmartTube;
    private ProgressBar pbLoading;
    private TextView tvEmptyError;
    private RecyclerView rvQueue;
    private MaterialButton btnApplyOrder;
    private MaterialButton btnRefresh;
    private TextView tvFooterNotice;

    public static YoutubeQueueBottomSheet newInstance(
            String tvId,
            String tvHost,
            String playingVideoId,
            String playingTitle,
            String playingChannel,
            boolean forceFetch,
            boolean smartTubeMode) {
        YoutubeQueueBottomSheet sheet = new YoutubeQueueBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_TV_ID, tvId);
        args.putString(ARG_TV_HOST, tvHost);
        args.putString(ARG_MEDIA_VIDEO_ID, YoutubeTitleResolver.extractValidVideoId(playingVideoId));
        args.putString(ARG_MEDIA_TITLE, YoutubeTitleResolver.sanitizeTitle(playingTitle));
        args.putString(ARG_MEDIA_CHANNEL, YoutubeTitleResolver.sanitizeTitle(playingChannel));
        args.putBoolean(ARG_FORCE_FETCH, forceFetch);
        args.putBoolean(ARG_SMARTTUBE_MODE, smartTubeMode);
        sheet.setArguments(args);
        return sheet;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            tvId = getArguments().getString(ARG_TV_ID, "");
            tvHost = getArguments().getString(ARG_TV_HOST, "");
            playingVideoId = YoutubeTitleResolver.extractValidVideoId(getArguments().getString(ARG_MEDIA_VIDEO_ID, ""));
            playingTitle = YoutubeTitleResolver.sanitizeTitle(getArguments().getString(ARG_MEDIA_TITLE, ""));
            playingChannel = YoutubeTitleResolver.sanitizeTitle(getArguments().getString(ARG_MEDIA_CHANNEL, ""));
            forceFetch = getArguments().getBoolean(ARG_FORCE_FETCH, false);
            smartTubeMode = getArguments().getBoolean(ARG_SMARTTUBE_MODE, false);
        }
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        BottomSheetDialog dialog = (BottomSheetDialog) super.onCreateDialog(savedInstanceState);
        dialog.setOnShowListener(d -> {
            View bottom = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottom != null) {
                BottomSheetBehavior.from(bottom).setState(BottomSheetBehavior.STATE_EXPANDED);
            }
        });
        return dialog;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_youtube_queue, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        tvSubtitle = view.findViewById(R.id.tvQueueSubtitle);
        layoutSmartTubeBanner = view.findViewById(R.id.layoutSmartTubeBanner);
        tvSmartTubeBannerMsg = view.findViewById(R.id.tvSmartTubeBannerMsg);
        btnLinkSmartTube = view.findViewById(R.id.btnLinkSmartTube);
        pbLoading = view.findViewById(R.id.pbQueueLoading);
        tvEmptyError = view.findViewById(R.id.tvQueueEmptyError);
        rvQueue = view.findViewById(R.id.rvYoutubeQueue);
        btnApplyOrder = view.findViewById(R.id.btnQueueApplyOrder);
        btnRefresh = view.findViewById(R.id.btnQueueRefresh);
        tvFooterNotice = view.findViewById(R.id.tvQueueFooterNotice);

        adapter = new YoutubeQueueAdapter(new YoutubeQueueAdapter.Listener() {
            @Override
            public void onQueueItemClick(YoutubeQueueClient.QueueItem item) {
                onQueueItemSelected(item);
            }

            @Override
            public void onStartDrag(RecyclerView.ViewHolder holder) {
                if (touchHelper != null) {
                    touchHelper.startDrag(holder);
                }
            }

            @Override
            public void onOrderChanged() {
                if (!smartTubeMode && btnApplyOrder != null) {
                    btnApplyOrder.setVisibility(View.VISIBLE);
                }
            }
        });
        adapter.setReorderEnabled(!smartTubeMode);
        rvQueue.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvQueue.setAdapter(adapter);

        touchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override
            public boolean onMove(
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder,
                    @NonNull RecyclerView.ViewHolder target) {
                return adapter.moveItem(viewHolder.getBindingAdapterPosition(), target.getBindingAdapterPosition());
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
            }
        });
        touchHelper.attachToRecyclerView(rvQueue);

        btnRefresh.setOnClickListener(v -> confirmAndRefresh());
        btnApplyOrder.setOnClickListener(v -> confirmAndApplyOrder());
        btnLinkSmartTube.setOnClickListener(v -> openSmartTubeLinkDialog());

        updateSmartTubeChrome();

        if (!forceFetch && tryShowFromCache()) {
            return;
        }
        loadQueueLive();
    }

    private void updateSmartTubeChrome() {
        if (!isAdded()) return;
        if (!smartTubeMode) {
            layoutSmartTubeBanner.setVisibility(View.GONE);
            tvFooterNotice.setText(R.string.yt_queue_footer_notice);
            return;
        }
        String stScreenId = YoutubeQueueCache.getSmartTubeScreenId(requireContext(), tvId);
        if (stScreenId.isEmpty()) {
            layoutSmartTubeBanner.setVisibility(View.VISIBLE);
            btnLinkSmartTube.setText(R.string.yt_queue_smarttube_link_btn);
            tvFooterNotice.setText(R.string.yt_queue_footer_smarttube_unlinked);
        } else {
            layoutSmartTubeBanner.setVisibility(View.GONE);
            tvFooterNotice.setText(R.string.yt_queue_footer_smarttube_linked);
        }
    }

    private String cacheKey() {
        return YoutubeQueueCache.cacheKey(tvId, smartTubeMode);
    }

    public void onLiveMediaChanged(String newVideoId, String newTitle, String newChannel) {
        playingVideoId = YoutubeTitleResolver.extractValidVideoId(newVideoId);
        playingTitle = YoutubeTitleResolver.sanitizeTitle(newTitle);
        playingChannel = YoutubeTitleResolver.sanitizeTitle(newChannel);
        if (!isAdded() || currentSnapshot == null || currentSnapshot.items.isEmpty()) {
            return;
        }
        int matched = YoutubeQueueCache.matchAndMarkCurrent(
                currentSnapshot.items, playingVideoId, playingTitle, playingChannel);
        if (matched >= 0) {
            adapter.submitItems(currentSnapshot.items);
            YoutubeQueueCache.save(requireContext(), cacheKey(), currentSnapshot);
        }
    }

    private boolean tryShowFromCache() {
        YoutubeQueueCache.CachedQueue cached = YoutubeQueueCache.load(requireContext(), cacheKey());
        if (cached == null || cached.items == null || cached.items.isEmpty()) {
            return false;
        }
        YoutubeQueueClient.QueueSnapshot snap = new YoutubeQueueClient.QueueSnapshot();
        snap.playlistTitle = cached.playlistTitle;
        snap.upNextRecommendations = cached.upNextRecommendations;
        snap.items.addAll(cached.items);
        snap.session = YoutubeQueueCache.getActiveSession(tvId);
        cachedListId = cached.listId != null ? cached.listId : "";
        YoutubeQueueCache.matchAndMarkCurrent(snap.items, playingVideoId, playingTitle, playingChannel);

        currentSnapshot = snap;
        renderSnapshot(snap, true);
        return true;
    }

    private void confirmAndRefresh() {
        if (!isAdded()) return;
        if (smartTubeMode && YoutubeQueueCache.getSmartTubeScreenId(requireContext(), tvId).isEmpty()) {
            loadQueueLive();
            return;
        }
        boolean hasSession = (currentSnapshot != null && currentSnapshot.session != null)
                || YoutubeQueueCache.hasActiveSession(tvId);
        if (!hasSession && YoutubeQueueCache.willLikelyShowToast(requireContext(), tvId)) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.yt_queue_warn_title)
                    .setMessage(R.string.yt_queue_warn_message)
                    .setNegativeButton(R.string.pairing_cancel, null)
                    .setPositiveButton(R.string.yt_queue_warn_confirm, (d, w) -> loadQueueLive())
                    .show();
        } else {
            loadQueueLive();
        }
    }

    private void loadQueueLive() {
        pbLoading.setVisibility(View.VISIBLE);
        tvEmptyError.setVisibility(View.GONE);
        rvQueue.setVisibility(View.GONE);
        btnApplyOrder.setVisibility(View.GONE);
        btnRefresh.setEnabled(false);
        tvSubtitle.setText(R.string.yt_queue_subtitle_loading);

        String stScreenId = smartTubeMode
                ? YoutubeQueueCache.getSmartTubeScreenId(requireContext(), tvId)
                : "";
        YoutubeQueueClient.LoungeSession prevSession = currentSnapshot != null && currentSnapshot.session != null
                ? currentSnapshot.session
                : YoutubeQueueCache.getActiveSession(tvId);

        executor.execute(() -> {
            try {
                if (playingTitle.isEmpty() && !playingVideoId.isEmpty()) {
                    YoutubeTitleResolver.ResolvedMeta resolved = YoutubeTitleResolver.resolveSync(playingVideoId);
                    if (resolved != null && !YoutubeTitleResolver.isPlaceholderTitle(resolved.title)) {
                        playingTitle = resolved.title;
                    }
                }
                YoutubeQueueClient.QueueSnapshot snap = null;
                if (prevSession != null && (!smartTubeMode || !stScreenId.isEmpty())) {
                    try {
                        snap = queueClient.refreshQueueWithSession(prevSession, playingTitle, playingChannel);
                    } catch (Exception staleErr) {
                        YoutubeQueueCache.clearActiveSession(tvId);
                    }
                }
                if (snap == null) {
                    if (smartTubeMode) {
                        if (!stScreenId.isEmpty()) {
                            snap = queueClient.connectAndFetchWithScreenId(stScreenId, playingTitle, playingChannel);
                            if (isAdded()) {
                                YoutubeQueueCache.recordLoungeConnected(requireContext(), tvId);
                            }
                        } else if (!playingVideoId.isEmpty()) {
                            snap = queueClient.fetchWatchQueueMetadata(playingVideoId, null);
                        } else {
                            snap = queueClient.fetchQueueBySearch(playingTitle, playingChannel);
                        }
                    } else {
                        snap = queueClient.connectAndFetchQueue(tvHost);
                        if (isAdded()) {
                            YoutubeQueueCache.recordLoungeConnected(requireContext(), tvId);
                        }
                    }
                }

                if (isAdded()) {
                    if (snap.session != null) {
                        YoutubeQueueCache.saveActiveSession(tvId, snap.session);
                    }
                    YoutubeQueueCache.matchAndMarkCurrent(snap.items, playingVideoId, playingTitle, playingChannel);
                    YoutubeQueueCache.save(requireContext(), cacheKey(), snap);
                }
                YoutubeQueueClient.QueueSnapshot finalSnap = snap;
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    cachedListId = finalSnap.session != null && finalSnap.session.listId != null ? finalSnap.session.listId : "";
                    currentSnapshot = finalSnap;
                    updateSmartTubeChrome();
                    renderSnapshot(finalSnap, false);
                });
            } catch (YoutubeQueueClient.YoutubeNotActiveException e) {
                mainHandler.post(() -> showError(getString(R.string.yt_queue_err_inactive)));
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isAdded() && smartTubeMode && !stScreenId.isEmpty()) {
                        layoutSmartTubeBanner.setVisibility(View.VISIBLE);
                        btnLinkSmartTube.setText(R.string.yt_queue_smarttube_relink_btn);
                    }
                    showError(getString(
                            R.string.yt_queue_err_generic,
                            e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
                });
            }
        });
    }

    private void renderSnapshot(YoutubeQueueClient.QueueSnapshot snap, boolean fromCache) {
        btnRefresh.setEnabled(true);
        btnApplyOrder.setVisibility(View.GONE);
        pbLoading.setVisibility(View.GONE);
        if (snap.items.isEmpty()) {
            rvQueue.setVisibility(View.GONE);
            tvEmptyError.setVisibility(View.VISIBLE);
            tvEmptyError.setText(R.string.yt_queue_empty);
            tvSubtitle.setText(R.string.yt_queue_subtitle_upnext);
            return;
        }
        tvEmptyError.setVisibility(View.GONE);
        rvQueue.setVisibility(View.VISIBLE);
        adapter.submitItems(snap.items);
        if (!snap.upNextRecommendations && snap.playlistTitle != null && !snap.playlistTitle.isEmpty()) {
            tvSubtitle.setText(getString(
                    fromCache ? R.string.yt_queue_subtitle_playlist_cached : R.string.yt_queue_subtitle_playlist,
                    snap.playlistTitle));
        } else {
            tvSubtitle.setText(fromCache ? R.string.yt_queue_subtitle_upnext_cached : R.string.yt_queue_subtitle_upnext);
        }
        int curPos = -1;
        for (int i = 0; i < snap.items.size(); i++) {
            if (snap.items.get(i).current) {
                curPos = i;
                break;
            }
        }
        if (curPos > 0) {
            rvQueue.scrollToPosition(curPos);
        }
    }

    private void showError(String msg) {
        if (!isAdded()) return;
        btnRefresh.setEnabled(true);
        pbLoading.setVisibility(View.GONE);
        rvQueue.setVisibility(View.GONE);
        tvEmptyError.setVisibility(View.VISIBLE);
        tvEmptyError.setText(msg);
        tvSubtitle.setText(R.string.yt_queue_sheet_title);
    }

    private void openSmartTubeLinkDialog() {
        if (!isAdded()) return;
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(requireContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        EditText et = new EditText(requireContext());
        et.setHint(R.string.yt_queue_smarttube_dialog_hint);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(et);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.yt_queue_smarttube_dialog_title)
                .setMessage(R.string.yt_queue_smarttube_dialog_msg)
                .setView(box)
                .setNegativeButton(R.string.pairing_cancel, null)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String rawCode = et.getText() != null ? et.getText().toString().trim() : "";
                    if (rawCode.isEmpty()) return;
                    executor.execute(() -> {
                        try {
                            String screenId = queueClient.resolveScreenIdFromPairingCode(rawCode);
                            mainHandler.post(() -> {
                                if (!isAdded()) return;
                                YoutubeQueueCache.saveSmartTubeScreenId(requireContext(), tvId, screenId);
                                updateSmartTubeChrome();
                                Toast.makeText(requireContext(), R.string.yt_queue_smarttube_link_ok, Toast.LENGTH_SHORT).show();
                                loadQueueLive();
                            });
                        } catch (Exception e) {
                            mainHandler.post(() -> {
                                if (isAdded()) {
                                    Toast.makeText(
                                            requireContext(),
                                            getString(R.string.yt_queue_smarttube_link_err, e.getMessage()),
                                            Toast.LENGTH_LONG).show();
                                }
                            });
                        }
                    });
                })
                .show();
    }

    private void onQueueItemSelected(YoutubeQueueClient.QueueItem item) {
        if (currentSnapshot == null || item == null) return;
        if (smartTubeMode && YoutubeQueueCache.getSmartTubeScreenId(requireContext(), tvId).isEmpty()) {
            openSmartTubeLinkDialog();
            return;
        }
        boolean hasSession = currentSnapshot.session != null || YoutubeQueueCache.hasActiveSession(tvId);
        if (!hasSession && YoutubeQueueCache.willLikelyShowToast(requireContext(), tvId)) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.yt_queue_warn_title)
                    .setMessage(R.string.yt_queue_warn_message)
                    .setNegativeButton(R.string.pairing_cancel, null)
                    .setPositiveButton(R.string.yt_queue_warn_confirm, (d, w) -> connectAndPlay(item))
                    .show();
            return;
        }
        connectAndPlay(item);
    }

    private void confirmAndApplyOrder() {
        if (currentSnapshot == null || smartTubeMode) return;
        boolean hasSession = currentSnapshot.session != null || YoutubeQueueCache.hasActiveSession(tvId);
        if (!hasSession && YoutubeQueueCache.willLikelyShowToast(requireContext(), tvId)) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.yt_queue_warn_title)
                    .setMessage(R.string.yt_queue_warn_message)
                    .setNegativeButton(R.string.pairing_cancel, null)
                    .setPositiveButton(R.string.yt_queue_warn_confirm, (d, w) -> applyOrderToTv())
                    .show();
            return;
        }
        applyOrderToTv();
    }

    private void applyOrderToTv() {
        if (currentSnapshot == null) return;
        List<YoutubeQueueClient.QueueItem> ordered = adapter.getItems();
        btnApplyOrder.setEnabled(false);
        String stScreenId = smartTubeMode
                ? YoutubeQueueCache.getSmartTubeScreenId(requireContext(), tvId)
                : "";
        executor.execute(() -> {
            try {
                ensureSessionReady(stScreenId);
                try {
                    queueClient.updatePlaylistOrder(currentSnapshot.session, ordered);
                } catch (Exception staleErr) {
                    reopenSession(stScreenId);
                    queueClient.updatePlaylistOrder(currentSnapshot.session, ordered);
                }
                currentSnapshot.upNextRecommendations = false;
                currentSnapshot.items.clear();
                currentSnapshot.items.addAll(ordered);
                if (currentSnapshot.session != null && currentSnapshot.session.listId != null) {
                    cachedListId = currentSnapshot.session.listId;
                }
                if (isAdded()) {
                    YoutubeQueueCache.save(requireContext(), cacheKey(), currentSnapshot);
                }
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    btnApplyOrder.setEnabled(true);
                    btnApplyOrder.setVisibility(View.GONE);
                    Toast.makeText(requireContext(), R.string.yt_queue_msg_order_updated, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    btnApplyOrder.setEnabled(true);
                    Toast.makeText(
                            requireContext(),
                            getString(R.string.yt_queue_err_generic, e.getMessage()),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void connectAndPlay(YoutubeQueueClient.QueueItem item) {
        if (currentSnapshot == null) return;
        String stScreenId = smartTubeMode
                ? YoutubeQueueCache.getSmartTubeScreenId(requireContext(), tvId)
                : "";
        executor.execute(() -> {
            try {
                ensureSessionReady(stScreenId);
                populateSessionVideoIdsIfQueue();
                try {
                    queueClient.playQueueVideo(currentSnapshot.session, item);
                } catch (Exception staleErr) {
                    reopenSession(stScreenId);
                    populateSessionVideoIdsIfQueue();
                    queueClient.playQueueVideo(currentSnapshot.session, item);
                }
                for (YoutubeQueueClient.QueueItem q : currentSnapshot.items) {
                    q.current = q.videoId.equals(item.videoId);
                }
                if (isAdded()) {
                    YoutubeQueueCache.save(requireContext(), cacheKey(), currentSnapshot);
                }
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    adapter.submitItems(currentSnapshot.items);
                    Toast.makeText(
                            requireContext(),
                            getString(R.string.yt_queue_msg_playing, item.title),
                            Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isAdded()) {
                        Toast.makeText(
                                requireContext(),
                                getString(R.string.yt_queue_err_generic, e.getMessage()),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void populateSessionVideoIdsIfQueue() {
        if (currentSnapshot == null || currentSnapshot.session == null
                || currentSnapshot.upNextRecommendations
                || !currentSnapshot.session.videoIds.isEmpty()
                || currentSnapshot.items == null || currentSnapshot.items.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (YoutubeQueueClient.QueueItem q : currentSnapshot.items) {
            if (q != null && q.videoId != null && !q.videoId.isEmpty()) {
                if (sb.length() > 0) sb.append(',');
                sb.append(q.videoId);
            }
        }
        currentSnapshot.session.videoIds = sb.toString();
    }

    private void ensureSessionReady(String stScreenId) throws java.io.IOException {
        if (currentSnapshot.session == null) {
            YoutubeQueueClient.LoungeSession warm = YoutubeQueueCache.getActiveSession(tvId);
            if (warm != null && warm.sid != null && !warm.sid.isEmpty()) {
                currentSnapshot.session = warm;
                return;
            }
            reopenSession(stScreenId);
        }
    }

    private void reopenSession(String stScreenId) throws java.io.IOException {
        YoutubeQueueClient.LoungeSession opened = smartTubeMode && !stScreenId.isEmpty()
                ? queueClient.openLoungeSessionForScreenId(stScreenId)
                : queueClient.openLoungeSession(tvHost);
        queueClient.queryNowPlayingViaLongPoll(opened);
        if (opened.listId.isEmpty() && !cachedListId.isEmpty()) {
            opened.listId = cachedListId;
        }
        currentSnapshot.session = opened;
        YoutubeQueueCache.saveActiveSession(tvId, opened);
        if (isAdded()) {
            YoutubeQueueCache.recordLoungeConnected(requireContext(), tvId);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (adapter != null) {
            adapter.shutdown();
        }
        YoutubeQueueClient.LoungeSession session = currentSnapshot != null ? currentSnapshot.session : null;
        if (session != null) {
            YoutubeQueueCache.saveActiveSession(tvId, session);
            currentSnapshot.session = null;
        }
        executor.shutdownNow();
    }
}
