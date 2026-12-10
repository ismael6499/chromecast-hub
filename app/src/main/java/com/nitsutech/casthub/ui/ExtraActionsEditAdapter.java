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

import com.google.android.material.materialswitch.MaterialSwitch;
import com.nitsutech.casthub.R;

import java.util.Collections;
import java.util.List;

/**
 * Edit-mode adapter allowing drag-and-drop / arrow reordering and per-action visibility toggles.
 */
public final class ExtraActionsEditAdapter extends RecyclerView.Adapter<ExtraActionsEditAdapter.VH> {
    public interface Listener {
        void onChanged();
        void onStartDrag(RecyclerView.ViewHolder holder);
    }

    private final List<ExtraActionsPrefs.ActionSlot> items;
    private final Listener listener;

    public ExtraActionsEditAdapter(List<ExtraActionsPrefs.ActionSlot> items, Listener listener) {
        this.items = items;
        this.listener = listener;
    }

    public boolean onItemMove(int fromPos, int toPos) {
        if (fromPos < 0 || toPos < 0 || fromPos >= items.size() || toPos >= items.size() || fromPos == toPos) {
            return false;
        }
        if (fromPos < toPos) {
            for (int i = fromPos; i < toPos; i++) {
                Collections.swap(items, i, i + 1);
            }
        } else {
            for (int i = fromPos; i > toPos; i--) {
                Collections.swap(items, i, i - 1);
            }
        }
        notifyItemMoved(fromPos, toPos);
        listener.onChanged();
        return true;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_extra_action_edit, parent, false);
        return new VH(v);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        ExtraActionsPrefs.ActionSlot slot = items.get(position);
        ExtraActionsPrefs.ActionDef def = ExtraActionsPrefs.getDef(slot.id);
        if (def == null) return;

        h.ivIcon.setImageResource(def.iconRes);
        h.tvTitle.setText(def.labelRes);
        int sourceRes = def.source == ExtraActionsPrefs.SOURCE_OMNITV
                ? R.string.extra_source_omnitv
                : (def.source == ExtraActionsPrefs.SOURCE_HYBRID ? R.string.extra_source_hybrid : R.string.extra_source_remote);
        h.tvSource.setText(sourceRes);

        h.switchVisible.setOnCheckedChangeListener(null);
        h.switchVisible.setChecked(slot.visible);
        h.switchVisible.setOnCheckedChangeListener((btn, isChecked) -> {
            int pos = h.getBindingAdapterPosition();
            if (pos >= 0 && pos < items.size()) {
                items.get(pos).visible = isChecked;
                listener.onChanged();
            }
        });

        boolean canUp = position > 0;
        boolean canDown = position < items.size() - 1;
        h.btnUp.setEnabled(canUp);
        h.btnUp.setAlpha(canUp ? 1f : 0.3f);
        h.btnUp.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos > 0 && onItemMove(pos, pos - 1)) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                notifyItemChanged(pos);
                notifyItemChanged(pos - 1);
            }
        });

        h.btnDown.setEnabled(canDown);
        h.btnDown.setAlpha(canDown ? 1f : 0.3f);
        h.btnDown.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos >= 0 && pos < items.size() - 1 && onItemMove(pos, pos + 1)) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                notifyItemChanged(pos);
                notifyItemChanged(pos + 1);
            }
        });

        h.ivDrag.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                listener.onStartDrag(h);
            }
            return false;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class VH extends RecyclerView.ViewHolder {
        final ImageView ivDrag;
        final ImageView ivIcon;
        final TextView tvTitle;
        final TextView tvSource;
        final ImageButton btnUp;
        final ImageButton btnDown;
        final MaterialSwitch switchVisible;

        VH(@NonNull View itemView) {
            super(itemView);
            ivDrag = itemView.findViewById(R.id.ivExtraEditDrag);
            ivIcon = itemView.findViewById(R.id.ivExtraEditIcon);
            tvTitle = itemView.findViewById(R.id.tvExtraEditTitle);
            tvSource = itemView.findViewById(R.id.tvExtraEditSource);
            btnUp = itemView.findViewById(R.id.btnExtraMoveUp);
            btnDown = itemView.findViewById(R.id.btnExtraMoveDown);
            switchVisible = itemView.findViewById(R.id.switchExtraVisible);
        }
    }
}
