package com.nitsutech.casthub.ui;

import android.annotation.SuppressLint;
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
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.wear.WearDataSyncManager;

import java.util.Collections;
import java.util.List;

/**
 * Drag-and-drop & up/down reorderable adapter for Wear OS pages and quick buttons.
 */
public final class WearConfigItemAdapter extends RecyclerView.Adapter<WearConfigItemAdapter.ViewHolder> {
    public interface Listener {
        void onConfigChanged();
        void onStartDrag(RecyclerView.ViewHolder holder);
    }

    public static final int MODE_PAGE = 0;
    public static final int MODE_REMOTE_BUTTON = 1;
    public static final int MODE_OMNI_BUTTON = 2;

    private final List<WearLayoutConfig.ToggleItem> items;
    private final int mode;
    private final Listener listener;

    public WearConfigItemAdapter(
            List<WearLayoutConfig.ToggleItem> items,
            boolean isButtonList,
            Listener listener) {
        this(items, isButtonList ? MODE_REMOTE_BUTTON : MODE_PAGE, listener);
    }

    public WearConfigItemAdapter(
            List<WearLayoutConfig.ToggleItem> items,
            int mode,
            Listener listener) {
        this.items = items;
        this.mode = mode;
        this.listener = listener;
    }

    public void onItemMove(int fromPos, int toPos) {
        if (fromPos < 0 || toPos < 0 || fromPos >= items.size() || toPos >= items.size()) {
            return;
        }
        Collections.swap(items, fromPos, toPos);
        notifyItemMoved(fromPos, toPos);
        if (mode == MODE_REMOTE_BUTTON) {
            notifyItemRangeChanged(0, items.size());
        }
        listener.onConfigChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_wear_config_row, parent, false);
        return new ViewHolder(v);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        WearLayoutConfig.ToggleItem item = items.get(position);
        if (mode == MODE_REMOTE_BUTTON) {
            holder.icon.setImageResource(WearDataSyncManager.iconResForAction(item.id));
            holder.title.setText(WearDataSyncManager.labelResForAction(item.id));
            int cornerIndex = findEnabledCornerRank(item.id);
            if (cornerIndex >= 1 && cornerIndex <= 4) {
                holder.badge.setVisibility(View.VISIBLE);
                holder.badge.setText(holder.itemView.getContext()
                        .getString(R.string.wear_corner_badge, cornerIndex));
            } else {
                holder.badge.setVisibility(View.GONE);
            }
        } else if (mode == MODE_OMNI_BUTTON) {
            holder.icon.setImageResource(WearDataSyncManager.iconResForOmniAction(item.id));
            holder.title.setText(WearDataSyncManager.labelResForOmniAction(item.id));
            holder.badge.setVisibility(View.GONE);
        } else {
            holder.icon.setImageResource(R.drawable.ic_watch);
            holder.title.setText(WearDataSyncManager.labelResForPage(item.id));
            holder.badge.setVisibility(View.GONE);
        }

        holder.enabledSwitch.setOnCheckedChangeListener(null);
        boolean lockedOn = mode == MODE_PAGE && WearLayoutConfig.PAGE_REMOTE.equals(item.id);
        holder.enabledSwitch.setChecked(item.enabled || lockedOn);
        holder.enabledSwitch.setEnabled(!lockedOn);
        holder.enabledSwitch.setOnCheckedChangeListener((btn, checked) -> {
            item.enabled = checked;
            if (mode == MODE_REMOTE_BUTTON) {
                notifyDataSetChanged();
            }
            listener.onConfigChanged();
        });

        holder.btnUp.setEnabled(position > 0);
        holder.btnUp.setAlpha(position > 0 ? 1f : 0.35f);
        holder.btnUp.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (pos > 0) {
                onItemMove(pos, pos - 1);
            }
        });

        holder.btnDown.setEnabled(position < items.size() - 1);
        holder.btnDown.setAlpha(position < items.size() - 1 ? 1f : 0.35f);
        holder.btnDown.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (pos >= 0 && pos < items.size() - 1) {
                onItemMove(pos, pos + 1);
            }
        });

        holder.dragHandle.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                listener.onStartDrag(holder);
            }
            return false;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private int findEnabledCornerRank(String actionId) {
        int rank = 0;
        for (WearLayoutConfig.ToggleItem it : items) {
            if (it.enabled) {
                rank++;
                if (actionId.equals(it.id)) {
                    return rank;
                }
            }
        }
        return -1;
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView dragHandle;
        final ImageView icon;
        final TextView title;
        final TextView badge;
        final ImageButton btnUp;
        final ImageButton btnDown;
        final MaterialSwitch enabledSwitch;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            dragHandle = itemView.findViewById(R.id.ivDragHandle);
            icon = itemView.findViewById(R.id.ivConfigIcon);
            title = itemView.findViewById(R.id.tvConfigTitle);
            badge = itemView.findViewById(R.id.tvConfigBadge);
            btnUp = itemView.findViewById(R.id.btnMoveUp);
            btnDown = itemView.findViewById(R.id.btnMoveDown);
            enabledSwitch = itemView.findViewById(R.id.switchItemEnabled);
        }
    }
}
