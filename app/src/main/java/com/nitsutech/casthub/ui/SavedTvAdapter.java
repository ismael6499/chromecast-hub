package com.nitsutech.casthub.ui;

import android.annotation.SuppressLint;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.core.model.TvProfile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reorderable RecyclerView adapter for saved TVs in TVsManagerBottomSheet.
 */
public final class SavedTvAdapter extends RecyclerView.Adapter<SavedTvAdapter.ViewHolder> {
    public interface Listener {
        void onImeChanged(TvProfile tv, boolean enabled);
        void onOmniTvClicked(TvProfile tv);
        void onRepairClicked(TvProfile tv);
        void onRenameClicked(TvProfile tv);
        void onDeleteClicked(TvProfile tv);
        void onStartDrag(RecyclerView.ViewHolder holder);
        void onOrderChanged(List<String> orderedIds);
    }

    private final List<TvProfile> items = new ArrayList<>();
    private final Listener listener;
    private boolean reorderMode;

    public SavedTvAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setReorderMode(boolean reorderMode) {
        if (this.reorderMode == reorderMode) return;
        this.reorderMode = reorderMode;
        notifyDataSetChanged();
    }

    public void setItems(List<TvProfile> tvs) {
        items.clear();
        if (tvs != null) {
            items.addAll(tvs);
        }
        notifyDataSetChanged();
    }

    public boolean onItemMove(int fromPos, int toPos) {
        if (fromPos < 0 || toPos < 0 || fromPos >= items.size() || toPos >= items.size() || fromPos == toPos) {
            return false;
        }
        Collections.swap(items, fromPos, toPos);
        notifyItemMoved(fromPos, toPos);
        return true;
    }

    public List<String> getOrderedIds() {
        List<String> ids = new ArrayList<>(items.size());
        for (TvProfile tv : items) {
            ids.add(tv.getId());
        }
        return ids;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_tv_saved, parent, false);
        return new ViewHolder(view);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onBindViewHolder(@NonNull ViewHolder h, int position) {
        TvProfile tv = items.get(position);
        h.tvName.setText(tv.getName());
        h.tvHost.setText(tv.getHost() + ":" + tv.getRemotePort());

        h.switchIme.setOnCheckedChangeListener(null);
        h.switchIme.setChecked(tv.isImeEnabled());
        h.switchIme.setOnCheckedChangeListener((btn, isChecked) -> listener.onImeChanged(tv, isChecked));

        h.btnOmniTv.setOnClickListener(v -> listener.onOmniTvClicked(tv));
        h.btnRepair.setOnClickListener(v -> listener.onRepairClicked(tv));
        h.btnRename.setOnClickListener(v -> listener.onRenameClicked(tv));
        h.btnDelete.setOnClickListener(v -> listener.onDeleteClicked(tv));

        h.dragHandle.setVisibility(reorderMode ? View.VISIBLE : View.GONE);
        h.btnMoveUp.setVisibility(reorderMode ? View.VISIBLE : View.GONE);
        h.btnMoveDown.setVisibility(reorderMode ? View.VISIBLE : View.GONE);
        h.btnOmniTv.setVisibility(reorderMode ? View.GONE : View.VISIBLE);
        h.btnRepair.setVisibility(reorderMode ? View.GONE : View.VISIBLE);
        h.btnRename.setVisibility(reorderMode ? View.GONE : View.VISIBLE);
        h.btnDelete.setVisibility(reorderMode ? View.GONE : View.VISIBLE);
        h.switchIme.setVisibility(reorderMode ? View.GONE : View.VISIBLE);

        boolean canMoveUp = position > 0;
        boolean canMoveDown = position < items.size() - 1;
        h.btnMoveUp.setEnabled(canMoveUp);
        h.btnMoveUp.setAlpha(canMoveUp ? 1f : 0.3f);
        h.btnMoveUp.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos > 0 && onItemMove(pos, pos - 1)) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                notifyItemChanged(pos);
                notifyItemChanged(pos - 1);
                listener.onOrderChanged(getOrderedIds());
            }
        });

        h.btnMoveDown.setEnabled(canMoveDown);
        h.btnMoveDown.setAlpha(canMoveDown ? 1f : 0.3f);
        h.btnMoveDown.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos >= 0 && pos < items.size() - 1 && onItemMove(pos, pos + 1)) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                notifyItemChanged(pos);
                notifyItemChanged(pos + 1);
                listener.onOrderChanged(getOrderedIds());
            }
        });

        h.dragHandle.setOnTouchListener((v, event) -> {
            if (reorderMode && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                listener.onStartDrag(h);
            }
            return false;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView dragHandle;
        final TextView tvName;
        final TextView tvHost;
        final ImageButton btnMoveUp;
        final ImageButton btnMoveDown;
        final MaterialButton btnOmniTv;
        final MaterialButton btnRepair;
        final ImageButton btnRename;
        final ImageButton btnDelete;
        final MaterialSwitch switchIme;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            dragHandle = itemView.findViewById(R.id.ivSavedDragHandle);
            tvName = itemView.findViewById(R.id.tvSavedName);
            tvHost = itemView.findViewById(R.id.tvSavedHost);
            btnMoveUp = itemView.findViewById(R.id.btnSavedMoveUp);
            btnMoveDown = itemView.findViewById(R.id.btnSavedMoveDown);
            btnOmniTv = itemView.findViewById(R.id.btnSavedOmniTv);
            btnRepair = itemView.findViewById(R.id.btnSavedRepair);
            btnRename = itemView.findViewById(R.id.btnSavedRename);
            btnDelete = itemView.findViewById(R.id.btnSavedDelete);
            switchIme = itemView.findViewById(R.id.switchImeEnabled);
        }
    }
}
