package com.nitsutech.casthub.ui;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.SeekBar;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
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
    private static final long PREVIEW_POLL_MS = 450L;

    private final ExecutorService commandExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService companionExecutor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ActivityMainBinding binding;
    private CastHubApp app;
    private AppShortcutAdapter shortcutAdapter;
    private String activeTvId;
    private boolean touchpadMode;
    private boolean mouseMode;
    private boolean previewExpanded;
    private boolean companionReachable;
    private boolean companionActivityActive;
    private boolean userDraggingVolume;
    private boolean userDraggingMedia;
    private int companionConsecutiveFailures;
    private String lastArtKey = "";
    private String lastWatchStateSignature = "";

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

        setupTopActions();
        setupCompanionCard();
        setupPadModeToggle();
        setupDpadAndButtons();
        setupShortcuts();
        setupBackNavigation();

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
        super.onStop();
        app.getDiscoveryManager().stopDiscovery();
    }

    @Override
    protected void onDestroy() {
        app.getSessionPool().setListener(null);
        commandExecutor.shutdown();
        companionExecutor.shutdownNow();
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
        binding.btnAddShortcut.setOnClickListener(v -> openShortcutEditor(null));
    }

    private void setupCompanionCard() {
        binding.btnMediaPrev.setOnClickListener(v -> sendCompanionMedia("previous", 0L));
        binding.btnMediaPlayPause.setOnClickListener(v -> sendCompanionMedia("playPause", 0L));
        binding.btnMediaNext.setOnClickListener(v -> sendCompanionMedia("next", 0L));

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
                companionExecutor.execute(() -> {
                    try {
                        app.getCompanionClient().movePointer(active.getHost(), dx, dy);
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
        bindShortButton(binding.btnPower, RemoteMessages.KEYCODE_POWER);
        bindShortButton(binding.btnRewind, RemoteMessages.KEYCODE_MEDIA_REWIND);
        bindShortButton(binding.btnPlayPause, RemoteMessages.KEYCODE_MEDIA_PLAY_PAUSE);
        bindShortButton(binding.btnFastForward, RemoteMessages.KEYCODE_MEDIA_FAST_FORWARD);
        bindShortButton(binding.btnVolDown, RemoteMessages.KEYCODE_VOLUME_DOWN);
        bindShortButton(binding.btnMute, RemoteMessages.KEYCODE_VOLUME_MUTE);
        bindShortButton(binding.btnVolUp, RemoteMessages.KEYCODE_VOLUME_UP);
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
                if (touchpadMode) {
                    binding.togglePadMode.check(R.id.btnModeDpad);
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
            return;
        }
        String targetHost = active.getHost();
        companionExecutor.execute(() -> {
            try {
                CompanionClient.CompanionStatus status = app.getCompanionClient().fetchStatus(targetHost);
                mainHandler.post(() -> {
                    if (!companionActivityActive) return;
                    TvProfile current = app.getProfileStore().getTvById(activeTvId);
                    if (current != null && targetHost.equals(current.getHost())) {
                        companionConsecutiveFailures = 0;
                        applyCompanionStatus(current, status);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!companionActivityActive) return;
                    TvProfile current = app.getProfileStore().getTvById(activeTvId);
                    if (current != null && targetHost.equals(current.getHost())) {
                        companionConsecutiveFailures++;
                        if (companionConsecutiveFailures >= 3) {
                            applyCompanionDisconnected();
                        }
                    }
                });
            }
        });
    }

    private void pollScreenPreview() {
        TvProfile active = app.getProfileStore().getTvById(activeTvId);
        if (active == null) return;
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
            }
        });
    }

    private void applyCompanionDisconnected() {
        companionReachable = false;
        binding.cardCompanionHub.setVisibility(View.GONE);
        binding.btnModeMouse.setEnabled(false);
        binding.btnModeMouse.setAlpha(0.45f);
        if (mouseMode) {
            binding.togglePadMode.check(R.id.btnModeDpad);
        }
    }

    private void applyCompanionStatus(TvProfile tv, CompanionClient.CompanionStatus st) {
        companionReachable = true;
        binding.cardCompanionHub.setVisibility(View.VISIBLE);
        binding.btnModeMouse.setEnabled(st.accessibilityEnabled);
        binding.btnModeMouse.setAlpha(st.accessibilityEnabled ? 1.0f : 0.45f);
        binding.btnTogglePreview.setVisibility(st.screenPreviewAvailable ? View.VISIBLE : View.GONE);

        if (st.volumeMax > 0) {
            binding.seekVolume.setMax(st.volumeMax);
            if (!userDraggingVolume) {
                binding.seekVolume.setProgress(st.volumeLevel);
            }
        }

        CompanionClient.MediaInfo media = st.media;
        boolean hasMedia = media != null && media.title != null && !media.title.isEmpty();
        if (hasMedia) {
            binding.tvMediaTitle.setText(media.title);
            String sub = !media.subtitle.isEmpty() ? media.subtitle : media.appLabel;
            if (!media.state.isEmpty() && !"NONE".equals(media.state)) {
                sub = (sub.isEmpty() ? "" : sub + " • ") + media.state;
            }
            binding.tvMediaSubtitle.setText(sub);
            if (media.durationMs > 0) {
                binding.seekMediaProgress.setVisibility(View.VISIBLE);
                binding.seekMediaProgress.setMax((int) media.durationMs);
                if (!userDraggingMedia) {
                    binding.seekMediaProgress.setProgress((int) Math.min(media.positionMs, media.durationMs));
                }
            } else {
                binding.seekMediaProgress.setVisibility(View.GONE);
            }
            String artKey = media.packageName + "|" + media.title;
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
                binding.tvMediaTitle.setText(st.foregroundLabel);
            } else {
                binding.tvMediaTitle.setText(R.string.companion_now_playing_idle);
            }
            binding.tvMediaSubtitle.setText(R.string.companion_now_playing_sub);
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

        String mediaKey = media != null ? (media.title + "|" + media.state) : "";
        String sig = tv.getId() + "|" + st.volumeLevel + "/" + st.volumeMax + "|" + st.volumeMuted + "|" + mediaKey;
        if (!sig.equals(lastWatchStateSignature)) {
            lastWatchStateSignature = sig;
            WearDataSyncManager.pushLiveStateToWatch(
                    this, tv, app.getSessionPool().getState(tv.getId()), st);
        }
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
        app.getProfileStore().setLastActiveTvId(tvId);
        app.getSessionPool().connectActiveTv(target);
        refreshTvChipStrokes();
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
        if (companionReachable && link != null && link.startsWith("market://launch?id=")) {
            String pkg = link.substring("market://launch?id=".length());
            Toast.makeText(this, getString(R.string.msg_launched_app, shortcut.getLabel()),
                    Toast.LENGTH_SHORT).show();
            companionExecutor.execute(() -> {
                try {
                    app.getCompanionClient().launchApp(active.getHost(), pkg);
                } catch (Exception ignored) {
                }
            });
            return;
        }
        RemoteSession session = app.getSessionPool().getOrCreateSession(active);
        Toast.makeText(this, getString(R.string.msg_launched_app, shortcut.getLabel()),
                Toast.LENGTH_SHORT).show();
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
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_ime_input, null);
        TextInputLayout til = view.findViewById(R.id.tilImeText);
        TextInputEditText et = view.findViewById(R.id.etImeText);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ime_dialog_title)
                .setView(view)
                .setNegativeButton(R.string.pairing_cancel, null)
                .setNeutralButton(R.string.ime_send, null)
                .setPositiveButton(R.string.ime_send_enter, null)
                .create();

        dialog.setOnShowListener(d -> {
            et.requestFocus();
            et.post(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
                }
            });

            View.OnClickListener sendHandler = btn -> {
                boolean pressEnter = btn == dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                String text = et.getText() != null ? et.getText().toString() : "";
                if (text.isEmpty()) {
                    til.setError(getString(R.string.ime_empty_error));
                    return;
                }
                RemoteSession session = app.getSessionPool().getOrCreateSession(active);
                if (companionReachable) {
                    companionExecutor.execute(() -> {
                        try {
                            app.getCompanionClient().injectText(active.getHost(), text);
                        } catch (Exception ignored) {
                        }
                    });
                }
                if (session.isConnected()) {
                    commandExecutor.execute(() -> {
                        session.sendText(text);
                        if (pressEnter) {
                            session.sendShortKey(RemoteMessages.KEYCODE_DPAD_CENTER);
                        }
                    });
                } else if (!companionReachable) {
                    Toast.makeText(this, R.string.msg_not_connected, Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(this, R.string.ime_sent_feedback, Toast.LENGTH_SHORT).show();
                dialog.dismiss();
            };

            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(sendHandler);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(sendHandler);
            et.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendHandler.onClick(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
                    return true;
                }
                return false;
            });
        });

        dialog.show();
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
            binding.layoutTelemetryRow.setVisibility(View.INVISIBLE);
            return;
        }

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
