package com.nitsutech.casthub.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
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
        final TextView label;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            label = itemView.findViewById(R.id.tvShortcutLabel);
        }
    }
}
