package com.nitsutech.casthub.ui;

import android.app.Dialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.gson.JsonObject;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.companion.YoutubeQueueCache;
import com.nitsutech.casthub.companion.YoutubeQueueClient;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.proto.RemoteMessages;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Customizable keypad dialog/sheet combining extra Android TV Remote v2 keys (like Toggle Captions)
 * with live OmniTV brightness/blue-light sliders, AI quick prompt, and reorderable/toggleable controls.
 */
public class ExtraActionsBottomSheet extends BottomSheetDialogFragment {
    public interface Listener {
        void onButtonPlacementChanged(int placement);
    }

    private static final String ARG_TV_ID = "tv_id";

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private CastHubApp app;
    private String tvId = "";
    private TvProfile tv;
    private ExtraActionsPrefs.Config config;
    private OmniTvClient.OmniState omniState;
    private boolean omniReachable;
    private boolean editMode;
    private boolean draggingBrightness;
    private boolean draggingBlueLight;
    private int omniRefreshRetries;
    private int omniConsecutiveFailures;
    private Listener listener;

    private TextView tvOmniStatusSummary;
    private TextView tvOmniCancelQueued;
    private MaterialButton btnOmniTvLink;
    private MaterialButton btnOmniTvConfig;
    private MaterialButton btnEditToggle;

    private LinearLayout layoutNormal;
    private MaterialCardView cardOmniLive;
    private LinearLayout layoutBrightnessRow;
    private TextView tvBrightnessVal;
    private MaterialButton btnDimmerToggle;
    private SeekBar seekBrightness;
    private LinearLayout layoutBlueLightRow;
    private TextView tvBlueLightVal;
    private MaterialButton btnBlueLightToggle;
    private SeekBar seekBlueLight;
    private LinearLayout layoutAiQuick;
    private TextInputEditText etAiQuery;
    private MaterialButton btnAiSend;

    private LinearLayout containerActionsGrid;
    private ExtraActionsGridAdapter gridAdapter;

    private LinearLayout layoutEdit;
    private MaterialButtonToggleGroup togglePlacement;
    private MaterialSwitch switchBrightnessSlider;
    private MaterialSwitch switchBlueLightSlider;
    private MaterialSwitch switchAiQuickBar;
    private RecyclerView rvEdit;
    private ExtraActionsEditAdapter editAdapter;
    private ItemTouchHelper editTouchHelper;

    private Runnable pendingBrightnessSend;
    private Runnable pendingBlueLightSend;

    public static ExtraActionsBottomSheet newInstance(String tvId) {
        ExtraActionsBottomSheet sheet = new ExtraActionsBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_TV_ID, tvId);
        sheet.setArguments(args);
        return sheet;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_extra_actions, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        app = (CastHubApp) requireActivity().getApplication();
        tvId = getArguments() != null ? getArguments().getString(ARG_TV_ID, "") : "";
        tv = app.getProfileStore().getTvById(tvId);
        config = ExtraActionsPrefs.load(requireContext());

        tvOmniStatusSummary = view.findViewById(R.id.tvOmniStatusSummary);
        tvOmniCancelQueued = view.findViewById(R.id.tvOmniCancelQueued);
        btnOmniTvLink = view.findViewById(R.id.btnOmniTvLink);
        btnOmniTvConfig = view.findViewById(R.id.btnOmniTvConfig);
        btnEditToggle = view.findViewById(R.id.btnExtraEditToggle);

        layoutNormal = view.findViewById(R.id.layoutExtraNormal);
        cardOmniLive = view.findViewById(R.id.cardOmniLiveControls);
        layoutBrightnessRow = view.findViewById(R.id.layoutOmniBrightnessRow);
        tvBrightnessVal = view.findViewById(R.id.tvOmniBrightnessVal);
        btnDimmerToggle = view.findViewById(R.id.btnOmniDimmerToggle);
        seekBrightness = view.findViewById(R.id.seekOmniBrightness);
        layoutBlueLightRow = view.findViewById(R.id.layoutOmniBlueLightRow);
        tvBlueLightVal = view.findViewById(R.id.tvOmniBlueLightVal);
        btnBlueLightToggle = view.findViewById(R.id.btnOmniBlueLightToggle);
        seekBlueLight = view.findViewById(R.id.seekOmniBlueLight);
        layoutAiQuick = view.findViewById(R.id.layoutOmniAiQuick);
        etAiQuery = view.findViewById(R.id.etOmniAiQuery);
        btnAiSend = view.findViewById(R.id.btnOmniAiSend);
        containerActionsGrid = view.findViewById(R.id.containerExtraActionsGrid);

        layoutEdit = view.findViewById(R.id.layoutExtraEdit);
        togglePlacement = view.findViewById(R.id.toggleExtraBtnPlacement);
        switchBrightnessSlider = view.findViewById(R.id.switchEditBrightnessSlider);
        switchBlueLightSlider = view.findViewById(R.id.switchEditBlueLightSlider);
        switchAiQuickBar = view.findViewById(R.id.switchEditAiQuickBar);
        rvEdit = view.findViewById(R.id.rvExtraActionsEdit);
        MaterialButton btnReset = view.findViewById(R.id.btnResetExtraActions);

        setupHeaderActions();
        setupLiveControls();
        setupGrid();
        setupEditMode(btnReset);
        renderMode();
        refreshOmniState();
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog) {
            View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet != null) {
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
                behavior.setSkipCollapsed(true);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            }
        }
    }

    @Override
    public void onDestroy() {
        if (pendingBrightnessSend != null) mainHandler.removeCallbacks(pendingBrightnessSend);
        if (pendingBlueLightSend != null) mainHandler.removeCallbacks(pendingBlueLightSend);
        executor.shutdownNow();
        super.onDestroy();
    }

    private void setupHeaderActions() {
        View.OnClickListener openLink = v -> {
            if (tv == null) {
                Toast.makeText(requireContext(), R.string.status_no_tv_selected, Toast.LENGTH_SHORT).show();
                return;
            }
            OmniTvLinkHelper.showLinkDialog(requireContext(), app, tv, updated -> {
                tv = updated;
                refreshOmniState();
            });
        };
        tvOmniStatusSummary.setOnClickListener(v -> {
            if (tv != null && tv.hasOmniTvToken() && !omniReachable) {
                refreshOmniState();
            } else {
                openLink.onClick(v);
            }
        });
        if (tvOmniCancelQueued != null) {
            tvOmniCancelQueued.setOnClickListener(v -> {
                if (tvId == null || tvId.isEmpty()) return;
                app.getOmniTvClient().clearPendingActions(requireContext(), tvId);
                updatePendingQueueBadge();
                if (tv != null) {
                    com.nitsutech.casthub.wear.WearDataSyncManager.pushLiveStateToWatch(
                            requireContext(), tv, app.getSessionPool().getState(tvId), null, omniState);
                }
                Toast.makeText(requireContext(), R.string.omnitv_queued_cleared, Toast.LENGTH_SHORT).show();
            });
        }
        btnOmniTvLink.setOnClickListener(openLink);

        btnOmniTvConfig.setOnClickListener(v -> openOmniConfig(OmniTvConfigBottomSheet.TAB_BRIGHTNESS));

        btnEditToggle.setOnClickListener(v -> {
            editMode = !editMode;
            renderMode();
        });
    }

    private void setupLiveControls() {
        btnDimmerToggle.setOnClickListener(v -> runOmniAction("toggle_dimmer"));
        btnBlueLightToggle.setOnClickListener(v -> runOmniAction("toggle_blue_light"));

        seekBrightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                tvBrightnessVal.setText(progress + "%");
                scheduleBrightnessUpdate(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                draggingBrightness = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                draggingBrightness = false;
                sendBrightnessImmediate(seekBar.getProgress(), true);
            }
        });

        seekBlueLight.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int pctDisp = Math.round(progress / 10f);
                tvBlueLightVal.setText(pctDisp + "%");
                scheduleBlueLightUpdate(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                draggingBlueLight = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                draggingBlueLight = false;
                sendBlueLightImmediate(seekBar.getProgress());
            }
        });

        btnAiSend.setOnClickListener(v -> sendAiQuery());
        etAiQuery.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                sendAiQuery();
                return true;
            }
            return false;
        });
    }

    private void setupGrid() {
        gridAdapter = new ExtraActionsGridAdapter(new ExtraActionsGridAdapter.Listener() {
            @Override
            public void onActionClick(String actionId) {
                handleActionClick(actionId, false);
            }

            @Override
            public boolean onActionLongClick(String actionId) {
                return handleActionClick(actionId, true);
            }
        });
        gridAdapter.setRemoteFinderSupported(tv != null && tv.isRemoteFinderSupported());
    }

    private void renderActionGrid() {
        if (!isAdded() || containerActionsGrid == null || gridAdapter == null) return;
        boolean supported = (omniState != null && omniState.supportsRemoteFinder())
                || (tv != null && tv.isRemoteFinderSupported());
        gridAdapter.setRemoteFinderSupported(supported);
        gridAdapter.submitData(config.actions, omniState, omniReachable);
        gridAdapter.renderIntoLinearGrid(containerActionsGrid, LayoutInflater.from(requireContext()));
    }

    private void setupEditMode(MaterialButton btnReset) {
        rvEdit.setLayoutManager(new LinearLayoutManager(requireContext()));
        editAdapter = new ExtraActionsEditAdapter(config.actions, new ExtraActionsEditAdapter.Listener() {
            @Override
            public void onChanged() {
                saveConfig();
            }

            @Override
            public void onStartDrag(RecyclerView.ViewHolder holder) {
                if (editTouchHelper != null) {
                    editTouchHelper.startDrag(holder);
                }
            }
        });
        rvEdit.setAdapter(editAdapter);

        editTouchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }

            @Override
            public boolean onMove(
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder,
                    @NonNull RecyclerView.ViewHolder target) {
                boolean moved = editAdapter.onItemMove(
                        viewHolder.getBindingAdapterPosition(),
                        target.getBindingAdapterPosition());
                if (moved) {
                    viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                return moved;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
            }
        });
        editTouchHelper.attachToRecyclerView(rvEdit);

        bindEditToggles();

        btnReset.setOnClickListener(v -> {
            config = ExtraActionsPrefs.resetDefaults(requireContext());
            editAdapter = new ExtraActionsEditAdapter(config.actions, new ExtraActionsEditAdapter.Listener() {
                @Override
                public void onChanged() {
                    saveConfig();
                }

                @Override
                public void onStartDrag(RecyclerView.ViewHolder holder) {
                    editTouchHelper.startDrag(holder);
                }
            });
            rvEdit.setAdapter(editAdapter);
            bindEditToggles();
            renderActionGrid();
            if (listener != null) {
                listener.onButtonPlacementChanged(config.buttonPlacement);
            }
        });
    }

    private void bindEditToggles() {
        togglePlacement.clearOnButtonCheckedListeners();
        int placeId = config.buttonPlacement == ExtraActionsPrefs.PLACEMENT_TOP_BAR
                ? R.id.btnPlaceTopBar
                : (config.buttonPlacement == ExtraActionsPrefs.PLACEMENT_UNDER_CLUSTER
                ? R.id.btnPlaceBottom : R.id.btnPlacePadRow);
        togglePlacement.check(placeId);
        togglePlacement.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.btnPlaceTopBar) {
                config.buttonPlacement = ExtraActionsPrefs.PLACEMENT_TOP_BAR;
            } else if (checkedId == R.id.btnPlaceBottom) {
                config.buttonPlacement = ExtraActionsPrefs.PLACEMENT_UNDER_CLUSTER;
            } else {
                config.buttonPlacement = ExtraActionsPrefs.PLACEMENT_PAD_ROW;
            }
            saveConfig();
            if (listener != null) {
                listener.onButtonPlacementChanged(config.buttonPlacement);
            }
        });

        switchBrightnessSlider.setOnCheckedChangeListener(null);
        switchBrightnessSlider.setChecked(config.showBrightnessSlider);
        switchBrightnessSlider.setOnCheckedChangeListener((b, c) -> {
            config.showBrightnessSlider = c;
            saveConfig();
        });

        switchBlueLightSlider.setOnCheckedChangeListener(null);
        switchBlueLightSlider.setChecked(config.showBlueLightSlider);
        switchBlueLightSlider.setOnCheckedChangeListener((b, c) -> {
            config.showBlueLightSlider = c;
            saveConfig();
        });

        switchAiQuickBar.setOnCheckedChangeListener(null);
        switchAiQuickBar.setChecked(config.showAiQuickBar);
        switchAiQuickBar.setOnCheckedChangeListener((b, c) -> {
            config.showAiQuickBar = c;
            saveConfig();
        });
    }

    private void saveConfig() {
        ExtraActionsPrefs.save(requireContext(), config);
        renderActionGrid();
        renderOmniStateUi();
    }

    private void renderMode() {
        layoutNormal.setVisibility(editMode ? View.GONE : View.VISIBLE);
        layoutEdit.setVisibility(editMode ? View.VISIBLE : View.GONE);
        btnEditToggle.setText(editMode ? R.string.action_done : R.string.action_edit);
        if (!editMode) {
            renderActionGrid();
            renderOmniStateUi();
        } else {
            rvEdit.requestLayout();
        }
    }

    private void refreshOmniState() {
        if (tv == null || !tv.hasOmniTvToken()) {
            omniReachable = false;
            omniState = null;
            tvOmniStatusSummary.setText(R.string.omnitv_status_not_linked);
            renderOmniStateUi();
            return;
        }
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        String token = tv.getOmnitvToken();
        OmniTvClient.OmniState cached = app.getOmniTvClient().getRecentState(host, port, 45_000L);
        if (cached != null && !omniReachable) {
            omniState = cached;
            omniReachable = true;
            tvOmniStatusSummary.setText(getString(R.string.omnitv_status_connected, host, port));
            renderActionGrid();
            renderOmniStateUi();
        } else if (!omniReachable) {
            tvOmniStatusSummary.setText(getString(R.string.omnitv_status_connecting, host, port));
        }
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().fetchState(host, port, token);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniRefreshRetries = 0;
                    omniConsecutiveFailures = 0;
                    omniState = st;
                    omniReachable = st != null && st.ok;
                    if (st != null && tv != null && tv.isRemoteFinderSupported() != st.supportsRemoteFinder()) {
                        tv.setRemoteFinderSupported(st.supportsRemoteFinder());
                        app.getProfileStore().upsertTv(tv);
                    }
                    tvOmniStatusSummary.setText(getString(R.string.omnitv_status_connected, host, port));
                    renderActionGrid();
                    renderOmniStateUi();
                });
            } catch (OmniTvClient.OmniAuthException authEx) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniConsecutiveFailures = 0;
                    omniReachable = false;
                    tvOmniStatusSummary.setText(R.string.omnitv_status_auth_error);
                    renderOmniStateUi();
                });
            } catch (Exception ex) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniConsecutiveFailures++;
                    if (omniState == null || omniConsecutiveFailures >= 2) {
                        omniReachable = false;
                        tvOmniStatusSummary.setText(getString(R.string.omnitv_status_unreachable, host, port));
                        renderActionGrid();
                        renderOmniStateUi();
                    }
                    if (omniRefreshRetries < 2) {
                        omniRefreshRetries++;
                        mainHandler.postDelayed(() -> {
                            if (isAdded()) {
                                refreshOmniState();
                            }
                        }, omniRefreshRetries == 1 ? 1400L : 2600L);
                    }
                });
            }
        });
    }

    private void updatePendingQueueBadge() {
        if (!isAdded() || tvOmniCancelQueued == null) return;
        int count = (tvId != null && !tvId.isEmpty())
                ? app.getOmniTvClient().getPendingCount(requireContext(), tvId)
                : 0;
        if (count > 0) {
            tvOmniCancelQueued.setVisibility(View.VISIBLE);
            tvOmniCancelQueued.setText(getString(R.string.omnitv_cancel_queued, count));
        } else {
            tvOmniCancelQueued.setVisibility(View.GONE);
        }
    }

    private void renderOmniStateUi() {
        if (!isAdded()) return;
        updatePendingQueueBadge();
        boolean showCard = omniReachable
                && (config.showBrightnessSlider || config.showBlueLightSlider || config.showAiQuickBar);
        cardOmniLive.setVisibility(showCard ? View.VISIBLE : View.GONE);
        layoutBrightnessRow.setVisibility(config.showBrightnessSlider ? View.VISIBLE : View.GONE);
        layoutBlueLightRow.setVisibility(config.showBlueLightSlider ? View.VISIBLE : View.GONE);
        layoutAiQuick.setVisibility(config.showAiQuickBar ? View.VISIBLE : View.GONE);

        if (omniState != null) {
            if (!draggingBrightness) {
                seekBrightness.setProgress(Math.max(0, Math.min(100, omniState.dimmerPct)));
                tvBrightnessVal.setText(omniState.dimmerPct + "%");
            }
            btnDimmerToggle.setText(omniState.dimmerEnabled ? R.string.status_on_short : R.string.status_off_short);
            btnDimmerToggle.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    ContextCompat.getColor(requireContext(),
                            omniState.dimmerEnabled ? R.color.ch_primary_container : R.color.ch_surface_elevated)));

            if (!draggingBlueLight) {
                int bl = Math.max(0, Math.min(800, omniState.blueLightPct));
                seekBlueLight.setProgress(bl);
                tvBlueLightVal.setText(Math.round(bl / 10f) + "%");
            }
            btnBlueLightToggle.setText(omniState.blueLightEnabled ? R.string.status_on_short : R.string.status_off_short);
            btnBlueLightToggle.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    ContextCompat.getColor(requireContext(),
                            omniState.blueLightEnabled ? R.color.ch_primary_container : R.color.ch_surface_elevated)));
        }
        gridAdapter.updateState(omniState, omniReachable);
        if (!editMode && containerActionsGrid != null) {
            gridAdapter.renderIntoLinearGrid(containerActionsGrid, LayoutInflater.from(requireContext()));
        }
    }

    private void scheduleBrightnessUpdate(int pct) {
        if (pendingBrightnessSend != null) mainHandler.removeCallbacks(pendingBrightnessSend);
        pendingBrightnessSend = () -> sendBrightnessImmediate(pct, false);
        mainHandler.postDelayed(pendingBrightnessSend, 85);
    }

    private void sendBrightnessImmediate(int pct, boolean showHud) {
        if (tv == null || !tv.hasOmniTvToken()) return;
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        String token = tv.getOmnitvToken();
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().setBrightness(host, port, token, pct, true, null, showHud);
                mainHandler.post(() -> {
                    if (!isAdded() || st == null) return;
                    omniState = st;
                    omniReachable = true;
                    renderOmniStateUi();
                });
            } catch (Exception ignored) {
            }
        });
    }

    private void scheduleBlueLightUpdate(int pct) {
        if (pendingBlueLightSend != null) mainHandler.removeCallbacks(pendingBlueLightSend);
        pendingBlueLightSend = () -> sendBlueLightImmediate(pct);
        mainHandler.postDelayed(pendingBlueLightSend, 85);
    }

    private void sendBlueLightImmediate(int pct) {
        if (tv == null || !tv.hasOmniTvToken()) return;
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        String token = tv.getOmnitvToken();
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().setBlueLight(host, port, token, pct, pct > 0);
                mainHandler.post(() -> {
                    if (!isAdded() || st == null) return;
                    omniState = st;
                    omniReachable = true;
                    renderOmniStateUi();
                });
            } catch (Exception ignored) {
            }
        });
    }

    private void sendAiQuery() {
        String q = etAiQuery.getText() != null ? etAiQuery.getText().toString().trim() : "";
        if (q.isEmpty()) return;
        if (tv == null || !tv.hasOmniTvToken()) {
            Toast.makeText(requireContext(), R.string.extra_msg_omni_required, Toast.LENGTH_SHORT).show();
            return;
        }
        JsonObject extras = new JsonObject();
        extras.addProperty("query", q);
        etAiQuery.setText("");
        runOmniAction("query_ai_summary", extras, R.string.extra_msg_ai_sent);
    }

    private void openOmniConfig(int initialTab) {
        if (tv == null || !tv.hasOmniTvToken()) {
            Toast.makeText(requireContext(), R.string.extra_msg_omni_required, Toast.LENGTH_SHORT).show();
            return;
        }
        OmniTvConfigBottomSheet cfgSheet = OmniTvConfigBottomSheet.newInstance(tv.getId(), initialTab);
        cfgSheet.setListener(state -> {
            omniState = state;
            omniReachable = true;
            renderOmniStateUi();
        });
        cfgSheet.show(getParentFragmentManager(), "omnitv_config");
    }

    private boolean handleActionClick(String id, boolean longClick) {
        if (getView() != null) {
            getView().performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
        switch (id) {
            case ExtraActionsPrefs.ACT_CAPTIONS:
                if (longClick) {
                    handleCaptionsLongPress();
                } else if (tv != null && app.getSessionPool().getState(tvId) == TvConnectionState.CONNECTED) {
                    executor.execute(() -> {
                        boolean ok = app.getSessionPool().getOrCreateSession(tv).sendShortKey(RemoteMessages.KEYCODE_CAPTIONS);
                        if (ok) {
                            mainHandler.post(() -> {
                                if (isAdded()) {
                                    Toast.makeText(requireContext(), R.string.extra_msg_captions_remote, Toast.LENGTH_SHORT).show();
                                }
                            });
                        } else if (tv.hasOmniTvToken()) {
                            mainHandler.post(() -> {
                                if (isAdded()) toggleCaptionsViaOmniTv();
                            });
                        } else {
                            mainHandler.post(() -> {
                                if (isAdded()) {
                                    Toast.makeText(requireContext(), R.string.msg_not_connected, Toast.LENGTH_SHORT).show();
                                }
                            });
                        }
                    });
                } else if (tv != null && tv.hasOmniTvToken()) {
                    toggleCaptionsViaOmniTv();
                } else {
                    Toast.makeText(requireContext(), R.string.msg_not_connected, Toast.LENGTH_SHORT).show();
                }
                return true;
            case ExtraActionsPrefs.ACT_OMNITV_CAPTIONS:
                toggleCaptionsViaOmniTv();
                return true;
            case ExtraActionsPrefs.ACT_STOP:
                sendRemoteKey(RemoteMessages.KEYCODE_MEDIA_STOP);
                return true;
            case ExtraActionsPrefs.ACT_PREV_TRACK:
                if (longClick && tv != null && tv.hasOmniTvToken()) runOmniAction("skip_prev");
                else sendRemoteKey(RemoteMessages.KEYCODE_MEDIA_PREVIOUS);
                return true;
            case ExtraActionsPrefs.ACT_NEXT_TRACK:
                if (longClick && tv != null && tv.hasOmniTvToken()) runOmniAction("skip_next");
                else sendRemoteKey(RemoteMessages.KEYCODE_MEDIA_NEXT);
                return true;
            case ExtraActionsPrefs.ACT_TV_INPUT:
                sendRemoteKey(RemoteMessages.KEYCODE_TV_INPUT);
                return true;
            case ExtraActionsPrefs.ACT_INFO:
                sendRemoteKey(RemoteMessages.KEYCODE_INFO);
                return true;
            case ExtraActionsPrefs.ACT_SETTINGS:
                sendRemoteKey(RemoteMessages.KEYCODE_SETTINGS);
                return true;
            case ExtraActionsPrefs.ACT_SLEEP_KEY:
                sendRemoteKey(RemoteMessages.KEYCODE_SLEEP);
                return true;
            case ExtraActionsPrefs.ACT_WAKEUP_KEY:
                sendRemoteKey(RemoteMessages.KEYCODE_WAKEUP);
                return true;
            case ExtraActionsPrefs.ACT_OMNI_DIMMER:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_BRIGHTNESS);
                else runOmniAction("toggle_dimmer");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_CYCLE_BRIGHTNESS:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_BRIGHTNESS);
                else runOmniAction("cycle_brightness");
                return true;
            case ExtraActionsPrefs.ACT_PHONE_BRIGHTNESS_SLIDER:
                BrightnessSliderBottomSheet.newInstance(tvId)
                        .show(getParentFragmentManager(), "brightness_slider");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_BRIGHTNESS_SLIDER:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_BRIGHTNESS);
                else runOmniAction("show_brightness_slider");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_BLUE_LIGHT:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_NIGHT_SLEEP);
                else runOmniAction("toggle_blue_light");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_GRAYSCALE:
                runOmniAction("toggle_grayscale");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_CINE_MODE:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_CINE_CLOCK);
                else runOmniAction("toggle_cine_mode");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_BLACK_SCREEN:
                runOmniAction("black_screen");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_PAUSE_SCREEN_OFF:
                runOmniAction("pause_screen_off");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_CLOCK:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_CINE_CLOCK);
                else runOmniAction("toggle_clock");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_OLED_SAVER:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_NIGHT_SLEEP);
                else runOmniAction("toggle_oled_saver");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_NIGHT_SCHEDULE:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_NIGHT_SLEEP);
                else runOmniAction("toggle_night_schedule");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_STILL_WATCHING:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_STILL_WATCHING);
                else runOmniAction("toggle_still_watching");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_SLEEP_TIMER:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_NIGHT_SLEEP);
                else openSleepTimerPicker();
                return true;
            case ExtraActionsPrefs.ACT_OMNI_AI_SUMMARY:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_AI_VOT);
                else runOmniAction("open_ai_summary");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_DICTATION:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_AI_VOT);
                else runOmniAction("dictate_text");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_TRANSLATE_SCREEN:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_AI_VOT);
                else runOmniAction("translate_screen");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_TEXT_TRANSLATOR:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_AI_VOT);
                else runOmniAction("open_text_translator");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_VOT:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_AI_VOT);
                else runOmniAction("toggle_vot");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_FRAME_PREV: {
                JsonObject ext = new JsonObject();
                ext.addProperty("steps", -1);
                runOmniAction("frame_step", ext, 0);
                return true;
            }
            case ExtraActionsPrefs.ACT_OMNI_FRAME_NEXT: {
                JsonObject ext = new JsonObject();
                ext.addProperty("steps", 1);
                runOmniAction("frame_step", ext, 0);
                return true;
            }
            case ExtraActionsPrefs.ACT_OMNI_SPEED:
                if (longClick) openOmniConfig(OmniTvConfigBottomSheet.TAB_BUTTONS);
                else runOmniAction("toggle_speed");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_ADB_WIFI:
                runOmniAction("toggle_adb_wifi");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_FIND_REMOTE: {
                boolean stop = longClick || (omniState != null && omniState.remoteFinderRinging);
                runOmniAction(stop ? "stop_find_my_remote" : "find_my_remote", null,
                        stop ? R.string.msg_find_remote_stopped : R.string.msg_find_remote_ringing);
                return true;
            }
            case ExtraActionsPrefs.ACT_OMNI_QUICK_MENU:
                runOmniAction("open_quick_menu");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_SYSTEM_INFO:
                runOmniAction("system_info");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_BT_SETTINGS:
                runOmniAction("open_bluetooth");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_DEV_OPTIONS:
                runOmniAction("open_dev_options");
                return true;
            case ExtraActionsPrefs.ACT_OMNI_REBOOT:
                runOmniAction("reboot");
                return true;
            default:
                return false;
        }
    }

    private boolean isOfficialYouTubeForeground() {
        if (omniState != null && "com.google.android.youtube.tv".equals(omniState.foregroundPackage)) {
            return true;
        }
        TvLiveStatus live = app != null ? app.getSessionPool().getLiveStatus(tvId) : null;
        return live != null && "com.google.android.youtube.tv".equals(live.getCurrentAppPackage());
    }

    private void handleCaptionsLongPress() {
        if (tv != null && isOfficialYouTubeForeground()) {
            boolean hasSession = YoutubeQueueCache.hasActiveSession(tvId);
            if (!hasSession && YoutubeQueueCache.willLikelyShowToast(requireContext(), tvId)) {
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.yt_subs_warn_title)
                        .setMessage(R.string.yt_subs_warn_message)
                        .setNegativeButton(R.string.pairing_cancel, null)
                        .setPositiveButton(R.string.yt_queue_warn_confirm, (d, w) -> openYoutubeLoungeCaptionsPicker())
                        .show();
            } else {
                openYoutubeLoungeCaptionsPicker();
            }
            return;
        }
        toggleCaptionsViaOmniTv();
    }

    private void openYoutubeLoungeCaptionsPicker() {
        if (tv == null || !isAdded()) return;
        Toast.makeText(requireContext(), R.string.yt_subs_loading, Toast.LENGTH_SHORT).show();
        YoutubeQueueClient client = new YoutubeQueueClient();
        String host = tv.getHost();
        YoutubeQueueClient.LoungeSession warm = YoutubeQueueCache.getActiveSession(tvId);
        executor.execute(() -> {
            YoutubeQueueClient.SubtitleSessionInfo info = null;
            try {
                if (warm != null) {
                    try {
                        info = client.fetchSubtitlesWithSession(warm);
                    } catch (Exception stale) {
                        YoutubeQueueCache.clearActiveSession(tvId);
                    }
                }
                if (info == null) {
                    info = client.connectAndFetchSubtitles(host);
                    if (isAdded()) {
                        YoutubeQueueCache.recordLoungeConnected(requireContext(), tvId);
                    }
                }
                if (info.session != null) {
                    YoutubeQueueCache.saveActiveSession(tvId, info.session);
                }
                YoutubeQueueClient.SubtitleSessionInfo finalInfo = info;
                mainHandler.post(() -> {
                    if (!isAdded()) {
                        return;
                    }
                    showYoutubeCaptionsDialog(client, finalInfo);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isAdded()) {
                        String msg = e instanceof YoutubeQueueClient.YoutubeNotActiveException
                                ? getString(R.string.yt_queue_err_inactive)
                                : getString(R.string.yt_subs_err_generic,
                                        e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void showYoutubeCaptionsDialog(
            YoutubeQueueClient client,
            YoutubeQueueClient.SubtitleSessionInfo info) {
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<String> langCodes = new java.util.ArrayList<>();

        String offLabel = getString(R.string.yt_subs_off);
        if (info.activeLang == null || info.activeLang.isEmpty()) {
            offLabel = offLabel + " \u2713";
        }
        labels.add(offLabel);
        langCodes.add("");

        if (!info.tracks.isEmpty()) {
            for (YoutubeQueueClient.SubtitleTrack t : info.tracks) {
                String lbl = t.label + " (" + t.languageCode + ")";
                if (t.languageCode.equalsIgnoreCase(info.activeLang)) {
                    lbl = lbl + " \u2713";
                }
                labels.add(lbl);
                langCodes.add(t.languageCode);
            }
        } else {
            String[] fallbacks = {"es", "en", "pt"};
            String[] fallbackNames = {
                    getString(R.string.yt_subs_fallback_es),
                    getString(R.string.yt_subs_fallback_en),
                    getString(R.string.yt_subs_fallback_pt)
            };
            for (int i = 0; i < fallbacks.length; i++) {
                String lbl = fallbackNames[i] + " (" + fallbacks[i] + ")";
                if (fallbacks[i].equalsIgnoreCase(info.activeLang)) {
                    lbl = lbl + " \u2713";
                }
                labels.add(lbl);
                langCodes.add(fallbacks[i]);
            }
        }

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.yt_subs_picker_title)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    String chosenLang = langCodes.get(which);
                    String chosenLabel = labels.get(which).replace(" \u2713", "");
                    executor.execute(() -> {
                        try {
                            client.setSubtitlesTrack(info.session, chosenLang, info.videoId);
                            mainHandler.post(() -> {
                                if (!isAdded()) return;
                                String msg = chosenLang.isEmpty()
                                        ? getString(R.string.yt_subs_msg_disabled)
                                        : getString(R.string.yt_subs_msg_enabled, chosenLabel);
                                Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show();
                            });
                        } catch (Exception e) {
                            mainHandler.post(() -> {
                                if (isAdded()) {
                                    Toast.makeText(
                                            requireContext(),
                                            getString(R.string.yt_subs_err_generic, e.getMessage()),
                                            Toast.LENGTH_SHORT).show();
                                }
                            });
                        }
                    });
                })
                .show();
    }

    private void toggleCaptionsViaOmniTv() {
        if (tv == null || !tv.hasOmniTvToken()) {
            Toast.makeText(requireContext(), R.string.extra_msg_omni_required, Toast.LENGTH_SHORT).show();
            return;
        }
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        String token = tv.getOmnitvToken();
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().sendAction(host, port, token, "toggle_subtitles");
                mainHandler.post(() -> {
                    if (!isAdded() || st == null) return;
                    omniState = st;
                    omniReachable = true;
                    renderOmniStateUi();
                    int msgRes = "accessibility_ui".equals(st.method)
                            ? R.string.extra_msg_captions_omnitv_ui
                            : R.string.extra_msg_captions_omnitv_key;
                    Toast.makeText(requireContext(), msgRes, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(),
                                getString(R.string.omnitv_status_unreachable, host, port),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void openSleepTimerPicker() {
        if (tv == null || !tv.hasOmniTvToken()) {
            Toast.makeText(requireContext(), R.string.extra_msg_omni_required, Toast.LENGTH_SHORT).show();
            return;
        }
        final int[] minutesValues = {0, 15, 30, 45, 60, 90, 120};
        String[] labels = new String[minutesValues.length];
        labels[0] = getString(R.string.extra_sleep_off);
        for (int i = 1; i < minutesValues.length; i++) {
            labels[i] = getString(R.string.extra_sleep_min_fmt, minutesValues[i]);
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.extra_sleep_picker_title)
                .setItems(labels, (d, which) -> {
                    int mins = minutesValues[which];
                    String host = tv.getEffectiveOmniTvHost();
                    int port = tv.getOmnitvPort();
                    String token = tv.getOmnitvToken();
                    executor.execute(() -> {
                        try {
                            OmniTvClient.OmniState st = app.getOmniTvClient().setSleepTimer(host, port, token, mins);
                            mainHandler.post(() -> {
                                if (!isAdded()) return;
                                omniState = st;
                                omniReachable = true;
                                renderOmniStateUi();
                                if (mins > 0) {
                                    Toast.makeText(requireContext(),
                                            getString(R.string.extra_msg_sleep_timer_set, mins),
                                            Toast.LENGTH_SHORT).show();
                                } else {
                                    Toast.makeText(requireContext(), R.string.extra_msg_sleep_timer_off, Toast.LENGTH_SHORT).show();
                                }
                            });
                        } catch (Exception ignored) {
                        }
                    });
                })
                .show();
    }

    private void runOmniAction(String action) {
        runOmniAction(action, null, 0);
    }

    private void runOmniAction(String action, JsonObject extras, int toastRes) {
        if (tv == null || !tv.hasOmniTvToken()) {
            Toast.makeText(requireContext(), R.string.extra_msg_omni_required, Toast.LENGTH_SHORT).show();
            return;
        }
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        String token = tv.getOmnitvToken();
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = "dictate_text".equals(action)
                        ? app.getOmniTvClient().dictateText(host, port, token)
                        : app.getOmniTvClient().sendAction(host, port, token, action, extras);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    if (st != null) {
                        omniState = st;
                        omniReachable = true;
                        renderOmniStateUi();
                    }
                    if (toastRes != 0) {
                        Toast.makeText(requireContext(), toastRes, Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (OmniTvClient.OmniAuthException authEx) {
                mainHandler.post(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(), R.string.omnitv_status_auth_error, Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception ex) {
                mainHandler.post(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(),
                                getString(R.string.omnitv_status_unreachable, host, port),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void sendRemoteKey(int keyCode) {
        if (!sendRemoteKeyIfConnected(keyCode)) {
            Toast.makeText(requireContext(), R.string.msg_not_connected, Toast.LENGTH_SHORT).show();
        }
    }

    private boolean sendRemoteKeyIfConnected(int keyCode) {
        if (tv == null || tvId == null || tvId.isEmpty()) return false;
        if (app.getSessionPool().getState(tvId) != TvConnectionState.CONNECTED) {
            return false;
        }
        executor.execute(() -> app.getSessionPool().getOrCreateSession(tv).sendShortKey(keyCode));
        return true;
    }
}
