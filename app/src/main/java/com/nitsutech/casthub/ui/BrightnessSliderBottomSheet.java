package com.nitsutech.casthub.ui;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.slider.Slider;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.core.model.TvProfile;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dedicated quick popup slider & preset cycler for TV brightness, blue light, and screen-off modes.
 */
public class BrightnessSliderBottomSheet extends BottomSheetDialogFragment {
    private static final String ARG_TV_ID = "tv_id";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private CastHubApp app;
    private String tvId;
    private TvProfile tv;
    private OmniTvClient.OmniState omniState;
    private boolean omniReachable;
    private boolean updatingSliders;
    private boolean suppressModeListener;

    private TextView tvStatus;
    private TextView tvBrightnessPct;
    private MaterialButton btnDimmerToggle;
    private Slider sliderBrightness;
    private MaterialButtonToggleGroup toggleMode;
    private MaterialButton btnCycle;
    private LinearLayout containerPresets;
    private TextView tvBlueLightPct;
    private MaterialButton btnBlueLightToggle;
    private Slider sliderBlueLight;
    private MaterialButton btnGrayscale;

    private Runnable pendingBrightnessSend;
    private Runnable pendingBlueLightSend;

    public static BrightnessSliderBottomSheet newInstance(String tvId) {
        BrightnessSliderBottomSheet sheet = new BrightnessSliderBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_TV_ID, tvId);
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_brightness_slider, container, false);
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog) {
            FrameLayout bs = ((BottomSheetDialog) dialog).findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bs != null) {
                BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(bs);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                behavior.setSkipCollapsed(true);
            }
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        app = (CastHubApp) requireActivity().getApplication();
        tvId = getArguments() != null ? getArguments().getString(ARG_TV_ID, "") : "";
        tv = app.getProfileStore().getTvById(tvId);
        if (tv == null) tv = app.getProfileStore().getActiveOrFirstTv();

        tvStatus = view.findViewById(R.id.tvBrightnessStatus);
        tvBrightnessPct = view.findViewById(R.id.tvPhoneBrightnessPct);
        btnDimmerToggle = view.findViewById(R.id.btnPhoneDimmerToggle);
        sliderBrightness = view.findViewById(R.id.sliderPhoneBrightness);
        toggleMode = view.findViewById(R.id.togglePhoneBrightnessMode);
        btnCycle = view.findViewById(R.id.btnPhoneCycleBrightness);
        containerPresets = view.findViewById(R.id.containerBrightnessPresets);
        tvBlueLightPct = view.findViewById(R.id.tvPhoneBlueLightPct);
        btnBlueLightToggle = view.findViewById(R.id.btnPhoneBlueLightToggle);
        sliderBlueLight = view.findViewById(R.id.sliderPhoneBlueLight);
        btnGrayscale = view.findViewById(R.id.btnPhoneGrayscale);

        view.findViewById(R.id.btnBrightnessConfigLink).setOnClickListener(v -> {
            if (tv == null) return;
            OmniTvLinkHelper.showLinkDialog(requireContext(), app, tv, updatedTv -> {
                tv = updatedTv != null ? updatedTv : app.getProfileStore().getTvById(tv.getId());
                refreshState();
            });
        });
        tvStatus.setOnClickListener(v -> refreshState());

        btnDimmerToggle.setOnClickListener(v -> runOmniAction("toggle_dimmer"));
        btnCycle.setOnClickListener(v -> runOmniAction("cycle_brightness"));
        btnCycle.setOnLongClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            runOmniAction("cycle_brightness_reverse");
            return true;
        });
        btnBlueLightToggle.setOnClickListener(v -> runOmniAction("toggle_blue_light"));
        btnGrayscale.setOnClickListener(v -> runOmniAction("toggle_grayscale"));
        view.findViewById(R.id.btnPhoneScreenOff).setOnClickListener(v -> runOmniAction("black_screen"));
        view.findViewById(R.id.btnPhonePauseOff).setOnClickListener(v -> runOmniAction("pause_screen_off"));

        toggleMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked || suppressModeListener) return;
            int mode = 0;
            if (checkedId == R.id.btnPhoneModeSystem) mode = 1;
            else if (checkedId == R.id.btnPhoneModeBoth) mode = 2;
            sendBrightnessImmediate(-1, null, mode);
        });

        sliderBrightness.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser || updatingSliders) return;
            int pct = Math.round(value);
            tvBrightnessPct.setText(getString(R.string.pad_pct_format, pct));
            if (pendingBrightnessSend != null) mainHandler.removeCallbacks(pendingBrightnessSend);
            pendingBrightnessSend = () -> sendBrightnessImmediate(pct, true, null);
            mainHandler.postDelayed(pendingBrightnessSend, 75L);
        });

        sliderBlueLight.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser || updatingSliders) return;
            int pct = Math.round(value);
            tvBlueLightPct.setText(getString(R.string.pad_pct_format, pct));
            if (pendingBlueLightSend != null) mainHandler.removeCallbacks(pendingBlueLightSend);
            pendingBlueLightSend = () -> sendBlueLightImmediate(pct);
            mainHandler.postDelayed(pendingBlueLightSend, 85L);
        });

        renderState();
        refreshState();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    private void refreshState() {
        if (tv == null || !tv.hasOmniTvToken()) {
            tvStatus.setText(R.string.omnitv_status_not_linked);
            return;
        }
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        String token = tv.getOmnitvToken();
        OmniTvClient.OmniState cached = app.getOmniTvClient().getRecentState(host, port, 45_000L);
        if (cached != null && !omniReachable) {
            omniState = cached;
            omniReachable = true;
            tvStatus.setText(getString(R.string.omnitv_status_connected, host, port));
            renderState();
        } else if (!omniReachable) {
            tvStatus.setText(getString(R.string.omnitv_status_connecting, host, port));
        }

        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().fetchState(host, port, token);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniState = st;
                    omniReachable = true;
                    tvStatus.setText(getString(R.string.omnitv_status_connected, host, port));
                    renderState();
                });
            } catch (OmniTvClient.OmniAuthException authEx) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniReachable = false;
                    tvStatus.setText(R.string.omnitv_status_auth_error);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    if (!omniReachable) {
                        tvStatus.setText(getString(R.string.omnitv_status_unreachable, host, port));
                        mainHandler.postDelayed(() -> {
                            if (isAdded() && !omniReachable) {
                                refreshState();
                            }
                        }, 1600L);
                    }
                });
            }
        });
    }

    private void sendBrightnessImmediate(int pct, Boolean enabled, Integer mode) {
        if (tv == null || !tv.hasOmniTvToken()) return;
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().setBrightness(
                        tv.getEffectiveOmniTvHost(), tv.getOmnitvPort(), tv.getOmnitvToken(),
                        pct, enabled, mode, true);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniState = st;
                    omniReachable = true;
                    renderState();
                });
            } catch (Exception ignored) {
            }
        });
    }

    private void sendBlueLightImmediate(int pct) {
        if (tv == null || !tv.hasOmniTvToken()) return;
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().setBlueLight(
                        tv.getEffectiveOmniTvHost(), tv.getOmnitvPort(), tv.getOmnitvToken(),
                        pct, pct > 0);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniState = st;
                    omniReachable = true;
                    renderState();
                });
            } catch (Exception ignored) {
            }
        });
    }

    private void runOmniAction(String action) {
        if (tv == null || !tv.hasOmniTvToken()) {
            Toast.makeText(requireContext(), R.string.extra_msg_omni_required, Toast.LENGTH_SHORT).show();
            return;
        }
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        String token = tv.getOmnitvToken();
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState st = app.getOmniTvClient().sendAction(host, port, token, action);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    omniState = st;
                    omniReachable = true;
                    tvStatus.setText(getString(R.string.omnitv_status_connected, host, port));
                    renderState();
                });
            } catch (OmniTvClient.OmniAuthException authEx) {
                mainHandler.post(() -> {
                    if (isAdded()) Toast.makeText(requireContext(), R.string.omnitv_status_auth_error, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isAdded()) Toast.makeText(requireContext(), getString(R.string.omnitv_status_unreachable, host, port), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void renderState() {
        if (!isAdded()) return;
        int dimmerPct = omniState != null ? omniState.dimmerPct : 50;
        boolean dimmerOn = omniState != null && omniState.dimmerEnabled;
        int mode = omniState != null ? omniState.brightnessMode : 0;
        int blPct = omniState != null ? (int) Math.round(omniState.blueLightDisplayPct) : 10;
        boolean blOn = omniState != null && omniState.blueLightEnabled;
        boolean grayOn = omniState != null && omniState.grayscaleEnabled;
        String levelsRaw = omniState != null && !TextUtils.isEmpty(omniState.brightnessLevels)
                ? omniState.brightnessLevels : "80,50,20";

        updatingSliders = true;
        sliderBrightness.setValue(Math.max(0, Math.min(100, dimmerPct)));
        tvBrightnessPct.setText(getString(R.string.pad_pct_format, dimmerPct));
        btnCycle.setText(getString(R.string.brightness_btn_cycle, dimmerPct));
        sliderBlueLight.setValue(Math.max(0, Math.min(100, blPct)));
        tvBlueLightPct.setText(getString(R.string.pad_pct_format, blPct));
        updatingSliders = false;

        suppressModeListener = true;
        toggleMode.check(mode == 1 ? R.id.btnPhoneModeSystem : (mode == 2 ? R.id.btnPhoneModeBoth : R.id.btnPhoneModeDimmer));
        suppressModeListener = false;

        stylePill(btnDimmerToggle, dimmerOn);
        stylePill(btnBlueLightToggle, blOn);
        btnGrayscale.setStrokeColor(ColorStateList.valueOf(ContextCompat.getColor(
                requireContext(), grayOn ? R.color.ch_primary : R.color.ch_outline)));

        renderPresets(levelsRaw, dimmerPct);
    }

    private void renderPresets(String levelsRaw, int activePct) {
        containerPresets.removeAllViews();
        String[] parts = levelsRaw.split(",");
        for (String raw : parts) {
            int p;
            try {
                p = Integer.parseInt(raw.trim());
            } catch (Exception e) {
                continue;
            }
            if (p < 1 || p > 100) continue;
            MaterialButton chip = new MaterialButton(requireContext(), null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            lp.setMarginEnd(dp(6));
            chip.setLayoutParams(lp);
            chip.setMinWidth(dp(52));
            chip.setPadding(dp(10), 0, dp(10), 0);
            chip.setText(getString(R.string.pad_pct_format, p));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setCornerRadius(dp(12));
            boolean isActive = (p == activePct);
            chip.setStrokeColor(ColorStateList.valueOf(ContextCompat.getColor(
                    requireContext(), isActive ? R.color.ch_primary : R.color.ch_outline)));
            chip.setTextColor(ContextCompat.getColor(
                    requireContext(), isActive ? R.color.ch_primary : R.color.ch_text_primary));
            chip.setOnClickListener(v -> sendBrightnessImmediate(p, true, null));
            containerPresets.addView(chip);
        }
    }

    private void stylePill(MaterialButton btn, boolean on) {
        btn.setText(on ? R.string.status_on_short : R.string.status_off_short);
        int bg = ContextCompat.getColor(requireContext(), on ? R.color.ch_primary_container : R.color.ch_surface);
        int fg = ContextCompat.getColor(requireContext(), on ? R.color.ch_on_primary_container : R.color.ch_text_secondary);
        btn.setBackgroundTintList(ColorStateList.valueOf(bg));
        btn.setTextColor(fg);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
