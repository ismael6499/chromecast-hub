package com.nitsutech.casthub.ui;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.discovery.NsdDiscoveryManager;

import java.util.List;

/**
 * Modal manager for saved TVs (drag-to-reorder/rename/re-pair/IME/delete), mDNS discovered TVs,
 * and manual IP pairing.
 */
public class TvsManagerBottomSheet extends BottomSheetDialogFragment
        implements NsdDiscoveryManager.Listener {
    public interface Listener {
        void onTvsChanged(TvProfile newlyPairedOrSelected);
    }

    private CastHubApp app;
    private Listener listener;

    private TextView tvSavedEmpty;
    private TextView tvSavedReorderHint;
    private MaterialButton btnToggleReorderTvs;
    private RecyclerView rvSavedTvs;
    private SavedTvAdapter savedTvAdapter;
    private ItemTouchHelper itemTouchHelper;
    private boolean reorderMode;
    private TextView tvDiscoveredStatus;
    private LinearLayout containerDiscovered;

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_tvs_manager, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        app = (CastHubApp) requireActivity().getApplication();

        tvSavedEmpty = view.findViewById(R.id.tvSavedEmpty);
        tvSavedReorderHint = view.findViewById(R.id.tvSavedReorderHint);
        btnToggleReorderTvs = view.findViewById(R.id.btnToggleReorderTvs);
        rvSavedTvs = view.findViewById(R.id.rvSavedTvs);
        tvDiscoveredStatus = view.findViewById(R.id.tvDiscoveredStatus);
        containerDiscovered = view.findViewById(R.id.containerDiscoveredTvs);

        btnToggleReorderTvs.setOnClickListener(v -> setReorderMode(!reorderMode));
        setupSavedTvsRecyclerView();

        TextInputEditText etManualName = view.findViewById(R.id.etManualName);
        TextInputLayout tilManualHost = view.findViewById(R.id.tilManualHost);
        TextInputEditText etManualHost = view.findViewById(R.id.etManualHost);
        TextInputEditText etManualPort = view.findViewById(R.id.etManualPort);
        MaterialButton btnPairManual = view.findViewById(R.id.btnPairManual);

        btnPairManual.setOnClickListener(v -> {
            String host = etManualHost.getText() != null ? etManualHost.getText().toString().trim() : "";
            if (host.isEmpty()) {
                tilManualHost.setError(getString(R.string.err_invalid_host));
                return;
            }
            tilManualHost.setError(null);
            String name = etManualName.getText() != null ? etManualName.getText().toString().trim() : "";
            if (name.isEmpty()) {
                name = getString(R.string.default_manual_tv_name);
            }
            int port = TvProfile.DEFAULT_PAIRING_PORT;
            if (etManualPort.getText() != null) {
                try {
                    int parsed = Integer.parseInt(etManualPort.getText().toString().trim());
                    if (parsed > 0 && parsed <= 65535) {
                        port = parsed;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            launchPairing(null, name, "", host, port);
        });

        renderSavedTvs();
        app.getDiscoveryManager().addListener(this);
        app.getDiscoveryManager().restartDiscovery();
    }

    private void setupSavedTvsRecyclerView() {
        rvSavedTvs.setLayoutManager(new LinearLayoutManager(requireContext()));
        savedTvAdapter = new SavedTvAdapter(new SavedTvAdapter.Listener() {
            @Override
            public void onImeChanged(TvProfile tv, boolean enabled) {
                app.getProfileStore().setImeEnabled(tv.getId(), enabled);
                TvProfile updated = app.getProfileStore().getTvById(tv.getId());
                if (updated != null) {
                    app.getSessionPool().updateProfileIfPresent(updated);
                }
            }

            @Override
            public void onOmniTvClicked(TvProfile tv) {
                OmniTvLinkHelper.showLinkDialog(requireContext(), app, tv, updated -> renderSavedTvs());
            }

            @Override
            public void onRepairClicked(TvProfile tv) {
                launchPairing(tv.getId(), tv.getName(), tv.getMdnsServiceName(),
                        tv.getHost(), tv.getPairingPort());
            }

            @Override
            public void onRenameClicked(TvProfile tv) {
                showRenameDialog(tv);
            }

            @Override
            public void onDeleteClicked(TvProfile tv) {
                showDeleteConfirmDialog(tv);
            }

            @Override
            public void onStartDrag(RecyclerView.ViewHolder holder) {
                if (itemTouchHelper != null && reorderMode) {
                    itemTouchHelper.startDrag(holder);
                }
            }

            @Override
            public void onOrderChanged(List<String> orderedIds) {
                if (app.getProfileStore().reorderSavedTvs(orderedIds) && listener != null) {
                    listener.onTvsChanged(null);
                }
            }
        });
        rvSavedTvs.setAdapter(savedTvAdapter);

        itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            private boolean movedDuringDrag;

            @Override
            public boolean isLongPressDragEnabled() {
                return reorderMode;
            }

            @Override
            public boolean onMove(
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder,
                    @NonNull RecyclerView.ViewHolder target) {
                boolean moved = savedTvAdapter.onItemMove(
                        viewHolder.getBindingAdapterPosition(),
                        target.getBindingAdapterPosition());
                if (moved) {
                    movedDuringDrag = true;
                    viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                return moved;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
            }

            @Override
            public void onSelectedChanged(@Nullable RecyclerView.ViewHolder viewHolder, int actionState) {
                super.onSelectedChanged(viewHolder, actionState);
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    movedDuringDrag = false;
                    rvSavedTvs.requestDisallowInterceptTouchEvent(true);
                    if (rvSavedTvs.getParent() != null) {
                        rvSavedTvs.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    viewHolder.itemView.setAlpha(0.92f);
                    viewHolder.itemView.setScaleX(1.02f);
                    viewHolder.itemView.setScaleY(1.02f);
                }
            }

            @Override
            public void clearView(
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder) {
                super.clearView(recyclerView, viewHolder);
                viewHolder.itemView.setAlpha(1f);
                viewHolder.itemView.setScaleX(1f);
                viewHolder.itemView.setScaleY(1f);
                rvSavedTvs.requestDisallowInterceptTouchEvent(false);
                if (movedDuringDrag) {
                    movedDuringDrag = false;
                    if (app.getProfileStore().reorderSavedTvs(savedTvAdapter.getOrderedIds())
                            && listener != null) {
                        listener.onTvsChanged(null);
                    }
                }
            }
        });
        itemTouchHelper.attachToRecyclerView(rvSavedTvs);
    }

    @Override
    public void onDestroyView() {
        if (app != null) {
            app.getDiscoveryManager().removeListener(this);
        }
        super.onDestroyView();
    }

    @Override
    public void onDiscoveredUpdated(List<NsdDiscoveryManager.DiscoveredTv> services) {
        if (!isAdded() || containerDiscovered == null) {
            return;
        }
        containerDiscovered.removeAllViews();
        if (services == null || services.isEmpty()) {
            tvDiscoveredStatus.setText(R.string.discovered_none);
            return;
        }
        tvDiscoveredStatus.setText(R.string.discovered_scanning);
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (NsdDiscoveryManager.DiscoveredTv d : services) {
            View item = inflater.inflate(R.layout.item_tv_discovered, containerDiscovered, false);
            TextView tvName = item.findViewById(R.id.tvDiscoveredName);
            TextView tvHost = item.findViewById(R.id.tvDiscoveredHost);
            MaterialButton btnPair = item.findViewById(R.id.btnPairDiscovered);

            tvName.setText(d.serviceName);
            tvHost.setText(d.host + ":" + d.port);

            TvProfile existing = app.getProfileStore().findByMdnsOrHost(d.serviceName, d.host);
            if (existing != null) {
                btnPair.setText(R.string.badge_saved);
                btnPair.setEnabled(false);
            } else {
                btnPair.setText(R.string.action_pair);
                btnPair.setEnabled(true);
                btnPair.setOnClickListener(v -> launchPairing(
                        null, d.serviceName, d.serviceName, d.host, TvProfile.DEFAULT_PAIRING_PORT));
            }
            containerDiscovered.addView(item);
        }
    }

    private void setReorderMode(boolean active) {
        reorderMode = active;
        if (savedTvAdapter != null) {
            savedTvAdapter.setReorderMode(active);
        }
        if (tvSavedReorderHint != null) {
            tvSavedReorderHint.setVisibility(active ? View.VISIBLE : View.GONE);
        }
        if (btnToggleReorderTvs != null && isAdded()) {
            btnToggleReorderTvs.setText(active ? R.string.action_done : R.string.action_reorder_tvs);
            btnToggleReorderTvs.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(
                    requireContext(),
                    active ? R.color.ch_primary_container : R.color.ch_surface_elevated)));
        }
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog) {
            ((BottomSheetDialog) dialog).getBehavior().setDraggable(!active);
        }
    }

    private void renderSavedTvs() {
        List<TvProfile> saved = app.getProfileStore().getSavedTvs();
        tvSavedEmpty.setVisibility(saved.isEmpty() ? View.VISIBLE : View.GONE);
        boolean canReorder = saved.size() > 1;
        btnToggleReorderTvs.setVisibility(canReorder ? View.VISIBLE : View.GONE);
        if (!canReorder && reorderMode) {
            setReorderMode(false);
        } else {
            tvSavedReorderHint.setVisibility(reorderMode && canReorder ? View.VISIBLE : View.GONE);
        }
        savedTvAdapter.setItems(saved);
    }

    private void launchPairing(
            String existingId, String name, String mdnsName, String host, int pairingPort) {
        PairingDialogHelper.startPairingFlow(
                requireContext(), app, existingId, name, mdnsName, host, pairingPort, profile -> {
                    app.getSessionPool().reconnectIfKnown(profile);
                    renderSavedTvs();
                    onDiscoveredUpdated(app.getDiscoveryManager().getDiscoveredTvs());
                    if (listener != null) {
                        listener.onTvsChanged(profile);
                    }
                    dismissAllowingStateLoss();
                });
    }

    private void showRenameDialog(TvProfile tv) {
        View view = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_rename_tv, null);
        TextInputEditText etName = view.findViewById(R.id.etRenameTv);
        etName.setText(tv.getName());

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.rename_tv_title)
                .setView(view)
                .setNegativeButton(R.string.pairing_cancel, null)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String newName = etName.getText() != null ? etName.getText().toString().trim() : "";
                    if (!newName.isEmpty()) {
                        app.getProfileStore().renameTv(tv.getId(), newName);
                        TvProfile updated = app.getProfileStore().getTvById(tv.getId());
                        if (updated != null) {
                            app.getSessionPool().updateProfileIfPresent(updated);
                        }
                        renderSavedTvs();
                        if (listener != null) {
                            listener.onTvsChanged(null);
                        }
                    }
                })
                .show();
    }

    private void showDeleteConfirmDialog(TvProfile tv) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.delete_tv_title, tv.getName()))
                .setMessage(R.string.delete_tv_message)
                .setNegativeButton(R.string.pairing_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> {
                    app.getSessionPool().removeSession(tv.getId());
                    app.getProfileStore().deleteTv(tv.getId());
                    renderSavedTvs();
                    onDiscoveredUpdated(app.getDiscoveryManager().getDiscoveredTvs());
                    if (listener != null) {
                        listener.onTvsChanged(null);
                    }
                })
                .show();
    }
}
