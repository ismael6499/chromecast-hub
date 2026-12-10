package com.nitsutech.casthub.ui;

import android.annotation.SuppressLint;
import android.content.res.ColorStateList;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.nitsutech.casthub.R;

import java.util.Collections;
import java.util.List;

/**
 * 2x4 grid adapter allowing drag-and-drop or tap-to-swap customization of the remote control buttons.
 */
public class ButtonSlotAdapter extends RecyclerView.Adapter<ButtonSlotAdapter.VH> {
    public interface Listener {
        void onOrderChanged();
        void onStartDrag(RecyclerView.ViewHolder holder);
    }

    private final List<String> items;
    private final Listener listener;
    private int selectedPosition = RecyclerView.NO_POSITION;

    public ButtonSlotAdapter(List<String> items, Listener listener) {
        this.items = items;
        this.listener = listener;
    }

    public void onItemMove(int fromPos, int toPos) {
        if (fromPos < 0 || toPos < 0 || fromPos >= items.size() || toPos >= items.size()) {
            return;
        }
        selectedPosition = RecyclerView.NO_POSITION;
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
        if (listener != null) {
            listener.onOrderChanged();
        }
    }

    public void clearSelection() {
        int prev = selectedPosition;
        selectedPosition = RecyclerView.NO_POSITION;
        if (prev != RecyclerView.NO_POSITION) {
            notifyItemChanged(prev);
        }
    }

    public void setItems(List<String> newItems) {
        selectedPosition = RecyclerView.NO_POSITION;
        items.clear();
        if (newItems != null) {
            items.addAll(newItems);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_button_slot, parent, false);
        return new VH(v);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        String id = items.get(position);
        holder.ivIcon.setImageResource(iconForButton(id));
        holder.tvLabel.setText(labelForButton(id));

        int iconTint = PadSizePrefs.BTN_POWER.equals(id)
                ? R.color.ch_status_offline
                : (PadSizePrefs.BTN_PLAY_PAUSE.equals(id) ? R.color.ch_primary : R.color.ch_text_primary);
        holder.ivIcon.setImageTintList(ColorStateList.valueOf(
                ContextCompat.getColor(holder.itemView.getContext(), iconTint)));

        boolean selected = (position == selectedPosition);
        holder.card.setStrokeColor(ContextCompat.getColor(
                holder.itemView.getContext(), selected ? R.color.ch_primary : R.color.ch_outline));
        holder.card.setCardBackgroundColor(ContextCompat.getColor(
                holder.itemView.getContext(), selected ? R.color.ch_primary_container : R.color.ch_surface_elevated));

        holder.ivDrag.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && listener != null) {
                selectedPosition = RecyclerView.NO_POSITION;
                listener.onStartDrag(holder);
            }
            return false;
        });

        holder.itemView.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) return;
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (selectedPosition == RecyclerView.NO_POSITION) {
                selectedPosition = pos;
                notifyItemChanged(pos);
            } else if (selectedPosition == pos) {
                selectedPosition = RecyclerView.NO_POSITION;
                notifyItemChanged(pos);
            } else {
                int first = selectedPosition;
                selectedPosition = RecyclerView.NO_POSITION;
                Collections.swap(items, first, pos);
                notifyItemChanged(first);
                notifyItemChanged(pos);
                if (listener != null) {
                    listener.onOrderChanged();
                }
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private static int iconForButton(String id) {
        switch (id) {
            case PadSizePrefs.BTN_BACK: return R.drawable.ic_back;
            case PadSizePrefs.BTN_HOME: return R.drawable.ic_home;
            case PadSizePrefs.BTN_SEARCH: return R.drawable.ic_search;
            case PadSizePrefs.BTN_POWER: return R.drawable.ic_power;
            case PadSizePrefs.BTN_REWIND: return R.drawable.ic_rewind;
            case PadSizePrefs.BTN_PLAY_PAUSE: return R.drawable.ic_play_pause;
            case PadSizePrefs.BTN_FAST_FORWARD: return R.drawable.ic_fast_forward;
            case PadSizePrefs.BTN_MUTE:
            default:
                return R.drawable.ic_vol_mute;
        }
    }

    private static int labelForButton(String id) {
        switch (id) {
            case PadSizePrefs.BTN_BACK: return R.string.slot_back;
            case PadSizePrefs.BTN_HOME: return R.string.slot_home;
            case PadSizePrefs.BTN_SEARCH: return R.string.slot_search;
            case PadSizePrefs.BTN_POWER: return R.string.slot_power;
            case PadSizePrefs.BTN_REWIND: return R.string.slot_rewind;
            case PadSizePrefs.BTN_PLAY_PAUSE: return R.string.slot_play_pause;
            case PadSizePrefs.BTN_FAST_FORWARD: return R.string.slot_forward;
            case PadSizePrefs.BTN_MUTE:
            default:
                return R.string.slot_mute;
        }
    }

    static final class VH extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final ImageView ivDrag;
        final ImageView ivIcon;
        final TextView tvLabel;

        VH(@NonNull View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.cardButtonSlot);
            ivDrag = itemView.findViewById(R.id.ivSlotDrag);
            ivIcon = itemView.findViewById(R.id.ivSlotIcon);
            tvLabel = itemView.findViewById(R.id.tvSlotLabel);
        }
    }
}
