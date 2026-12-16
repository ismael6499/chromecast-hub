package com.nitsutech.casthub.wear.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.view.InputDeviceCompat;
import androidx.core.view.MotionEventCompat;
import androidx.core.view.ViewCompat;
import androidx.core.widget.TextViewCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.google.gson.JsonObject;
import com.nitsutech.casthub.companion.YoutubeQueueClient;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.wear.R;
import com.nitsutech.casthub.wear.WatchApp;
import com.nitsutech.casthub.wear.data.WatchBridgeClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Wear OS main remote controller featuring Material You dark surfaces, live volume/media rockers,
 * colorful non-closing action grid, streaming app launcher grid, TV switcher, rotary volume,
 * voice dictation, keyboard input, and swipe-locked Mouse Pointer mode.
 */
public class WearMainActivity extends AppCompatActivity implements WatchBridgeClient.Listener {
    private static final String PREFS_WEAR_UI = "casthub_wear_ui";
    private static final String KEY_HAS_LOCAL_PAD = "has_local_pad_override";
    private static final String KEY_LOCAL_TOUCHPAD = "local_touchpad_override";
    private static final String KEY_LAST_CFG_TS = "last_remote_cfg_updated_at";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WatchApp app;
    private ViewPager2 viewPager;
    private TextView tvRotaryHud;
    private PagesAdapter pagesAdapter;

    private AlertDialog activeBrightnessDialog;
    private TextView dlgBrightPct;
    private TextView dlgDimmerToggle;
    private SeekBar dlgSeek;
    private TextView dlgCycle;
    private TextView dlgMode;
    private LinearLayout dlgPresets;
    private boolean updatingDlgSeek;
    private Runnable pendingWatchBrightSend;

    private AlertDialog activeQueueDialog;
    private TextView dlgQueueSubtitle;
    private TextView dlgQueueRefresh;
    private LinearLayout dlgQueueStBanner;
    private TextView dlgQueueLinkSt;
    private View dlgQueueLoading;
    private TextView dlgQueueEmpty;
    private RecyclerView dlgQueueRv;
    private WearQueueAdapter dlgQueueAdapter;
    private final List<YoutubeQueueClient.QueueItem> dlgQueueItems = new ArrayList<>();
    private boolean dlgQueueSmartTubeMode;
    private String dlgQueueLastMediaSig = "";

    private boolean localTouchpadOverride;
    private boolean hasLocalPadOverride;
    private boolean lastOmniFinderSupported;
    private long lastRemoteConfigUpdatedAtMs;
    private boolean mouseModeActive;
    private long lastRotaryStepMs;

    private final Runnable hideRotaryHud = () -> {
        if (tvRotaryHud != null) {
            tvRotaryHud.setVisibility(View.GONE);
        }
    };

    private final Runnable statusPoller = new Runnable() {
        @Override
        public void run() {
            app.getBridgeClient().refreshDirectStatusIfNoPhone();
            app.getBridgeClient().requestStateRefresh();
            mainHandler.postDelayed(this, 3000L);
        }
    };

    private final WearVoiceStreamer voiceStreamer = new WearVoiceStreamer();
    private boolean wearVoiceStreamingActive;
    private final ActivityResultLauncher<String> micPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!granted) {
                    Toast.makeText(this, R.string.voice_mic_permission_required, Toast.LENGTH_SHORT).show();
                }
            });

    private final ActivityResultLauncher<Intent> voiceLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    ArrayList<String> matches = result.getData()
                            .getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                    if (matches != null && !matches.isEmpty()) {
                        String spoken = matches.get(0);
                        app.getBridgeClient().sendText(spoken, true);
                        Toast.makeText(this, getString(R.string.msg_sent_to_tv, spoken),
                                Toast.LENGTH_SHORT).show();
                    }
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wear_main);

        app = (WatchApp) getApplication();
        loadLocalPadPrefs();
        viewPager = findViewById(R.id.wearViewPager);
        tvRotaryHud = findViewById(R.id.tvWearRotaryHud);

        pagesAdapter = new PagesAdapter();
        viewPager.setAdapter(pagesAdapter);
        viewPager.setOffscreenPageLimit(2);
        viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                if (WearLayoutConfig.PAGE_OMNITV.equals(pagesAdapter.pageAt(position))) {
                    app.getBridgeClient().requestOmniState();
                }
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                if (state == ViewPager2.SCROLL_STATE_IDLE && pagesAdapter.isLooping()) {
                    int pos = viewPager.getCurrentItem();
                    int count = pagesAdapter.getItemCount();
                    if (pos == 0) {
                        viewPager.setCurrentItem(pagesAdapter.lastRealPosition(), false);
                    } else if (pos == count - 1) {
                        viewPager.setCurrentItem(pagesAdapter.firstRealPosition(), false);
                    }
                }
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (mouseModeActive) {
                    exitMouseMode();
                    return;
                }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });

        reloadUiFromStore();
    }

    @Override
    protected void onStart() {
        super.onStart();
        app.getBridgeClient().addListener(this);
        app.getBridgeClient().pullLatestDataItemAndRequestSync();
        app.getBridgeClient().requestStateRefresh();
        mainHandler.removeCallbacks(statusPoller);
        mainHandler.post(statusPoller);
    }

    @Override
    protected void onStop() {
        voiceStreamer.stop();
        mainHandler.removeCallbacks(statusPoller);
        app.getBridgeClient().removeListener(this);
        super.onStop();
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (event != null
                && event.getAction() == MotionEvent.ACTION_SCROLL
                && event.isFromSource(InputDeviceCompat.SOURCE_ROTARY_ENCODER)) {
            float delta = -event.getAxisValue(MotionEventCompat.AXIS_SCROLL);
            if (Math.abs(delta) > 0.05f) {
                WearLayoutConfig cfg = app.getProfileStore().getWearLayoutConfig();
                long now = System.currentTimeMillis();
                int dir = delta > 0 ? 1 : -1;
                if (cfg.isRotaryVolumeEnabled()) {
                    if (now - lastRotaryStepMs >= 110L) {
                        lastRotaryStepMs = now;
                        adjustVolumeWithFeedback(dir);
                        viewPager.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        showRotaryHudText(getString(dir > 0 ? R.string.vol_up_toast : R.string.vol_down_toast));
                    }
                } else if (!mouseModeActive) {
                    if (now - lastRotaryStepMs >= 240L) {
                        lastRotaryStepMs = now;
                        stepSphereByRotary(dir);
                    }
                }
            }
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private void stepSphereByRotary(int dir) {
        if (viewPager == null || pagesAdapter == null) return;
        int count = pagesAdapter.getItemCount();
        if (count <= 1) return;
        int cur = viewPager.getCurrentItem();
        if (pagesAdapter.isLooping()) {
            if (cur == 0) {
                cur = pagesAdapter.lastRealPosition();
                viewPager.setCurrentItem(cur, false);
            } else if (cur == count - 1) {
                cur = pagesAdapter.firstRealPosition();
                viewPager.setCurrentItem(cur, false);
            }
        }
        int target = Math.max(0, Math.min(count - 1, cur + dir));
        if (target == cur) return;
        viewPager.setCurrentItem(target, true);
        viewPager.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        int labelRes = labelForPage(pagesAdapter.pageAt(target));
        if (labelRes != 0) {
            showRotaryHudText(getString(labelRes));
        }
    }

    private int labelForPage(String pageId) {
        if (WearLayoutConfig.PAGE_NOW_PLAYING.equals(pageId)) return R.string.page_now_playing;
        if (WearLayoutConfig.PAGE_OMNITV.equals(pageId)) return R.string.page_omnitv;
        if (WearLayoutConfig.PAGE_QUICK_ACTIONS.equals(pageId)) return R.string.page_quick_actions;
        if (WearLayoutConfig.PAGE_APPS.equals(pageId)) return R.string.apps_pill;
        if (WearLayoutConfig.PAGE_TV_SWITCHER.equals(pageId)) return R.string.page_tvs;
        return R.string.short_pad;
    }

    private void showRotaryHudText(String text) {
        tvRotaryHud.setText(text);
        tvRotaryHud.setVisibility(View.VISIBLE);
        mainHandler.removeCallbacks(hideRotaryHud);
        mainHandler.postDelayed(hideRotaryHud, 1200L);
    }

    @Override
    public void onSyncApplied() {
        long remoteUpdatedAt = app.getProfileStore().getWearLayoutConfig().getUpdatedAtMs();
        if (lastRemoteConfigUpdatedAtMs > 0L && remoteUpdatedAt > lastRemoteConfigUpdatedAtMs) {
            hasLocalPadOverride = false;
        }
        if (remoteUpdatedAt > 0L) {
            lastRemoteConfigUpdatedAtMs = remoteUpdatedAt;
        }
        saveLocalPadPrefs();
        reloadUiFromStore();
    }

    @Override
    public void onLiveStateUpdated(WatchBridgeClient.LiveWatchState state) {
        updateBoundLiveViews(state);
    }

    private void reloadUiFromStore() {
        updateHeaderTvText();
        pagesAdapter.refreshPages(app.getProfileStore().getWearLayoutConfig().getEnabledPages());
        pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_REMOTE);
        pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_QUICK_ACTIONS);
        rebuildOmniButtonsIfBound();
    }

    private RecyclerView getPagerRecyclerView() {
        if (viewPager != null && viewPager.getChildCount() > 0) {
            View child = viewPager.getChildAt(0);
            if (child instanceof RecyclerView) {
                return (RecyclerView) child;
            }
        }
        return null;
    }

    private void updateHeaderTvText() {
        RecyclerView rv = getPagerRecyclerView();
        if (rv == null) return;
        for (int i = 0; i < rv.getChildCount(); i++) {
            updateHeaderTvInRoot(rv.getChildAt(i));
        }
    }

    private void updateHeaderTvInRoot(View root) {
        if (root == null) return;
        TextView headerTv = root.findViewById(R.id.tvWearHeaderTv);
        if (headerTv == null) return;
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        TvConnectionState state = resolveEffectiveConnectionState(active, app.getBridgeClient().getLiveState());
        String displayName = active != null ? active.getName() : getString(R.string.app_name);
        headerTv.setText(displayName + " ▾");

        int bgRes;
        int dotColor;
        int textColor;
        int cdRes;
        if (state == TvConnectionState.CONNECTED) {
            bgRes = R.drawable.bg_wear_pill_connected;
            dotColor = Color.parseColor("#34D399");
            textColor = Color.parseColor("#6EE7B7");
            cdRes = R.string.cd_tv_status_connected;
        } else if (state == TvConnectionState.CONNECTING) {
            bgRes = R.drawable.bg_wear_pill_connecting;
            dotColor = Color.parseColor("#7DD3FC");
            textColor = Color.parseColor("#BAE6FD");
            cdRes = R.string.cd_tv_status_connecting;
        } else {
            bgRes = R.drawable.bg_wear_pill_disconnected;
            dotColor = Color.parseColor("#F87171");
            textColor = Color.parseColor("#FCA5A5");
            cdRes = R.string.cd_tv_status_disconnected;
        }
        headerTv.setBackgroundResource(bgRes);
        headerTv.setTextColor(textColor);
        TextViewCompat.setCompoundDrawableTintList(headerTv, ColorStateList.valueOf(dotColor));
        headerTv.setContentDescription(getString(cdRes, displayName));
    }

    private TvConnectionState resolveEffectiveConnectionState(
            TvProfile active,
            WatchBridgeClient.LiveWatchState st) {
        if (active == null) {
            return TvConnectionState.DISCONNECTED;
        }
        if (st != null && (st.tvId == null || st.tvId.isEmpty() || st.tvId.equals(active.getId()))) {
            return st.connectionState != null ? st.connectionState : TvConnectionState.DISCONNECTED;
        }
        return TvConnectionState.CONNECTING;
    }

    private String shortStatusLabel(TvConnectionState state) {
        if (state == TvConnectionState.CONNECTED) {
            return getString(R.string.status_connected_short);
        }
        if (state == TvConnectionState.CONNECTING) {
            return getString(R.string.status_connecting_short);
        }
        if (state == TvConnectionState.PAIRING_NEEDED) {
            return getString(R.string.status_pairing_short);
        }
        return getString(R.string.status_disconnected_short);
    }

    private void loadLocalPadPrefs() {
        SharedPreferences prefs = getSharedPreferences(PREFS_WEAR_UI, MODE_PRIVATE);
        hasLocalPadOverride = prefs.getBoolean(KEY_HAS_LOCAL_PAD, false);
        localTouchpadOverride = prefs.getBoolean(KEY_LOCAL_TOUCHPAD, false);
        lastRemoteConfigUpdatedAtMs = prefs.getLong(KEY_LAST_CFG_TS, 0L);
    }

    private void saveLocalPadPrefs() {
        getSharedPreferences(PREFS_WEAR_UI, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HAS_LOCAL_PAD, hasLocalPadOverride)
                .putBoolean(KEY_LOCAL_TOUCHPAD, localTouchpadOverride)
                .putLong(KEY_LAST_CFG_TS, lastRemoteConfigUpdatedAtMs)
                .apply();
    }

    private void navigateToPage(String pageId, Runnable fallback) {
        int idx = pagesAdapter.indexOf(pageId);
        if (idx >= 0) {
            viewPager.setCurrentItem(idx, true);
        } else if (fallback != null) {
            fallback.run();
        }
    }

    private void navigateToRemoteHome(boolean smooth) {
        int idx = pagesAdapter.indexOf(WearLayoutConfig.PAGE_REMOTE);
        if (idx < 0) {
            idx = pagesAdapter.firstRealPosition();
        }
        if (pagesAdapter.getItemCount() > 0) {
            viewPager.setCurrentItem(idx, smooth);
        }
    }

    private void enterMouseMode() {
        mouseModeActive = true;
        viewPager.setUserInputEnabled(false);
        navigateToRemoteHome(false);
        pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_REMOTE);
    }

    private void exitMouseMode() {
        mouseModeActive = false;
        viewPager.setUserInputEnabled(true);
        app.getBridgeClient().sendPointerHide();
        pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_REMOTE);
    }

    private void toggleTouchpadMode() {
        if (mouseModeActive) {
            exitMouseMode();
        }
        WearLayoutConfig cfg = app.getProfileStore().getWearLayoutConfig();
        boolean currentTouch = hasLocalPadOverride
                ? localTouchpadOverride
                : WearLayoutConfig.PAD_TOUCHPAD.equals(cfg.getPrimaryPadMode());
        localTouchpadOverride = !currentTouch;
        hasLocalPadOverride = true;
        if (cfg.getUpdatedAtMs() > 0L) {
            lastRemoteConfigUpdatedAtMs = cfg.getUpdatedAtMs();
        }
        saveLocalPadPrefs();
        pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_REMOTE);
        navigateToRemoteHome(true);
    }

    private void adjustVolumeWithFeedback(int delta) {
        app.getBridgeClient().adjustVolume(delta);
        mainHandler.postDelayed(() -> app.getBridgeClient().requestStateRefresh(), 350L);
    }

    private void launchAppOnTv(String appLink, int brandLabelRes) {
        app.getBridgeClient().sendLaunchApp(appLink);
        Toast.makeText(this, getString(R.string.msg_sent_to_tv, getString(brandLabelRes).replace('\n', ' ')),
                Toast.LENGTH_SHORT).show();
    }

    private void showQuickTvSelectorDialog() {
        List<TvProfile> tvs = app.getProfileStore().getSavedTvs();
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        TvConnectionState state = resolveEffectiveConnectionState(active, app.getBridgeClient().getLiveState());

        List<String> labels = new ArrayList<>();
        for (TvProfile tv : tvs) {
            boolean isActive = active != null && tv.getId().equals(active.getId());
            labels.add(isActive ? ("● " + tv.getName() + " (" + shortStatusLabel(state) + ")") : tv.getName());
        }
        boolean showReconnect = active != null && state != TvConnectionState.CONNECTED;
        if (showReconnect) {
            labels.add("↻ " + getString(R.string.btn_reconnect_tv));
        }
        labels.add("↻ " + getString(R.string.btn_sync_phone));

        String title = active != null
                ? (getString(R.string.dialog_switch_tv_title) + " • " + shortStatusLabel(state))
                : getString(R.string.dialog_switch_tv_title);

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which < tvs.size()) {
                        TvProfile chosen = tvs.get(which);
                        app.getBridgeClient().selectTv(chosen.getId());
                        reloadUiFromStore();
                        app.getBridgeClient().requestStateRefresh();
                        Toast.makeText(this, getString(R.string.msg_tv_selected, chosen.getName()),
                                Toast.LENGTH_SHORT).show();
                    } else if (showReconnect && which == tvs.size()) {
                        app.getBridgeClient().reconnectActiveTv();
                    } else {
                        app.getBridgeClient().pullLatestDataItemAndRequestSync();
                    }
                })
                .show();
    }

    private void showMoreActionsDialog() {
        List<RowEntry> entries = buildExtraActionEntries();
        String[] labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            labels[i] = entries.get(i).label;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_more_actions_title)
                .setItems(labels, (d, which) -> {
                    if (which >= 0 && which < entries.size()) {
                        entries.get(which).onClick.run();
                    }
                })
                .show();
    }

    private List<RowEntry> buildExtraActionEntries() {
        List<RowEntry> rows = new ArrayList<>();
        rows.add(new RowEntry(R.drawable.ic_mouse,
                mouseModeActive ? getString(R.string.action_exit_mouse) : getString(R.string.action_mouse_mode),
                () -> executeAction(WearLayoutConfig.ACT_MOUSE)));
        rows.add(new RowEntry(R.drawable.ic_tv, getString(R.string.dialog_switch_tv_title),
                this::showQuickTvSelectorDialog));
        rows.add(new RowEntry(R.drawable.ic_keyboard, getString(R.string.action_keyboard),
                this::openKeyboardDialog));
        rows.add(new RowEntry(R.drawable.ic_mic, getString(R.string.action_voice),
                this::launchVoiceDictation));
        rows.add(new RowEntry(R.drawable.ic_vol_mute, getString(R.string.action_mute),
                () -> executeAction(WearLayoutConfig.ACT_MUTE)));
        rows.add(new RowEntry(R.drawable.ic_power, getString(R.string.action_power),
                () -> executeAction(WearLayoutConfig.ACT_POWER)));
        rows.add(new RowEntry(R.drawable.ic_search, getString(R.string.action_search),
                () -> executeAction(WearLayoutConfig.ACT_SEARCH)));
        rows.add(new RowEntry(R.drawable.ic_rewind, getString(R.string.action_rewind),
                () -> executeAction(WearLayoutConfig.ACT_REWIND)));
        rows.add(new RowEntry(R.drawable.ic_fast_forward, getString(R.string.action_fast_forward),
                () -> executeAction(WearLayoutConfig.ACT_FAST_FORWARD)));
        rows.add(new RowEntry(R.drawable.ic_queue_list, getString(R.string.yt_queue_title),
                this::openWearYoutubeQueue));
        rows.add(new RowEntry(R.drawable.ic_touchpad, getString(R.string.action_toggle_touchpad),
                this::toggleTouchpadMode));
        boolean rotaryVol = app.getProfileStore().getWearLayoutConfig().isRotaryVolumeEnabled();
        rows.add(new RowEntry(
                rotaryVol ? R.drawable.ic_vol_up : R.drawable.ic_touchpad,
                getString(R.string.action_rotary_mode_fmt,
                        getString(rotaryVol ? R.string.rotary_mode_volume : R.string.rotary_mode_spheres)),
                this::toggleRotaryBezelMode));
        int curWidthPct = app.getProfileStore().getWearLayoutConfig().getTouchpadWidthPercent();
        rows.add(new RowEntry(R.drawable.ic_touchpad, getString(R.string.action_touchpad_width, curWidthPct),
                this::showWearTouchpadWidthDialog));
        int pendingCount = app.getBridgeClient().getLiveState().pendingOmniCount;
        if (pendingCount > 0) {
            rows.add(new RowEntry(R.drawable.ic_stop, getString(R.string.omni_cancel_queued, pendingCount),
                    this::cancelQueuedOmniActions));
        }
        rows.add(new RowEntry(R.drawable.ic_play_pause, getString(R.string.action_pause_all),
                () -> app.getBridgeClient().sendBatchKey(RemoteMessages.KEYCODE_MEDIA_PAUSE)));
        rows.add(new RowEntry(R.drawable.ic_apps, getString(R.string.wear_edit_shortcuts),
                this::showWearShortcutEditor));
        return rows;
    }

    private void showWearTouchpadWidthDialog() {
        final int[] presets = {55, 65, 72, 85, 100};
        WearLayoutConfig config = app.getProfileStore().getWearLayoutConfig();
        int current = config.getTouchpadWidthPercent();
        String[] labels = new String[presets.length];
        for (int i = 0; i < presets.length; i++) {
            labels[i] = presets[i] == current ? (presets[i] + "% \u2713") : (presets[i] + "%");
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_touchpad_width_title)
                .setItems(labels, (d, which) -> {
                    config.setTouchpadWidthPercent(presets[which]);
                    app.getBridgeClient().updateWearLayoutConfig(config);
                    pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_REMOTE);
                })
                .show();
    }

    private void showWearShortcutEditor() {
        WearLayoutConfig config = app.getProfileStore().getWearLayoutConfig();
        List<WearLayoutConfig.ToggleItem> buttons = config.getRemoteButtons();
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        list.setPadding(pad, pad / 2, pad, pad / 2);
        scroll.addView(list);
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < buttons.size(); i++) {
                final int index = i;
                WearLayoutConfig.ToggleItem item = buttons.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                CheckBox enabled = new CheckBox(this);
                enabled.setText(labelForAction(item.id));
                enabled.setTextColor(Color.WHITE);
                enabled.setChecked(item.enabled);
                enabled.setOnCheckedChangeListener((button, checked) -> item.enabled = checked);
                row.addView(enabled, new LinearLayout.LayoutParams(0, -2, 1f));
                ImageButton up = new ImageButton(this);
                up.setImageResource(R.drawable.ic_arrow_up);
                up.setContentDescription(getString(R.string.wear_move_up));
                up.setEnabled(index > 0);
                up.setOnClickListener(v -> {
                    Collections.swap(buttons, index, index - 1);
                    render[0].run();
                });
                row.addView(up, new LinearLayout.LayoutParams(pad * 3, pad * 3));
                ImageButton down = new ImageButton(this);
                down.setImageResource(R.drawable.ic_arrow_down);
                down.setContentDescription(getString(R.string.wear_move_down));
                down.setEnabled(index < buttons.size() - 1);
                down.setOnClickListener(v -> {
                    Collections.swap(buttons, index, index + 1);
                    render[0].run();
                });
                row.addView(down, new LinearLayout.LayoutParams(pad * 3, pad * 3));
                list.addView(row);
            }
        };
        render[0].run();
        new AlertDialog.Builder(this)
                .setTitle(R.string.wear_edit_shortcuts)
                .setMessage(R.string.wear_edit_shortcuts_hint)
                .setView(scroll)
                .setNegativeButton(R.string.kbd_cancel, null)
                .setPositiveButton(R.string.wear_edit_done, (dialog, which) -> {
                    config.setRemoteButtons(buttons);
                    app.getBridgeClient().updateWearLayoutConfig(config);
                    pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_REMOTE);
                })
                .show();
    }

    private void executeAction(String actionId) {
        if (actionId == null) return;
        switch (actionId) {
            case WearLayoutConfig.ACT_BACK:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_BACK, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_HOME:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_HOME, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_PLAY_PAUSE:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_MEDIA_PLAY_PAUSE, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_CAPTIONS:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_CAPTIONS, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_MUTE:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_VOLUME_MUTE, RemoteMessages.DIRECTION_SHORT);
                mainHandler.postDelayed(() -> app.getBridgeClient().requestStateRefresh(), 350L);
                break;
            case WearLayoutConfig.ACT_POWER:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_POWER, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_SEARCH:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_SEARCH, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_REWIND:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_MEDIA_REWIND, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_FAST_FORWARD:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_MEDIA_FAST_FORWARD, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_VOL_DOWN:
                adjustVolumeWithFeedback(-1);
                break;
            case WearLayoutConfig.ACT_VOL_UP:
                adjustVolumeWithFeedback(1);
                break;
            case WearLayoutConfig.ACT_VOICE:
                launchVoiceDictation();
                break;
            case WearLayoutConfig.ACT_KEYBOARD:
                openKeyboardDialog();
                break;
            case WearLayoutConfig.ACT_MOUSE:
                if (mouseModeActive) {
                    exitMouseMode();
                } else {
                    enterMouseMode();
                }
                break;
            case WearLayoutConfig.ACT_OMNITV:
                openOmniTvSphereOrMenu();
                break;
            default:
                break;
        }
    }

    private void launchVoiceDictation() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_prompt));
        try {
            voiceLauncher.launch(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    private void openKeyboardDialog() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_wear_keyboard, null);
        EditText et = v.findViewById(R.id.etWearKeyboardInput);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.kbd_dialog_title)
                .setView(v)
                .setNegativeButton(R.string.kbd_cancel, null)
                .setPositiveButton(R.string.kbd_send, (d, w) -> {
                    String txt = et.getText() != null ? et.getText().toString().trim() : "";
                    if (!txt.isEmpty()) {
                        app.getBridgeClient().sendText(txt, true);
                        Toast.makeText(this, getString(R.string.msg_sent_to_tv, txt),
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .create();
        et.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                String txt = et.getText() != null ? et.getText().toString().trim() : "";
                if (!txt.isEmpty()) {
                    app.getBridgeClient().sendText(txt, true);
                    Toast.makeText(this, getString(R.string.msg_sent_to_tv, txt),
                            Toast.LENGTH_SHORT).show();
                }
                dialog.dismiss();
                return true;
            }
            return false;
        });
        dialog.show();
    }

    private int iconForAction(String id) {
        switch (id) {
            case WearLayoutConfig.ACT_BACK: return R.drawable.ic_back;
            case WearLayoutConfig.ACT_HOME: return R.drawable.ic_home;
            case WearLayoutConfig.ACT_VOICE: return R.drawable.ic_mic;
            case WearLayoutConfig.ACT_PLAY_PAUSE: return R.drawable.ic_play_pause;
            case WearLayoutConfig.ACT_CAPTIONS: return R.drawable.ic_captions;
            case WearLayoutConfig.ACT_KEYBOARD: return R.drawable.ic_keyboard;
            case WearLayoutConfig.ACT_MUTE: return R.drawable.ic_vol_mute;
            case WearLayoutConfig.ACT_POWER: return R.drawable.ic_power;
            case WearLayoutConfig.ACT_SEARCH: return R.drawable.ic_search;
            case WearLayoutConfig.ACT_REWIND: return R.drawable.ic_rewind;
            case WearLayoutConfig.ACT_FAST_FORWARD: return R.drawable.ic_fast_forward;
            case WearLayoutConfig.ACT_VOL_DOWN: return R.drawable.ic_vol_down;
            case WearLayoutConfig.ACT_VOL_UP: return R.drawable.ic_vol_up;
            case WearLayoutConfig.ACT_MOUSE: return R.drawable.ic_mouse;
            case WearLayoutConfig.ACT_OMNITV: return R.drawable.ic_brightness;
            default: return R.drawable.ic_apps;
        }
    }

    private int labelForAction(String id) {
        switch (id) {
            case WearLayoutConfig.ACT_BACK: return R.string.action_back;
            case WearLayoutConfig.ACT_HOME: return R.string.action_home;
            case WearLayoutConfig.ACT_VOICE: return R.string.action_voice;
            case WearLayoutConfig.ACT_PLAY_PAUSE: return R.string.action_play_pause;
            case WearLayoutConfig.ACT_CAPTIONS: return R.string.action_captions;
            case WearLayoutConfig.ACT_KEYBOARD: return R.string.action_keyboard;
            case WearLayoutConfig.ACT_MUTE: return R.string.action_mute;
            case WearLayoutConfig.ACT_POWER: return R.string.action_power;
            case WearLayoutConfig.ACT_SEARCH: return R.string.action_search;
            case WearLayoutConfig.ACT_REWIND: return R.string.action_rewind;
            case WearLayoutConfig.ACT_FAST_FORWARD: return R.string.action_fast_forward;
            case WearLayoutConfig.ACT_VOL_DOWN: return R.string.action_vol_down;
            case WearLayoutConfig.ACT_VOL_UP: return R.string.action_vol_up;
            case WearLayoutConfig.ACT_MOUSE: return R.string.action_mouse_mode;
            case WearLayoutConfig.ACT_OMNITV: return R.string.page_omnitv;
            default: return R.string.app_name;
        }
    }

    private final class PagesAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final List<String> realPages = new ArrayList<>();
        private final List<String> adapterPages = new ArrayList<>();

        void refreshPages(List<String> newPages) {
            if (realPages.equals(newPages)) {
                return;
            }
            boolean wasEmpty = realPages.isEmpty();
            String currentPageId = pageAt(viewPager.getCurrentItem());

            realPages.clear();
            realPages.addAll(newPages);
            adapterPages.clear();
            if (realPages.size() >= 2) {
                adapterPages.add(realPages.get(realPages.size() - 1));
                adapterPages.addAll(realPages);
                adapterPages.add(realPages.get(0));
            } else {
                adapterPages.addAll(realPages);
            }
            notifyDataSetChanged();

            if (adapterPages.isEmpty()) return;
            int targetPos = -1;
            if (!wasEmpty && !currentPageId.isEmpty()) {
                targetPos = indexOf(currentPageId);
            }
            if (targetPos < 0) {
                targetPos = indexOf(WearLayoutConfig.PAGE_REMOTE);
            }
            if (targetPos < 0) {
                targetPos = firstRealPosition();
            }
            viewPager.setCurrentItem(targetPos, false);
        }

        boolean isLooping() {
            return realPages.size() >= 2;
        }

        int firstRealPosition() {
            return isLooping() ? 1 : 0;
        }

        int lastRealPosition() {
            return isLooping() ? realPages.size() : Math.max(0, realPages.size() - 1);
        }

        int indexOf(String pageId) {
            int realIdx = realPages.indexOf(pageId);
            if (realIdx < 0) return -1;
            return isLooping() ? realIdx + 1 : realIdx;
        }

        String pageAt(int pos) {
            return pos >= 0 && pos < adapterPages.size() ? adapterPages.get(pos) : "";
        }

        void notifyPageChanged(String pageId) {
            for (int i = 0; i < adapterPages.size(); i++) {
                if (pageId.equals(adapterPages.get(i))) {
                    notifyItemChanged(i);
                }
            }
        }

        @Override
        public int getItemViewType(int position) {
            String page = adapterPages.get(position);
            if (WearLayoutConfig.PAGE_NOW_PLAYING.equals(page)) return 1;
            if (WearLayoutConfig.PAGE_QUICK_ACTIONS.equals(page)) return 2;
            if (WearLayoutConfig.PAGE_TV_SWITCHER.equals(page)) return 3;
            if (WearLayoutConfig.PAGE_APPS.equals(page)) return 4;
            if (WearLayoutConfig.PAGE_OMNITV.equals(page)) return 5;
            return 0;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inf = LayoutInflater.from(parent.getContext());
            if (viewType == 1) {
                return new SimpleHolder(inf.inflate(R.layout.page_wear_now_playing, parent, false));
            }
            if (viewType == 2) {
                return new SimpleHolder(inf.inflate(R.layout.page_wear_actions_grid, parent, false));
            }
            if (viewType == 3) {
                return new SimpleHolder(inf.inflate(R.layout.page_wear_list, parent, false));
            }
            if (viewType == 4) {
                return new SimpleHolder(inf.inflate(R.layout.page_wear_apps_grid, parent, false));
            }
            if (viewType == 5) {
                return new SimpleHolder(inf.inflate(R.layout.page_wear_omnitv, parent, false));
            }
            return new SimpleHolder(inf.inflate(R.layout.page_wear_remote, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            int type = getItemViewType(position);
            View root = holder.itemView;
            if (type == 0) {
                bindRemotePage(root);
            } else if (type == 1) {
                bindNowPlayingPage(root);
            } else if (type == 2) {
                bindActionsGridPage(root);
            } else if (type == 4) {
                bindAppsGridPage(root);
            } else if (type == 5) {
                bindOmniTvPage(root);
            } else {
                bindTvSwitcherPage(root);
            }
        }

        @Override
        public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
            super.onViewAttachedToWindow(holder);
            int type = holder.getItemViewType();
            View root = holder.itemView;
            if (type == 0) {
                updateHeaderTvInRoot(root);
            } else if (type == 1) {
                updateNowPlayingInRoot(root, app.getBridgeClient().getLiveState());
            } else if (type == 5) {
                rebuildOmniButtonsInRoot(root);
            }
        }

        @Override
        public int getItemCount() {
            return adapterPages.size();
        }
    }

    private void bindRemotePage(View root) {
        TextView headerTv = root.findViewById(R.id.tvWearHeaderTv);
        headerTv.setOnClickListener(v -> showQuickTvSelectorDialog());
        updateHeaderTvInRoot(root);

        WearLayoutConfig cfg = app.getProfileStore().getWearLayoutConfig();
        boolean useTouchpad = mouseModeActive || (hasLocalPadOverride
                ? localTouchpadOverride
                : WearLayoutConfig.PAD_TOUCHPAD.equals(cfg.getPrimaryPadMode()));

        View dpad = root.findViewById(R.id.wearDpadContainer);
        View touchpad = root.findViewById(R.id.wearTouchpadContainer);
        TextView tpLabel = root.findViewById(R.id.tvWearTouchpadLabel);
        dpad.setVisibility(useTouchpad ? View.GONE : View.VISIBLE);
        touchpad.setVisibility(useTouchpad ? View.VISIBLE : View.GONE);
        if (touchpad.getLayoutParams() instanceof ConstraintLayout.LayoutParams) {
            ConstraintLayout.LayoutParams lp = (ConstraintLayout.LayoutParams) touchpad.getLayoutParams();
            float pct = cfg.getTouchpadWidthPercent() / 100f;
            if (Math.abs(lp.matchConstraintPercentWidth - pct) > 0.001f) {
                lp.matchConstraintPercentWidth = pct;
                touchpad.setLayoutParams(lp);
            }
        }
        tpLabel.setText(mouseModeActive ? R.string.mouse_mode_label : R.string.touchpad_label);

        root.post(() -> {
            if (useTouchpad && root.getHeight() > 0) {
                int edgePx = Math.round(48f * getResources().getDisplayMetrics().density);
                ViewCompat.setSystemGestureExclusionRects(
                        root, Collections.singletonList(new Rect(0, 0, edgePx, root.getHeight())));
            } else {
                ViewCompat.setSystemGestureExclusionRects(root, Collections.emptyList());
            }
        });

        WearDpadHoldListener.Dispatcher disp = (k, d) -> app.getBridgeClient().sendKey(k, d);
        root.findViewById(R.id.btnWearUp).setOnTouchListener(
                new WearDpadHoldListener(RemoteMessages.KEYCODE_DPAD_UP, disp));
        root.findViewById(R.id.btnWearDown).setOnTouchListener(
                new WearDpadHoldListener(RemoteMessages.KEYCODE_DPAD_DOWN, disp));
        root.findViewById(R.id.btnWearLeft).setOnTouchListener(
                new WearDpadHoldListener(RemoteMessages.KEYCODE_DPAD_LEFT, disp));
        root.findViewById(R.id.btnWearRight).setOnTouchListener(
                new WearDpadHoldListener(RemoteMessages.KEYCODE_DPAD_RIGHT, disp));
        root.findViewById(R.id.btnWearOk).setOnTouchListener(
                new WearDpadHoldListener(RemoteMessages.KEYCODE_DPAD_CENTER, disp));

        WearTouchpadView tp = root.findViewById(R.id.wearTouchpadView);
        tp.setMouseMode(mouseModeActive);
        tp.setKeyListener(new WearTouchpadView.KeyListener() {
            @Override
            public void onKey(int keyCode, int direction) {
                app.getBridgeClient().sendKey(keyCode, direction);
            }

            @Override
            public void onPointerMove(float dx, float dy) {
                app.getBridgeClient().sendPointerMove(dx, dy);
            }

            @Override
            public void onPointerClick() {
                app.getBridgeClient().sendPointerClick();
            }
        });

        View btnOpenOmni = root.findViewById(R.id.btnWearOpenOmni);
        if (btnOpenOmni != null) {
            btnOpenOmni.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                openOmniTvSphereOrMenu();
            });
        }

        root.findViewById(R.id.btnWearMoreActions).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            navigateToPage(WearLayoutConfig.PAGE_APPS,
                    () -> navigateToPage(WearLayoutConfig.PAGE_QUICK_ACTIONS, this::showMoreActionsDialog));
        });

        ImageButton[] corners = {
                root.findViewById(R.id.btnCorner0),
                root.findViewById(R.id.btnCorner1),
                root.findViewById(R.id.btnCorner2),
                root.findViewById(R.id.btnCorner3)
        };
        List<String> cornerIds = cfg.getCornerButtons();
        for (int i = 0; i < corners.length; i++) {
            if (mouseModeActive && i == 2) {
                corners[i].setVisibility(View.VISIBLE);
                corners[i].setBackgroundResource(R.drawable.bg_wear_circle_green);
                corners[i].setImageResource(R.drawable.ic_back);
                corners[i].setContentDescription(getString(R.string.action_exit_mouse));
                corners[i].setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    exitMouseMode();
                });
            } else if (i < cornerIds.size()) {
                String actionId = cornerIds.get(i);
                corners[i].setVisibility(View.VISIBLE);
                corners[i].setBackgroundResource(R.drawable.bg_wear_circle_dark);
                corners[i].setImageResource(iconForAction(actionId));
                corners[i].setContentDescription(getString(labelForAction(actionId)));
                corners[i].setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    executeAction(actionId);
                });
            } else {
                corners[i].setVisibility(View.GONE);
            }
        }
    }

    private void bindNowPlayingPage(View root) {
        updateNowPlayingInRoot(root, app.getBridgeClient().getLiveState());

        root.findViewById(R.id.btnWearVolUp).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            adjustVolumeWithFeedback(1);
        });
        root.findViewById(R.id.btnWearVolDown).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            adjustVolumeWithFeedback(-1);
        });

        root.findViewById(R.id.btnCtrlHome).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            executeAction(WearLayoutConfig.ACT_HOME);
        });
        root.findViewById(R.id.btnCtrlBack).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            executeAction(WearLayoutConfig.ACT_BACK);
        });
        root.findViewById(R.id.btnCtrlMute).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            executeAction(WearLayoutConfig.ACT_MUTE);
        });
        root.findViewById(R.id.btnCtrlPlayPause).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            app.getBridgeClient().sendMediaControl("playPause");
        });
        root.findViewById(R.id.btnWearOpenActionsGrid).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            navigateToPage(WearLayoutConfig.PAGE_QUICK_ACTIONS, this::showMoreActionsDialog);
        });

        root.findViewById(R.id.btnWearMediaPrev).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            app.getBridgeClient().sendMediaControl("previous");
        });
        root.findViewById(R.id.btnWearMediaPlayPause).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            app.getBridgeClient().sendMediaControl("playPause");
        });
        root.findViewById(R.id.btnWearMediaNext).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            app.getBridgeClient().sendMediaControl("next");
        });
        View btnQueue = root.findViewById(R.id.btnWearYoutubeQueue);
        if (btnQueue != null) {
            btnQueue.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                openWearYoutubeQueue();
            });
        }
    }

    private void updateBoundLiveViews(WatchBridgeClient.LiveWatchState st) {
        if (st == null) return;
        updateHeaderTvText();
        if (st.omniRemoteFinderSupported != lastOmniFinderSupported) {
            lastOmniFinderSupported = st.omniRemoteFinderSupported;
            rebuildOmniButtonsIfBound();
        }
        RecyclerView rv = getPagerRecyclerView();
        if (rv != null) {
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                updateNowPlayingInRoot(child, st);
                refreshOmniTvStatusInRoot(child, st);
            }
        }
        refreshBrightnessDialogViews(st);
        onLiveMediaUpdatedForQueue(st);
    }

    private void updateNowPlayingInRoot(View root, WatchBridgeClient.LiveWatchState st) {
        if (root == null || st == null) return;
        TextView mediaTitle = root.findViewById(R.id.tvWearMediaTitle);
        TextView volLabel = root.findViewById(R.id.tvWearVolLabel);
        if (mediaTitle == null && volLabel == null) return;

        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        TvConnectionState connState = resolveEffectiveConnectionState(active, st);
        if (mediaTitle != null) {
            String cleanMediaTitle = com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(st.mediaTitle);
            String nextTitle;
            if (!cleanMediaTitle.isEmpty()) {
                nextTitle = cleanMediaTitle;
            } else if (connState == TvConnectionState.CONNECTED
                    && st.foregroundLabel != null && !st.foregroundLabel.isEmpty()) {
                nextTitle = st.foregroundLabel;
            } else if (active != null) {
                if (connState == TvConnectionState.CONNECTING) {
                    nextTitle = getString(R.string.status_connecting_tv, active.getName());
                } else if (connState == TvConnectionState.PAIRING_NEEDED) {
                    nextTitle = getString(R.string.status_pairing_tv, active.getName());
                } else if (connState == TvConnectionState.CONNECTED) {
                    nextTitle = getString(R.string.media_idle, active.getName());
                } else {
                    nextTitle = getString(R.string.status_disconnected_tv, active.getName());
                }
            } else {
                nextTitle = getString(R.string.page_now_playing);
            }
            if (!nextTitle.contentEquals(mediaTitle.getText())) {
                mediaTitle.setText(nextTitle);
            }
            if (!mediaTitle.isSelected()) {
                mediaTitle.setSelected(true);
            }
        }
        if (volLabel != null) {
            if (st.volumeMax > 0 && st.volumeLevel >= 0) {
                int pct = Math.round((st.volumeLevel * 100f) / st.volumeMax);
                volLabel.setText(st.volumeMuted
                        ? getString(R.string.cd_mute)
                        : getString(R.string.vol_percent_format, st.volumeLevel, st.volumeMax, pct));
            } else {
                volLabel.setText(R.string.vol_pill_label);
            }
        }
        View btnQueue = root.findViewById(R.id.btnWearYoutubeQueue);
        if (btnQueue != null) {
            btnQueue.setVisibility(isYoutubeOrSmartTubeActive(st) ? View.VISIBLE : View.GONE);
        }
    }

    private void bindActionsGridPage(View root) {
        bindGridButton(root, R.id.btnGridOmniTv, this::openOmniTvSphereOrMenu);
        bindGridButton(root, R.id.btnGridBrightnessSlider, this::showWearBrightnessSliderDialog);
        bindVoiceGridButton(root);
        bindGridButton(root, R.id.btnGridKbd, () -> executeAction(WearLayoutConfig.ACT_KEYBOARD));
        bindGridButton(root, R.id.btnGridPower, () -> executeAction(WearLayoutConfig.ACT_POWER));
        bindGridButton(root, R.id.btnGridMouse, () -> executeAction(WearLayoutConfig.ACT_MOUSE));
        bindGridButton(root, R.id.btnGridRew, () -> executeAction(WearLayoutConfig.ACT_REWIND));
        bindGridButton(root, R.id.btnGridFwd, () -> executeAction(WearLayoutConfig.ACT_FAST_FORWARD));
        bindGridButton(root, R.id.btnGridSearch, () -> executeAction(WearLayoutConfig.ACT_SEARCH));
        bindGridButton(root, R.id.btnGridPauseAll,
                () -> app.getBridgeClient().sendBatchKey(RemoteMessages.KEYCODE_MEDIA_PAUSE));
        bindGridButton(root, R.id.btnGridTogglePad, this::toggleTouchpadMode);
        bindGridButton(root, R.id.btnGridSwitchTv,
                () -> navigateToPage(WearLayoutConfig.PAGE_TV_SWITCHER, this::showQuickTvSelectorDialog));
        bindGridButton(root, R.id.btnGridQueue, this::openWearYoutubeQueue);
        bindGridButton(root, R.id.btnGridRotaryMode, this::toggleRotaryBezelMode);
        refreshGridRotaryModeInRoot(root);
    }

    private void toggleRotaryBezelMode() {
        WearLayoutConfig config = app.getProfileStore().getWearLayoutConfig();
        boolean nextVol = !config.isRotaryVolumeEnabled();
        config.setRotaryVolumeEnabled(nextVol);
        app.getBridgeClient().updateWearLayoutConfig(config);
        pagesAdapter.notifyPageChanged(WearLayoutConfig.PAGE_QUICK_ACTIONS);
        String modeLabel = getString(nextVol ? R.string.rotary_mode_volume : R.string.rotary_mode_spheres);
        Toast.makeText(this, getString(R.string.msg_rotary_mode_fmt, modeLabel), Toast.LENGTH_SHORT).show();
    }

    private void refreshGridRotaryModeInRoot(View root) {
        if (root == null) return;
        View btn = root.findViewById(R.id.btnGridRotaryMode);
        if (btn == null) return;
        boolean vol = app.getProfileStore().getWearLayoutConfig().isRotaryVolumeEnabled();
        btn.setBackgroundResource(vol ? R.drawable.bg_wear_circle_green : R.drawable.bg_wear_circle_dark);
        ImageView iv = root.findViewById(R.id.ivGridRotaryMode);
        TextView tv = root.findViewById(R.id.tvGridRotaryMode);
        if (iv != null) {
            iv.setImageResource(vol ? R.drawable.ic_vol_up : R.drawable.ic_touchpad);
            ImageViewCompat.setImageTintList(iv, ColorStateList.valueOf(
                    vol ? Color.WHITE : Color.parseColor("#A8C7FA")));
        }
        if (tv != null) {
            tv.setText(vol ? R.string.short_rotary_vol : R.string.short_rotary_spheres);
        }
    }

    private void bindAppsGridPage(View root) {
        bindGridButton(root, R.id.cardAppSmartTube,
                () -> launchAppOnTv("market://launch?id=org.smarttube.stable", R.string.brand_smarttube));
        bindGridButton(root, R.id.cardAppYt, () -> launchAppOnTv("vnd.youtube://", R.string.brand_youtube));
        bindGridButton(root, R.id.cardAppNetflix, () -> launchAppOnTv("https://www.netflix.com", R.string.brand_netflix));
        bindGridButton(root, R.id.cardAppPrime, () -> launchAppOnTv("https://app.primevideo.com", R.string.brand_prime));
        bindGridButton(root, R.id.cardAppDisney, () -> launchAppOnTv("https://www.disneyplus.com", R.string.brand_disney));
        bindGridButton(root, R.id.cardAppTwitch, () -> launchAppOnTv("https://www.twitch.tv", R.string.brand_twitch));
        bindGridButton(root, R.id.cardAppSpotify, () -> launchAppOnTv("https://open.spotify.com", R.string.brand_spotify));
    }

    private void bindGridButton(View root, int viewId, Runnable action) {
        View btn = root.findViewById(viewId);
        if (btn != null) {
            btn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                action.run();
            });
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void bindVoiceGridButton(View root) {
        View btn = root.findViewById(R.id.btnGridVoice);
        if (btn == null) return;
        ImageView icon = findFirstImageView(btn);
        final long holdThresholdMs = 450L;
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        final float[] downX = { 0f };
        final float[] downY = { 0f };
        final boolean[] cancelledGesture = { false };
        Runnable startVoice = () -> {
            if (cancelledGesture[0] || !btn.isPressed() || wearVoiceStreamingActive) return;
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) {
                cancelledGesture[0] = true;
                btn.setPressed(false);
                Toast.makeText(this, R.string.voice_mic_permission_required, Toast.LENGTH_SHORT).show();
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
                return;
            }
            btn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            setWearVoiceVisual(icon, true);
            voiceStreamer.start(app.getBridgeClient(), new WearVoiceStreamer.Listener() {
                @Override
                public void onVoiceStopped() {
                    setWearVoiceVisual(icon, false);
                }

                @Override
                public void onVoiceError(int errorResId) {
                    setWearVoiceVisual(icon, false);
                    Toast.makeText(WearMainActivity.this, errorResId, Toast.LENGTH_SHORT).show();
                }
            });
        };

        btn.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelledGesture[0] = false;
                    downX[0] = event.getX();
                    downY[0] = event.getY();
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    mainHandler.postDelayed(startVoice, holdThresholdMs);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = Math.abs(event.getX() - downX[0]);
                    float dy = Math.abs(event.getY() - downY[0]);
                    if (dx > touchSlop || dy > touchSlop) {
                        cancelledGesture[0] = true;
                        mainHandler.removeCallbacks(startVoice);
                        if (wearVoiceStreamingActive) {
                            voiceStreamer.stop();
                            setWearVoiceVisual(icon, false);
                        }
                        v.setPressed(false);
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mainHandler.removeCallbacks(startVoice);
                    cancelledGesture[0] = true;
                    v.setPressed(false);
                    if (wearVoiceStreamingActive) {
                        voiceStreamer.stop();
                        setWearVoiceVisual(icon, false);
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    private void setWearVoiceVisual(ImageView icon, boolean active) {
        wearVoiceStreamingActive = active;
        if (icon == null) return;
        int color = active ? Color.parseColor("#D93025") : Color.parseColor("#1F1F1F");
        ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(color));
    }

    private static ImageView findFirstImageView(View root) {
        if (root instanceof ImageView) return (ImageView) root;
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ImageView found = findFirstImageView(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void openOmniTvSphereOrMenu() {
        app.getBridgeClient().requestOmniState();
        navigateToPage(WearLayoutConfig.PAGE_OMNITV, this::showOmniFallbackMenuDialog);
    }

    private void showOmniFallbackMenuDialog() {
        boolean finderSupported = app.getBridgeClient().getLiveState().omniRemoteFinderSupported;
        List<String> rawEnabled = app.getProfileStore().getWearLayoutConfig().getEnabledOmniButtons();
        List<String> actionIds = new ArrayList<>();
        List<String> labelsList = new ArrayList<>();
        for (String id : rawEnabled) {
            if (WearLayoutConfig.OMNI_FIND_REMOTE.equals(id) && !finderSupported) continue;
            actionIds.add(id);
            labelsList.add(getString(labelForOmniAction(id)));
            if (WearLayoutConfig.OMNI_FIND_REMOTE.equals(id)) {
                actionIds.add("STOP_FIND_REMOTE");
                labelsList.add(getString(R.string.omni_btn_stop_find_remote));
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.page_omnitv)
                .setItems(labelsList.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < actionIds.size()) {
                        String chosen = actionIds.get(which);
                        if ("STOP_FIND_REMOTE".equals(chosen)) {
                            stopFindRemote();
                        } else {
                            handleWearOmniAction(chosen);
                        }
                    }
                })
                .show();
    }

    private void bindOmniTvPage(View root) {
        TextView omniStatus = root.findViewById(R.id.tvWearOmniStatus);
        if (omniStatus != null) {
            omniStatus.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                app.getBridgeClient().requestOmniState(true);
            });
        }
        TextView btnCancelQueue = root.findViewById(R.id.btnWearOmniCancelQueue);
        if (btnCancelQueue != null) {
            btnCancelQueue.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                cancelQueuedOmniActions();
            });
        }
        rebuildOmniButtonsInRoot(root);
        app.getBridgeClient().requestOmniState(false);
    }

    private void cancelQueuedOmniActions() {
        app.getBridgeClient().clearPendingOmniActions();
        Toast.makeText(this, R.string.omni_queued_cleared, Toast.LENGTH_SHORT).show();
    }

    private void rebuildOmniButtonsIfBound() {
        RecyclerView rv = getPagerRecyclerView();
        if (rv == null) return;
        for (int i = 0; i < rv.getChildCount(); i++) {
            rebuildOmniButtonsInRoot(rv.getChildAt(i));
        }
    }

    private void rebuildOmniButtonsInRoot(View root) {
        if (root == null) return;
        LinearLayout omniContainer = root.findViewById(R.id.containerWearOmniButtons);
        if (omniContainer == null) return;
        omniContainer.removeAllViews();
        boolean finderSupported = app.getBridgeClient().getLiveState().omniRemoteFinderSupported;
        lastOmniFinderSupported = finderSupported;
        List<String> enabled = app.getProfileStore().getWearLayoutConfig().getEnabledOmniButtons();
        float density = getResources().getDisplayMetrics().density;
        int gapPx = Math.round(6 * density);

        for (int i = 0; i < enabled.size(); i++) {
            final String id = enabled.get(i);
            if (WearLayoutConfig.OMNI_FIND_REMOTE.equals(id) && !finderSupported) {
                continue;
            }
            LinearLayout card = new LinearLayout(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = gapPx;
            card.setLayoutParams(lp);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(android.view.Gravity.CENTER_VERTICAL);
            card.setPadding(Math.round(11 * density), Math.round(9 * density),
                    Math.round(11 * density), Math.round(9 * density));
            card.setClickable(true);
            card.setFocusable(true);
            card.setTag(id);

            ImageView iv = new ImageView(this);
            int iconPx = Math.round(18 * density);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(iconPx, iconPx);
            ilp.setMarginEnd(Math.round(8 * density));
            iv.setLayoutParams(ilp);
            iv.setImageResource(iconForOmniAction(id));

            TextView tvTitle = new TextView(this);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tvTitle.setText(labelForOmniAction(id));
            tvTitle.setTextSize(12f);
            tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            tvTitle.setMaxLines(2);

            TextView tvBadge = new TextView(this);
            tvBadge.setTag("badge");
            tvBadge.setTextSize(10f);
            tvBadge.setTypeface(null, android.graphics.Typeface.BOLD);
            tvBadge.setPadding(Math.round(6 * density), 0, 0, 0);

            card.addView(iv);
            card.addView(tvTitle);
            card.addView(tvBadge);

            card.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                handleWearOmniAction(id);
            });
            if (WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS.equals(id)) {
                card.setOnLongClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    triggerCycleBrightnessReverse();
                    return true;
                });
            } else if (WearLayoutConfig.OMNI_FIND_REMOTE.equals(id)) {
                card.setOnLongClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    stopFindRemote();
                    return true;
                });
                tvBadge.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    stopFindRemote();
                });
            }
            omniContainer.addView(card);
        }
        refreshOmniTvStatusInRoot(root, app.getBridgeClient().getLiveState());
    }

    private void refreshOmniTvStatusInRoot(View root, WatchBridgeClient.LiveWatchState st) {
        if (root == null || st == null) return;
        TextView omniStatus = root.findViewById(R.id.tvWearOmniStatus);
        LinearLayout omniContainer = root.findViewById(R.id.containerWearOmniButtons);
        if (omniStatus == null && omniContainer == null) return;

        if (omniStatus != null) {
            TvProfile activeTv = app.getProfileStore().getActiveOrFirstTv();
            boolean hasOmni = activeTv != null && activeTv.hasOmniTvToken();
            if (st.pendingOmniCount > 0) {
                omniStatus.setBackgroundResource(R.drawable.bg_wear_pill_connecting);
                omniStatus.setTextColor(Color.parseColor("#BAE6FD"));
                omniStatus.setText(getString(R.string.omni_status_queued, st.pendingOmniCount));
            } else if (st.omniReachable) {
                omniStatus.setBackgroundResource(R.drawable.bg_wear_pill_connected);
                omniStatus.setTextColor(Color.parseColor("#A7F3D0"));
                omniStatus.setText(getString(R.string.omni_status_fmt,
                        st.omniDimmerPct, getString(st.omniDimmerOn ? R.string.omni_on : R.string.omni_off)));
            } else if (hasOmni) {
                omniStatus.setBackgroundResource(R.drawable.bg_wear_pill_connecting);
                omniStatus.setTextColor(Color.parseColor("#BAE6FD"));
                omniStatus.setText(R.string.omni_status_via_phone);
            } else {
                omniStatus.setBackgroundResource(R.drawable.bg_wear_pill_disconnected);
                omniStatus.setTextColor(Color.parseColor("#9AA6B8"));
                omniStatus.setText(R.string.omni_status_offline);
            }
        }
        TextView btnCancelQueue = root.findViewById(R.id.btnWearOmniCancelQueue);
        if (btnCancelQueue != null) {
            if (st.pendingOmniCount > 0) {
                btnCancelQueue.setVisibility(View.VISIBLE);
                btnCancelQueue.setText(getString(R.string.omni_cancel_queued, st.pendingOmniCount));
            } else {
                btnCancelQueue.setVisibility(View.GONE);
            }
        }
        if (omniContainer == null) return;
        for (int i = 0; i < omniContainer.getChildCount(); i++) {
            View child = omniContainer.getChildAt(i);
            Object tag = child.getTag();
            if (!(tag instanceof String)) continue;
            String id = (String) tag;
            boolean isHero = WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS.equals(id)
                    || WearLayoutConfig.OMNI_BRIGHTNESS_SLIDER.equals(id);
            boolean active = isOmniActionActive(id, st);
            child.setEnabled(true);
            child.setAlpha(1.0f);
            child.setBackgroundResource((active || isHero)
                    ? R.drawable.bg_wear_omni_card_active
                    : R.drawable.bg_wear_omni_card);
            if (child instanceof LinearLayout && ((LinearLayout) child).getChildCount() >= 3) {
                ImageView iv = (ImageView) ((LinearLayout) child).getChildAt(0);
                TextView tvTitle = (TextView) ((LinearLayout) child).getChildAt(1);
                TextView tvBadge = (TextView) ((LinearLayout) child).getChildAt(2);
                if (WearLayoutConfig.OMNI_FIND_REMOTE.equals(id)) {
                    iv.setImageResource(active ? R.drawable.ic_stop : R.drawable.ic_find_remote);
                }
                int fg = (active || isHero) ? Color.parseColor("#C6EEFF") : Color.parseColor("#F3F6FA");
                tvTitle.setTextColor(fg);
                ImageViewCompat.setImageTintList(iv, ColorStateList.valueOf(
                        (active || isHero) ? Color.parseColor("#56CCF2") : Color.parseColor("#9AA6B8")));
                String badge = badgeForOmniAction(id, st);
                if (WearLayoutConfig.OMNI_FIND_REMOTE.equals(id)) {
                    tvBadge.setVisibility(View.VISIBLE);
                    tvBadge.setText(R.string.omni_stop);
                    tvBadge.setBackgroundResource(active ? R.drawable.bg_wear_pill_blue : R.drawable.bg_wear_pill);
                    tvBadge.setTextColor(Color.parseColor(active ? "#041E2B" : "#FCA5A5"));
                    float d = getResources().getDisplayMetrics().density;
                    tvBadge.setPadding(Math.round(8 * d), Math.round(3 * d),
                            Math.round(8 * d), Math.round(3 * d));
                } else {
                    tvBadge.setVisibility(badge.isEmpty() ? View.GONE : View.VISIBLE);
                    tvBadge.setText(badge);
                    tvBadge.setTextColor(active ? Color.parseColor("#34D399") : Color.parseColor("#9AA6B8"));
                }
            }
        }
    }

    private void handleWearOmniAction(String id) {
        if (id == null) return;
        switch (id) {
            case WearLayoutConfig.OMNI_BRIGHTNESS_SLIDER:
                showWearBrightnessSliderDialog();
                return;
            case WearLayoutConfig.OMNI_SLEEP_TIMER:
                showWearSleepTimerDialog();
                return;
            case WearLayoutConfig.OMNI_FIND_REMOTE: {
                boolean stop = app.getBridgeClient().getLiveState().omniRemoteFinderRinging;
                app.getBridgeClient().sendOmniAction(stop ? "stop_find_my_remote" : "find_my_remote");
                Toast.makeText(this,
                        stop ? R.string.msg_find_remote_stopped : R.string.msg_find_remote_ringing,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            default:
                break;
        }
        String action = remoteActionForWearOmni(id);
        if (action == null) return;
        app.getBridgeClient().sendOmniAction(action);
        Toast.makeText(this, getString(R.string.omni_sent_fmt, getString(labelForOmniAction(id))),
                Toast.LENGTH_SHORT).show();
    }

    private void stopFindRemote() {
        app.getBridgeClient().sendOmniAction("stop_find_my_remote");
        Toast.makeText(this, R.string.msg_find_remote_stopped, Toast.LENGTH_SHORT).show();
    }

    private void triggerCycleBrightnessReverse() {
        app.getBridgeClient().sendOmniAction("cycle_brightness_reverse");
        Toast.makeText(this,
                getString(R.string.omni_sent_fmt, getString(R.string.omni_cycle_reverse_btn)),
                Toast.LENGTH_SHORT).show();
    }

    private void showWearBrightnessSliderDialog() {
        if (activeBrightnessDialog != null && activeBrightnessDialog.isShowing()) {
            refreshBrightnessDialogViews(app.getBridgeClient().getLiveState());
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_wear_brightness, null);
        dlgBrightPct = view.findViewById(R.id.tvWearDlgBrightPct);
        dlgDimmerToggle = view.findViewById(R.id.btnWearDlgDimmerToggle);
        dlgSeek = view.findViewById(R.id.seekWearBrightness);
        dlgCycle = view.findViewById(R.id.btnWearDlgCycle);
        dlgMode = view.findViewById(R.id.btnWearDlgMode);
        dlgPresets = view.findViewById(R.id.containerWearDlgPresets);

        dlgDimmerToggle.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            app.getBridgeClient().sendOmniAction("toggle_dimmer");
        });
        dlgCycle.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            app.getBridgeClient().sendOmniAction("cycle_brightness");
        });
        dlgCycle.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            triggerCycleBrightnessReverse();
            return true;
        });
        view.findViewById(R.id.btnWearDlgMinus).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            stepDialogBrightness(-5);
        });
        view.findViewById(R.id.btnWearDlgPlus).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            stepDialogBrightness(5);
        });
        dlgMode.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            int cur = app.getBridgeClient().getLiveState().omniBrightnessMode;
            int next = (cur + 1) % 3;
            app.getBridgeClient().setOmniBrightness(-1, null, next, true);
        });

        dlgSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || updatingDlgSeek) return;
                dlgBrightPct.setText(getString(R.string.omni_brightness_hud_fmt, progress));
                scheduleDialogBrightnessSend(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .create();
        dialog.setOnDismissListener(d -> {
            activeBrightnessDialog = null;
            dlgBrightPct = null;
            dlgDimmerToggle = null;
            dlgSeek = null;
            dlgCycle = null;
            dlgMode = null;
            dlgPresets = null;
        });
        activeBrightnessDialog = dialog;
        dialog.show();

        if (dialog.getWindow() != null) {
            View decor = dialog.getWindow().getDecorView();
            decor.setFocusableInTouchMode(true);
            decor.requestFocus();
            decor.setOnGenericMotionListener((v, event) -> {
                if (event.getAction() == MotionEvent.ACTION_SCROLL
                        && event.isFromSource(InputDeviceCompat.SOURCE_ROTARY_ENCODER)) {
                    float delta = -event.getAxisValue(MotionEventCompat.AXIS_SCROLL);
                    long now = System.currentTimeMillis();
                    if (Math.abs(delta) > 0.05f && now - lastRotaryStepMs >= 90L) {
                        lastRotaryStepMs = now;
                        stepDialogBrightness(delta > 0 ? 5 : -5);
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    }
                    return true;
                }
                return false;
            });
        }

        refreshBrightnessDialogViews(app.getBridgeClient().getLiveState());
        app.getBridgeClient().requestOmniState();
    }

    private void stepDialogBrightness(int delta) {
        if (dlgSeek == null) return;
        int next = Math.max(0, Math.min(100, dlgSeek.getProgress() + delta));
        updatingDlgSeek = true;
        dlgSeek.setProgress(next);
        updatingDlgSeek = false;
        if (dlgBrightPct != null) {
            dlgBrightPct.setText(getString(R.string.omni_brightness_hud_fmt, next));
        }
        scheduleDialogBrightnessSend(next);
    }

    private void scheduleDialogBrightnessSend(int pct) {
        if (pendingWatchBrightSend != null) {
            mainHandler.removeCallbacks(pendingWatchBrightSend);
        }
        pendingWatchBrightSend = () -> app.getBridgeClient().setOmniBrightness(pct, true, null, true);
        mainHandler.postDelayed(pendingWatchBrightSend, 80L);
    }

    private void refreshBrightnessDialogViews(WatchBridgeClient.LiveWatchState st) {
        if (activeBrightnessDialog == null || !activeBrightnessDialog.isShowing() || st == null) return;
        int pct = Math.max(0, Math.min(100, st.omniDimmerPct));
        if (dlgBrightPct != null) {
            dlgBrightPct.setText(getString(R.string.omni_brightness_hud_fmt, pct));
        }
        if (dlgSeek != null) {
            updatingDlgSeek = true;
            dlgSeek.setProgress(pct);
            updatingDlgSeek = false;
        }
        if (dlgDimmerToggle != null) {
            dlgDimmerToggle.setText(st.omniDimmerOn ? R.string.omni_on : R.string.omni_off);
            dlgDimmerToggle.setBackgroundResource(st.omniDimmerOn ? R.drawable.bg_wear_pill_blue : R.drawable.bg_wear_pill);
            dlgDimmerToggle.setTextColor(Color.parseColor(st.omniDimmerOn ? "#041E2B" : "#FFFFFF"));
        }
        if (dlgCycle != null) {
            dlgCycle.setText(getString(R.string.omni_cycle_pct_fmt, pct));
        }
        if (dlgMode != null) {
            int modeRes = st.omniBrightnessMode == 1
                    ? R.string.omni_mode_system
                    : (st.omniBrightnessMode == 2 ? R.string.omni_mode_both : R.string.omni_mode_dimmer);
            dlgMode.setText(modeRes);
        }
        if (dlgPresets != null) {
            dlgPresets.removeAllViews();
            String levels = st.omniBrightnessLevels != null && !st.omniBrightnessLevels.isEmpty()
                    ? st.omniBrightnessLevels : "80,50,20";
            float density = getResources().getDisplayMetrics().density;
            for (String raw : levels.split(",")) {
                int val;
                try {
                    val = Integer.parseInt(raw.trim());
                } catch (Exception e) {
                    continue;
                }
                if (val < 1 || val > 100) continue;
                TextView pill = new TextView(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(28 * density));
                lp.setMarginEnd(Math.round(5 * density));
                pill.setLayoutParams(lp);
                pill.setPadding(Math.round(10 * density), 0, Math.round(10 * density), 0);
                pill.setGravity(android.view.Gravity.CENTER);
                pill.setText(val + "%");
                pill.setTextSize(11f);
                pill.setTypeface(null, android.graphics.Typeface.BOLD);
                pill.setBackgroundResource(val == pct ? R.drawable.bg_wear_omni_card_active : R.drawable.bg_wear_omni_card);
                pill.setTextColor(Color.parseColor(val == pct ? "#C6EEFF" : "#F3F6FA"));
                pill.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    app.getBridgeClient().setOmniBrightness(val, true, null, true);
                });
                dlgPresets.addView(pill);
            }
        }
    }

    private void showWearSleepTimerDialog() {
        final int[] mins = {0, 15, 30, 45, 60, 90, 120};
        String[] labels = new String[mins.length];
        labels[0] = getString(R.string.omni_sleep_off);
        for (int i = 1; i < mins.length; i++) {
            labels[i] = getString(R.string.omni_sleep_min_fmt, mins[i]);
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.omni_sleep_title)
                .setItems(labels, (d, which) -> {
                    if (which >= 0 && which < mins.length) {
                        app.getBridgeClient().setOmniSleepTimer(mins[which]);
                    }
                })
                .show();
    }

    private static boolean isYoutubeOrSmartTubeActive(WatchBridgeClient.LiveWatchState st) {
        if (st == null) return false;
        return YoutubeQueueClient.isYoutubeOrSmartTubePackage(st.foregroundPackage)
                || YoutubeQueueClient.isYoutubeOrSmartTubePackage(st.mediaPackage);
    }

    private static boolean isSmartTubeActive(WatchBridgeClient.LiveWatchState st) {
        if (st == null) return false;
        return YoutubeQueueClient.isSmartTubePackage(st.foregroundPackage)
                || YoutubeQueueClient.isSmartTubePackage(st.mediaPackage);
    }

    private void openWearYoutubeQueue() {
        if (activeQueueDialog != null && activeQueueDialog.isShowing()) {
            return;
        }
        WatchBridgeClient.LiveWatchState st = app.getBridgeClient().getLiveState();
        dlgQueueSmartTubeMode = isSmartTubeActive(st);
        dlgQueueItems.clear();
        dlgQueueLastMediaSig = mediaQueueSignature(st);

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_wear_youtube_queue, null);
        dlgQueueSubtitle = view.findViewById(R.id.tvWearQueueSubtitle);
        dlgQueueRefresh = view.findViewById(R.id.btnWearQueueRefresh);
        dlgQueueStBanner = view.findViewById(R.id.layoutWearQueueStBanner);
        dlgQueueLinkSt = view.findViewById(R.id.btnWearQueueLinkSt);
        dlgQueueLoading = view.findViewById(R.id.pbWearQueueLoading);
        dlgQueueEmpty = view.findViewById(R.id.tvWearQueueEmpty);
        dlgQueueRv = view.findViewById(R.id.rvWearQueue);

        dlgQueueAdapter = new WearQueueAdapter(dlgQueueItems, this::onWearQueueItemClicked);
        dlgQueueRv.setLayoutManager(new LinearLayoutManager(this));
        dlgQueueRv.setAdapter(dlgQueueAdapter);

        dlgQueueRefresh.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            requestWearQueueLoad(true);
        });
        dlgQueueLinkSt.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            openWearSmartTubeLinkDialog();
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .create();
        dialog.setOnDismissListener(d -> {
            activeQueueDialog = null;
            dlgQueueSubtitle = null;
            dlgQueueRefresh = null;
            dlgQueueStBanner = null;
            dlgQueueLinkSt = null;
            dlgQueueLoading = null;
            dlgQueueEmpty = null;
            dlgQueueRv = null;
            dlgQueueAdapter = null;
            dlgQueueItems.clear();
            app.getBridgeClient().closeYoutubeQueue();
        });
        activeQueueDialog = dialog;
        dialog.show();

        requestWearQueueLoad(false);
    }

    private void requestWearQueueLoad(boolean forceFetch) {
        if (activeQueueDialog == null || !activeQueueDialog.isShowing()) return;
        dlgQueueLoading.setVisibility(View.VISIBLE);
        dlgQueueEmpty.setVisibility(View.GONE);
        dlgQueueRv.setVisibility(View.GONE);
        dlgQueueRefresh.setEnabled(false);
        dlgQueueSubtitle.setText(R.string.yt_queue_subtitle_loading);

        WatchBridgeClient.LiveWatchState st = app.getBridgeClient().getLiveState();
        String videoId = com.nitsutech.casthub.companion.YoutubeTitleResolver.extractValidVideoId(st.mediaVideoId);
        String title = com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(st.mediaTitle);
        String channel = com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(st.mediaSubtitle);
        app.getBridgeClient().fetchYoutubeQueue(dlgQueueSmartTubeMode, videoId, title, channel, forceFetch, res -> {
            if (activeQueueDialog == null || !activeQueueDialog.isShowing()) return;
            boolean ok = res != null && res.has("ok") && res.get("ok").getAsBoolean();
            boolean needsWarning = res != null && res.has("needsWarning") && res.get("needsWarning").getAsBoolean();
            boolean stLinked = res != null && res.has("smartTubeLinked") && res.get("smartTubeLinked").getAsBoolean();

            if (dlgQueueSmartTubeMode && !stLinked) {
                dlgQueueStBanner.setVisibility(View.VISIBLE);
                dlgQueueLinkSt.setText(R.string.yt_queue_smarttube_link_btn);
            } else {
                dlgQueueStBanner.setVisibility(View.GONE);
            }

            if (ok && needsWarning) {
                dlgQueueLoading.setVisibility(View.GONE);
                dlgQueueRefresh.setEnabled(true);
                new AlertDialog.Builder(this)
                        .setTitle(R.string.yt_queue_warn_title)
                        .setMessage(R.string.yt_queue_warn_message)
                        .setNegativeButton(R.string.kbd_cancel, (d, w) -> {
                            if (dlgQueueItems.isEmpty() && activeQueueDialog != null && activeQueueDialog.isShowing()) {
                                activeQueueDialog.dismiss();
                            } else if (dlgQueueRv != null && !dlgQueueItems.isEmpty()) {
                                dlgQueueRv.setVisibility(View.VISIBLE);
                            }
                        })
                        .setPositiveButton(R.string.yt_queue_warn_confirm, (d, w) -> requestWearQueueLoad(true))
                        .show();
                return;
            }

            dlgQueueLoading.setVisibility(View.GONE);
            dlgQueueRefresh.setEnabled(true);
            if (!ok) {
                boolean notActive = res != null && res.has("notActive") && res.get("notActive").getAsBoolean();
                if (dlgQueueSmartTubeMode && stLinked) {
                    dlgQueueStBanner.setVisibility(View.VISIBLE);
                    dlgQueueLinkSt.setText(R.string.yt_queue_smarttube_relink_btn);
                }
                String err = res != null && res.has("error") && !res.get("error").isJsonNull()
                        ? res.get("error").getAsString() : "";
                dlgQueueRv.setVisibility(View.GONE);
                dlgQueueEmpty.setVisibility(View.VISIBLE);
                dlgQueueEmpty.setText(notActive
                        ? getString(R.string.yt_queue_err_inactive)
                        : getString(R.string.yt_queue_err_generic, err));
                dlgQueueSubtitle.setText(R.string.yt_queue_title);
                return;
            }

            List<YoutubeQueueClient.QueueItem> parsed = WatchBridgeClient.parseQueueItems(res);
            dlgQueueItems.clear();
            dlgQueueItems.addAll(parsed);
            if (dlgQueueItems.isEmpty()) {
                dlgQueueRv.setVisibility(View.GONE);
                dlgQueueEmpty.setVisibility(View.VISIBLE);
                dlgQueueEmpty.setText(R.string.yt_queue_empty);
                dlgQueueSubtitle.setText(R.string.yt_queue_subtitle_upnext);
                return;
            }

            dlgQueueEmpty.setVisibility(View.GONE);
            dlgQueueRv.setVisibility(View.VISIBLE);
            dlgQueueAdapter.notifyDataSetChanged();

            boolean fromCache = res.has("fromCache") && res.get("fromCache").getAsBoolean();
            boolean upNext = res.has("upNextRecommendations") && res.get("upNextRecommendations").getAsBoolean();
            String plTitle = res.has("playlistTitle") && !res.get("playlistTitle").isJsonNull()
                    ? res.get("playlistTitle").getAsString() : "";
            if (!upNext && !plTitle.isEmpty()) {
                dlgQueueSubtitle.setText(getString(
                        fromCache ? R.string.yt_queue_subtitle_playlist_cached : R.string.yt_queue_subtitle_playlist,
                        plTitle));
            } else {
                dlgQueueSubtitle.setText(fromCache
                        ? R.string.yt_queue_subtitle_upnext_cached
                        : R.string.yt_queue_subtitle_upnext);
            }

            int curPos = -1;
            for (int i = 0; i < dlgQueueItems.size(); i++) {
                if (dlgQueueItems.get(i).current) {
                    curPos = i;
                    break;
                }
            }
            if (curPos > 0) {
                dlgQueueRv.scrollToPosition(curPos);
            }
        });
    }

    private void onWearQueueItemClicked(YoutubeQueueClient.QueueItem item) {
        if (item == null) return;
        sendWearQueuePlay(item, false);
    }

    private void sendWearQueuePlay(YoutubeQueueClient.QueueItem item, boolean confirmToast) {
        app.getBridgeClient().playYoutubeQueueItem(dlgQueueSmartTubeMode, item, confirmToast, res -> {
            if (res == null) return;
            boolean ok = res.has("ok") && res.get("ok").getAsBoolean();
            boolean needsLink = res.has("needsSmartTubeLink") && res.get("needsSmartTubeLink").getAsBoolean();
            boolean needsWarn = res.has("needsWarning") && res.get("needsWarning").getAsBoolean();
            if (needsLink) {
                openWearSmartTubeLinkDialog();
                return;
            }
            if (needsWarn) {
                new AlertDialog.Builder(this)
                        .setTitle(R.string.yt_queue_warn_title)
                        .setMessage(R.string.yt_queue_warn_message)
                        .setNegativeButton(R.string.kbd_cancel, null)
                        .setPositiveButton(R.string.yt_queue_warn_confirm, (d, w) -> sendWearQueuePlay(item, true))
                        .show();
                return;
            }
            if (ok) {
                for (YoutubeQueueClient.QueueItem q : dlgQueueItems) {
                    q.current = q.videoId.equals(item.videoId);
                }
                if (dlgQueueAdapter != null) {
                    dlgQueueAdapter.notifyDataSetChanged();
                }
                Toast.makeText(this, getString(R.string.yt_queue_msg_playing, item.title), Toast.LENGTH_SHORT).show();
            } else {
                String err = res.has("error") && !res.get("error").isJsonNull()
                        ? res.get("error").getAsString() : "";
                Toast.makeText(this, getString(R.string.yt_queue_err_generic, err), Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void openWearSmartTubeLinkDialog() {
        float d = getResources().getDisplayMetrics().density;
        int pad = Math.round(14 * d);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Math.round(6 * d), pad, 0);
        EditText et = new EditText(this);
        et.setHint(R.string.yt_queue_smarttube_dialog_hint);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(et);

        new AlertDialog.Builder(this)
                .setTitle(R.string.yt_queue_smarttube_dialog_title)
                .setMessage(R.string.yt_queue_smarttube_dialog_msg)
                .setView(box)
                .setNegativeButton(R.string.kbd_cancel, null)
                .setPositiveButton(R.string.kbd_send, (dlg, w) -> {
                    String code = et.getText() != null ? et.getText().toString().trim() : "";
                    if (code.isEmpty()) return;
                    app.getBridgeClient().linkSmartTubeCode(code, res -> {
                        boolean ok = res != null && res.has("ok") && res.get("ok").getAsBoolean();
                        if (ok) {
                            Toast.makeText(this, R.string.yt_queue_smarttube_link_ok, Toast.LENGTH_SHORT).show();
                            requestWearQueueLoad(true);
                        } else {
                            String err = res != null && res.has("error") && !res.get("error").isJsonNull()
                                    ? res.get("error").getAsString() : "";
                            Toast.makeText(this, getString(R.string.yt_queue_smarttube_link_err, err),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                })
                .show();
    }

    private static String mediaQueueSignature(WatchBridgeClient.LiveWatchState st) {
        if (st == null) return "";
        return com.nitsutech.casthub.companion.YoutubeTitleResolver.extractValidVideoId(st.mediaVideoId)
                + "|" + com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(st.mediaTitle)
                + "|" + com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(st.mediaSubtitle);
    }

    private void onLiveMediaUpdatedForQueue(WatchBridgeClient.LiveWatchState st) {
        if (activeQueueDialog == null || !activeQueueDialog.isShowing() || dlgQueueItems.isEmpty()) {
            return;
        }
        String sig = mediaQueueSignature(st);
        if (sig.equals(dlgQueueLastMediaSig)) {
            return;
        }
        dlgQueueLastMediaSig = sig;
        String videoId = com.nitsutech.casthub.companion.YoutubeTitleResolver.extractValidVideoId(st.mediaVideoId);
        String title = com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(st.mediaTitle);
        String channel = com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(st.mediaSubtitle);
        int matched = YoutubeQueueClient.matchAndMarkCurrent(dlgQueueItems, videoId, title, channel);
        if (matched >= 0 && dlgQueueAdapter != null) {
            dlgQueueAdapter.notifyDataSetChanged();
        }
    }

    private static String remoteActionForWearOmni(String id) {
        switch (id) {
            case WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS: return "cycle_brightness";
            case WearLayoutConfig.OMNI_DIMMER: return "toggle_dimmer";
            case WearLayoutConfig.OMNI_PAUSE_SCREEN_OFF: return "pause_screen_off";
            case WearLayoutConfig.OMNI_BLACK_SCREEN: return "black_screen";
            case WearLayoutConfig.OMNI_BLUE_LIGHT: return "toggle_blue_light";
            case WearLayoutConfig.OMNI_GRAYSCALE: return "toggle_grayscale";
            case WearLayoutConfig.OMNI_CINE_MODE: return "toggle_cine_mode";
            case WearLayoutConfig.OMNI_CAPTIONS: return "toggle_subtitles";
            case WearLayoutConfig.OMNI_CLOCK: return "toggle_clock";
            case WearLayoutConfig.OMNI_NIGHT_SCHEDULE: return "toggle_night_schedule";
            case WearLayoutConfig.OMNI_OLED_SAVER: return "toggle_oled_saver";
            case WearLayoutConfig.OMNI_STILL_WATCHING: return "toggle_still_watching";
            case WearLayoutConfig.OMNI_VOT: return "toggle_vot";
            case WearLayoutConfig.OMNI_SPEED: return "toggle_speed";
            case WearLayoutConfig.OMNI_ADB_WIFI: return "toggle_adb_wifi";
            case WearLayoutConfig.OMNI_MINDFUL_DELAY: return "toggle_mindful_delay";
            case WearLayoutConfig.OMNI_AI_SUMMARY: return "open_ai_summary";
            case WearLayoutConfig.OMNI_TRANSLATE_SCREEN: return "translate_screen";
            case WearLayoutConfig.OMNI_TV_SLIDER: return "show_brightness_slider";
            case WearLayoutConfig.OMNI_FIND_REMOTE: return "toggle_find_my_remote";
            case WearLayoutConfig.OMNI_QUICK_MENU: return "open_quick_menu";
            default: return null;
        }
    }

    private static boolean isOmniActionActive(String id, WatchBridgeClient.LiveWatchState st) {
        if (!st.omniReachable) return false;
        switch (id) {
            case WearLayoutConfig.OMNI_DIMMER: return st.omniDimmerOn;
            case WearLayoutConfig.OMNI_BLACK_SCREEN: return st.omniBlackScreenOn;
            case WearLayoutConfig.OMNI_BLUE_LIGHT: return st.omniBlueLightOn;
            case WearLayoutConfig.OMNI_GRAYSCALE: return st.omniGrayscaleOn;
            case WearLayoutConfig.OMNI_CINE_MODE: return st.omniCineOn;
            case WearLayoutConfig.OMNI_CLOCK: return st.omniClockOn;
            case WearLayoutConfig.OMNI_NIGHT_SCHEDULE: return st.omniNightOn;
            case WearLayoutConfig.OMNI_OLED_SAVER: return st.omniOledOn;
            case WearLayoutConfig.OMNI_STILL_WATCHING: return st.omniStillWatchingOn;
            case WearLayoutConfig.OMNI_VOT: return st.omniVotOn;
            case WearLayoutConfig.OMNI_ADB_WIFI: return st.omniAdbOn;
            case WearLayoutConfig.OMNI_MINDFUL_DELAY: return st.omniMindfulOn;
            case WearLayoutConfig.OMNI_SLEEP_TIMER: return st.omniSleepRemainingSec > 0;
            case WearLayoutConfig.OMNI_FIND_REMOTE: return st.omniRemoteFinderRinging;
            default: return false;
        }
    }

    private String badgeForOmniAction(String id, WatchBridgeClient.LiveWatchState st) {
        if (!st.omniReachable) return "";
        switch (id) {
            case WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS:
            case WearLayoutConfig.OMNI_BRIGHTNESS_SLIDER:
                return st.omniDimmerPct + "%";
            case WearLayoutConfig.OMNI_SLEEP_TIMER:
                return st.omniSleepRemainingSec > 0
                        ? Math.max(1, (st.omniSleepRemainingSec + 59) / 60) + "m"
                        : getString(R.string.omni_off);
            case WearLayoutConfig.OMNI_FIND_REMOTE:
                return st.omniRemoteFinderRinging ? getString(R.string.omni_stop) : "";
            case WearLayoutConfig.OMNI_DIMMER:
            case WearLayoutConfig.OMNI_BLACK_SCREEN:
            case WearLayoutConfig.OMNI_BLUE_LIGHT:
            case WearLayoutConfig.OMNI_GRAYSCALE:
            case WearLayoutConfig.OMNI_CINE_MODE:
            case WearLayoutConfig.OMNI_CLOCK:
            case WearLayoutConfig.OMNI_NIGHT_SCHEDULE:
            case WearLayoutConfig.OMNI_OLED_SAVER:
            case WearLayoutConfig.OMNI_STILL_WATCHING:
            case WearLayoutConfig.OMNI_VOT:
            case WearLayoutConfig.OMNI_ADB_WIFI:
            case WearLayoutConfig.OMNI_MINDFUL_DELAY:
                return getString(isOmniActionActive(id, st) ? R.string.omni_on : R.string.omni_off);
            default:
                return "";
        }
    }

    private static int iconForOmniAction(String id) {
        switch (id) {
            case WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS:
            case WearLayoutConfig.OMNI_BRIGHTNESS_SLIDER:
            case WearLayoutConfig.OMNI_DIMMER:
                return R.drawable.ic_brightness;
            case WearLayoutConfig.OMNI_PAUSE_SCREEN_OFF:
                return R.drawable.ic_play_pause;
            case WearLayoutConfig.OMNI_BLACK_SCREEN:
                return R.drawable.ic_power;
            case WearLayoutConfig.OMNI_BLUE_LIGHT:
            case WearLayoutConfig.OMNI_NIGHT_SCHEDULE:
            case WearLayoutConfig.OMNI_OLED_SAVER:
            case WearLayoutConfig.OMNI_SLEEP_TIMER:
            case WearLayoutConfig.OMNI_MINDFUL_DELAY:
                return R.drawable.ic_sleep;
            case WearLayoutConfig.OMNI_GRAYSCALE:
            case WearLayoutConfig.OMNI_TV_SLIDER:
                return R.drawable.ic_tune;
            case WearLayoutConfig.OMNI_CINE_MODE:
            case WearLayoutConfig.OMNI_STILL_WATCHING:
                return R.drawable.ic_tv;
            case WearLayoutConfig.OMNI_CAPTIONS:
                return R.drawable.ic_captions;
            case WearLayoutConfig.OMNI_CLOCK:
                return R.drawable.ic_info;
            case WearLayoutConfig.OMNI_VOT:
                return R.drawable.ic_mic;
            case WearLayoutConfig.OMNI_SPEED:
                return R.drawable.ic_fast_forward;
            case WearLayoutConfig.OMNI_ADB_WIFI:
                return R.drawable.ic_watch;
            case WearLayoutConfig.OMNI_FIND_REMOTE:
                return R.drawable.ic_find_remote;
            case WearLayoutConfig.OMNI_AI_SUMMARY:
                return R.drawable.ic_ai_spark;
            case WearLayoutConfig.OMNI_TRANSLATE_SCREEN:
                return R.drawable.ic_translate;
            case WearLayoutConfig.OMNI_QUICK_MENU:
            default:
                return R.drawable.ic_grid_actions;
        }
    }

    private static int labelForOmniAction(String id) {
        switch (id) {
            case WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS: return R.string.omni_cycle_btn;
            case WearLayoutConfig.OMNI_BRIGHTNESS_SLIDER: return R.string.omni_btn_slider;
            case WearLayoutConfig.OMNI_DIMMER: return R.string.omni_btn_dimmer;
            case WearLayoutConfig.OMNI_PAUSE_SCREEN_OFF: return R.string.omni_btn_pause_screen_off;
            case WearLayoutConfig.OMNI_BLACK_SCREEN: return R.string.omni_btn_black_screen;
            case WearLayoutConfig.OMNI_BLUE_LIGHT: return R.string.omni_btn_blue_light;
            case WearLayoutConfig.OMNI_GRAYSCALE: return R.string.omni_btn_grayscale;
            case WearLayoutConfig.OMNI_CINE_MODE: return R.string.omni_btn_cine;
            case WearLayoutConfig.OMNI_CAPTIONS: return R.string.omni_btn_captions;
            case WearLayoutConfig.OMNI_CLOCK: return R.string.omni_btn_clock;
            case WearLayoutConfig.OMNI_NIGHT_SCHEDULE: return R.string.omni_btn_night;
            case WearLayoutConfig.OMNI_OLED_SAVER: return R.string.omni_btn_oled;
            case WearLayoutConfig.OMNI_STILL_WATCHING: return R.string.omni_btn_still_watching;
            case WearLayoutConfig.OMNI_VOT: return R.string.omni_btn_vot;
            case WearLayoutConfig.OMNI_SPEED: return R.string.omni_btn_speed;
            case WearLayoutConfig.OMNI_SLEEP_TIMER: return R.string.omni_btn_sleep;
            case WearLayoutConfig.OMNI_ADB_WIFI: return R.string.omni_btn_adb;
            case WearLayoutConfig.OMNI_MINDFUL_DELAY: return R.string.omni_btn_mindful;
            case WearLayoutConfig.OMNI_AI_SUMMARY: return R.string.omni_btn_ai;
            case WearLayoutConfig.OMNI_TRANSLATE_SCREEN: return R.string.omni_btn_translate;
            case WearLayoutConfig.OMNI_TV_SLIDER: return R.string.omni_btn_tv_slider;
            case WearLayoutConfig.OMNI_FIND_REMOTE: return R.string.omni_btn_find_remote;
            case WearLayoutConfig.OMNI_QUICK_MENU: return R.string.omni_btn_quick_menu;
            default: return R.string.omni_cycle_btn;
        }
    }

    private void bindTvSwitcherPage(View root) {
        TextView header = root.findViewById(R.id.tvWearListHeader);
        header.setText(R.string.page_tvs);
        RecyclerView rv = root.findViewById(R.id.rvWearList);
        rv.setLayoutManager(new LinearLayoutManager(this));

        List<TvProfile> tvs = app.getProfileStore().getSavedTvs();
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        List<RowEntry> rows = new ArrayList<>();

        for (TvProfile tv : tvs) {
            boolean isActive = active != null && tv.getId().equals(active.getId());
            String label = isActive ? ("● " + tv.getName()) : tv.getName();
            rows.add(new RowEntry(R.drawable.ic_tv, label, () -> {
                app.getBridgeClient().selectTv(tv.getId());
                reloadUiFromStore();
                app.getBridgeClient().requestStateRefresh();
                Toast.makeText(this, getString(R.string.msg_tv_selected, tv.getName()),
                        Toast.LENGTH_SHORT).show();
                navigateToRemoteHome(true);
            }));
        }
        rows.add(new RowEntry(R.drawable.ic_tv, getString(R.string.btn_sync_phone),
                () -> app.getBridgeClient().pullLatestDataItemAndRequestSync()));
        rv.setAdapter(new WearRowAdapter(rows));
    }

    private static final class SimpleHolder extends RecyclerView.ViewHolder {
        SimpleHolder(@NonNull View itemView) {
            super(itemView);
        }
    }

    private static final class RowEntry {
        final int iconRes;
        final String label;
        final Runnable onClick;

        RowEntry(int iconRes, String label, Runnable onClick) {
            this.iconRes = iconRes;
            this.label = label;
            this.onClick = onClick;
        }
    }

    private static final class WearRowAdapter extends RecyclerView.Adapter<WearRowAdapter.VH> {
        private final List<RowEntry> items;

        WearRowAdapter(List<RowEntry> items) {
            this.items = items;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_wear_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            RowEntry entry = items.get(pos);
            h.icon.setImageResource(entry.iconRes);
            h.label.setText(entry.label);
            h.itemView.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                entry.onClick.run();
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class VH extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView label;

            VH(@NonNull View itemView) {
                super(itemView);
                icon = itemView.findViewById(R.id.ivWearRowIcon);
                label = itemView.findViewById(R.id.tvWearRowLabel);
            }
        }
    }

    private final class WearQueueAdapter extends RecyclerView.Adapter<WearQueueAdapter.QVH> {
        interface OnItemClick {
            void onClick(YoutubeQueueClient.QueueItem item);
        }

        private final List<YoutubeQueueClient.QueueItem> items;
        private final OnItemClick listener;

        WearQueueAdapter(List<YoutubeQueueClient.QueueItem> items, OnItemClick listener) {
            this.items = items;
            this.listener = listener;
        }

        @NonNull
        @Override
        public QVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_wear_queue, parent, false);
            return new QVH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull QVH h, int pos) {
            YoutubeQueueClient.QueueItem item = items.get(pos);
            h.card.setBackgroundResource(item.current
                    ? R.drawable.bg_wear_omni_card_active
                    : R.drawable.bg_wear_omni_card);
            if (item.current) {
                h.badge.setBackgroundResource(R.drawable.bg_wear_pill_blue);
                h.badge.setText(R.string.yt_queue_badge_now);
                h.badge.setTextColor(Color.parseColor("#041E2B"));
                h.title.setTextColor(Color.parseColor("#C6EEFF"));
            } else {
                h.badge.setBackground(null);
                h.badge.setText(String.valueOf(pos + 1));
                h.badge.setTextColor(Color.parseColor("#9AA6B8"));
                h.title.setTextColor(Color.parseColor("#F3F6FA"));
            }
            h.title.setText(item.title != null && !item.title.isEmpty() ? item.title : item.videoId);
            StringBuilder meta = new StringBuilder();
            if (item.channel != null && !item.channel.isEmpty()) {
                meta.append(item.channel);
            }
            if (item.duration != null && !item.duration.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(item.duration);
            }
            h.meta.setText(meta.toString());
            h.meta.setVisibility(meta.length() > 0 ? View.VISIBLE : View.GONE);
            h.card.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                listener.onClick(item);
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        final class QVH extends RecyclerView.ViewHolder {
            final View card;
            final TextView badge;
            final TextView title;
            final TextView meta;

            QVH(@NonNull View itemView) {
                super(itemView);
                card = itemView.findViewById(R.id.cardWearQueueItem);
                badge = itemView.findViewById(R.id.tvWearQueueBadge);
                title = itemView.findViewById(R.id.tvWearQueueTitle);
                meta = itemView.findViewById(R.id.tvWearQueueMeta);
            }
        }
    }
}
