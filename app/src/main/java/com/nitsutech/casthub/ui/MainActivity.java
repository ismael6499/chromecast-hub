package com.nitsutech.casthub.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.ColorRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.core.model.AppShortcut;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.core.protocol.RemoteSession;
import com.nitsutech.casthub.databinding.ActivityMainBinding;
import com.nitsutech.casthub.wear.WearDataSyncManager;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Main Material 3 universal remote controller activity supporting multi-TV instant switching and TV Companion.
 */
public class MainActivity extends AppCompatActivity implements RemoteSession.Listener {
    private static final long COMPANION_POLL_MS = 2500L;
    private static final long OMNITV_POLL_MS = 6000L;
    private static final long PREVIEW_POLL_MS = 450L;

    private final ExecutorService commandExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService companionExecutor = Executors.newFixedThreadPool(3);
    private final ExecutorService companionStatusExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService omniStatusExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService pointerMoveExecutor = Executors.newSingleThreadExecutor();
    private final Object pointerMoveLock = new Object();
    private float pendingPointerDx;
    private float pendingPointerDy;
    private boolean pointerMoveScheduled;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ActivityMainBinding binding;
    private CastHubApp app;
    private AppShortcutAdapter shortcutAdapter;
    private String activeTvId;
    private boolean touchpadMode;
    private boolean mouseMode;
    private boolean suppressPadPersist;
    private boolean previewExpanded;
    private boolean companionReachable;
    private boolean companionAccessibilityEnabled;
    private boolean companionActivityActive;
    private boolean userDraggingVolume;
    private boolean userDraggingMedia;
    private int companionConsecutiveFailures;
    private int omniConsecutiveFailures;
    private long lastCompanionSuccessMs;
    private volatile boolean companionStatusInFlight;
    private volatile boolean omniStateInFlight;
    private volatile boolean previewInFlight;
    private long lastOmniPollMs;
    private OmniTvClient.OmniState latestActiveOmniState;
    private String lastArtKey = "";
    private String lastWatchStateSignature = "";
    private String latestMediaVideoId = "";
    private String latestMediaTitle = "";
    private String latestMediaChannel = "";
    private String latestForegroundPackage = "";
    private String latestMediaPackage = "";
    private PadSizePrefs.Config padSizeConfig;
    private int lastKnownVolLevel = -1;
    private int lastKnownVolMax;
    private boolean lastKnownVolMuted;
    private final RemoteVoiceStreamer voiceStreamer = new RemoteVoiceStreamer();
    private boolean voiceStreamingActive;
    private final ActivityResultLauncher<String> micPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            granted -> {
                if (!granted) {
                    Toast.makeText(this, R.string.voice_mic_permission_required, Toast.LENGTH_SHORT).show();
                }
            });

    private final Runnable companionStatusPoller = new Runnable() {
        @Override
        public void run() {
            if (!companionActivityActive) return;
            pollCompanionStatus();
            mainHandler.postDelayed(this, COMPANION_POLL_MS);
        }
    };

    private final Runnable previewPoller = new Runnable() {
        @Override
        public void run() {
            if (!companionActivityActive || !previewExpanded) return;
            pollScreenPreview();
            mainHandler.postDelayed(this, PREVIEW_POLL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        app = (CastHubApp) getApplication();
        app.getSessionPool().setListener(this);
        padSizeConfig = PadSizePrefs.load(this);
        binding.cardVolumeRocker.setClipToOutline(true);

        setupTopActions();
        setupCompanionCard();
        setupPadModeToggle();
        applyInitialPadMode();
        setupDpadAndButtons();
        setupShortcuts();
        setupBackNavigation();
        applyButtonLayout(padSizeConfig);
        applyExtraButtonPlacement(ExtraActionsPrefs.load(this).buttonPlacement);
        binding.padStage.post(() -> applyPadSizes(padSizeConfig));

        refreshTvChipsAndRestoreActive(true);
    }

    @Override
    protected void onStart() {
        super.onStart();
        companionActivityActive = true;
        app.getDiscoveryManager().startDiscovery();
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active != null) {
            app.getSessionPool().connectActiveTv(active);
            updateStatusUi(active, app.getSessionPool().getState(active.getId()),
                    app.getSessionPool().getLiveStatus(active.getId()));
        }
        mainHandler.removeCallbacks(companionStatusPoller);
        mainHandler.post(companionStatusPoller);
        if (previewExpanded) {
            mainHandler.removeCallbacks(previewPoller);
            mainHandler.post(previewPoller);
        }
    }

    @Override
    protected void onStop() {
        companionActivityActive = false;
        mainHandler.removeCallbacks(companionStatusPoller);
        mainHandler.removeCallbacks(previewPoller);
        stopVoiceStreamingUi();
        super.onStop();
        app.getDiscoveryManager().stopDiscovery();
    }

    @Override
    protected void onDestroy() {
        stopVoiceStreamingUi();
        app.getSessionPool().setListener(null);
        commandExecutor.shutdown();
        companionExecutor.shutdownNow();
        companionStatusExecutor.shutdownNow();
        omniStatusExecutor.shutdownNow();
        pointerMoveExecutor.shutdownNow();
        super.onDestroy();
    }

    private void setupTopActions() {
        binding.btnManageTvs.setOnClickListener(v -> openTvsManager());
        binding.btnWearSettings.setOnClickListener(v ->
                startActivity(new Intent(this, WearConfiguratorActivity.class)));
        binding.btnBatchActions.setOnClickListener(v -> {
            BatchActionsBottomSheet sheet = new BatchActionsBottomSheet();
            sheet.show(getSupportFragmentManager(), "batch_actions");
        });
        binding.btnTvTools.setOnClickListener(v -> {
            TvProfile active = app.getProfileStore().getTvById(activeTvId);
            if (active == null) {
                openTvsManager();
                return;
            }
            if (!companionReachable) {
                Toast.makeText(this, R.string.msg_companion_unavailable, Toast.LENGTH_SHORT).show();
                return;
            }
            TvCompanionToolsBottomSheet sheet = TvCompanionToolsBottomSheet.newInstance(active.getHost());
            sheet.setListener(() -> shortcutAdapter.submitList(app.getProfileStore().getShortcuts()));
            sheet.show(getSupportFragmentManager(), "companion_tools");
        });
        binding.btnKeyboard.setOnClickListener(v -> openImeInputDialog());
        binding.btnPadSize.setOnClickListener(v -> openPadSizeSheet());
        binding.btnExtraActionsTop.setOnClickListener(v -> openExtraActionsSheet());
        binding.btnExtraActionsPad.setOnClickListener(v -> openExtraActionsSheet());
        binding.btnExtraActionsBottom.setOnClickListener(v -> openExtraActionsSheet());
        binding.btnQuickBrightness.setOnClickListener(v -> openBrightnessSliderSheet());
        binding.btnFindRemote.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            boolean stop = latestActiveOmniState != null && latestActiveOmniState.remoteFinderRinging;
            triggerFindMyRemote(!stop);
        });
        binding.btnFindRemote.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            triggerFindMyRemote(false);
            return true;
        });
        binding.btnAddShortcut.setOnClickListener(v -> openShortcutEditor(null));
    }

    private void applyExtraButtonPlacement(int placement) {
        binding.btnExtraActionsTop.setVisibility(
                placement == ExtraActionsPrefs.PLACEMENT_TOP_BAR ? View.VISIBLE : View.GONE);
        binding.btnExtraActionsPad.setVisibility(
                placement == ExtraActionsPrefs.PLACEMENT_PAD_ROW ? View.VISIBLE : View.GONE);
        binding.btnExtraActionsBottom.setVisibility(
                placement == ExtraActionsPrefs.PLACEMENT_UNDER_CLUSTER ? View.VISIBLE : View.GONE);
    }

    private void openBrightnessSliderSheet() {
        BrightnessSliderBottomSheet.newInstance(activeTvId)
                .show(getSupportFragmentManager(), "brightness_slider");
    }

    private void openExtraActionsSheet() {
        ExtraActionsBottomSheet sheet = ExtraActionsBottomSheet.newInstance(activeTvId);
        sheet.setListener(this::applyExtraButtonPlacement);
        sheet.show(getSupportFragmentManager(), "extra_actions");
    }

    private void setupCompanionCard() {
        binding.btnMediaPrev.setOnClickListener(v -> sendCompanionMedia("previous", 0L));
        binding.btnMediaPlayPause.setOnClickListener(v -> sendCompanionMedia("playPause", 0L));
        binding.btnMediaNext.setOnClickListener(v -> sendCompanionMedia("next", 0L));

        binding.btnYoutubeQueue.setOnClickListener(v -> confirmAndOpenYoutubeQueue());

        binding.btnTogglePreview.setOnClickListener(v -> {
            previewExpanded = !previewExpanded;
            binding.layoutScreenPreview.setVisibility(previewExpanded ? View.VISIBLE : View.GONE);
            binding.btnTogglePreview.setText(previewExpanded
                    ? R.string.companion_preview_hide
                    : R.string.companion_preview_show);
            mainHandler.removeCallbacks(previewPoller);
            if (previewExpanded) {
                mainHandler.post(previewPoller);
            }
        });

        binding.seekVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                TvProfile active = app.getProfileStore().getTvById(activeTvId);
                if (active == null) return;
                companionExecutor.execute(() -> {
                    try {
                        app.getCompanionClient().setVolume(active.getHost(), progress, false);
                    } catch (Exception ignored) {
                    }
                });
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                userDraggingVolume = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                userDraggingVolume = false;
            }
        });

        binding.seekMediaProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {}

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                userDraggingMedia = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                userDraggingMedia = false;
                sendCompanionMedia("seek", seekBar.getProgress());
            }
        });
    }

    private void setupPadModeToggle() {
        binding.togglePadMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                return;
            }
            boolean wasMouse = mouseMode;
            mouseMode = (checkedId == R.id.btnModeMouse);
            touchpadMode = (checkedId == R.id.btnModeTouchpad) || mouseMode;
            if (!suppressPadPersist && padSizeConfig != null) {
                padSizeConfig.lastUsedPadMode = touchpadMode
                        ? PadSizePrefs.PAD_TOUCHPAD
                        : PadSizePrefs.PAD_DPAD;
                PadSizePrefs.saveLastUsedPadMode(this, touchpadMode);
            }
            binding.containerDpad.setVisibility(touchpadMode ? View.GONE : View.VISIBLE);
            binding.containerTouchpad.setVisibility(touchpadMode ? View.VISIBLE : View.GONE);
            binding.touchpadView.setMouseMode(mouseMode);
            binding.tvTouchpadTitle.setText(mouseMode
                    ? R.string.mouse_hint_title
                    : R.string.touchpad_hint_title);
            binding.tvTouchpadSubtitle.setText(mouseMode
                    ? R.string.mouse_hint_subtitle
                    : R.string.touchpad_hint_subtitle);

            if (wasMouse && !mouseMode) {
                TvProfile active = app.getProfileStore().getTvById(activeTvId);
                if (active != null) {
                    companionExecutor.execute(() -> {
                        try {
                            app.getCompanionClient().hidePointer(active.getHost());
                        } catch (Exception ignored) {
                        }
                    });
                }
            }
        });

        binding.touchpadView.setListener(new TouchpadView.Listener() {
            @Override
            public void onKey(int keyCode, int direction) {
                dispatchKey(keyCode, direction);
            }

            @Override
            public void onPointerMove(float dx, float dy) {
                TvProfile active = app.getProfileStore().getTvById(activeTvId);
                if (active == null) return;
                boolean shouldSchedule;
                synchronized (pointerMoveLock) {
                    pendingPointerDx += dx;
                    pendingPointerDy += dy;
                    shouldSchedule = !pointerMoveScheduled;
                    pointerMoveScheduled = true;
                }
                if (!shouldSchedule) return;
                String host = active.getHost();
                pointerMoveExecutor.execute(() -> {
                    float sendDx;
                    float sendDy;
                    synchronized (pointerMoveLock) {
                        sendDx = pendingPointerDx;
                        sendDy = pendingPointerDy;
                        pendingPointerDx = 0f;
                        pendingPointerDy = 0f;
                        pointerMoveScheduled = false;
                    }
                    if (sendDx == 0f && sendDy == 0f) return;
                    try {
                        app.getCompanionClient().movePointer(host, sendDx, sendDy);
                    } catch (Exception ignored) {
                    }
                });
            }

            @Override
            public void onPointerClick() {
                TvProfile active = app.getProfileStore().getTvById(activeTvId);
                if (active == null) return;
                companionExecutor.execute(() -> {
                    try {
                        app.getCompanionClient().clickPointer(active.getHost());
                    } catch (Exception ignored) {
                    }
                });
            }
        });
    }

    private void setupDpadAndButtons() {
        DpadHoldListener.KeyDispatcher dispatcher = this::dispatchKey;
        binding.btnDpadUp.setOnTouchListener(new DpadHoldListener(RemoteMessages.KEYCODE_DPAD_UP, dispatcher));
        binding.btnDpadDown.setOnTouchListener(new DpadHoldListener(RemoteMessages.KEYCODE_DPAD_DOWN, dispatcher));
        binding.btnDpadLeft.setOnTouchListener(new DpadHoldListener(RemoteMessages.KEYCODE_DPAD_LEFT, dispatcher));
        binding.btnDpadRight.setOnTouchListener(new DpadHoldListener(RemoteMessages.KEYCODE_DPAD_RIGHT, dispatcher));
        binding.btnDpadCenter.setOnTouchListener(new DpadHoldListener(RemoteMessages.KEYCODE_DPAD_CENTER, dispatcher));

        bindShortButton(binding.btnBack, RemoteMessages.KEYCODE_BACK);
        bindShortButton(binding.btnHome, RemoteMessages.KEYCODE_HOME);
        bindShortButton(binding.btnSearch, RemoteMessages.KEYCODE_SEARCH);
        bindMicButton();
        binding.btnGridKeyboard.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            openImeInputDialog();
        });
        bindShortButton(binding.btnPower, RemoteMessages.KEYCODE_POWER);
        bindShortButton(binding.btnRewind, RemoteMessages.KEYCODE_MEDIA_REWIND);
        bindShortButton(binding.btnPlayPause, RemoteMessages.KEYCODE_MEDIA_PLAY_PAUSE);
        bindShortButton(binding.btnFastForward, RemoteMessages.KEYCODE_MEDIA_FAST_FORWARD);
        binding.btnVolDown.setOnTouchListener(new DpadHoldListener(RemoteMessages.KEYCODE_VOLUME_DOWN, dispatcher));
        binding.btnMute.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (lastKnownVolMax > 0) {
                updateVolumeRocker(lastKnownVolLevel, lastKnownVolMax, !lastKnownVolMuted);
            }
            dispatchKey(RemoteMessages.KEYCODE_VOLUME_MUTE, RemoteMessages.DIRECTION_SHORT);
        });
        binding.btnVolUp.setOnTouchListener(new DpadHoldListener(RemoteMessages.KEYCODE_VOLUME_UP, dispatcher));
    }

    @SuppressLint("ClickableViewAccessibility")
    private void bindMicButton() {
        final long holdThresholdMs = 400L;
        final long[] downTimeMs = { 0L };
        final boolean[] startedOnDown = { false };

        binding.btnMic.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    downTimeMs[0] = SystemClock.elapsedRealtime();
                    if (!voiceStreamingActive) {
                        startedOnDown[0] = true;
                        startVoiceStreamingUi();
                    } else {
                        startedOnDown[0] = false;
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    long heldMs = SystemClock.elapsedRealtime() - downTimeMs[0];
                    if (!startedOnDown[0] || (heldMs >= holdThresholdMs && voiceStreamingActive)) {
                        stopVoiceStreamingUi();
                    }
                    startedOnDown[0] = false;
                    return true;
                default:
                    return false;
            }
        });
    }

    private void startVoiceStreamingUi() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.voice_mic_permission_required, Toast.LENGTH_SHORT).show();
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) {
            openTvsManager();
            return;
        }
        binding.btnMic.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        setMicButtonActive(true);
        RemoteSession session = app.getSessionPool().getOrCreateSession(active);
        voiceStreamer.start(session, new RemoteVoiceStreamer.Listener() {
            @Override
            public void onVoiceStopped() {
                setMicButtonActive(false);
            }

            @Override
            public void onVoiceError(int errorResId) {
                setMicButtonActive(false);
                Toast.makeText(MainActivity.this, errorResId, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void setMicButtonActive(boolean active) {
        voiceStreamingActive = active;
        if (binding == null) {
            return;
        }
        int tintColor = ContextCompat.getColor(this,
                active ? R.color.ch_status_offline : R.color.ch_text_primary);
        binding.btnMic.setIconTint(ColorStateList.valueOf(tintColor));
    }

    private void stopVoiceStreamingUi() {
        voiceStreamer.stop();
        setMicButtonActive(false);
    }

    private void applyInitialPadMode() {
        boolean startTouchpad = PadSizePrefs.resolveInitialTouchpad(padSizeConfig);
        suppressPadPersist = true;
        binding.togglePadMode.check(startTouchpad ? R.id.btnModeTouchpad : R.id.btnModeDpad);
        suppressPadPersist = false;
    }

    private void switchPadProgrammatically(int checkedId) {
        suppressPadPersist = true;
        binding.togglePadMode.check(checkedId);
        suppressPadPersist = false;
    }

    private void openPadSizeSheet() {
        PadSizeBottomSheet sheet = PadSizeBottomSheet.newInstance(touchpadMode);
        sheet.setListener(new PadSizeBottomSheet.Listener() {
            @Override
            public void onPadSizesChanged(PadSizePrefs.Config config) {
                padSizeConfig = config;
                applyPadSizes(config);
                applyButtonLayout(config);
            }

            @Override
            public void onPreviewTargetSelected(boolean touchpad) {
                if (touchpad && !touchpadMode) {
                    binding.togglePadMode.check(R.id.btnModeTouchpad);
                } else if (!touchpad && touchpadMode) {
                    binding.togglePadMode.check(R.id.btnModeDpad);
                }
            }
        });
        sheet.show(getSupportFragmentManager(), "pad_size");
    }

    private void applyPadSizes(PadSizePrefs.Config cfg) {
        if (cfg == null) return;
        int availWidth = binding.padStage.getWidth();
        if (availWidth <= 0) {
            availWidth = getResources().getDisplayMetrics().widthPixels - dpToPx(32);
        }

        int tpHeightPx = dpToPx(cfg.touchpadHeightDp);
        int tpWidthPx = cfg.touchpadCustomWidth
                ? Math.round(availWidth * (cfg.touchpadWidthPercent / 100f))
                : ViewGroup.LayoutParams.MATCH_PARENT;
        ViewGroup.LayoutParams tpLp = binding.containerTouchpad.getLayoutParams();
        tpLp.width = tpWidthPx;
        tpLp.height = tpHeightPx;
        binding.containerTouchpad.setLayoutParams(tpLp);

        int dpadHeightPx = dpToPx(cfg.dpadHeightDp);
        int dpadWidthPx = cfg.dpadCustomWidth
                ? Math.round(availWidth * (cfg.dpadWidthPercent / 100f))
                : Math.min(dpadHeightPx, availWidth);
        ViewGroup.LayoutParams dpadLp = binding.containerDpad.getLayoutParams();
        dpadLp.width = dpadWidthPx;
        dpadLp.height = dpadHeightPx;
        binding.containerDpad.setLayoutParams(dpadLp);

        int minSide = Math.min(dpadWidthPx, dpadHeightPx);
        int centerSize = Math.max(dpToPx(60), Math.min(dpToPx(108), Math.round(minSide * 0.36f)));
        setViewSize(binding.btnDpadCenter, centerSize, centerSize);

        int vBtnW = Math.round(dpadWidthPx * 0.32f);
        int vBtnH = Math.round(dpadHeightPx * 0.27f);
        setViewSize(binding.btnDpadUp, vBtnW, vBtnH);
        setViewSize(binding.btnDpadDown, vBtnW, vBtnH);

        int hBtnW = Math.round(dpadWidthPx * 0.27f);
        int hBtnH = Math.round(dpadHeightPx * 0.32f);
        setViewSize(binding.btnDpadLeft, hBtnW, hBtnH);
        setViewSize(binding.btnDpadRight, hBtnW, hBtnH);
    }

    private void setViewSize(View view, int widthPx, int heightPx) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp.width != widthPx || lp.height != heightPx) {
            lp.width = widthPx;
            lp.height = heightPx;
            view.setLayoutParams(lp);
        }
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private void applyButtonLayout(PadSizePrefs.Config cfg) {
        if (cfg == null) return;
        binding.containerControlCluster.removeAllViews();
        LinearLayout.LayoutParams gridLp = (LinearLayout.LayoutParams) binding.containerButtonsGrid.getLayoutParams();
        LinearLayout.LayoutParams volLp = (LinearLayout.LayoutParams) binding.cardVolumeRocker.getLayoutParams();
        int gap = dpToPx(12);
        if (cfg.volumeOnRight) {
            gridLp.setMarginStart(0);
            gridLp.setMarginEnd(gap);
            volLp.setMarginStart(0);
            volLp.setMarginEnd(0);
            binding.containerControlCluster.addView(binding.containerButtonsGrid, gridLp);
            binding.containerControlCluster.addView(binding.cardVolumeRocker, volLp);
        } else {
            volLp.setMarginStart(0);
            volLp.setMarginEnd(0);
            gridLp.setMarginStart(gap);
            gridLp.setMarginEnd(0);
            binding.containerControlCluster.addView(binding.cardVolumeRocker, volLp);
            binding.containerControlCluster.addView(binding.containerButtonsGrid, gridLp);
        }

        binding.rowButtons1.removeAllViews();
        binding.rowButtons2.removeAllViews();
        int btnHeight = dpToPx(58);
        int btnGap = dpToPx(8);
        List<View> visible = new java.util.ArrayList<>();
        for (String key : cfg.buttonOrder) {
            if (cfg.hiddenButtons != null && cfg.hiddenButtons.contains(key)) {
                continue;
            }
            View btn = resolveRemoteButton(key);
            if (btn != null) {
                visible.add(btn);
            }
        }
        int row1Count = visible.size() <= 8 ? 4 : (visible.size() + 1) / 2;
        for (int i = 0; i < visible.size(); i++) {
            View btn = visible.get(i);
            boolean inRow1 = i < row1Count;
            LinearLayout row = inRow1 ? binding.rowButtons1 : binding.rowButtons2;
            int colIdx = inRow1 ? i : (i - row1Count);
            int rowSize = inRow1 ? Math.min(row1Count, visible.size()) : (visible.size() - row1Count);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, btnHeight, 1f);
            lp.setMarginEnd((colIdx < rowSize - 1) ? btnGap : 0);
            row.addView(btn, lp);
        }
        binding.rowButtons2.setVisibility(visible.size() > row1Count ? View.VISIBLE : View.GONE);
    }

    private View resolveRemoteButton(String key) {
        switch (key) {
            case PadSizePrefs.BTN_BACK: return binding.btnBack;
            case PadSizePrefs.BTN_HOME: return binding.btnHome;
            case PadSizePrefs.BTN_SEARCH: return binding.btnSearch;
            case PadSizePrefs.BTN_MIC: return binding.btnMic;
            case PadSizePrefs.BTN_KEYBOARD: return binding.btnGridKeyboard;
            case PadSizePrefs.BTN_POWER: return binding.btnPower;
            case PadSizePrefs.BTN_REWIND: return binding.btnRewind;
            case PadSizePrefs.BTN_PLAY_PAUSE: return binding.btnPlayPause;
            case PadSizePrefs.BTN_FAST_FORWARD: return binding.btnFastForward;
            case PadSizePrefs.BTN_MUTE: return binding.btnMute;
            default: return null;
        }
    }

    private static void setMarqueeText(android.widget.TextView tv, CharSequence text) {
        String next = text != null ? text.toString() : "";
        if (!next.contentEquals(tv.getText())) {
            tv.setText(next);
        }
        if (!tv.isSelected()) {
            tv.setSelected(true);
        }
    }

    private void updateVolumeRocker(int level, int max, boolean muted) {
        lastKnownVolLevel = level;
        lastKnownVolMax = max;
        lastKnownVolMuted = muted;
        binding.volumeLevelFillView.setVolume(level, max, muted);
        if (muted) {
            binding.tvVolumeRockerValue.setText(R.string.vol_rocker_muted);
        } else if (max > 0 && level >= 0) {
            binding.tvVolumeRockerValue.setText(String.valueOf(level));
        } else {
            binding.tvVolumeRockerValue.setText(R.string.vol_rocker_empty);
        }
        binding.btnMute.setIconTint(ColorStateList.valueOf(ContextCompat.getColor(
                this, muted ? R.color.ch_status_offline : R.color.ch_text_primary)));
    }

    private void bindShortButton(View view, int keyCode) {
        view.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            dispatchKey(keyCode, RemoteMessages.DIRECTION_SHORT);
        });
    }

    private void setupShortcuts() {
        shortcutAdapter = new AppShortcutAdapter(new AppShortcutAdapter.Listener() {
            @Override
            public void onLaunch(AppShortcut shortcut) {
                launchAppShortcut(shortcut);
            }

            @Override
            public void onEdit(AppShortcut shortcut) {
                openShortcutEditor(shortcut);
            }
        });
        binding.rvAppShortcuts.setLayoutManager(
                new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        binding.rvAppShortcuts.setAdapter(shortcutAdapter);
        shortcutAdapter.submitList(app.getProfileStore().getShortcuts());
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (previewExpanded) {
                    binding.btnTogglePreview.performClick();
                    return;
                }
                if (mouseMode) {
                    switchPadProgrammatically(R.id.btnModeTouchpad);
                    return;
                }
                boolean defaultTouchpad = PadSizePrefs.resolveInitialTouchpad(padSizeConfig);
                if (touchpadMode && !defaultTouchpad) {
                    switchPadProgrammatically(R.id.btnModeDpad);
                    return;
                }
                if (!touchpadMode && defaultTouchpad) {
                    switchPadProgrammatically(R.id.btnModeTouchpad);
                    return;
                }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });
    }

    private void pollCompanionStatus() {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) {
            applyCompanionDisconnected();
            updateFindRemoteButton(null);
            return;
        }
        pollActiveOmniStateIfDue(active);
        if (companionStatusInFlight) {
            return;
        }
        companionStatusInFlight = true;
        String targetHost = active.getHost();
        companionStatusExecutor.execute(() -> {
            try {
                CompanionClient.CompanionStatus status = app.getCompanionClient().fetchStatus(targetHost);
                mainHandler.post(() -> {
                    companionStatusInFlight = false;
                    if (!companionActivityActive) return;
                    TvProfile current = app.getProfileStore().getTvById(activeTvId);
                    if (current != null && targetHost.equals(current.getHost())) {
                        companionConsecutiveFailures = 0;
                        lastCompanionSuccessMs = SystemClock.elapsedRealtime();
                        applyCompanionStatus(current, status);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    companionStatusInFlight = false;
                    if (!companionActivityActive) return;
                    TvProfile current = app.getProfileStore().getTvById(activeTvId);
                    if (current != null && targetHost.equals(current.getHost())) {
                        companionConsecutiveFailures++;
                        long elapsedSinceOk = SystemClock.elapsedRealtime() - lastCompanionSuccessMs;
                        if (companionReachable && companionConsecutiveFailures >= 6 && elapsedSinceOk >= 18000L) {
                            applyCompanionDisconnected();
                        }
                    }
                });
            }
        });
    }

    private void pollScreenPreview() {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null || previewInFlight) return;
        previewInFlight = true;
        String targetHost = active.getHost();
        companionExecutor.execute(() -> {
            try {
                byte[] jpeg = app.getCompanionClient().fetchScreenJpeg(targetHost);
                Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (bmp != null) {
                    mainHandler.post(() -> {
                        if (companionActivityActive && previewExpanded) {
                            binding.ivScreenPreview.setImageBitmap(bmp);
                        }
                    });
                }
            } catch (Exception ignored) {
            } finally {
                previewInFlight = false;
            }
        });
    }

    private void applyCompanionDisconnected() {
        companionReachable = false;
        companionAccessibilityEnabled = false;
        latestMediaVideoId = "";
        latestMediaTitle = "";
        latestMediaChannel = "";
        latestForegroundPackage = "";
        latestMediaPackage = "";
        binding.cardCompanionHub.setVisibility(View.GONE);
        binding.btnYoutubeQueue.setVisibility(View.GONE);
        binding.btnModeMouse.setEnabled(false);
        binding.btnModeMouse.setAlpha(0.45f);
        if (mouseMode) {
            switchPadProgrammatically(PadSizePrefs.resolveInitialTouchpad(padSizeConfig)
                    ? R.id.btnModeTouchpad
                    : R.id.btnModeDpad);
        }
    }

    private void applyCompanionStatus(TvProfile tv, CompanionClient.CompanionStatus st) {
        companionReachable = true;
        companionAccessibilityEnabled = st.accessibilityEnabled;
        binding.cardCompanionHub.setVisibility(View.VISIBLE);
        binding.btnModeMouse.setEnabled(st.accessibilityEnabled);
        binding.btnModeMouse.setAlpha(st.accessibilityEnabled ? 1.0f : 0.45f);
        binding.btnTogglePreview.setVisibility(st.screenPreviewAvailable ? View.VISIBLE : View.GONE);

        if (st.volumeMax > 0) {
            binding.seekVolume.setMax(st.volumeMax);
            if (!userDraggingVolume) {
                binding.seekVolume.setProgress(st.volumeLevel);
            }
            updateVolumeRocker(st.volumeLevel, st.volumeMax, st.volumeMuted);
        }

        CompanionClient.MediaInfo media = st.media;
        String rawVideoId = media != null
                ? com.nitsutech.casthub.companion.YoutubeTitleResolver.extractValidVideoId(media.videoId)
                : "";
        String sanitizedTitle = media != null
                ? com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(media.title)
                : "";
        String sanitizedSubtitle = media != null
                ? com.nitsutech.casthub.companion.YoutubeTitleResolver.sanitizeTitle(media.subtitle)
                : "";
        if (sanitizedTitle.isEmpty() && !rawVideoId.isEmpty()) {
            com.nitsutech.casthub.companion.YoutubeTitleResolver.ResolvedMeta cachedMeta =
                    com.nitsutech.casthub.companion.YoutubeTitleResolver.getCached(rawVideoId);
            if (cachedMeta != null && !com.nitsutech.casthub.companion.YoutubeTitleResolver.isPlaceholderTitle(cachedMeta.title)) {
                sanitizedTitle = cachedMeta.title;
                if (sanitizedSubtitle.isEmpty() && !cachedMeta.author.isEmpty()) {
                    sanitizedSubtitle = cachedMeta.author;
                }
            } else {
                final String targetVid = rawVideoId;
                final String targetTvId = tv.getId();
                com.nitsutech.casthub.companion.YoutubeTitleResolver.resolveAsync(targetVid, (vid, resolved) ->
                        mainHandler.post(() -> {
                            if (!companionActivityActive || resolved == null
                                    || com.nitsutech.casthub.companion.YoutubeTitleResolver.isPlaceholderTitle(resolved.title)) {
                                return;
                            }
                            TvProfile currentTv = app.getProfileStore().getTvById(activeTvId);
                            if (currentTv == null || !targetTvId.equals(currentTv.getId())
                                    || !vid.equals(latestMediaVideoId)) {
                                return;
                            }
                            latestMediaTitle = resolved.title;
                            if (latestMediaChannel.isEmpty() && !resolved.author.isEmpty()) {
                                latestMediaChannel = resolved.author;
                            }
                            setMarqueeText(binding.tvMediaTitle, resolved.title);
                            if (media != null) {
                                media.title = resolved.title;
                                if (media.subtitle == null || media.subtitle.isEmpty()) {
                                    media.subtitle = latestMediaChannel;
                                }
                            }
                            androidx.fragment.app.Fragment qf = getSupportFragmentManager().findFragmentByTag("youtube_queue");
                            if (qf instanceof YoutubeQueueBottomSheet) {
                                ((YoutubeQueueBottomSheet) qf).onLiveMediaChanged(
                                        latestMediaVideoId, latestMediaTitle, latestMediaChannel);
                            }
                            String resolvedSig = currentTv.getId() + "|" + st.volumeLevel + "/" + st.volumeMax
                                    + "|" + st.volumeMuted + "|" + vid + "|" + resolved.title + "|" + (media != null ? media.state : "");
                            if (!resolvedSig.equals(lastWatchStateSignature)) {
                                lastWatchStateSignature = resolvedSig;
                                WearDataSyncManager.pushLiveStateToWatch(
                                        this, currentTv, app.getSessionPool().getState(currentTv.getId()), st, latestActiveOmniState);
                            }
                        }));
            }
        }
        if (media != null) {
            media.videoId = rawVideoId;
            media.title = sanitizedTitle;
            media.subtitle = sanitizedSubtitle;
        }
        latestMediaVideoId = rawVideoId;
        latestMediaTitle = sanitizedTitle;
        latestMediaChannel = sanitizedSubtitle;
        latestForegroundPackage = st.foregroundPackage != null ? st.foregroundPackage : "";
        latestMediaPackage = media != null && media.packageName != null ? media.packageName : "";
        com.nitsutech.casthub.companion.YoutubeQueueCache.onCompanionPackagesObserved(
                this, tv.getId(), latestForegroundPackage, latestMediaPackage);
        boolean queueAppActive = isYoutubeOrSmartTubePackage(st.foregroundPackage)
                || (media != null && isYoutubeOrSmartTubePackage(media.packageName));
        binding.btnYoutubeQueue.setVisibility(queueAppActive ? View.VISIBLE : View.GONE);
        if (queueAppActive) {
            androidx.fragment.app.Fragment qf = getSupportFragmentManager().findFragmentByTag("youtube_queue");
            if (qf instanceof YoutubeQueueBottomSheet) {
                ((YoutubeQueueBottomSheet) qf).onLiveMediaChanged(
                        latestMediaVideoId, latestMediaTitle, latestMediaChannel);
            }
        }
        boolean hasMedia = media != null && (!sanitizedTitle.isEmpty() || !rawVideoId.isEmpty());
        if (hasMedia) {
            String displayTitle = !sanitizedTitle.isEmpty()
                    ? sanitizedTitle
                    : (!media.appLabel.isEmpty()
                            ? media.appLabel
                            : (st.foregroundLabel != null ? st.foregroundLabel : ""));
            setMarqueeText(binding.tvMediaTitle, displayTitle);
            String sub = !sanitizedSubtitle.isEmpty() ? sanitizedSubtitle : media.appLabel;
            if (!media.state.isEmpty() && !"NONE".equals(media.state)) {
                sub = (sub.isEmpty() ? "" : sub + " • ") + media.state;
            }
            setMarqueeText(binding.tvMediaSubtitle, sub);
            if (media.durationMs > 0) {
                binding.seekMediaProgress.setVisibility(View.VISIBLE);
                binding.seekMediaProgress.setMax((int) media.durationMs);
                if (!userDraggingMedia) {
                    binding.seekMediaProgress.setProgress((int) Math.min(media.positionMs, media.durationMs));
                }
            } else {
                binding.seekMediaProgress.setVisibility(View.GONE);
            }
            String artKey = !rawVideoId.isEmpty()
                    ? (media.packageName + "|vid:" + rawVideoId)
                    : (media.packageName + "|" + sanitizedTitle);
            if (media.hasArtwork && !artKey.equals(lastArtKey)) {
                lastArtKey = artKey;
                loadArtwork(tv.getHost());
            } else if (!media.hasArtwork) {
                binding.ivMediaArt.setImageResource(R.drawable.ic_tv);
            }
        } else {
            lastArtKey = "";
            binding.seekMediaProgress.setVisibility(View.GONE);
            binding.ivMediaArt.setImageResource(R.drawable.ic_tv);
            if (st.foregroundLabel != null && !st.foregroundLabel.isEmpty()) {
                setMarqueeText(binding.tvMediaTitle, st.foregroundLabel);
            } else {
                setMarqueeText(binding.tvMediaTitle, getString(R.string.companion_now_playing_idle));
            }
            setMarqueeText(binding.tvMediaSubtitle, getString(R.string.companion_now_playing_sub));
        }

        if (st.foregroundPackage != null && !st.foregroundPackage.isEmpty()) {
            binding.layoutTelemetryRow.setVisibility(View.VISIBLE);
            binding.tvTelemetryApp.setVisibility(View.VISIBLE);
            binding.tvTelemetryApp.setText(getString(
                    R.string.telemetry_app_prefix,
                    st.foregroundLabel != null && !st.foregroundLabel.isEmpty()
                            ? st.foregroundLabel
                            : friendlyAppName(st.foregroundPackage)));
        }

        String mediaKey = media != null ? (rawVideoId + "|" + sanitizedTitle + "|" + media.state) : "";
        String sig = tv.getId() + "|" + st.volumeLevel + "/" + st.volumeMax + "|" + st.volumeMuted + "|" + mediaKey;
        if (!sig.equals(lastWatchStateSignature)) {
            lastWatchStateSignature = sig;
            WearDataSyncManager.pushLiveStateToWatch(
                    this, tv, app.getSessionPool().getState(tv.getId()), st, latestActiveOmniState);
        }
    }

    private static boolean isOfficialYoutubePackage(String pkg) {
        return com.nitsutech.casthub.companion.YoutubeQueueClient.isOfficialYoutubePackage(pkg);
    }

    private static boolean isYoutubeOrSmartTubePackage(String pkg) {
        return com.nitsutech.casthub.companion.YoutubeQueueClient.isYoutubeOrSmartTubePackage(pkg);
    }

    private static boolean isSmartTubePackage(String pkg) {
        return com.nitsutech.casthub.companion.YoutubeQueueClient.isSmartTubePackage(pkg);
    }

    private void confirmAndOpenYoutubeQueue() {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) return;
        boolean smartTubeMode = isSmartTubePackage(latestForegroundPackage) || isSmartTubePackage(latestMediaPackage);
        String cacheKey = com.nitsutech.casthub.companion.YoutubeQueueCache.cacheKey(active.getId(), smartTubeMode);
        com.nitsutech.casthub.companion.YoutubeQueueCache.CachedQueue cached =
                com.nitsutech.casthub.companion.YoutubeQueueCache.load(this, cacheKey);
        String matchSig = !latestMediaVideoId.isEmpty() ? latestMediaVideoId : latestMediaTitle;
        boolean cacheUsable = cached != null && cached.items != null && !cached.items.isEmpty()
                && (matchSig.isEmpty()
                        || com.nitsutech.casthub.companion.YoutubeQueueCache.matchAndMarkCurrent(
                                cached.items, latestMediaVideoId, latestMediaTitle, latestMediaChannel) >= 0);

        boolean unlinkedSmartTube = smartTubeMode
                && com.nitsutech.casthub.companion.YoutubeQueueCache.getSmartTubeScreenId(this, active.getId()).isEmpty();
        boolean hasActiveSession = com.nitsutech.casthub.companion.YoutubeQueueCache.hasActiveSession(active.getId());
        boolean needsWarning = !cacheUsable
                && !unlinkedSmartTube
                && !hasActiveSession
                && com.nitsutech.casthub.companion.YoutubeQueueCache.willLikelyShowToast(this, active.getId());

        if (!needsWarning) {
            YoutubeQueueBottomSheet.newInstance(
                            active.getId(),
                            active.getHost(),
                            latestMediaVideoId,
                            latestMediaTitle,
                            latestMediaChannel,
                            !cacheUsable,
                            smartTubeMode)
                    .show(getSupportFragmentManager(), "youtube_queue");
            return;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.yt_queue_warn_title)
                .setMessage(R.string.yt_queue_warn_message)
                .setNegativeButton(R.string.pairing_cancel, null)
                .setPositiveButton(R.string.yt_queue_warn_confirm, (d, w) ->
                        YoutubeQueueBottomSheet.newInstance(
                                        active.getId(),
                                        active.getHost(),
                                        latestMediaVideoId,
                                        latestMediaTitle,
                                        latestMediaChannel,
                                        true,
                                        smartTubeMode)
                                .show(getSupportFragmentManager(), "youtube_queue"))
                .show();
    }

    private void pollActiveOmniStateIfDue(TvProfile active) {
        if (active == null || !active.hasOmniTvToken() || omniStateInFlight) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long intervalMs = (latestActiveOmniState != null && latestActiveOmniState.remoteFinderRinging)
                ? 2000L
                : OMNITV_POLL_MS;
        if (latestActiveOmniState != null && (now - lastOmniPollMs) < intervalMs) {
            return;
        }
        omniStateInFlight = true;
        String targetId = active.getId();
        String host = active.getEffectiveOmniTvHost();
        int port = active.getOmnitvPort();
        String token = active.getOmnitvToken();
        omniStatusExecutor.execute(() -> {
            try {
                OmniTvClient.OmniState flushed = app.getOmniTvClient().hasPendingActions(this, targetId)
                        ? app.getOmniTvClient().flushPendingActions(this, targetId, host, port, token)
                        : null;
                OmniTvClient.OmniState st = flushed != null
                        ? flushed
                        : app.getOmniTvClient().fetchState(host, port, token);
                mainHandler.post(() -> {
                    omniStateInFlight = false;
                    lastOmniPollMs = SystemClock.elapsedRealtime();
                    if (!companionActivityActive) return;
                    TvProfile current = app.getProfileStore().getTvById(activeTvId);
                    if (current == null || !targetId.equals(current.getId())) return;
                    omniConsecutiveFailures = 0;
                    latestActiveOmniState = st;
                    boolean supported = st != null && st.supportsRemoteFinder();
                    if (current.isRemoteFinderSupported() != supported) {
                        current.setRemoteFinderSupported(supported);
                        app.getProfileStore().upsertTv(current);
                    }
                    updateFindRemoteButton(current);
                    WearDataSyncManager.pushLiveStateToWatch(
                            this, current, app.getSessionPool().getState(current.getId()), null, st);
                });
            } catch (Exception ignored) {
                mainHandler.post(() -> {
                    omniStateInFlight = false;
                    lastOmniPollMs = SystemClock.elapsedRealtime();
                    TvProfile current = app.getProfileStore().getTvById(activeTvId);
                    if (current != null && targetId.equals(current.getId())) {
                        omniConsecutiveFailures++;
                        if (omniConsecutiveFailures >= 3) {
                            latestActiveOmniState = null;
                            WearDataSyncManager.markOmniUnreachable(targetId);
                            WearDataSyncManager.pushLiveStateToWatch(
                                    this, current, app.getSessionPool().getState(current.getId()), null, null);
                        }
                    }
                });
            }
        });
    }

    private void triggerFindMyRemote(boolean activate) {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null || !active.hasOmniTvToken()) {
            Toast.makeText(this, R.string.extra_msg_omni_required, Toast.LENGTH_SHORT).show();
            return;
        }
        String host = active.getEffectiveOmniTvHost();
        int port = active.getOmnitvPort();
        String token = active.getOmnitvToken();
        String action = activate ? "find_my_remote" : "stop_find_my_remote";
        commandExecutor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().sendAction(host, port, token, action);
                mainHandler.post(() -> {
                    latestActiveOmniState = st;
                    updateFindRemoteButton(active);
                    WearDataSyncManager.pushLiveStateToWatch(
                            this, active, app.getSessionPool().getState(active.getId()), null, st);
                    Toast.makeText(this,
                            activate ? R.string.msg_find_remote_ringing : R.string.msg_find_remote_stopped,
                            Toast.LENGTH_SHORT).show();
                });
            } catch (Exception ex) {
                mainHandler.post(() -> Toast.makeText(this,
                        getString(R.string.omnitv_status_unreachable, host, port),
                        Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void updateFindRemoteButton(TvProfile tv) {
        if (binding == null) return;
        boolean show = tv != null && (tv.isRemoteFinderSupported()
                || (latestActiveOmniState != null && latestActiveOmniState.supportsRemoteFinder()));
        binding.btnFindRemote.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        boolean ringing = latestActiveOmniState != null && latestActiveOmniState.remoteFinderRinging;
        binding.btnFindRemote.setIconResource(ringing ? R.drawable.ic_stop : R.drawable.ic_find_remote);
        binding.btnFindRemote.setContentDescription(getString(
                ringing ? R.string.cd_stop_find_remote : R.string.cd_find_remote));
        binding.btnFindRemote.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(
                this, ringing ? R.color.ch_primary_container : R.color.ch_surface_elevated)));
        binding.btnFindRemote.setIconTintResource(
                ringing ? R.color.ch_on_primary_container : R.color.ch_primary);
    }

    private void loadArtwork(String host) {
        companionExecutor.execute(() -> {
            try {
                byte[] jpeg = app.getCompanionClient().fetchArtworkJpeg(host);
                Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (bmp != null) {
                    mainHandler.post(() -> {
                        if (companionActivityActive) {
                            binding.ivMediaArt.setImageBitmap(bmp);
                        }
                    });
                }
            } catch (Exception ignored) {
            }
        });
    }

    private void sendCompanionMedia(String action, long posMs) {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) return;
        companionExecutor.execute(() -> {
            try {
                app.getCompanionClient().sendMediaControl(active.getHost(), action, posMs);
            } catch (Exception ignored) {
            }
        });
    }

    private void refreshTvChipsAndRestoreActive(boolean autoConnect) {
        List<TvProfile> saved = app.getProfileStore().getSavedTvs();
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        activeTvId = active != null ? active.getId() : null;

        binding.chipGroupTvs.setOnCheckedStateChangeListener(null);
        binding.chipGroupTvs.removeAllViews();

        for (TvProfile tv : saved) {
            Chip chip = new Chip(this);
            chip.setId(View.generateViewId());
            chip.setText(tv.getName());
            chip.setCheckable(true);
            chip.setCheckedIconVisible(false);
            chip.setChipBackgroundColor(ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.ch_surface_elevated)));
            chip.setChipStrokeColor(ColorStateList.valueOf(
                    ContextCompat.getColor(this,
                            tv.getId().equals(activeTvId) ? R.color.ch_primary : R.color.ch_outline)));
            chip.setChipStrokeWidth(getResources().getDisplayMetrics().density);
            chip.setTag(tv.getId());
            if (tv.getId().equals(activeTvId)) {
                chip.setChecked(true);
            }
            binding.chipGroupTvs.addView(chip);
        }

        Chip addChip = new Chip(this);
        addChip.setId(View.generateViewId());
        addChip.setText(R.string.chip_add_tv);
        addChip.setCheckable(false);
        addChip.setChipBackgroundColor(ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.ch_primary_container)));
        addChip.setTextColor(ContextCompat.getColor(this, R.color.ch_on_primary_container));
        addChip.setOnClickListener(v -> openTvsManager());
        binding.chipGroupTvs.addView(addChip);

        binding.chipGroupTvs.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty()) {
                return;
            }
            View selected = group.findViewById(checkedIds.get(0));
            if (selected != null && selected.getTag() instanceof String) {
                switchToTv((String) selected.getTag());
            }
        });

        if (active == null) {
            updateStatusUi(null, TvConnectionState.DISCONNECTED, TvLiveStatus.empty());
            applyCompanionDisconnected();
        } else {
            if (autoConnect) {
                app.getSessionPool().connectActiveTv(active);
            }
            updateStatusUi(active, app.getSessionPool().getState(active.getId()),
                    app.getSessionPool().getLiveStatus(active.getId()));
            pollCompanionStatus();
        }
        WearDataSyncManager.syncToWatch(this, app.getProfileStore(), app.getCertificateManager(), null);
    }

    private void switchToTv(String tvId) {
        if (tvId.equals(activeTvId)) {
            return;
        }
        TvProfile target = app.getProfileStore().getTvById(tvId);
        if (target == null) {
            return;
        }
        activeTvId = tvId;
        lastArtKey = "";
        companionConsecutiveFailures = 0;
        lastCompanionSuccessMs = 0L;
        companionStatusInFlight = false;
        omniStateInFlight = false;
        lastOmniPollMs = 0L;
        omniConsecutiveFailures = 0;
        latestActiveOmniState = null;
        app.getProfileStore().setLastActiveTvId(tvId);
        app.getSessionPool().connectActiveTv(target);
        refreshTvChipStrokes();
        updateVolumeRocker(-1, 0, false);
        updateStatusUi(target, app.getSessionPool().getState(tvId),
                app.getSessionPool().getLiveStatus(tvId));
        applyCompanionDisconnected();
        pollCompanionStatus();
        WearDataSyncManager.syncToWatch(this, app.getProfileStore(), app.getCertificateManager(), null);
    }

    private void refreshTvChipStrokes() {
        for (int i = 0; i < binding.chipGroupTvs.getChildCount(); i++) {
            View child = binding.chipGroupTvs.getChildAt(i);
            if (child instanceof Chip && child.getTag() instanceof String) {
                Chip chip = (Chip) child;
                boolean isActive = child.getTag().equals(activeTvId);
                chip.setChecked(isActive);
                chip.setChipStrokeColor(ColorStateList.valueOf(ContextCompat.getColor(
                        this, isActive ? R.color.ch_primary : R.color.ch_outline)));
            }
        }
    }

    private void dispatchKey(int keyCode, int direction) {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) {
            openTvsManager();
            return;
        }
        if ((keyCode == RemoteMessages.KEYCODE_VOLUME_UP || keyCode == RemoteMessages.KEYCODE_VOLUME_DOWN)
                && direction != RemoteMessages.DIRECTION_END_LONG) {
            if (lastKnownVolMax > 0 && lastKnownVolLevel >= 0) {
                int delta = keyCode == RemoteMessages.KEYCODE_VOLUME_UP ? 1 : -1;
                int next = Math.max(0, Math.min(lastKnownVolMax, lastKnownVolLevel + delta));
                updateVolumeRocker(next, lastKnownVolMax, false);
            }
            mainHandler.postDelayed(this::pollCompanionStatus, 450L);
        }
        RemoteSession session = app.getSessionPool().getOrCreateSession(active);
        commandExecutor.execute(() -> session.sendKey(keyCode, direction));
    }

    private void launchAppShortcut(AppShortcut shortcut) {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) {
            openTvsManager();
            return;
        }
        String link = shortcut.getAppLink();
        Toast.makeText(this, getString(R.string.msg_launched_app, shortcut.getLabel()),
                Toast.LENGTH_SHORT).show();
        if (link != null && link.startsWith("market://launch?id=")) {
            String pkg = link.substring("market://launch?id=".length());
            companionExecutor.execute(() -> {
                boolean launched = false;
                try {
                    launched = app.getCompanionClient().launchApp(active.getHost(), pkg);
                } catch (Exception ignored) {
                }
                if (!launched && active.hasOmniTvToken()) {
                    try {
                        com.google.gson.JsonObject extras = new com.google.gson.JsonObject();
                        extras.addProperty("packageName", pkg);
                        app.getOmniTvClient().sendAction(
                                active.getEffectiveOmniTvHost(),
                                active.getOmnitvPort(),
                                active.getOmnitvToken(),
                                "launch_app",
                                extras);
                        launched = true;
                    } catch (Exception ignored) {
                    }
                }
                if (!launched) {
                    commandExecutor.execute(() ->
                            app.getSessionPool().getOrCreateSession(active).launchApp(link));
                }
            });
            return;
        }
        RemoteSession session = app.getSessionPool().getOrCreateSession(active);
        commandExecutor.execute(() -> session.launchApp(link));
    }

    private void openTvsManager() {
        TvsManagerBottomSheet sheet = new TvsManagerBottomSheet();
        sheet.setListener(newlyPaired -> {
            if (newlyPaired != null) {
                activeTvId = newlyPaired.getId();
                app.getProfileStore().setLastActiveTvId(activeTvId);
            }
            refreshTvChipsAndRestoreActive(true);
        });
        sheet.show(getSupportFragmentManager(), "tvs_manager");
    }

    private void openImeInputDialog() {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) {
            openTvsManager();
            return;
        }
        RemoteSession session = app.getSessionPool().getOrCreateSession(active);
        if (!session.isConnected()) {
            commandExecutor.execute(() -> session.ensureConnected(2500L));
        }

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_ime_input, null);
        ImageButton btnClose = view.findViewById(R.id.btnCloseIme);
        EditText et = view.findViewById(R.id.etImeText);
        boolean activeImeOnOpen = session.hasActiveImeField();
        String currentImeText = activeImeOnOpen ? session.getImeFieldValue() : "";
        et.setText(currentImeText);
        et.setSelection(et.length());
        String currentApp = session.getLiveStatus().getCurrentAppPackage();
        boolean youtubeTextField = isYoutubeOrSmartTubePackage(currentApp)
                || isYoutubeOrSmartTubePackage(latestForegroundPackage);
        int defaultEditorAction = youtubeTextField
                ? EditorInfo.IME_ACTION_SEARCH : EditorInfo.IME_ACTION_DONE;
        et.setImeOptions(defaultEditorAction);

        Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.setContentView(view);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }

        final String[] lastSentText = { currentImeText };
        final String[] lastFallbackText = { currentImeText };
        final java.util.concurrent.atomic.AtomicReference<String> pendingSetText =
                new java.util.concurrent.atomic.AtomicReference<>(null);
        final java.util.concurrent.atomic.AtomicBoolean setTextInFlight =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        et.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String text = s != null ? s.toString() : "";
                String prev = lastSentText[0];
                if (text.equals(prev)) {
                    return;
                }
                String currentApp = session.getLiveStatus().getCurrentAppPackage();
                boolean youtubeTextField = isYoutubeOrSmartTubePackage(currentApp)
                        || isYoutubeOrSmartTubePackage(latestForegroundPackage);
                System.out.println("CastHubIME route app=" + currentApp
                        + " companion=" + companionReachable
                        + " a11y=" + companionAccessibilityEnabled
                        + " youtubeField=" + youtubeTextField);
                if (companionReachable && companionAccessibilityEnabled && !youtubeTextField) {
                    lastSentText[0] = text;
                    pendingSetText.set(text);
                    if (setTextInFlight.compareAndSet(false, true)) {
                        commandExecutor.execute(() -> {
                            try {
                                String next;
                                while ((next = pendingSetText.getAndSet(null)) != null) {
                                    boolean applied = false;
                                    try {
                                        applied = app.getCompanionClient().injectText(active.getHost(), next);
                                    } catch (Exception ignored) {
                                    }
                                    if (!applied) {
                                        sendTextDiffCompat(session, lastFallbackText[0], next);
                                    }
                                    lastFallbackText[0] = next;
                                }
                            } finally {
                                setTextInFlight.set(false);
                                String retry = pendingSetText.getAndSet(null);
                                if (retry != null) {
                                    boolean applied = false;
                                    try {
                                        applied = app.getCompanionClient().injectText(active.getHost(), retry);
                                    } catch (Exception ignored) {
                                    }
                                    if (!applied) {
                                        sendTextDiffCompat(session, lastFallbackText[0], retry);
                                    }
                                    lastFallbackText[0] = retry;
                                }
                            }
                        });
                    }
                    return;
                }

                lastSentText[0] = text;
                commandExecutor.execute(() -> {
                    sendTextDiffCompat(session, lastFallbackText[0], text);
                    lastFallbackText[0] = text;
                });
            }
        });

        Runnable deleteOneRemoteCharacter = () -> commandExecutor.execute(() ->
                session.sendShortKey(RemoteMessages.KEYCODE_DEL));
        ((RemoteImeEditText) et).setEmptyBackspaceListener(deleteOneRemoteCharacter);
        et.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode != KeyEvent.KEYCODE_DEL || et.length() != 0) {
                return false;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                deleteOneRemoteCharacter.run();
            }
            return true;
        });

        et.setOnEditorActionListener((v, actionId, event) -> {
            boolean enterPressed = event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (enterPressed
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEND) {
                int editorAction = actionId != EditorInfo.IME_ACTION_UNSPECIFIED
                        ? actionId : defaultEditorAction;
                System.out.println("CastHubIME send editor action=" + editorAction
                        + " youtubeField=" + youtubeTextField + " event=" + (event != null));
                commandExecutor.execute(() -> {
                    String livePkg = session.getLiveStatus().getCurrentAppPackage();
                    String effectivePkg = (livePkg != null && !livePkg.isEmpty())
                            ? livePkg : latestForegroundPackage;
                    boolean officialYoutube = isOfficialYoutubePackage(effectivePkg);
                    session.submitEditorActionCompat(editorAction, officialYoutube);
                });
                dialog.dismiss();
                return true;
            }
            return false;
        });

        btnClose.setOnClickListener(v -> dialog.dismiss());
        dialog.setOnShowListener(d -> {
            et.requestFocus();
            et.post(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
                }
            });
        });

        dialog.show();
    }

    private static void sendTextDiffCompat(RemoteSession session, String prev, String next) {
        String safePrev = prev != null ? prev : "";
        String safeNext = next != null ? next : "";
        if (safePrev.equals(safeNext)) {
            return;
        }
        int prevLen = safePrev.length();
        int minLen = Math.min(prevLen, safeNext.length());
        int prefix = 0;
        while (prefix < minLen && safePrev.charAt(prefix) == safeNext.charAt(prefix)) {
            prefix++;
        }
        int deleteCount = prevLen - prefix;
        String inserted = safeNext.substring(prefix);
        if (!session.hasActiveImeField()) {
            session.sendDeletesCompat(deleteCount);
            if (!inserted.isEmpty()) {
                session.sendTextAsKeyEvents(inserted);
            }
            return;
        }
        int counterBefore = session.getImeFieldCounter();
        session.sendDeletesCompat(deleteCount);
        if (deleteCount > 0 && session.hasActiveImeField()) {
            session.waitForImeCounterChange(counterBefore, 200L);
        }
        if (!inserted.isEmpty()) {
            int cBefore = session.getImeFieldCounter();
            session.sendText(inserted);
            if (session.hasActiveImeField()) {
                session.waitForImeCounterChange(cBefore, 120L);
            }
        }
    }

    private void openShortcutEditor(AppShortcut existing) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_shortcut, null);
        TextInputLayout tilLabel = view.findViewById(R.id.tilShortcutLabel);
        TextInputLayout tilLink = view.findViewById(R.id.tilShortcutLink);
        TextInputEditText etLabel = view.findViewById(R.id.etShortcutLabel);
        TextInputEditText etLink = view.findViewById(R.id.etShortcutLink);

        if (existing != null) {
            etLabel.setText(existing.getLabel());
            etLink.setText(existing.getAppLink());
        }

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(existing == null ? R.string.shortcut_add_title : R.string.shortcut_edit_title)
                .setView(view)
                .setNegativeButton(R.string.pairing_cancel, null)
                .setPositiveButton(R.string.action_save, null);

        if (existing != null) {
            builder.setNeutralButton(R.string.action_delete, (d, w) -> {
                app.getProfileStore().deleteShortcut(existing.getId());
                shortcutAdapter.submitList(app.getProfileStore().getShortcuts());
            });
        }

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String label = etLabel.getText() != null ? etLabel.getText().toString().trim() : "";
            String link = etLink.getText() != null ? etLink.getText().toString().trim() : "";
            if (label.isEmpty() || link.isEmpty()) {
                tilLabel.setError(label.isEmpty() ? getString(R.string.shortcut_err_empty) : null);
                tilLink.setError(link.isEmpty() ? getString(R.string.shortcut_err_empty) : null);
                return;
            }
            AppShortcut target = existing != null
                    ? new AppShortcut(existing.getId(), label, link, existing.getIconKey(), existing.isCustom())
                    : new AppShortcut(null, label, link, "custom", true);
            app.getProfileStore().upsertShortcut(target);
            shortcutAdapter.submitList(app.getProfileStore().getShortcuts());
            dialog.dismiss();
        }));
        dialog.show();
    }

    @Override
    public void onStateChanged(String tvId, TvConnectionState state, String errorMessage) {
        if (!tvId.equals(activeTvId)) {
            return;
        }
        runOnUiThread(() -> {
            TvProfile active = app.getProfileStore().getTvById(activeTvId);
            updateStatusUi(active, state, app.getSessionPool().getLiveStatus(tvId));
        });
    }

    @Override
    public void onLiveStatusChanged(String tvId, TvLiveStatus status) {
        if (!tvId.equals(activeTvId)) {
            return;
        }
        runOnUiThread(() -> {
            TvProfile active = app.getProfileStore().getTvById(activeTvId);
            updateStatusUi(active, app.getSessionPool().getState(tvId), status);
        });
    }

    private void updateStatusUi(TvProfile tv, TvConnectionState state, TvLiveStatus liveStatus) {
        if (tv == null) {
            binding.tvActiveName.setText(R.string.status_no_tv_selected);
            binding.tvActiveSubtitle.setText(R.string.status_no_tv_hint);
            setStatusDotColor(R.color.ch_status_muted);
            binding.btnStatusAction.setVisibility(View.GONE);
            binding.btnFindRemote.setVisibility(View.GONE);
            binding.layoutTelemetryRow.setVisibility(View.INVISIBLE);
            updateVolumeRocker(-1, 0, false);
            return;
        }
        updateFindRemoteButton(tv);

        binding.tvActiveName.setText(tv.getName());
        String stateText;
        @ColorRes int dotColor;
        switch (state) {
            case CONNECTED:
                stateText = getString(R.string.status_connected);
                dotColor = R.color.ch_status_connected;
                binding.btnStatusAction.setVisibility(View.GONE);
                break;
            case CONNECTING:
                stateText = getString(R.string.status_connecting);
                dotColor = R.color.ch_status_connecting;
                binding.btnStatusAction.setVisibility(View.GONE);
                break;
            case PAIRING_NEEDED:
                stateText = getString(R.string.status_pairing_needed);
                dotColor = R.color.ch_status_connecting;
                binding.btnStatusAction.setVisibility(View.VISIBLE);
                binding.btnStatusAction.setText(R.string.action_repair);
                binding.btnStatusAction.setOnClickListener(v -> PairingDialogHelper.startPairingFlow(
                        this, app, tv.getId(), tv.getName(), tv.getMdnsServiceName(),
                        tv.getHost(), tv.getPairingPort(), paired -> {
                            app.getSessionPool().reconnectIfKnown(paired);
                            refreshTvChipsAndRestoreActive(true);
                        }));
                break;
            case OFFLINE:
                stateText = getString(R.string.status_offline);
                dotColor = R.color.ch_status_offline;
                binding.btnStatusAction.setVisibility(View.VISIBLE);
                binding.btnStatusAction.setText(R.string.action_reconnect);
                binding.btnStatusAction.setOnClickListener(v -> app.getSessionPool().connectActiveTv(tv));
                break;
            default:
                stateText = getString(R.string.status_disconnected);
                dotColor = R.color.ch_status_muted;
                binding.btnStatusAction.setVisibility(View.VISIBLE);
                binding.btnStatusAction.setText(R.string.action_reconnect);
                binding.btnStatusAction.setOnClickListener(v -> app.getSessionPool().connectActiveTv(tv));
                break;
        }
        setStatusDotColor(dotColor);
        binding.tvActiveSubtitle.setText(tv.getHost() + " • " + stateText);

        boolean showTelemetry = state == TvConnectionState.CONNECTED && liveStatus != null
                && (liveStatus.getPoweredOn() != null
                        || liveStatus.hasVolume()
                        || !liveStatus.getCurrentAppPackage().isEmpty());
        binding.layoutTelemetryRow.setVisibility(showTelemetry ? View.VISIBLE : View.INVISIBLE);
        if (showTelemetry) {
            if (liveStatus.getPoweredOn() != null) {
                binding.tvTelemetryPower.setVisibility(View.VISIBLE);
                binding.tvTelemetryPower.setText(liveStatus.getPoweredOn()
                        ? R.string.telemetry_power_on
                        : R.string.telemetry_power_standby);
            } else {
                binding.tvTelemetryPower.setVisibility(View.GONE);
            }

            if (liveStatus.hasVolume()) {
                binding.tvTelemetryVolume.setVisibility(View.VISIBLE);
                if (liveStatus.isVolumeMuted()) {
                    binding.tvTelemetryVolume.setText(R.string.telemetry_vol_muted);
                } else {
                    int pct = Math.round((liveStatus.getVolumeLevel() * 100f) / liveStatus.getVolumeMax());
                    binding.tvTelemetryVolume.setText(getString(R.string.telemetry_vol_level, pct));
                }
                updateVolumeRocker(
                        liveStatus.getVolumeLevel(),
                        liveStatus.getVolumeMax(),
                        liveStatus.isVolumeMuted());
            } else {
                binding.tvTelemetryVolume.setVisibility(View.GONE);
            }

            if (!liveStatus.getCurrentAppPackage().isEmpty()) {
                binding.tvTelemetryApp.setVisibility(View.VISIBLE);
                binding.tvTelemetryApp.setText(getString(
                        R.string.telemetry_app_prefix,
                        friendlyAppName(liveStatus.getCurrentAppPackage())));
            } else {
                binding.tvTelemetryApp.setVisibility(View.GONE);
            }
        }
    }

    private void setStatusDotColor(@ColorRes int colorRes) {
        binding.viewStatusDot.setBackgroundTintList(
                ColorStateList.valueOf(ContextCompat.getColor(this, colorRes)));
    }

    private static String friendlyAppName(String packageName) {
        if (packageName.contains("youtube.tv")) return "YouTube";
        if (packageName.contains("netflix")) return "Netflix";
        if (packageName.contains("amazon.avod") || packageName.contains("primevideo")) return "Prime Video";
        if (packageName.contains("disneyplus")) return "Disney+";
        if (packageName.contains("twitch")) return "Twitch";
        if (packageName.contains("spotify")) return "Spotify";
        if (packageName.contains("tvlauncher")) return "Home";
        int lastDot = packageName.lastIndexOf('.');
        return lastDot >= 0 && lastDot < packageName.length() - 1
                ? packageName.substring(lastDot + 1)
                : packageName;
    }
}
