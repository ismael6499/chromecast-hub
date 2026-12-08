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
        void onRepairClicked(TvProfile tv);
        void onRenameClicked(TvProfile tv);
        void onDeleteClicked(TvProfile tv);
        void onStartDrag(RecyclerView.ViewHolder holder);
    }

    private final List<TvProfile> items = new ArrayList<>();
    private final Listener listener;

    public SavedTvAdapter(Listener listener) {
        this.listener = listener;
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

        h.btnRepair.setOnClickListener(v -> listener.onRepairClicked(tv));
        h.btnRename.setOnClickListener(v -> listener.onRenameClicked(tv));
        h.btnDelete.setOnClickListener(v -> listener.onDeleteClicked(tv));

        h.dragHandle.setOnTouchListener((v, event) -> {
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

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView dragHandle;
        final TextView tvName;
        final TextView tvHost;
        final MaterialButton btnRepair;
        final ImageButton btnRename;
        final ImageButton btnDelete;
        final MaterialSwitch switchIme;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            dragHandle = itemView.findViewById(R.id.ivSavedDragHandle);
            tvName = itemView.findViewById(R.id.tvSavedName);
            tvHost = itemView.findViewById(R.id.tvSavedHost);
            btnRepair = itemView.findViewById(R.id.btnSavedRepair);
            btnRename = itemView.findViewById(R.id.btnSavedRename);
            btnDelete = itemView.findViewById(R.id.btnSavedDelete);
            switchIme = itemView.findViewById(R.id.switchImeEnabled);
        }
    }
}
