package com.nitsutech.casthub.wear.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.InputDeviceCompat;
import androidx.core.view.MotionEventCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.wear.R;
import com.nitsutech.casthub.wear.WatchApp;
import com.nitsutech.casthub.wear.data.WatchBridgeClient;

import java.util.ArrayList;
import java.util.List;

/**
 * Wear OS main remote controller supporting dynamic phone-synced layouts, rotary bezel volume, voice & keyboard.
 */
public class WearMainActivity extends AppCompatActivity implements WatchBridgeClient.Listener {
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WatchApp app;
    private ViewPager2 viewPager;
    private TextView tvHeaderTv;
    private TextView tvRotaryHud;
    private PagesAdapter pagesAdapter;

    private boolean localTouchpadOverride;
    private boolean hasLocalPadOverride;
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
            mainHandler.postDelayed(this, 3000L);
        }
    };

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
        viewPager = findViewById(R.id.wearViewPager);
        tvHeaderTv = findViewById(R.id.tvWearHeaderTv);
        tvRotaryHud = findViewById(R.id.tvWearRotaryHud);

        pagesAdapter = new PagesAdapter();
        viewPager.setAdapter(pagesAdapter);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (viewPager.getCurrentItem() > 0) {
                    viewPager.setCurrentItem(0, true);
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
        mainHandler.removeCallbacks(statusPoller);
        mainHandler.post(statusPoller);
    }

    @Override
    protected void onStop() {
        mainHandler.removeCallbacks(statusPoller);
        app.getBridgeClient().removeListener(this);
        super.onStop();
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        WearLayoutConfig cfg = app.getProfileStore().getWearLayoutConfig();
        if (cfg.isRotaryVolumeEnabled()
                && event.getAction() == MotionEvent.ACTION_SCROLL
                && event.isFromSource(InputDeviceCompat.SOURCE_ROTARY_ENCODER)) {
            float delta = -event.getAxisValue(MotionEventCompat.AXIS_SCROLL);
            long now = System.currentTimeMillis();
            if (Math.abs(delta) > 0.05f && now - lastRotaryStepMs >= 110L) {
                lastRotaryStepMs = now;
                int dir = delta > 0 ? 1 : -1;
                app.getBridgeClient().adjustVolume(dir);
                viewPager.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                showRotaryHud(dir > 0 ? R.string.vol_up_toast : R.string.vol_down_toast);
            }
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    private void showRotaryHud(int textRes) {
        tvRotaryHud.setText(textRes);
        tvRotaryHud.setVisibility(View.VISIBLE);
        mainHandler.removeCallbacks(hideRotaryHud);
        mainHandler.postDelayed(hideRotaryHud, 1200L);
    }

    @Override
    public void onSyncApplied() {
        hasLocalPadOverride = false;
        reloadUiFromStore();
    }

    @Override
    public void onLiveStateUpdated(WatchBridgeClient.LiveWatchState state) {
        pagesAdapter.notifyDataSetChanged();
    }

    private void reloadUiFromStore() {
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        tvHeaderTv.setText(active != null ? active.getName() : getString(R.string.app_name));
        pagesAdapter.refreshPages(app.getProfileStore().getWearLayoutConfig().getEnabledPages());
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
            case WearLayoutConfig.ACT_MUTE:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_VOLUME_MUTE, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_POWER:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_POWER, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_SEARCH:
                app.getBridgeClient().sendKey(RemoteMessages.KEYCODE_SEARCH, RemoteMessages.DIRECTION_SHORT);
                break;
            case WearLayoutConfig.ACT_VOL_DOWN:
                app.getBridgeClient().adjustVolume(-1);
                break;
            case WearLayoutConfig.ACT_VOL_UP:
                app.getBridgeClient().adjustVolume(1);
                break;
            case WearLayoutConfig.ACT_VOICE:
                launchVoiceDictation();
                break;
            case WearLayoutConfig.ACT_KEYBOARD:
                openKeyboardDialog();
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
            case WearLayoutConfig.ACT_KEYBOARD: return R.drawable.ic_keyboard;
            case WearLayoutConfig.ACT_MUTE: return R.drawable.ic_vol_mute;
            case WearLayoutConfig.ACT_POWER: return R.drawable.ic_power;
            case WearLayoutConfig.ACT_SEARCH: return R.drawable.ic_search;
            case WearLayoutConfig.ACT_VOL_DOWN: return R.drawable.ic_vol_down;
            case WearLayoutConfig.ACT_VOL_UP: return R.drawable.ic_vol_up;
            default: return R.drawable.ic_apps;
        }
    }

    private int labelForAction(String id) {
        switch (id) {
            case WearLayoutConfig.ACT_BACK: return R.string.action_back;
            case WearLayoutConfig.ACT_HOME: return R.string.action_home;
            case WearLayoutConfig.ACT_VOICE: return R.string.action_voice;
            case WearLayoutConfig.ACT_PLAY_PAUSE: return R.string.action_play_pause;
            case WearLayoutConfig.ACT_KEYBOARD: return R.string.action_keyboard;
            case WearLayoutConfig.ACT_MUTE: return R.string.action_mute;
            case WearLayoutConfig.ACT_POWER: return R.string.action_power;
            case WearLayoutConfig.ACT_SEARCH: return R.string.action_search;
            case WearLayoutConfig.ACT_VOL_DOWN: return R.string.action_vol_down;
            case WearLayoutConfig.ACT_VOL_UP: return R.string.action_vol_up;
            default: return R.string.app_name;
        }
    }

    private final class PagesAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final List<String> pages = new ArrayList<>();

        void refreshPages(List<String> newPages) {
            pages.clear();
            pages.addAll(newPages);
            notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            String page = pages.get(position);
            if (WearLayoutConfig.PAGE_NOW_PLAYING.equals(page)) return 1;
            if (WearLayoutConfig.PAGE_QUICK_ACTIONS.equals(page)) return 2;
            if (WearLayoutConfig.PAGE_TV_SWITCHER.equals(page)) return 3;
            return 0;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inf = LayoutInflater.from(parent.getContext());
            if (viewType == 1) {
                return new SimpleHolder(inf.inflate(R.layout.page_wear_now_playing, parent, false));
            }
            if (viewType == 2 || viewType == 3) {
                return new SimpleHolder(inf.inflate(R.layout.page_wear_list, parent, false));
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
                bindQuickActionsPage(root);
            } else {
                bindTvSwitcherPage(root);
            }
        }

        @Override
        public int getItemCount() {
            return pages.size();
        }
    }

    private void bindRemotePage(View root) {
        WearLayoutConfig cfg = app.getProfileStore().getWearLayoutConfig();
        boolean useTouchpad = hasLocalPadOverride
                ? localTouchpadOverride
                : WearLayoutConfig.PAD_TOUCHPAD.equals(cfg.getPrimaryPadMode());

        View dpad = root.findViewById(R.id.wearDpadContainer);
        View touchpad = root.findViewById(R.id.wearTouchpadContainer);
        dpad.setVisibility(useTouchpad ? View.GONE : View.VISIBLE);
        touchpad.setVisibility(useTouchpad ? View.VISIBLE : View.GONE);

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
        tp.setKeyListener((k, d) -> app.getBridgeClient().sendKey(k, d));

        ImageButton[] corners = {
                root.findViewById(R.id.btnCorner0),
                root.findViewById(R.id.btnCorner1),
                root.findViewById(R.id.btnCorner2),
                root.findViewById(R.id.btnCorner3)
        };
        List<String> cornerIds = cfg.getCornerButtons();
        for (int i = 0; i < corners.length; i++) {
            if (i < cornerIds.size()) {
                String actionId = cornerIds.get(i);
                corners[i].setVisibility(View.VISIBLE);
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
        WatchBridgeClient.LiveWatchState st = app.getBridgeClient().getLiveState();
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();

        TextView title = root.findViewById(R.id.tvWearMediaTitle);
        TextView sub = root.findViewById(R.id.tvWearMediaSub);
        TextView volLabel = root.findViewById(R.id.tvWearVolLabel);

        if (st.mediaTitle != null && !st.mediaTitle.isEmpty()) {
            title.setText(st.mediaTitle);
            sub.setText(!st.mediaSubtitle.isEmpty() ? st.mediaSubtitle : st.mediaState);
        } else if (active != null) {
            title.setText(getString(R.string.media_idle, active.getName()));
            sub.setText(st.foregroundLabel != null ? st.foregroundLabel : "");
        } else {
            title.setText(R.string.tv_none_synced);
            sub.setText("");
        }

        if (st.volumeMax > 0) {
            int pct = Math.round((st.volumeLevel * 100f) / st.volumeMax);
            volLabel.setText(st.volumeMuted ? getString(R.string.action_mute) : (pct + "%"));
        } else {
            volLabel.setText("Vol");
        }

        root.findViewById(R.id.btnWearMediaPrev).setOnClickListener(
                v -> app.getBridgeClient().sendMediaControl("previous"));
        root.findViewById(R.id.btnWearMediaPlayPause).setOnClickListener(
                v -> app.getBridgeClient().sendMediaControl("playPause"));
        root.findViewById(R.id.btnWearMediaNext).setOnClickListener(
                v -> app.getBridgeClient().sendMediaControl("next"));
        root.findViewById(R.id.btnWearVolDown).setOnClickListener(
                v -> app.getBridgeClient().adjustVolume(-1));
        root.findViewById(R.id.btnWearVolUp).setOnClickListener(
                v -> app.getBridgeClient().adjustVolume(1));
    }

    private void bindQuickActionsPage(View root) {
        TextView header = root.findViewById(R.id.tvWearListHeader);
        header.setText(R.string.page_quick_actions);
        RecyclerView rv = root.findViewById(R.id.rvWearList);
        rv.setLayoutManager(new LinearLayoutManager(this));

        List<RowEntry> rows = new ArrayList<>();
        rows.add(new RowEntry(R.drawable.ic_apps, getString(R.string.action_toggle_touchpad), () -> {
            WearLayoutConfig cfg = app.getProfileStore().getWearLayoutConfig();
            boolean currentTouch = hasLocalPadOverride
                    ? localTouchpadOverride
                    : WearLayoutConfig.PAD_TOUCHPAD.equals(cfg.getPrimaryPadMode());
            localTouchpadOverride = !currentTouch;
            hasLocalPadOverride = true;
            pagesAdapter.notifyDataSetChanged();
            viewPager.setCurrentItem(0, true);
        }));

        for (String actionId : app.getProfileStore().getWearLayoutConfig().getEnabledRemoteButtons()) {
            rows.add(new RowEntry(iconForAction(actionId), getString(labelForAction(actionId)),
                    () -> executeAction(actionId)));
        }

        rows.add(new RowEntry(R.drawable.ic_play_pause, getString(R.string.action_pause_all),
                () -> app.getBridgeClient().sendBatchKey(RemoteMessages.KEYCODE_MEDIA_PAUSE)));

        rv.setAdapter(new WearRowAdapter(rows));
    }

    private void bindTvSwitcherPage(View root) {
        TextView header = root.findViewById(R.id.tvWearListHeader);
        header.setText(R.string.page_tvs);
        RecyclerView rv = root.findViewById(R.id.rvWearList);
        rv.setLayoutManager(new LinearLayoutManager(this));

        List<TvProfile> tvs = app.getProfileStore().getSavedTvs();
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        List<RowEntry> rows = new ArrayList<>();

        if (tvs.isEmpty()) {
            rows.add(new RowEntry(R.drawable.ic_tv, getString(R.string.btn_sync_phone),
                    () -> app.getBridgeClient().pullLatestDataItemAndRequestSync()));
        } else {
            for (TvProfile tv : tvs) {
                boolean isActive = active != null && tv.getId().equals(active.getId());
                String label = isActive ? ("● " + tv.getName()) : tv.getName();
                rows.add(new RowEntry(R.drawable.ic_tv, label, () -> {
                    app.getBridgeClient().selectTv(tv.getId());
                    tvHeaderTv.setText(tv.getName());
                    Toast.makeText(this, getString(R.string.msg_tv_selected, tv.getName()),
                            Toast.LENGTH_SHORT).show();
                    viewPager.setCurrentItem(0, true);
                    pagesAdapter.notifyDataSetChanged();
                }));
            }
        }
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
}
