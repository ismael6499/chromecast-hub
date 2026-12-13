package com.nitsutech.casthub.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.core.model.TvProfile;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full remote configuration editor for OmniTV mirroring all QuickMenuOverlay subpanels across 7 tabs.
 */
public class OmniTvConfigBottomSheet extends BottomSheetDialogFragment {
    public interface Listener {
        void onOmniConfigUpdated(OmniTvClient.OmniState state);
    }

    public static final int TAB_BRIGHTNESS = 0;
    public static final int TAB_STILL_WATCHING = 1;
    public static final int TAB_NIGHT_SLEEP = 2;
    public static final int TAB_CINE_CLOCK = 3;
    public static final int TAB_MINDFUL = 4;
    public static final int TAB_AI_VOT = 5;
    public static final int TAB_BUTTONS = 6;

    private static final String ARG_TV_ID = "tv_id";
    private static final String ARG_INITIAL_TAB = "initial_tab";

    private static final String[] VOT_SOURCE_CODES = {"auto", "en", "ko", "ja"};
    private static final String[] VOT_TARGET_CODES = {"es", "en", "ko", "ja"};
    private static final String[] SPEED_METHOD_VALUES = {"bar_click", "fast_forward"};
    private static final String[] GEMINI_MODELS = {
        "gemini-4-hydrogen", "gemini-4-neon", "gemini-4-carbon",
        "gemini-4-argon", "gemini-3.8-flash", "gemini-3.5-flash-lite"
    };
    private static final String[] OPENROUTER_MODELS = {
        "@auto:free-best",
        "meta-llama/llama-3.3-70b-instruct:free",
        "google/gemini-2.0-flash-001",
        "deepseek/deepseek-chat",
        "openai/gpt-4o-mini",
        "mistralai/mistral-small-24b-instruct-2501"
    };
    private static final String[] VISION_GEMINI_MODELS = {
        "gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash", "gemini-3.8-flash"
    };

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private CastHubApp app;
    private TvProfile tv;
    private Listener listener;

    private TextView tvSubtitle;
    private HorizontalScrollView scrollTabs;
    private LinearLayout containerTabs;
    private ProgressBar progressBar;
    private NestedScrollView scrollBody;
    private LinearLayout containerFields;
    private MaterialButton btnSave;

    private int activeTab = TAB_BRIGHTNESS;
    private OmniTvClient.OmniState loadedState;
    private JsonObject workingPrefs = new JsonObject();
    private JsonObject workingCine = new JsonObject();
    private JsonArray workingAutoRules = new JsonArray();
    private JsonArray workingSleepAlarms = new JsonArray();
    private int workingBrightnessMode = 0;
    private String workingLanguage = "en";
    private String pendingGeminiKey = "";
    private String pendingOpenRouterKey = "";

    public static OmniTvConfigBottomSheet newInstance(String tvId) {
        return newInstance(tvId, TAB_BRIGHTNESS);
    }

    public static OmniTvConfigBottomSheet newInstance(String tvId, int initialTab) {
        OmniTvConfigBottomSheet sheet = new OmniTvConfigBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_TV_ID, tvId);
        args.putInt(ARG_INITIAL_TAB, Math.max(0, Math.min(TAB_BUTTONS, initialTab)));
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
        return inflater.inflate(R.layout.bottom_sheet_omnitv_config, container, false);
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog) {
            FrameLayout bottomSheet = ((BottomSheetDialog) dialog).findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                DisplayMetrics dm = new DisplayMetrics();
                requireActivity().getWindowManager().getDefaultDisplay().getMetrics(dm);
                ViewGroup.LayoutParams lp = bottomSheet.getLayoutParams();
                if (lp != null) {
                    lp.height = Math.round(dm.heightPixels * 0.90f);
                    bottomSheet.setLayoutParams(lp);
                }
                BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(bottomSheet);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                behavior.setSkipCollapsed(true);
            }
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        app = (CastHubApp) requireActivity().getApplication();
        Bundle args = getArguments();
        String tvId = args != null ? args.getString(ARG_TV_ID, "") : "";
        activeTab = args != null ? args.getInt(ARG_INITIAL_TAB, TAB_BRIGHTNESS) : TAB_BRIGHTNESS;
        tv = app.getProfileStore().getTvById(tvId);

        tvSubtitle = view.findViewById(R.id.tvOmniConfigSubtitle);
        scrollTabs = view.findViewById(R.id.scrollOmniTabs);
        containerTabs = view.findViewById(R.id.containerOmniTabs);
        progressBar = view.findViewById(R.id.progressOmniConfig);
        scrollBody = view.findViewById(R.id.scrollOmniConfigBody);
        containerFields = view.findViewById(R.id.containerOmniConfigFields);
        btnSave = view.findViewById(R.id.btnSaveOmniConfig);

        btnSave.setEnabled(false);
        btnSave.setOnClickListener(v -> saveConfig());

        renderTabs();
        loadRemoteConfig();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private void loadRemoteConfig() {
        if (tv == null || !tv.hasOmniTvToken()) {
            progressBar.setVisibility(View.GONE);
            tvSubtitle.setText(R.string.extra_msg_omni_required);
            return;
        }
        progressBar.setVisibility(View.VISIBLE);
        scrollBody.setVisibility(View.GONE);

        executor.execute(() -> {
            try {
                OmniTvClient.OmniState state = app.getOmniTvClient().fetchConfig(
                        tv.getEffectiveOmniTvHost(), tv.getOmnitvPort(), tv.getOmnitvToken());
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    progressBar.setVisibility(View.GONE);
                    scrollBody.setVisibility(View.VISIBLE);
                    btnSave.setEnabled(true);
                    initWorkingState(state);
                    renderActiveTab();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    progressBar.setVisibility(View.GONE);
                    tvSubtitle.setText(getString(R.string.omnitv_status_unreachable,
                            tv.getEffectiveOmniTvHost(), tv.getOmnitvPort()));
                });
            }
        });
    }

    private void initWorkingState(OmniTvClient.OmniState s) {
        loadedState = s;
        String label = !TextUtils.isEmpty(s.model) ? s.model : tv.getName();
        tvSubtitle.setText(getString(R.string.sheet_omnitv_config_loaded, label));
        workingPrefs = s.prefs != null ? s.prefs.deepCopy() : new JsonObject();
        workingCine = s.cinePrefs != null ? s.cinePrefs.deepCopy() : new JsonObject();
        if (!workingCine.has("cine_blue_light")) workingCine.addProperty("cine_blue_light", s.cineBlueLight);
        if (!workingCine.has("cine_dimmer")) workingCine.addProperty("cine_dimmer", s.cineDimmer);
        if (!workingCine.has("cine_timer")) workingCine.addProperty("cine_timer", s.cineTimerMin);
        workingAutoRules = s.autoBrightnessSchedules != null ? s.autoBrightnessSchedules.deepCopy() : new JsonArray();
        workingSleepAlarms = s.scheduledSleepAlarms != null ? s.scheduledSleepAlarms.deepCopy() : new JsonArray();
        workingBrightnessMode = s.brightnessMode;
        workingLanguage = !TextUtils.isEmpty(s.language) ? s.language : "en";
        if (!workingPrefs.has("auto_brightness_global_enabled")) {
            workingPrefs.addProperty("auto_brightness_global_enabled", s.autoBrightnessEnabled);
        }
        if (!workingPrefs.has("scheduled_sleep_prompt_sec")) {
            workingPrefs.addProperty("scheduled_sleep_prompt_sec", s.scheduledSleepPromptSec);
        }
    }

    private void saveConfig() {
        if (tv == null) return;
        btnSave.setEnabled(false);

        JsonObject payload = new JsonObject();
        payload.addProperty("brightnessMode", workingBrightnessMode);
        payload.addProperty("language", workingLanguage);
        payload.addProperty("autoBrightnessEnabled", getBoolPref("auto_brightness_global_enabled", false));
        payload.addProperty("scheduledSleepPromptSec", getIntPref("scheduled_sleep_prompt_sec", 60));
        if (workingPrefs.has("vot_enabled")) {
            payload.addProperty("votEnabled", getBoolPref("vot_enabled", false));
        }
        payload.add("prefs", workingPrefs.deepCopy());
        payload.add("cinePrefs", workingCine.deepCopy());
        payload.add("autoBrightnessSchedules", workingAutoRules.deepCopy());
        payload.add("scheduledSleepAlarms", workingSleepAlarms.deepCopy());
        if (!TextUtils.isEmpty(pendingGeminiKey.trim())) {
            payload.addProperty("aiGeminiKey", pendingGeminiKey.trim());
        }
        if (!TextUtils.isEmpty(pendingOpenRouterKey.trim())) {
            payload.addProperty("aiOpenRouterKey", pendingOpenRouterKey.trim());
        }

        executor.execute(() -> {
            try {
                OmniTvClient.OmniState updated = app.getOmniTvClient().updateConfig(
                        tv.getEffectiveOmniTvHost(), tv.getOmnitvPort(), tv.getOmnitvToken(), payload);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    btnSave.setEnabled(true);
                    pendingGeminiKey = "";
                    pendingOpenRouterKey = "";
                    initWorkingState(updated);
                    renderActiveTab();
                    Toast.makeText(requireContext(), R.string.sheet_omnitv_config_saved, Toast.LENGTH_SHORT).show();
                    if (listener != null) listener.onOmniConfigUpdated(updated);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    btnSave.setEnabled(true);
                    Toast.makeText(requireContext(),
                            getString(R.string.omnitv_status_unreachable,
                                    tv.getEffectiveOmniTvHost(), tv.getOmnitvPort()),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void sendTestAction(String action, int toastResId) {
        if (tv == null || !tv.hasOmniTvToken()) return;
        executor.execute(() -> {
            try {
                OmniTvClient.OmniState updated = app.getOmniTvClient().sendAction(
                        tv.getEffectiveOmniTvHost(), tv.getOmnitvPort(), tv.getOmnitvToken(), action);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    if (listener != null) listener.onOmniConfigUpdated(updated);
                    Toast.makeText(requireContext(), toastResId, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    Toast.makeText(requireContext(),
                            getString(R.string.omnitv_status_unreachable,
                                    tv.getEffectiveOmniTvHost(), tv.getOmnitvPort()),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void renderTabs() {
        containerTabs.removeAllViews();
        int[] tabLabels = {
            R.string.omnitv_tab_brightness,
            R.string.omnitv_tab_still_watching,
            R.string.omnitv_tab_night_sleep,
            R.string.omnitv_tab_cine_clock,
            R.string.omnitv_tab_mindful,
            R.string.omnitv_tab_ai_vot,
            R.string.omnitv_tab_buttons
        };
        for (int i = 0; i < tabLabels.length; i++) {
            final int tabIdx = i;
            TextView pill = new TextView(requireContext());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(8));
            pill.setLayoutParams(lp);
            pill.setPadding(dp(14), dp(8), dp(14), dp(8));
            pill.setText(tabLabels[i]);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            pill.setTypeface(null, Typeface.BOLD);

            boolean selected = (i == activeTab);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(18));
            bg.setColor(ContextCompat.getColor(requireContext(),
                    selected ? R.color.ch_primary_container : R.color.ch_surface_elevated));
            bg.setStroke(dp(1), ContextCompat.getColor(requireContext(),
                    selected ? R.color.ch_primary : R.color.ch_outline));
            pill.setBackground(bg);
            pill.setTextColor(ContextCompat.getColor(requireContext(),
                    selected ? R.color.ch_on_primary_container : R.color.ch_text_secondary));

            pill.setOnClickListener(v -> {
                if (activeTab == tabIdx) return;
                activeTab = tabIdx;
                renderTabs();
                renderActiveTab();
                scrollBody.scrollTo(0, 0);
            });
            containerTabs.addView(pill);

            if (selected) {
                pill.post(() -> {
                    int targetX = Math.max(0, pill.getLeft() - dp(32));
                    scrollTabs.smoothScrollTo(targetX, 0);
                });
            }
        }
    }

    private void renderActiveTab() {
        if (!isAdded() || loadedState == null) return;
        containerFields.removeAllViews();
        switch (activeTab) {
            case TAB_BRIGHTNESS:
                buildBrightnessTab();
                break;
            case TAB_STILL_WATCHING:
                buildStillWatchingTab();
                break;
            case TAB_NIGHT_SLEEP:
                buildNightAndSleepTab();
                break;
            case TAB_CINE_CLOCK:
                buildCineClockAutoPauseTab();
                break;
            case TAB_MINDFUL:
                buildMindfulTab();
                break;
            case TAB_AI_VOT:
                buildAiTranslatorVotTab();
                break;
            case TAB_BUTTONS:
                buildButtonsCombosTab();
                break;
        }
    }

    // -------------------------------------------------------------------------
    // Tab 0: Brightness, HUD, Quick Slider & Auto-Brightness Schedules
    // -------------------------------------------------------------------------
    private void buildBrightnessTab() {
        addSectionHeader(getString(R.string.omnitv_cfg_brightness_section));

        String[] modes = {
            getString(R.string.omnitv_mode_dimmer),
            getString(R.string.omnitv_mode_system),
            getString(R.string.omnitv_mode_both)
        };
        addCustomPickerRow(getString(R.string.omnitv_cfg_brightness_section),
                modes[Math.max(0, Math.min(2, workingBrightnessMode))],
                modes, Math.max(0, Math.min(2, workingBrightnessMode)), idx -> {
                    workingBrightnessMode = idx;
                    renderActiveTab();
                });

        addIntStepperRow(getString(R.string.omnitv_cfg_dimmer_pct), "dimmer_brightness_pct", 50, 1, 100, 5);
        addTextEditRow(getString(R.string.omnitv_cfg_levels_hint),
                getStringPref("brightness_levels_list", "80,50,20"), false,
                val -> {
                    String trimmed = val.trim();
                    if (!trimmed.isEmpty()) workingPrefs.addProperty("brightness_levels_list", trimmed);
                });
        addSwitchRow(getString(R.string.omnitv_cfg_day_reset_enabled), "grayscale_day_auto_reset_enabled", true);
        addIntStepperRow(getString(R.string.omnitv_cfg_day_reset_start), "dimmer_day_reset_start_hour", 8, 0, 23, 1);
        addIntStepperRow(getString(R.string.omnitv_cfg_day_reset_end), "dimmer_day_reset_end_hour", 19, 0, 23, 1);

        addSectionHeader(getString(R.string.omnitv_cfg_hud_section));
        addArrayPickerRow(getString(R.string.omnitv_cfg_hud_format), "brightness_hud_format_idx", 0, R.array.omnitv_hud_formats);
        addArrayPickerRow(getString(R.string.omnitv_cfg_hud_text_color), "brightness_hud_text_color_idx", 0, R.array.omnitv_clock_colors);
        addArrayPickerRow(getString(R.string.omnitv_cfg_hud_bg_color), "brightness_hud_bg_color_idx", 0, R.array.omnitv_clock_bgs);
        addIntStepperRow(getString(R.string.omnitv_cfg_hud_bg_alpha), "brightness_hud_bg_alpha_pct", 35, 0, 100, 5);
        addIntStepperRow(getString(R.string.omnitv_cfg_hud_text_alpha), "brightness_hud_text_alpha_pct", 100, 10, 100, 5);
        addArrayPickerRow(getString(R.string.omnitv_cfg_hud_pos), "brightness_hud_position_idx", 0, R.array.omnitv_clock_positions);
        addIntStepperRow(getString(R.string.omnitv_cfg_hud_size), "brightness_hud_size_sp", 16, 6, 40, 2);
        addIntStepperRow(getString(R.string.omnitv_cfg_hud_pad), "brightness_hud_padding_dp", 12, 0, 40, 2);
        addIntStepperRow(getString(R.string.omnitv_cfg_hud_x), "brightness_hud_pos_x_dp", 16, 0, 120, 4);
        addIntStepperRow(getString(R.string.omnitv_cfg_hud_y), "brightness_hud_pos_y_dp", 16, 0, 120, 4);
        addIntStepperRow(getString(R.string.omnitv_cfg_hud_duration), "brightness_hud_duration_ms", 2000, 500, 10000, 250);
        addActionButton(getString(R.string.omnitv_btn_test_hud),
                () -> sendTestAction("test_brightness_hud", R.string.omnitv_test_sent));

        addSectionHeader(getString(R.string.omnitv_cfg_slider_section));
        addArrayPickerRow(getString(R.string.omnitv_cfg_slider_orient), "quick_slider_orientation", 0, R.array.omnitv_slider_orientations);
        addArrayPickerRow(getString(R.string.omnitv_cfg_slider_step), "quick_slider_step_idx", 0, R.array.omnitv_slider_steps);
        addArrayPickerRow(getString(R.string.omnitv_cfg_slider_perp), "quick_slider_perp_action", 0, R.array.omnitv_slider_perp);
        addArrayPickerRow(getString(R.string.omnitv_cfg_slider_pos), "quick_slider_pos_idx", 0, R.array.omnitv_slider_positions);
        addArrayPickerRow(getString(R.string.omnitv_cfg_slider_timeout), "quick_slider_timeout_idx", 0, R.array.omnitv_slider_timeouts);

        addSectionHeader(getString(R.string.omnitv_cfg_auto_sched_section));
        addSwitchRow(getString(R.string.omnitv_cfg_auto_brightness), "auto_brightness_global_enabled", false);

        if (workingAutoRules.size() == 0) {
            addMutedNote(getString(R.string.omnitv_cfg_no_rules));
        } else {
            for (int i = 0; i < workingAutoRules.size(); i++) {
                final int idx = i;
                JsonObject rule = workingAutoRules.get(i).getAsJsonObject();
                boolean en = !rule.has("enabled") || rule.get("enabled").getAsBoolean();
                int sMin = rule.has("startMinutes") ? rule.get("startMinutes").getAsInt() : 480;
                int eMin = rule.has("endMinutes") ? rule.get("endMinutes").getAsInt() : 1140;
                boolean useFirst = rule.has("useFirstLevel") && rule.get("useFirstLevel").getAsBoolean();
                int pct = rule.has("brightnessPct") ? rule.get("brightnessPct").getAsInt() : 80;
                String title = String.format(Locale.US, "%s %s - %s",
                        en ? "●" : "○", fmtMin(sMin), fmtMin(eMin));
                String sub = useFirst
                        ? getString(R.string.omnitv_sched_target_first)
                        : getString(R.string.omnitv_sched_target_custom, pct);
                addEditableCard(title, sub, en, () -> showAutoBrightnessRuleDialog(idx));
            }
        }
        addActionButton(getString(R.string.omnitv_btn_add_rule), () -> showAutoBrightnessRuleDialog(-1));
    }

    // -------------------------------------------------------------------------
    // Tab 1: Still Watching?
    // -------------------------------------------------------------------------
    private void buildStillWatchingTab() {
        addSectionHeader(getString(R.string.omnitv_cfg_sw_section));
        addSwitchRow(getString(R.string.omnitv_cfg_still_watching), "still_watching", false);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_interval), "still_watching_interval", 30, 5, 360, 5);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_timeout), "still_watching_timeout", 30, 5, 180, 5);

        addSwitchRow(getString(R.string.omnitv_cfg_sw_beep), "still_watching_beep", true);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_beep_delay), "still_watching_beep_delay", 9, 0, 120, 1);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_beep_interval), "still_watching_beep_interval", 10, 1, 60, 1);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_beep_vol), "still_watching_beep_volume", 65, 1, 100, 5);
        addArrayPickerRow(getString(R.string.omnitv_cfg_sw_beep_tone), "still_watching_beep_tone", 0, R.array.omnitv_sw_tones);
        addActionButton(getString(R.string.omnitv_btn_test_beep),
                () -> sendTestAction("test_still_watching_beep", R.string.omnitv_test_sent));

        addArrayPickerRow(getString(R.string.omnitv_cfg_sw_action), "still_watching_action", 0, R.array.omnitv_sw_actions);
        addArrayPickerRow(getString(R.string.omnitv_cfg_sw_pos), "still_watching_pos", 0, R.array.omnitv_sw_positions);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_alpha), "still_watching_alpha", 85, 10, 100, 5);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_size), "still_watching_size", 14, 10, 36, 2);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_x), "still_watching_x", 16, 0, 120, 4);
        addIntStepperRow(getString(R.string.omnitv_cfg_sw_y), "still_watching_y", 16, 0, 120, 4);
    }

    // -------------------------------------------------------------------------
    // Tab 2: Night Schedule, OLED Saver & Scheduled Sleep Alarms
    // -------------------------------------------------------------------------
    private void buildNightAndSleepTab() {
        addSectionHeader(getString(R.string.omnitv_cfg_night_section));
        addSwitchRow(getString(R.string.omnitv_cfg_night_enabled), "night_schedule", false);
        addIntStepperRow(getString(R.string.omnitv_cfg_night_start), "night_start", 22, 0, 23, 1);
        addIntStepperRow(getString(R.string.omnitv_cfg_night_end), "night_end", 7, 0, 23, 1);
        addIntStepperRow(getString(R.string.omnitv_cfg_night_blue), "night_blue_light", 40, 0, 800, 20);
        addIntStepperRow(getString(R.string.omnitv_cfg_night_dimmer), "night_dimmer", 50, 1, 100, 5);

        addSectionHeader(getString(R.string.omnitv_cfg_protection_section));
        addSwitchRow(getString(R.string.omnitv_cfg_oled_enabled), "oled_saver", false);
        addIntStepperRow(getString(R.string.omnitv_cfg_oled_minutes), "oled_minutes", 5, 1, 120, 1);
        addArrayPickerRow(getString(R.string.omnitv_cfg_oled_mode), "oled_mode", 0, R.array.omnitv_oled_modes);

        addSectionHeader(getString(R.string.omnitv_cfg_sched_sleep_section));
        addIntStepperRow(getString(R.string.omnitv_cfg_sched_prompt), "scheduled_sleep_prompt_sec", 60, 0, 300, 15);
        if (workingSleepAlarms.size() == 0) {
            addMutedNote(getString(R.string.omnitv_cfg_no_alarms));
        } else {
            for (int i = 0; i < workingSleepAlarms.size(); i++) {
                final int idx = i;
                JsonObject a = workingSleepAlarms.get(i).getAsJsonObject();
                boolean en = !a.has("enabled") || a.get("enabled").getAsBoolean();
                int h = a.has("hour") ? a.get("hour").getAsInt() : 23;
                int m = a.has("minute") ? a.get("minute").getAsInt() : 30;
                String days = a.has("days") ? a.get("days").getAsString() : "1,2,3,4,5,6,7";
                String skip = a.has("skipDate") ? a.get("skipDate").getAsString() : "";
                String title = String.format(Locale.US, "%s %02d:%02d", en ? "●" : "○", h, m);
                String sub = days + (!skip.isEmpty() ? (" · " + getString(R.string.omnitv_alarm_skip_active, skip)) : "");
                addEditableCard(title, sub, en, () -> showSleepAlarmDialog(idx));
            }
        }
        addActionButton(getString(R.string.omnitv_btn_add_alarm), () -> showSleepAlarmDialog(-1));
    }

    // -------------------------------------------------------------------------
    // Tab 3: Cinema Mode, On-Screen Clock & Video Auto-Pause
    // -------------------------------------------------------------------------
    private void buildCineClockAutoPauseTab() {
        addSectionHeader(getString(R.string.omnitv_cfg_cine_section));
        addCineSwitchRow(getString(R.string.omnitv_cfg_cine_bl), "cine_blue_light", true);
        addCineSwitchRow(getString(R.string.omnitv_cfg_cine_dimmer), "cine_dimmer", false);
        addCineIntStepperRow(getString(R.string.omnitv_cfg_cine_timer), "cine_timer", 0, 0, 240, 15);

        addSectionHeader(getString(R.string.omnitv_cfg_clock_section));
        addSwitchRow(getString(R.string.omnitv_cfg_clock_enabled), "clock", false);
        addArrayPickerRow(getString(R.string.omnitv_cfg_clock_text_color), "clock_text_color_idx", 0, R.array.omnitv_clock_colors);
        addArrayPickerRow(getString(R.string.omnitv_cfg_clock_bg_color), "clock_bg_color_idx", 0, R.array.omnitv_clock_bgs);
        addIntStepperRow(getString(R.string.omnitv_cfg_clock_bg_alpha), "clock_bg_alpha_pct", 35, 0, 100, 5);
        addIntStepperRow(getString(R.string.omnitv_cfg_clock_text_alpha), "clock_text_alpha_pct", 100, 10, 100, 5);
        addArrayPickerRow(getString(R.string.omnitv_cfg_clock_pos), "clock_position_idx", 0, R.array.omnitv_clock_positions);
        addIntStepperRow(getString(R.string.omnitv_cfg_clock_size), "clock_size_sp", 16, 6, 40, 2);
        addIntStepperRow(getString(R.string.omnitv_cfg_clock_pad), "clock_padding_dp", 12, 0, 40, 2);
        addIntStepperRow(getString(R.string.omnitv_cfg_clock_x), "clock_pos_x_dp", 16, 0, 120, 4);
        addIntStepperRow(getString(R.string.omnitv_cfg_clock_y), "clock_pos_y_dp", 16, 0, 120, 4);

        addSectionHeader(getString(R.string.omnitv_cfg_autopause_section));
        addArrayPickerRow(getString(R.string.omnitv_cfg_autopause_mode), "auto_pause_mode", 0, R.array.omnitv_autopause_modes);
        addIntStepperRow(getString(R.string.omnitv_cfg_autopause_count), "auto_pause_playlist_count", 2, 1, 50, 1);
        addSwitchRow(getString(R.string.omnitv_cfg_autopause_black), "auto_pause_black_screen", false);
        addSwitchRow(getString(R.string.omnitv_cfg_autodismiss_upnext), "auto_dismiss_up_next", true);
    }

    // -------------------------------------------------------------------------
    // Tab 4: Mindful Delay
    // -------------------------------------------------------------------------
    private void buildMindfulTab() {
        addSectionHeader(getString(R.string.omnitv_cfg_mindful_section));
        addSwitchRow(getString(R.string.omnitv_cfg_mindful_delay), "mindful_delay_enabled", false);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_secs), "mindful_delay_seconds", 60, 5, 300, 5);
        addArrayPickerRow(getString(R.string.omnitv_cfg_mindful_cancel), "mindful_delay_cancel_action", 0, R.array.omnitv_mindful_cancels);
        addArrayPickerRow(getString(R.string.omnitv_cfg_mindful_session_mode), "mindful_delay_session_mode", 0, R.array.omnitv_mindful_sessions);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_sess_hrs), "mindful_delay_session_hours", 0, 0, 23, 1);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_sess_mins), "mindful_delay_session_mins", 30, 0, 59, 5);
        addArrayPickerRow(getString(R.string.omnitv_cfg_mindful_msg), "mindful_delay_msg_idx", 0, R.array.omnitv_mindful_msgs);
        addArrayPickerRow(getString(R.string.omnitv_cfg_mindful_pos), "mindful_delay_pos_idx", 0, R.array.omnitv_mindful_positions);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_alpha), "mindful_delay_bg_alpha_pct", 90, 10, 100, 5);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_size), "mindful_delay_text_size_sp", 16, 10, 36, 2);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_pad), "mindful_delay_pad_dp", 16, 0, 48, 4);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_x), "mindful_delay_pos_x_dp", 0, -200, 200, 8);
        addIntStepperRow(getString(R.string.omnitv_cfg_mindful_y), "mindful_delay_pos_y_dp", 0, -200, 200, 8);

        addActionButton(getString(R.string.omnitv_btn_test_mindful),
                () -> sendTestAction("test_mindful_delay", R.string.omnitv_test_sent));
        addActionButton(getString(R.string.omnitv_btn_clear_sessions),
                () -> sendTestAction("clear_mindful_sessions", R.string.omnitv_sessions_cleared));

        addSectionHeader(getString(R.string.omnitv_cfg_mindful_apps));
        String[][] apps = {
            {"mindful_app_youtube", String.valueOf(R.string.omnitv_app_youtube)},
            {"mindful_app_netflix", String.valueOf(R.string.omnitv_app_netflix)},
            {"mindful_app_disney", String.valueOf(R.string.omnitv_app_disney)},
            {"mindful_app_prime", String.valueOf(R.string.omnitv_app_prime)},
            {"mindful_app_max", String.valueOf(R.string.omnitv_app_max)},
            {"mindful_app_star", String.valueOf(R.string.omnitv_app_star)},
            {"mindful_app_twitch", String.valueOf(R.string.omnitv_app_twitch)},
            {"mindful_app_tiktok", String.valueOf(R.string.omnitv_app_tiktok)},
            {"mindful_app_smarttube", String.valueOf(R.string.omnitv_app_smarttube)},
            {"mindful_app_stremio", String.valueOf(R.string.omnitv_app_stremio)},
            {"mindful_app_plex", String.valueOf(R.string.omnitv_app_plex)}
        };
        for (String[] pair : apps) {
            boolean defOn = "mindful_app_youtube".equals(pair[0]) || "mindful_app_tiktok".equals(pair[0]);
            addSwitchRow(getString(Integer.parseInt(pair[1])), pair[0], defOn);
        }
    }

    // -------------------------------------------------------------------------
    // Tab 5: AI Assistant, Screen Translator & Comments, Live VOT
    // -------------------------------------------------------------------------
    private void buildAiTranslatorVotTab() {
        addSectionHeader(getString(R.string.omnitv_cfg_vot_section));
        addSwitchRow(getString(R.string.omnitv_cfg_vot_enabled), "vot_enabled", false);
        addStringCodePickerRow(getString(R.string.omnitv_cfg_vot_source), "vot_source_lang", "auto",
                VOT_SOURCE_CODES, getResources().getStringArray(R.array.omnitv_vot_sources), false);
        addStringCodePickerRow(getString(R.string.omnitv_cfg_vot_target), "vot_target_lang", "es",
                VOT_TARGET_CODES, getResources().getStringArray(R.array.omnitv_vot_targets), false);
        addArrayPickerRow(getString(R.string.omnitv_cfg_vot_provider), "vot_translation_provider", 0, R.array.omnitv_vot_providers);
        addStringCodePickerRow(getString(R.string.omnitv_cfg_vot_or_model), "vot_openrouter_model",
                OPENROUTER_MODELS[0], OPENROUTER_MODELS, OPENROUTER_MODELS, true);
        addFloatStepperRow(getString(R.string.omnitv_cfg_vot_rate), "vot_speech_rate", 2.0f, 0.8f, 2.5f, 0.1f);
        addFloatStepperRow(getString(R.string.omnitv_cfg_vot_vol), "vot_tts_volume", 1.0f, 0.1f, 1.0f, 0.05f);
        addArrayPickerRow(getString(R.string.omnitv_cfg_vot_ducking), "vot_ducking_mode", 0, R.array.omnitv_vot_ducking);
        addSwitchRow(getString(R.string.omnitv_cfg_vot_subs), "vot_show_subtitles", true);
        addSwitchRow(getString(R.string.omnitv_cfg_vot_bilingual), "vot_bilingual", false);
        addSwitchRow(getString(R.string.omnitv_cfg_vot_local_only), "vot_local_voice_only", false);
        addActionButton(getString(R.string.omnitv_btn_test_vot),
                () -> sendTestAction("test_vot_voice", R.string.omnitv_test_sent));

        addSectionHeader(getString(R.string.omnitv_cfg_ai_section));
        String[] aiProvs = {getString(R.string.omnitv_ai_gemini), getString(R.string.omnitv_ai_openrouter)};
        int curAiProv = Math.max(0, Math.min(1, getIntPref("ai_provider", 0)));
        addCustomPickerRow(getString(R.string.omnitv_cfg_ai_section), aiProvs[curAiProv], aiProvs, curAiProv, idx -> {
            workingPrefs.addProperty("ai_provider", idx);
            renderActiveTab();
        });
        String textModelKey = curAiProv == 0 ? "ai_gemini_model" : "ai_openrouter_model";
        String[] textModels = curAiProv == 0 ? GEMINI_MODELS : OPENROUTER_MODELS;
        addStringCodePickerRow(getString(R.string.omnitv_cfg_ai_model_hint), textModelKey,
                textModels[0], textModels, textModels, true);

        String visionModelKey = curAiProv == 0 ? "ai_gemini_vision_model" : "ai_openrouter_vision_model";
        String[] visionModels = curAiProv == 0 ? VISION_GEMINI_MODELS : OPENROUTER_MODELS;
        addStringCodePickerRow(getString(R.string.omnitv_cfg_ai_vision_model), visionModelKey,
                visionModels[0], visionModels, visionModels, true);

        addArrayPickerRow(getString(R.string.omnitv_cfg_ai_voice_trigger), "ai_voice_trigger_mode", 0, R.array.omnitv_ai_voice_triggers);
        addIntStepperRow(getString(R.string.omnitv_cfg_ai_voice_hold), "ai_voice_hold_duration_ms", 800, 300, 3000, 100);
        addArrayPickerRow(getString(R.string.omnitv_cfg_ai_voice_mode), "ai_voice_interaction_mode", 0, R.array.omnitv_ai_voice_modes);
        addSectionHeader(getString(R.string.omnitv_cfg_dictation_section));
        addArrayPickerRow(getString(R.string.omnitv_cfg_dictation_language), "dictation_language_idx", 1, R.array.omnitv_dictation_languages);
        addSwitchRow(getString(R.string.omnitv_cfg_dictation_replace), "dictation_replace_existing", true);
        addSwitchRow(getString(R.string.omnitv_cfg_dictation_review), "dictation_review_enabled", false);
        addSwitchRow(getString(R.string.omnitv_cfg_dictation_korean), "dictation_korean_enabled", false);
        addSwitchRow(getString(R.string.omnitv_cfg_dictation_japanese), "dictation_japanese_enabled", false);

        String[] langs = getResources().getStringArray(R.array.omnitv_langs);
        int langIdx = "es".equalsIgnoreCase(workingLanguage) ? 1 : 0;
        addCustomPickerRow(getString(R.string.omnitv_cfg_lang_label), langs[langIdx], langs, langIdx, idx -> {
            workingLanguage = idx == 1 ? "es" : "en";
            renderActiveTab();
        });

        addTextEditRow(getString(R.string.omnitv_cfg_gemini_key) + " · "
                        + getString(loadedState.hasAiGeminiKey ? R.string.omnitv_cfg_api_key_set : R.string.omnitv_cfg_api_key_unset),
                pendingGeminiKey, true, val -> pendingGeminiKey = val);
        addTextEditRow(getString(R.string.omnitv_cfg_openrouter_key) + " · "
                        + getString(loadedState.hasAiOpenRouterKey ? R.string.omnitv_cfg_api_key_set : R.string.omnitv_cfg_api_key_unset),
                pendingOpenRouterKey, true, val -> pendingOpenRouterKey = val);

        addSectionHeader(getString(R.string.omnitv_cfg_trans_section));
        addArrayPickerRow(getString(R.string.omnitv_cfg_trans_source), "translate_source_lang_idx", 0, R.array.omnitv_trans_sources);
        addArrayPickerRow(getString(R.string.omnitv_cfg_trans_target), "translate_target_lang_idx", 0, R.array.omnitv_trans_targets);
        addSwitchRow(getString(R.string.omnitv_cfg_trans_autopause), "translate_auto_pause", true);
        addSwitchRow(getString(R.string.omnitv_cfg_trans_autoresume), "translate_auto_resume", true);
        addSwitchRow(getString(R.string.omnitv_cfg_trans_topbar), "translate_show_top_bar", false);
        addIntStepperRow(getString(R.string.omnitv_cfg_trans_alpha), "translate_bg_alpha_pct", 85, 10, 100, 5);
        addIntStepperRow(getString(R.string.omnitv_cfg_trans_size), "translate_text_size_sp", 14, 10, 32, 2);
        addSwitchRow(getString(R.string.omnitv_cfg_tt_pager_top), "tt_pagination_at_top", false);
        addArrayPickerRow(getString(R.string.omnitv_cfg_tt_sort), "tt_comments_sort_mode", 0, R.array.omnitv_tt_sort_modes);
        addIntStepperRow(getString(R.string.omnitv_cfg_tt_page_size), "tt_comments_page_size", 10, 5, 50, 5);
    }

    // -------------------------------------------------------------------------
    // Tab 6: Speed, Button Remapping & Combos
    // -------------------------------------------------------------------------
    private void buildButtonsCombosTab() {
        addSectionHeader(getString(R.string.omnitv_cfg_speed_section));
        addStringCodePickerRow(getString(R.string.omnitv_cfg_speed_method), "speed_toggle_method", "bar_click",
                SPEED_METHOD_VALUES, getResources().getStringArray(R.array.omnitv_speed_methods), false);
        addSwitchRow(getString(R.string.omnitv_cfg_combos_enabled), "btn_combos_enabled", true);

        addButtonSection("mute", getString(R.string.omnitv_cfg_btn_mute), 1, 7, 8, 23, 2);
        addButtonSection("youtube_190", getString(R.string.omnitv_cfg_btn_yt), 5, 4, 33, 0, 3);
        addButtonSection("youtube_189", getString(R.string.omnitv_cfg_btn_input), 5, 0, 33, 0, 4);

        addSectionHeader(getString(R.string.omnitv_cfg_combos_section));
        addActionPickerRow(getString(R.string.omnitv_combo_mute_ok_1), "combo_mute_ok_action", 23);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_ok_2), "combo_mute_ok_2_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_right_1), "combo_mute_right_action", 24);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_right_2), "combo_mute_right_2_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_left_1), "combo_mute_left_action", 25);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_left_2), "combo_mute_left_2_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_up_1), "combo_mute_up_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_up_2), "combo_mute_up_2_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_down_1), "combo_mute_down_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_mute_down_2), "combo_mute_down_2_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_yt_mute_1), "combo_youtube190_mute_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_yt_mute_2), "combo_youtube190_mute_2_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_input_ok_1), "combo_input_ok_action", 0);
        addActionPickerRow(getString(R.string.omnitv_combo_input_ok_2), "combo_input_ok_2_action", 0);
    }

    private void addButtonSection(String btnKey, String title, int d1, int d2, int d3, int d4, int dLong) {
        addSectionHeader(title);
        addActionPickerRow(getString(R.string.omnitv_cfg_click_1), "btn_" + btnKey + "_click_1_action", d1);
        addActionPickerRow(getString(R.string.omnitv_cfg_click_2), "btn_" + btnKey + "_click_2_action", d2);
        addActionPickerRow(getString(R.string.omnitv_cfg_click_3), "btn_" + btnKey + "_click_3_action", d3);
        addActionPickerRow(getString(R.string.omnitv_cfg_click_4), "btn_" + btnKey + "_click_4_action", d4);
        addActionPickerRow(getString(R.string.omnitv_cfg_click_long), "btn_" + btnKey + "_long_action", dLong);
        addIntStepperRow(getString(R.string.omnitv_cfg_long_ms), "btn_" + btnKey + "_long_duration_ms", 500, 250, 2000, 50);
    }

    // -------------------------------------------------------------------------
    // Dialog Editors for Auto-Brightness Rules & Sleep Alarms
    // -------------------------------------------------------------------------
    private void showAutoBrightnessRuleDialog(int editIdx) {
        boolean isNew = editIdx < 0;
        JsonObject existing = isNew ? new JsonObject() : workingAutoRules.get(editIdx).getAsJsonObject();

        final boolean[] enabled = {!existing.has("enabled") || existing.get("enabled").getAsBoolean()};
        final int[] startMin = {existing.has("startMinutes") ? existing.get("startMinutes").getAsInt() : 21 * 60};
        final int[] endMin = {existing.has("endMinutes") ? existing.get("endMinutes").getAsInt() : 23 * 60 + 59};
        final boolean[] useFirst = {existing.has("useFirstLevel") && existing.get("useFirstLevel").getAsBoolean()};
        final int[] pct = {existing.has("brightnessPct") ? existing.get("brightnessPct").getAsInt() : 80};

        LinearLayout box = new LinearLayout(requireContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        MaterialSwitch swEn = new MaterialSwitch(requireContext());
        swEn.setText(R.string.omnitv_sched_enabled);
        swEn.setChecked(enabled[0]);
        swEn.setOnCheckedChangeListener((b, c) -> enabled[0] = c);
        box.addView(swEn);

        TextInputLayout tilStart = new TextInputLayout(requireContext());
        tilStart.setHint(getString(R.string.omnitv_sched_start));
        EditText etStart = new EditText(requireContext());
        etStart.setText(fmtMin(startMin[0]));
        tilStart.addView(etStart);
        box.addView(tilStart);

        TextInputLayout tilEnd = new TextInputLayout(requireContext());
        tilEnd.setHint(getString(R.string.omnitv_sched_end));
        EditText etEnd = new EditText(requireContext());
        etEnd.setText(fmtMin(endMin[0]));
        tilEnd.addView(etEnd);
        box.addView(tilEnd);

        MaterialSwitch swFirst = new MaterialSwitch(requireContext());
        swFirst.setText(R.string.omnitv_sched_use_first);
        swFirst.setChecked(useFirst[0]);
        swFirst.setOnCheckedChangeListener((b, c) -> useFirst[0] = c);
        box.addView(swFirst);

        TextInputLayout tilPct = new TextInputLayout(requireContext());
        tilPct.setHint(getString(R.string.omnitv_sched_pct));
        EditText etPct = new EditText(requireContext());
        etPct.setInputType(InputType.TYPE_CLASS_NUMBER);
        etPct.setText(String.valueOf(pct[0]));
        tilPct.addView(etPct);
        box.addView(tilPct);

        MaterialAlertDialogBuilder dlg = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.omnitv_sched_edit_title)
                .setView(box)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    int s = parseHm(etStart.getText().toString(), startMin[0]);
                    int e = parseHm(etEnd.getText().toString(), endMin[0]);
                    int p = clamp(parseIntSafe(etPct.getText().toString(), pct[0]), 1, 100);
                    JsonObject obj = new JsonObject();
                    obj.addProperty("id", existing.has("id") ? existing.get("id").getAsString() : UUID.randomUUID().toString());
                    obj.addProperty("enabled", enabled[0]);
                    obj.addProperty("startMinutes", s);
                    obj.addProperty("endMinutes", e);
                    obj.addProperty("useFirstLevel", useFirst[0]);
                    obj.addProperty("brightnessPct", p);
                    if (isNew) workingAutoRules.add(obj);
                    else workingAutoRules.set(editIdx, obj);
                    renderActiveTab();
                })
                .setNegativeButton(android.R.string.cancel, null);
        if (!isNew) {
            dlg.setNeutralButton(R.string.omnitv_btn_delete, (d, w) -> {
                workingAutoRules.remove(editIdx);
                renderActiveTab();
            });
        }
        dlg.show();
    }

    private void showSleepAlarmDialog(int editIdx) {
        boolean isNew = editIdx < 0;
        JsonObject existing = isNew ? new JsonObject() : workingSleepAlarms.get(editIdx).getAsJsonObject();

        final boolean[] enabled = {!existing.has("enabled") || existing.get("enabled").getAsBoolean()};
        int h = existing.has("hour") ? existing.get("hour").getAsInt() : 23;
        int m = existing.has("minute") ? existing.get("minute").getAsInt() : 30;
        String days = existing.has("days") ? existing.get("days").getAsString() : "1,2,3,4,5,6,7";
        String skip = existing.has("skipDate") ? existing.get("skipDate").getAsString() : "";
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());

        LinearLayout box = new LinearLayout(requireContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        MaterialSwitch swEn = new MaterialSwitch(requireContext());
        swEn.setText(R.string.omnitv_sched_enabled);
        swEn.setChecked(enabled[0]);
        swEn.setOnCheckedChangeListener((b, c) -> enabled[0] = c);
        box.addView(swEn);

        TextInputLayout tilTime = new TextInputLayout(requireContext());
        tilTime.setHint(getString(R.string.omnitv_alarm_time));
        EditText etTime = new EditText(requireContext());
        etTime.setText(String.format(Locale.US, "%02d:%02d", h, m));
        tilTime.addView(etTime);
        box.addView(tilTime);

        TextInputLayout tilDays = new TextInputLayout(requireContext());
        tilDays.setHint(getString(R.string.omnitv_alarm_days));
        EditText etDays = new EditText(requireContext());
        etDays.setText(days);
        tilDays.addView(etDays);
        box.addView(tilDays);

        final boolean[] skipToday = {today.equals(skip)};
        MaterialSwitch swSkip = new MaterialSwitch(requireContext());
        swSkip.setText(R.string.omnitv_alarm_skip_today);
        swSkip.setChecked(skipToday[0]);
        swSkip.setOnCheckedChangeListener((b, c) -> skipToday[0] = c);
        box.addView(swSkip);

        MaterialAlertDialogBuilder dlg = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.omnitv_alarm_edit_title)
                .setView(box)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    int totalMin = parseHm(etTime.getText().toString(), h * 60 + m);
                    String newDays = etDays.getText().toString().trim();
                    if (newDays.isEmpty()) newDays = "1,2,3,4,5,6,7";
                    JsonObject obj = new JsonObject();
                    obj.addProperty("id", existing.has("id") ? existing.get("id").getAsString() : UUID.randomUUID().toString());
                    obj.addProperty("hour", totalMin / 60);
                    obj.addProperty("minute", totalMin % 60);
                    obj.addProperty("days", newDays);
                    obj.addProperty("enabled", enabled[0]);
                    obj.addProperty("skipDate", skipToday[0] ? today : "");
                    if (isNew) workingSleepAlarms.add(obj);
                    else workingSleepAlarms.set(editIdx, obj);
                    renderActiveTab();
                })
                .setNegativeButton(android.R.string.cancel, null);
        if (!isNew) {
            dlg.setNeutralButton(R.string.omnitv_btn_delete, (d, w) -> {
                workingSleepAlarms.remove(editIdx);
                renderActiveTab();
            });
        }
        dlg.show();
    }

    // -------------------------------------------------------------------------
    // Reusable UI Row Builders
    // -------------------------------------------------------------------------
    private void addSectionHeader(String title) {
        TextView tv = new TextView(requireContext());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        lp.bottomMargin = dp(6);
        tv.setLayoutParams(lp);
        tv.setText(title);
        tv.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_primary));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(null, Typeface.BOLD);
        containerFields.addView(tv);
    }

    private void addMutedNote(String msg) {
        TextView tv = new TextView(requireContext());
        tv.setPadding(dp(4), dp(4), dp(4), dp(6));
        tv.setText(msg);
        tv.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_text_secondary));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        containerFields.addView(tv);
    }

    private void addSwitchRow(String label, String key, boolean defVal) {
        MaterialSwitch sw = new MaterialSwitch(requireContext());
        sw.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sw.setText(label);
        sw.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_text_primary));
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sw.setPadding(0, dp(4), 0, dp(4));
        sw.setChecked(getBoolPref(key, defVal));
        sw.setOnCheckedChangeListener((btn, checked) -> workingPrefs.addProperty(key, checked));
        containerFields.addView(sw);
    }

    private void addCineSwitchRow(String label, String key, boolean defVal) {
        MaterialSwitch sw = new MaterialSwitch(requireContext());
        sw.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sw.setText(label);
        sw.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_text_primary));
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sw.setPadding(0, dp(4), 0, dp(4));
        boolean checked = workingCine.has(key) ? workingCine.get(key).getAsBoolean() : defVal;
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((btn, isChecked) -> workingCine.addProperty(key, isChecked));
        containerFields.addView(sw);
    }

    private void addCineIntStepperRow(String label, String key, int defVal, int min, int max, int step) {
        int val = workingCine.has(key) ? workingCine.get(key).getAsInt() : defVal;
        addStepperRowInternal(label, val, min, max, step, newVal -> workingCine.addProperty(key, newVal));
    }

    private void addIntStepperRow(String label, String key, int defVal, int min, int max, int step) {
        int val = getIntPref(key, defVal);
        addStepperRowInternal(label, val, min, max, step, newVal -> workingPrefs.addProperty(key, newVal));
    }

    private interface IntConsumer {
        void accept(int val);
    }

    private void addStepperRowInternal(String label, int initial, int min, int max, int step, IntConsumer onChange) {
        final int[] cur = {clamp(initial, min, max)};
        LinearLayout row = makeCardRow();
        TextView tvLabel = makeRowLabel(label);
        row.addView(tvLabel);

        TextView btnMinus = makeStepBtn("-");
        TextView tvVal = new TextView(requireContext());
        tvVal.setText(String.valueOf(cur[0]));
        tvVal.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_primary));
        tvVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvVal.setTypeface(null, Typeface.BOLD);
        tvVal.setMinWidth(dp(44));
        tvVal.setGravity(Gravity.CENTER);
        tvVal.setPadding(dp(6), dp(6), dp(6), dp(6));

        TextView btnPlus = makeStepBtn("+");

        btnMinus.setOnClickListener(v -> {
            cur[0] = clamp(cur[0] - step, min, max);
            tvVal.setText(String.valueOf(cur[0]));
            onChange.accept(cur[0]);
        });
        btnPlus.setOnClickListener(v -> {
            cur[0] = clamp(cur[0] + step, min, max);
            tvVal.setText(String.valueOf(cur[0]));
            onChange.accept(cur[0]);
        });
        tvVal.setOnClickListener(v -> {
            EditText input = new EditText(requireContext());
            input.setInputType(InputType.TYPE_CLASS_NUMBER | (min < 0 ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
            input.setText(String.valueOf(cur[0]));
            input.selectAll();
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(label)
                    .setView(input)
                    .setPositiveButton(android.R.string.ok, (d, w) -> {
                        cur[0] = clamp(parseIntSafe(input.getText().toString(), cur[0]), min, max);
                        tvVal.setText(String.valueOf(cur[0]));
                        onChange.accept(cur[0]);
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });

        row.addView(btnMinus);
        row.addView(tvVal);
        row.addView(btnPlus);
        containerFields.addView(row);
    }

    private void addFloatStepperRow(String label, String key, float defVal, float min, float max, float step) {
        final float[] cur = {Math.max(min, Math.min(max, getFloatPref(key, defVal)))};
        LinearLayout row = makeCardRow();
        row.addView(makeRowLabel(label));

        TextView btnMinus = makeStepBtn("-");
        TextView tvVal = new TextView(requireContext());
        tvVal.setText(String.format(Locale.US, "%.2f", cur[0]));
        tvVal.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_primary));
        tvVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvVal.setTypeface(null, Typeface.BOLD);
        tvVal.setMinWidth(dp(48));
        tvVal.setGravity(Gravity.CENTER);
        tvVal.setPadding(dp(6), dp(6), dp(6), dp(6));
        TextView btnPlus = makeStepBtn("+");

        btnMinus.setOnClickListener(v -> {
            cur[0] = Math.round(Math.max(min, cur[0] - step) * 100f) / 100f;
            tvVal.setText(String.format(Locale.US, "%.2f", cur[0]));
            workingPrefs.addProperty(key, cur[0]);
        });
        btnPlus.setOnClickListener(v -> {
            cur[0] = Math.round(Math.min(max, cur[0] + step) * 100f) / 100f;
            tvVal.setText(String.format(Locale.US, "%.2f", cur[0]));
            workingPrefs.addProperty(key, cur[0]);
        });

        row.addView(btnMinus);
        row.addView(tvVal);
        row.addView(btnPlus);
        containerFields.addView(row);
    }

    private void addArrayPickerRow(String label, String key, int defIdx, int arrayResId) {
        String[] labels = getResources().getStringArray(arrayResId);
        int curIdx = Math.max(0, Math.min(labels.length - 1, getIntPref(key, defIdx)));
        addCustomPickerRow(label, labels[curIdx], labels, curIdx, idx -> {
            workingPrefs.addProperty(key, idx);
            renderActiveTab();
        });
    }

    private void addStringCodePickerRow(
            String label,
            String key,
            String defVal,
            String[] codes,
            String[] labels,
            boolean allowCustom) {
        String curCode = getStringPref(key, defVal);
        int selectedIdx = -1;
        String display = curCode;
        for (int i = 0; i < codes.length; i++) {
            if (codes[i].equals(curCode)) {
                selectedIdx = i;
                display = i < labels.length ? labels[i] : curCode;
                break;
            }
        }
        addCustomPickerRow(label, display, labels, selectedIdx, idx -> {
            if (idx >= 0 && idx < codes.length) {
                workingPrefs.addProperty(key, codes[idx]);
                renderActiveTab();
            }
        });
        if (allowCustom) {
            addTextEditRow(label, curCode, false, val -> {
                if (!val.trim().isEmpty()) workingPrefs.addProperty(key, val.trim());
            });
        }
    }

    private void addActionPickerRow(String label, String key, int defActionId) {
        List<String> names = loadedState != null && loadedState.actionNames != null
                ? loadedState.actionNames : new ArrayList<>();
        if (names.isEmpty()) {
            addIntStepperRow(label, key, defActionId, 0, 45, 1);
            return;
        }
        String[] labels = names.toArray(new String[0]);
        int cur = Math.max(0, Math.min(labels.length - 1, getIntPref(key, defActionId)));
        addCustomPickerRow(label, labels[cur], labels, cur, idx -> {
            workingPrefs.addProperty(key, idx);
            renderActiveTab();
        });
    }

    private void addCustomPickerRow(String label, String valueDisplay, String[] options, int checkedIdx, IntConsumer onPick) {
        LinearLayout row = makeCardRow();
        row.setClickable(true);
        row.setFocusable(true);
        row.addView(makeRowLabel(label));

        TextView tvVal = new TextView(requireContext());
        tvVal.setText(valueDisplay + "  ▾");
        tvVal.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_primary));
        tvVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvVal.setTypeface(null, Typeface.BOLD);
        tvVal.setGravity(Gravity.END);
        tvVal.setMaxWidth(dp(180));
        tvVal.setEllipsize(TextUtils.TruncateAt.END);
        tvVal.setMaxLines(2);
        row.addView(tvVal);

        row.setOnClickListener(v -> new MaterialAlertDialogBuilder(requireContext())
                .setTitle(label)
                .setSingleChoiceItems(options, checkedIdx, (d, which) -> {
                    d.dismiss();
                    onPick.accept(which);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        containerFields.addView(row);
    }

    private interface TextConsumer {
        void accept(String val);
    }

    private void addTextEditRow(String hint, String initialVal, boolean password, TextConsumer onChange) {
        TextInputLayout til = new TextInputLayout(requireContext(), null,
                com.google.android.material.R.attr.textInputOutlinedStyle);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(4);
        til.setLayoutParams(lp);
        til.setHint(hint);

        TextInputEditText et = new TextInputEditText(requireContext());
        et.setText(initialVal);
        et.setMaxLines(1);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            et.setInputType(InputType.TYPE_CLASS_TEXT);
        }
        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                onChange.accept(s != null ? s.toString() : "");
            }
        });
        til.addView(et);
        containerFields.addView(til);
    }

    private void addEditableCard(String title, String sub, boolean active, Runnable onClick) {
        LinearLayout card = new LinearLayout(requireContext());
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        card.setLayoutParams(lp);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(ContextCompat.getColor(requireContext(), R.color.ch_surface_elevated));
        bg.setStroke(dp(1), ContextCompat.getColor(requireContext(),
                active ? R.color.ch_primary : R.color.ch_outline));
        card.setBackground(bg);

        TextView tvT = new TextView(requireContext());
        tvT.setText(title);
        tvT.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_text_primary));
        tvT.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvT.setTypeface(null, Typeface.BOLD);

        TextView tvS = new TextView(requireContext());
        tvS.setText(sub);
        tvS.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_text_secondary));
        tvS.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);

        card.addView(tvT);
        card.addView(tvS);
        card.setOnClickListener(v -> onClick.run());
        containerFields.addView(card);
    }

    private void addActionButton(String label, Runnable onClick) {
        MaterialButton btn = new MaterialButton(requireContext(), null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(4);
        btn.setLayoutParams(lp);
        btn.setText(label);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btn.setCornerRadius(dp(12));
        btn.setOnClickListener(v -> onClick.run());
        containerFields.addView(btn);
    }

    private LinearLayout makeCardRow() {
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        row.setPadding(dp(12), dp(8), dp(10), dp(8));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(ContextCompat.getColor(requireContext(), R.color.ch_surface_elevated));
        bg.setStroke(dp(1), ContextCompat.getColor(requireContext(), R.color.ch_outline));
        row.setBackground(bg);
        return row;
    }

    private TextView makeRowLabel(String text) {
        TextView tv = new TextView(requireContext());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginEnd(dp(8));
        tv.setLayoutParams(lp);
        tv.setText(text);
        tv.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_text_primary));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        return tv;
    }

    private TextView makeStepBtn(String txt) {
        TextView btn = new TextView(requireContext());
        btn.setText(txt);
        btn.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_text_primary));
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setWidth(dp(34));
        btn.setHeight(dp(32));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(8));
        bg.setColor(ContextCompat.getColor(requireContext(), R.color.ch_surface_pressed));
        btn.setBackground(bg);
        return btn;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private boolean getBoolPref(String key, boolean defVal) {
        JsonElement el = workingPrefs.get(key);
        if (el != null && el.isJsonPrimitive()) {
            try { return el.getAsBoolean(); } catch (Exception ignored) {}
        }
        return defVal;
    }

    private int getIntPref(String key, int defVal) {
        JsonElement el = workingPrefs.get(key);
        if (el != null && el.isJsonPrimitive()) {
            try { return el.getAsInt(); } catch (Exception ignored) {}
        }
        return defVal;
    }

    private float getFloatPref(String key, float defVal) {
        JsonElement el = workingPrefs.get(key);
        if (el != null && el.isJsonPrimitive()) {
            try { return el.getAsFloat(); } catch (Exception ignored) {}
        }
        return defVal;
    }

    private String getStringPref(String key, String defVal) {
        JsonElement el = workingPrefs.get(key);
        if (el != null && el.isJsonPrimitive()) {
            try { return el.getAsString(); } catch (Exception ignored) {}
        }
        return defVal;
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static int parseIntSafe(String raw, int fallback) {
        if (raw == null) return fallback;
        try { return Integer.parseInt(raw.trim()); } catch (Exception e) { return fallback; }
    }

    private static String fmtMin(int totalMin) {
        int m = Math.max(0, Math.min(1439, totalMin));
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private static int parseHm(String raw, int fallbackMin) {
        if (raw == null) return fallbackMin;
        String[] parts = raw.trim().split(":");
        if (parts.length != 2) return fallbackMin;
        try {
            int h = Math.max(0, Math.min(23, Integer.parseInt(parts[0].trim())));
            int m = Math.max(0, Math.min(59, Integer.parseInt(parts[1].trim())));
            return h * 60 + m;
        } catch (Exception e) {
            return fallbackMin;
        }
    }

    private int dp(int v) {
        Context ctx = getContext();
        float density = ctx != null ? ctx.getResources().getDisplayMetrics().density : 2.5f;
        return Math.round(v * density);
    }
}
