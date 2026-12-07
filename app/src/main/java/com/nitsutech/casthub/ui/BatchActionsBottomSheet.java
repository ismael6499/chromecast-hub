package com.nitsutech.casthub.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.core.model.BatchActionResult;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.proto.RemoteMessages;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Executes concurrent batch actions (Pause All, Mute All, Power Off All) across all paired TVs.
 */
public class BatchActionsBottomSheet extends BottomSheetDialogFragment {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private CastHubApp app;
    private View layoutProgress;
    private LinearLayout containerResults;
    private MaterialButton btnPauseAll;
    private MaterialButton btnMuteAll;
    private MaterialButton btnPowerOffAll;

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_batch_actions, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        app = (CastHubApp) requireActivity().getApplication();

        TextView tvSubtitle = view.findViewById(R.id.tvBatchSubtitle);
        layoutProgress = view.findViewById(R.id.layoutBatchProgress);
        containerResults = view.findViewById(R.id.containerBatchResults);
        btnPauseAll = view.findViewById(R.id.btnPauseAll);
        btnMuteAll = view.findViewById(R.id.btnMuteAll);
        btnPowerOffAll = view.findViewById(R.id.btnPowerOffAll);

        List<TvProfile> saved = app.getProfileStore().getSavedTvs();
        if (saved.isEmpty()) {
            tvSubtitle.setText(R.string.sheet_batch_empty);
            setButtonsEnabled(false);
        } else {
            tvSubtitle.setText(getString(R.string.sheet_batch_subtitle, saved.size()));
        }

        btnPauseAll.setOnClickListener(v -> runBatch(RemoteMessages.KEYCODE_MEDIA_PAUSE));
        btnMuteAll.setOnClickListener(v -> runBatch(RemoteMessages.KEYCODE_VOLUME_MUTE));
        btnPowerOffAll.setOnClickListener(v -> runBatch(RemoteMessages.KEYCODE_SLEEP));
    }

    @Override
    public void onDestroy() {
        executor.shutdown();
        super.onDestroy();
    }

    private void runBatch(int keyCode) {
        List<TvProfile> saved = app.getProfileStore().getSavedTvs();
        if (saved.isEmpty()) {
            return;
        }
        setButtonsEnabled(false);
        containerResults.removeAllViews();
        layoutProgress.setVisibility(View.VISIBLE);

        executor.execute(() -> {
            List<BatchActionResult> results = app.getSessionPool().executeBatchKeyAction(saved, keyCode);
            mainHandler.post(() -> {
                if (!isAdded()) {
                    return;
                }
                layoutProgress.setVisibility(View.GONE);
                setButtonsEnabled(true);
                renderResults(results);
            });
        });
    }

    private void renderResults(List<BatchActionResult> results) {
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (BatchActionResult res : results) {
            View row = inflater.inflate(R.layout.item_batch_result, containerResults, false);
            TextView tvName = row.findViewById(R.id.tvBatchTvName);
            TextView tvResult = row.findViewById(R.id.tvBatchResult);
            tvName.setText(res.getTvName());

            if (res.isSuccess()) {
                tvResult.setText(R.string.batch_result_ok);
                tvResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_status_connected));
            } else if ("PAIRING_NEEDED".equals(res.getErrorCode())) {
                tvResult.setText(R.string.batch_result_pairing_needed);
                tvResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_status_connecting));
            } else if ("OFFLINE".equals(res.getErrorCode())) {
                tvResult.setText(R.string.batch_result_offline);
                tvResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_status_offline));
            } else {
                tvResult.setText(R.string.batch_result_error);
                tvResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.ch_status_offline));
            }
            containerResults.addView(row);
        }
    }

    private void setButtonsEnabled(boolean enabled) {
        btnPauseAll.setEnabled(enabled);
        btnMuteAll.setEnabled(enabled);
        btnPowerOffAll.setEnabled(enabled);
    }
}
