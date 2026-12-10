package com.nitsutech.casthub.ui;

import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.nitsutech.casthub.R;
import com.nitsutech.casthub.core.model.AppShortcut;

import java.util.ArrayList;
import java.util.List;

/**
 * Horizontal RecyclerView adapter for TV app deep-link shortcuts.
 */
public final class AppShortcutAdapter extends RecyclerView.Adapter<AppShortcutAdapter.ViewHolder> {
    public interface Listener {
        void onLaunch(AppShortcut shortcut);
        void onEdit(AppShortcut shortcut);
    }

    private final List<AppShortcut> items = new ArrayList<>();
    private final Listener listener;

    public AppShortcutAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submitList(List<AppShortcut> shortcuts) {
        items.clear();
        if (shortcuts != null) {
            items.addAll(shortcuts);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_app_shortcut, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        AppShortcut item = items.get(position);
        holder.label.setText(item.getLabel());
        boolean isSmartTube = "smarttube".equals(item.getId()) || "smarttube".equals(item.getIconKey());
        holder.icon.setImageResource(isSmartTube ? R.drawable.ic_play_pause : R.drawable.ic_apps);
        int tint = ContextCompat.getColor(holder.itemView.getContext(),
                isSmartTube ? R.color.ch_danger : R.color.ch_primary);
        ImageViewCompat.setImageTintList(holder.icon, ColorStateList.valueOf(tint));
        holder.itemView.setOnClickListener(v -> listener.onLaunch(item));
        holder.itemView.setOnLongClickListener(v -> {
            listener.onEdit(item);
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView label;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.ivShortcutIcon);
            label = itemView.findViewById(R.id.tvShortcutLabel);
        }
    }
}
