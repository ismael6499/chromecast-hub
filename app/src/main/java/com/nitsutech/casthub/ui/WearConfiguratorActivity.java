package com.nitsutech.casthub.ui;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.SeekBar;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.databinding.ActivityWearConfiguratorBinding;
import com.nitsutech.casthub.wear.WearDataSyncManager;

import java.util.List;

/**
 * Visual Wear OS layout editor with live circular watch preview, drag-and-drop ordering, and instant DataLayer sync.
 */
public class WearConfiguratorActivity extends AppCompatActivity {
    private ActivityWearConfiguratorBinding binding;
    private CastHubApp app;
    private WearLayoutConfig config;
    private WearConfigItemAdapter pagesAdapter;
    private WearConfigItemAdapter buttonsAdapter;
    private WearConfigItemAdapter omniButtonsAdapter;
    private int selectedPreviewTab = R.id.btnPreviewRemote;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityWearConfiguratorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        app = (CastHubApp) getApplication();
        config = app.getProfileStore().getWearLayoutConfig();

        binding.btnWearConfigBack.setOnClickListener(v -> finish());
        setupPreviewTabs();
        setupPadAndRotaryControls();
        setupLists();

        binding.btnWearReset.setOnClickListener(v -> {
            config = WearLayoutConfig.createDefault();
            app.getProfileStore().saveWearLayoutConfig(config);
            setupPadAndRotaryControls();
            setupLists();
            renderWatchPreview();
            syncToWatch();
        });

        binding.btnWearSyncNow.setOnClickListener(v -> syncToWatch());

        renderWatchPreview();
    }

    private void setupPreviewTabs() {
        binding.togglePreviewPage.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (isChecked) {
                selectedPreviewTab = checkedId;
                renderWatchPreview();
            }
        });
    }

    private void setupPadAndRotaryControls() {
        binding.toggleWearPadMode.clearOnButtonCheckedListeners();
        boolean isTouch = WearLayoutConfig.PAD_TOUCHPAD.equals(config.getPrimaryPadMode());
        binding.toggleWearPadMode.check(isTouch ? R.id.btnWearPadTouchpad : R.id.btnWearPadDpad);
        binding.toggleWearPadMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            config.setPrimaryPadMode(checkedId == R.id.btnWearPadTouchpad
                    ? WearLayoutConfig.PAD_TOUCHPAD
                    : WearLayoutConfig.PAD_DPAD);
            onConfigEdited();
        });

        binding.switchWearRotaryVolume.setOnCheckedChangeListener(null);
        binding.switchWearRotaryVolume.setChecked(config.isRotaryVolumeEnabled());
        binding.switchWearRotaryVolume.setOnCheckedChangeListener((btn, checked) -> {
            config.setRotaryVolumeEnabled(checked);
            onConfigEdited();
        });

        int minPct = WearLayoutConfig.MIN_TOUCHPAD_WIDTH_PERCENT;
        int maxPct = WearLayoutConfig.MAX_TOUCHPAD_WIDTH_PERCENT;
        int curPct = config.getTouchpadWidthPercent();
        binding.seekWearTouchpadWidth.setOnSeekBarChangeListener(null);
        binding.seekWearTouchpadWidth.setMax(maxPct - minPct);
        binding.seekWearTouchpadWidth.setProgress(curPct - minPct);
        binding.tvWearTouchpadWidthValue.setText(getString(R.string.pad_pct_format, curPct));
        binding.seekWearTouchpadWidth.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pct = minPct + progress;
                binding.tvWearTouchpadWidthValue.setText(getString(R.string.pad_pct_format, pct));
                if (!fromUser) return;
                config.setTouchpadWidthPercent(pct);
                renderWatchPreview();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                onConfigEdited();
            }
        });
    }

    private void setupLists() {
        binding.rvWearPages.setLayoutManager(new LinearLayoutManager(this));
        ItemTouchHelper[] pagesHelper = new ItemTouchHelper[1];
        pagesAdapter = new WearConfigItemAdapter(
                config.getPages(),
                false,
                new WearConfigItemAdapter.Listener() {
                    @Override
                    public void onConfigChanged() {
                        onConfigEdited();
                    }

                    @Override
                    public void onStartDrag(RecyclerView.ViewHolder holder) {
                        pagesHelper[0].startDrag(holder);
                    }
                });
        binding.rvWearPages.setAdapter(pagesAdapter);
        pagesHelper[0] = attachDragHelper(binding.rvWearPages, pagesAdapter);

        binding.rvWearButtons.setLayoutManager(new LinearLayoutManager(this));
        ItemTouchHelper[] buttonsHelper = new ItemTouchHelper[1];
        buttonsAdapter = new WearConfigItemAdapter(
                config.getRemoteButtons(),
                true,
                new WearConfigItemAdapter.Listener() {
                    @Override
                    public void onConfigChanged() {
                        onConfigEdited();
                    }

                    @Override
                    public void onStartDrag(RecyclerView.ViewHolder holder) {
                        buttonsHelper[0].startDrag(holder);
                    }
                });
        binding.rvWearButtons.setAdapter(buttonsAdapter);
        buttonsHelper[0] = attachDragHelper(binding.rvWearButtons, buttonsAdapter);

        binding.rvWearOmniButtons.setLayoutManager(new LinearLayoutManager(this));
        ItemTouchHelper[] omniHelper = new ItemTouchHelper[1];
        omniButtonsAdapter = new WearConfigItemAdapter(
                config.getOmniButtons(),
                WearConfigItemAdapter.MODE_OMNI_BUTTON,
                new WearConfigItemAdapter.Listener() {
                    @Override
                    public void onConfigChanged() {
                        onConfigEdited();
                    }

                    @Override
                    public void onStartDrag(RecyclerView.ViewHolder holder) {
                        omniHelper[0].startDrag(holder);
                    }
                });
        binding.rvWearOmniButtons.setAdapter(omniButtonsAdapter);
        omniHelper[0] = attachDragHelper(binding.rvWearOmniButtons, omniButtonsAdapter);
    }

    private ItemTouchHelper attachDragHelper(RecyclerView rv, WearConfigItemAdapter adapter) {
        ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean onMove(
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder,
                    @NonNull RecyclerView.ViewHolder target) {
                adapter.onItemMove(viewHolder.getAdapterPosition(), target.getAdapterPosition());
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }
        });
        helper.attachToRecyclerView(rv);
        return helper;
    }

    private void onConfigEdited() {
        app.getProfileStore().saveWearLayoutConfig(config);
        renderWatchPreview();
        syncToWatch();
    }

    private void renderWatchPreview() {
        binding.previewPageRemote.setVisibility(View.GONE);
        binding.previewPageMedia.setVisibility(View.GONE);
        binding.previewPageList.setVisibility(View.GONE);

        if (selectedPreviewTab == R.id.btnPreviewRemote) {
            binding.previewPageRemote.setVisibility(View.VISIBLE);
            boolean isTouch = WearLayoutConfig.PAD_TOUCHPAD.equals(config.getPrimaryPadMode());
            binding.tvPreviewPadCenter.setText(isTouch ? R.string.mode_touchpad : R.string.dpad_ok);
            float d = getResources().getDisplayMetrics().density;
            ViewGroup.LayoutParams padLp = binding.tvPreviewPadCenter.getLayoutParams();
            if (isTouch) {
                padLp.width = Math.round(138f * d * (config.getTouchpadWidthPercent() / 100f));
                padLp.height = Math.round(90f * d);
            } else {
                padLp.width = Math.round(88f * d);
                padLp.height = Math.round(88f * d);
            }
            binding.tvPreviewPadCenter.setLayoutParams(padLp);
            binding.tvPreviewBezelBadge.setVisibility(
                    config.isRotaryVolumeEnabled() ? View.VISIBLE : View.INVISIBLE);

            ImageView[] corners = {
                    binding.ivCorner0, binding.ivCorner1, binding.ivCorner2, binding.ivCorner3
            };
            List<String> cornerIds = config.getCornerButtons();
            for (int i = 0; i < corners.length; i++) {
                if (i < cornerIds.size()) {
                    corners[i].setVisibility(View.VISIBLE);
                    corners[i].setImageResource(WearDataSyncManager.iconResForAction(cornerIds.get(i)));
                } else {
                    corners[i].setVisibility(View.INVISIBLE);
                }
            }
        } else if (selectedPreviewTab == R.id.btnPreviewMedia) {
            binding.previewPageMedia.setVisibility(View.VISIBLE);
        } else if (selectedPreviewTab == R.id.btnPreviewActions) {
            binding.previewPageList.setVisibility(View.VISIBLE);
            binding.tvPreviewListTitle.setText(R.string.wear_preview_tab_actions);
            StringBuilder sb = new StringBuilder();
            List<String> enabled = config.getEnabledRemoteButtons();
            for (int i = 0; i < Math.min(enabled.size(), 5); i++) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("• ").append(getString(WearDataSyncManager.labelResForAction(enabled.get(i))));
            }
            binding.tvPreviewListBody.setText(sb.toString());
        } else {
            binding.previewPageList.setVisibility(View.VISIBLE);
            binding.tvPreviewListTitle.setText(R.string.wear_preview_tab_tvs);
            StringBuilder sb = new StringBuilder();
            List<TvProfile> tvs = app.getProfileStore().getSavedTvs();
            for (int i = 0; i < Math.min(tvs.size(), 4); i++) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("• ").append(tvs.get(i).getName());
            }
            binding.tvPreviewListBody.setText(sb.length() > 0
                    ? sb.toString()
                    : getString(R.string.empty_saved_tvs));
        }
    }

    private void syncToWatch() {
        WearDataSyncManager.syncToWatch(
                this,
                app.getProfileStore(),
                app.getCertificateManager(),
                (hasWatch, tvCount) -> runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    binding.tvWearSyncStatus.setText(hasWatch
                            ? getString(R.string.wear_sync_success, tvCount)
                            : getString(R.string.wear_sync_no_watch));
                }));
    }
}
