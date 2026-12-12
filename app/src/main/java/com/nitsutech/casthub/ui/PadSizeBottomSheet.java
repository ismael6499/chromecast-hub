package com.nitsutech.casthub.ui;

import android.app.Dialog;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.nitsutech.casthub.R;

/**
 * Live-preview bottom sheet for customizing Touchpad/D-Pad sizes, remote button grid order, and volume bar side.
 */
public class PadSizeBottomSheet extends BottomSheetDialogFragment {
    public interface Listener {
        void onPadSizesChanged(PadSizePrefs.Config config);
        void onPreviewTargetSelected(boolean touchpad);
    }

    private static final int TAB_TOUCHPAD = 0;
    private static final int TAB_DPAD = 1;
    private static final int TAB_BUTTONS = 2;
    private static final String ARG_INITIAL_TOUCHPAD = "initial_touchpad";

    private PadSizePrefs.Config config;
    private int activeTab = TAB_TOUCHPAD;
    private boolean bindingControls;
    private Listener listener;

    private MaterialButtonToggleGroup toggleTarget;
    private View layoutSizeControls;
    private View layoutButtonsControls;
    private SeekBar seekVertical;
    private TextView tvVerticalValue;
    private MaterialSwitch switchHorizontal;
    private View layoutHorizontal;
    private SeekBar seekHorizontal;
    private TextView tvHorizontalValue;
    private MaterialButtonToggleGroup toggleVolumeSide;
    private MaterialButtonToggleGroup toggleStartupPadMode;
    private ButtonSlotAdapter buttonAdapter;
    private ItemTouchHelper buttonDragHelper;
    private BottomSheetBehavior<View> sheetBehavior;

    public static PadSizeBottomSheet newInstance(boolean initialTouchpad) {
        PadSizeBottomSheet sheet = new PadSizeBottomSheet();
        Bundle args = new Bundle();
        args.putBoolean(ARG_INITIAL_TOUCHPAD, initialTouchpad);
        sheet.setArguments(args);
        return sheet;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        BottomSheetDialog dialog = (BottomSheetDialog) super.onCreateDialog(savedInstanceState);
        dialog.setOnShowListener(d -> {
            View bottom = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottom != null) {
                sheetBehavior = BottomSheetBehavior.from(bottom);
                sheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                sheetBehavior.setSkipCollapsed(true);
            }
        });
        return dialog;
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog != null && dialog.getWindow() != null) {
            Window window = dialog.getWindow();
            window.setDimAmount(0.12f);
        }
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_pad_size, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        config = PadSizePrefs.load(requireContext());
        boolean initialTouchpad = getArguments() == null
                || getArguments().getBoolean(ARG_INITIAL_TOUCHPAD, true);
        activeTab = initialTouchpad ? TAB_TOUCHPAD : TAB_DPAD;

        toggleTarget = view.findViewById(R.id.togglePadTarget);
        layoutSizeControls = view.findViewById(R.id.layoutSizeControls);
        layoutButtonsControls = view.findViewById(R.id.layoutButtonsControls);
        seekVertical = view.findViewById(R.id.seekPadVertical);
        tvVerticalValue = view.findViewById(R.id.tvVerticalSizeValue);
        switchHorizontal = view.findViewById(R.id.switchCustomHorizontal);
        layoutHorizontal = view.findViewById(R.id.layoutHorizontalControls);
        seekHorizontal = view.findViewById(R.id.seekPadHorizontal);
        tvHorizontalValue = view.findViewById(R.id.tvHorizontalSizeValue);
        toggleVolumeSide = view.findViewById(R.id.toggleVolumeSide);
        toggleStartupPadMode = view.findViewById(R.id.toggleStartupPadMode);
        RecyclerView rvButtons = view.findViewById(R.id.rvRemoteButtons);
        MaterialButton btnReset = view.findViewById(R.id.btnResetPadSizes);

        rvButtons.setLayoutManager(new GridLayoutManager(requireContext(), 4));
        buttonAdapter = new ButtonSlotAdapter(config.buttonOrder, config.hiddenButtons, new ButtonSlotAdapter.Listener() {
            @Override
            public void onOrderChanged() {
                saveAndNotify();
            }

            @Override
            public void onStartDrag(RecyclerView.ViewHolder holder) {
                if (buttonDragHelper != null) {
                    if (sheetBehavior != null) {
                        sheetBehavior.setDraggable(false);
                    }
                    buttonDragHelper.startDrag(holder);
                }
            }
        });
        rvButtons.setAdapter(buttonAdapter);
        attachButtonDragHelper(rvButtons, buttonAdapter);

        toggleTarget.check(activeTab == TAB_TOUCHPAD ? R.id.btnTargetTouchpad : R.id.btnTargetDpad);
        toggleTarget.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.btnTargetTouchpad) {
                activeTab = TAB_TOUCHPAD;
                if (listener != null) listener.onPreviewTargetSelected(true);
            } else if (checkedId == R.id.btnTargetDpad) {
                activeTab = TAB_DPAD;
                if (listener != null) listener.onPreviewTargetSelected(false);
            } else {
                activeTab = TAB_BUTTONS;
            }
            bindControlsFromConfig();
        });

        seekVertical.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (bindingControls || activeTab == TAB_BUTTONS) return;
                boolean editingTouchpad = (activeTab == TAB_TOUCHPAD);
                int min = editingTouchpad ? PadSizePrefs.MIN_TOUCHPAD_HEIGHT_DP : PadSizePrefs.MIN_DPAD_HEIGHT_DP;
                int dp = min + progress;
                if (editingTouchpad) {
                    config.touchpadHeightDp = dp;
                } else {
                    config.dpadHeightDp = dp;
                }
                tvVerticalValue.setText(getString(R.string.pad_dp_format, dp));
                saveAndNotify();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        switchHorizontal.setOnCheckedChangeListener((btn, isChecked) -> {
            if (bindingControls || activeTab == TAB_BUTTONS) return;
            if (activeTab == TAB_TOUCHPAD) {
                config.touchpadCustomWidth = isChecked;
            } else {
                config.dpadCustomWidth = isChecked;
            }
            layoutHorizontal.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            saveAndNotify();
        });

        seekHorizontal.setMax(PadSizePrefs.MAX_WIDTH_PERCENT - PadSizePrefs.MIN_WIDTH_PERCENT);
        seekHorizontal.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (bindingControls || activeTab == TAB_BUTTONS) return;
                int pct = PadSizePrefs.MIN_WIDTH_PERCENT + progress;
                if (activeTab == TAB_TOUCHPAD) {
                    config.touchpadWidthPercent = pct;
                } else {
                    config.dpadWidthPercent = pct;
                }
                tvHorizontalValue.setText(getString(R.string.pad_pct_format, pct));
                saveAndNotify();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        toggleVolumeSide.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (bindingControls || !isChecked) return;
            config.volumeOnRight = (checkedId == R.id.btnVolumeRight);
            saveAndNotify();
        });

        toggleStartupPadMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (bindingControls || !isChecked) return;
            if (checkedId == R.id.btnStartupDpad) {
                config.startupPadMode = PadSizePrefs.STARTUP_MODE_DPAD;
            } else if (checkedId == R.id.btnStartupTouchpad) {
                config.startupPadMode = PadSizePrefs.STARTUP_MODE_TOUCHPAD;
            } else {
                config.startupPadMode = PadSizePrefs.STARTUP_MODE_LAST_USED;
            }
            saveAndNotify();
        });

        btnReset.setOnClickListener(v -> {
            if (activeTab == TAB_TOUCHPAD) {
                config.touchpadHeightDp = PadSizePrefs.DEFAULT_TOUCHPAD_HEIGHT_DP;
                config.touchpadCustomWidth = false;
                config.touchpadWidthPercent = PadSizePrefs.DEFAULT_WIDTH_PERCENT;
            } else if (activeTab == TAB_DPAD) {
                config.dpadHeightDp = PadSizePrefs.DEFAULT_DPAD_HEIGHT_DP;
                config.dpadCustomWidth = false;
                config.dpadWidthPercent = PadSizePrefs.DEFAULT_WIDTH_PERCENT;
            } else {
                config.volumeOnRight = false;
                buttonAdapter.setItems(PadSizePrefs.defaultButtonOrder(), PadSizePrefs.defaultHiddenButtons());
            }
            bindControlsFromConfig();
            saveAndNotify();
        });

        bindControlsFromConfig();
    }

    private void attachButtonDragHelper(RecyclerView rv, ButtonSlotAdapter adapter) {
        int dragDirs = ItemTouchHelper.UP | ItemTouchHelper.DOWN
                | ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT;
        buttonDragHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(dragDirs, 0) {
            @Override
            public boolean onMove(
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder,
                    @NonNull RecyclerView.ViewHolder target) {
                int from = viewHolder.getBindingAdapterPosition();
                int to = target.getBindingAdapterPosition();
                if (from != RecyclerView.NO_POSITION && to != RecyclerView.NO_POSITION) {
                    adapter.onItemMove(from, to);
                }
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }

            @Override
            public void onSelectedChanged(@Nullable RecyclerView.ViewHolder viewHolder, int actionState) {
                super.onSelectedChanged(viewHolder, actionState);
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    if (sheetBehavior != null) {
                        sheetBehavior.setDraggable(false);
                    }
                    viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    viewHolder.itemView.setScaleX(1.07f);
                    viewHolder.itemView.setScaleY(1.07f);
                }
            }

            @Override
            public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
                super.clearView(recyclerView, viewHolder);
                viewHolder.itemView.setScaleX(1.0f);
                viewHolder.itemView.setScaleY(1.0f);
                if (sheetBehavior != null) {
                    sheetBehavior.setDraggable(true);
                }
                saveAndNotify();
            }
        });
        buttonDragHelper.attachToRecyclerView(rv);
        rv.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView r, @NonNull MotionEvent e) {
                if (sheetBehavior != null) {
                    int act = e.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN) {
                        sheetBehavior.setDraggable(false);
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        sheetBehavior.setDraggable(true);
                    }
                }
                return false;
            }
        });
    }

    private void bindControlsFromConfig() {
        bindingControls = true;
        int startupChecked = R.id.btnStartupLast;
        if (config.startupPadMode == PadSizePrefs.STARTUP_MODE_DPAD) {
            startupChecked = R.id.btnStartupDpad;
        } else if (config.startupPadMode == PadSizePrefs.STARTUP_MODE_TOUCHPAD) {
            startupChecked = R.id.btnStartupTouchpad;
        }
        toggleStartupPadMode.check(startupChecked);

        boolean showButtons = (activeTab == TAB_BUTTONS);
        layoutSizeControls.setVisibility(showButtons ? View.GONE : View.VISIBLE);
        layoutButtonsControls.setVisibility(showButtons ? View.VISIBLE : View.GONE);

        if (showButtons) {
            toggleVolumeSide.check(config.volumeOnRight ? R.id.btnVolumeRight : R.id.btnVolumeLeft);
        } else {
            boolean editingTouchpad = (activeTab == TAB_TOUCHPAD);
            int minH = editingTouchpad ? PadSizePrefs.MIN_TOUCHPAD_HEIGHT_DP : PadSizePrefs.MIN_DPAD_HEIGHT_DP;
            int maxH = editingTouchpad ? PadSizePrefs.MAX_TOUCHPAD_HEIGHT_DP : PadSizePrefs.MAX_DPAD_HEIGHT_DP;
            int heightDp = editingTouchpad ? config.touchpadHeightDp : config.dpadHeightDp;
            boolean customW = editingTouchpad ? config.touchpadCustomWidth : config.dpadCustomWidth;
            int widthPct = editingTouchpad ? config.touchpadWidthPercent : config.dpadWidthPercent;

            seekVertical.setMax(maxH - minH);
            seekVertical.setProgress(Math.max(0, Math.min(maxH - minH, heightDp - minH)));
            tvVerticalValue.setText(getString(R.string.pad_dp_format, heightDp));

            switchHorizontal.setChecked(customW);
            layoutHorizontal.setVisibility(customW ? View.VISIBLE : View.GONE);
            seekHorizontal.setProgress(Math.max(0, Math.min(
                    PadSizePrefs.MAX_WIDTH_PERCENT - PadSizePrefs.MIN_WIDTH_PERCENT,
                    widthPct - PadSizePrefs.MIN_WIDTH_PERCENT)));
            tvHorizontalValue.setText(getString(R.string.pad_pct_format, widthPct));
        }
        bindingControls = false;
    }

    private void saveAndNotify() {
        PadSizePrefs.save(requireContext(), config);
        if (listener != null) {
            listener.onPadSizesChanged(config.copy());
        }
    }
}
