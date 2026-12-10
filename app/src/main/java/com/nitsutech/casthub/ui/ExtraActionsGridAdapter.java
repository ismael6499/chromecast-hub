package com.nitsutech.casthub.ui;

import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.OmniTvClient;

import java.util.ArrayList;
import java.util.List;

/**
 * 3-column keypad grid adapter rendering only visible Extra Actions with live OmniTV active highlights.
 */
public final class ExtraActionsGridAdapter extends RecyclerView.Adapter<ExtraActionsGridAdapter.VH> {
    public interface Listener {
        void onActionClick(String actionId);
        boolean onActionLongClick(String actionId);
    }

    private final List<ExtraActionsPrefs.ActionSlot> visibleItems = new ArrayList<>();
    private final Listener listener;
    private OmniTvClient.OmniState omniState;
    private boolean omniReachable;
    private boolean remoteFinderSupported;

    public ExtraActionsGridAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setRemoteFinderSupported(boolean remoteFinderSupported) {
        this.remoteFinderSupported = remoteFinderSupported;
    }

    public void submitData(List<ExtraActionsPrefs.ActionSlot> allSlots, OmniTvClient.OmniState state, boolean reachable) {
        visibleItems.clear();
        boolean finderAllowed = (state != null && state.supportsRemoteFinder()) || remoteFinderSupported;
        if (allSlots != null) {
            for (ExtraActionsPrefs.ActionSlot slot : allSlots) {
                if (slot != null && slot.visible && ExtraActionsPrefs.getDef(slot.id) != null) {
                    if (ExtraActionsPrefs.ACT_OMNI_FIND_REMOTE.equals(slot.id) && !finderAllowed) {
                        continue;
                    }
                    visibleItems.add(slot);
                }
            }
        }
        this.omniState = state;
        this.omniReachable = reachable;
        notifyDataSetChanged();
    }

    public void updateState(OmniTvClient.OmniState state, boolean reachable) {
        this.omniState = state;
        this.omniReachable = reachable;
        notifyDataSetChanged();
    }

    /**
     * Renders the visible tiles into 3-column rows inside a LinearLayout so NestedScrollView
     * always measures the exact full height after visibility/order changes.
     */
    public void renderIntoLinearGrid(LinearLayout container, LayoutInflater inflater) {
        if (container == null || inflater == null) return;
        container.removeAllViews();
        int count = visibleItems.size();
        for (int i = 0; i < count; i += 3) {
            LinearLayout row = new LinearLayout(container.getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            for (int col = 0; col < 3; col++) {
                int idx = i + col;
                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (idx < count) {
                    View tile = inflater.inflate(R.layout.item_extra_action_tile, row, false);
                    int m = Math.round(container.getResources().getDisplayMetrics().density * 4f);
                    cellLp.setMargins(m, m, m, m);
                    tile.setLayoutParams(cellLp);
                    VH vh = new VH(tile);
                    onBindViewHolder(vh, idx);
                    row.addView(tile);
                } else {
                    Space spacer = new Space(container.getContext());
                    spacer.setLayoutParams(cellLp);
                    row.addView(spacer);
                }
            }
            container.addView(row);
        }
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_extra_action_tile, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        ExtraActionsPrefs.ActionSlot slot = visibleItems.get(position);
        ExtraActionsPrefs.ActionDef def = ExtraActionsPrefs.getDef(slot.id);
        if (def == null) return;

        boolean isActive = isActionActive(def.id);
        if (ExtraActionsPrefs.ACT_OMNI_FIND_REMOTE.equals(def.id)) {
            h.ivIcon.setImageResource(isActive ? R.drawable.ic_stop : def.iconRes);
        } else {
            h.ivIcon.setImageResource(def.iconRes);
        }
        h.tvLabel.setText(def.labelRes);
        String badge = resolveBadge(h, def.id);
        if (badge != null && !badge.isEmpty()) {
            h.tvBadge.setVisibility(View.VISIBLE);
            h.tvBadge.setText(badge);
        } else {
            h.tvBadge.setVisibility(View.GONE);
        }

        boolean needsOmniDim = (def.source == ExtraActionsPrefs.SOURCE_OMNITV) && !omniReachable;
        h.card.setAlpha(needsOmniDim ? 0.52f : 1.0f);
        h.card.setCardBackgroundColor(ContextCompat.getColor(h.itemView.getContext(),
                isActive ? R.color.ch_primary_container : R.color.ch_surface_elevated));
        h.card.setStrokeColor(ContextCompat.getColor(h.itemView.getContext(),
                isActive ? R.color.ch_primary : R.color.ch_outline));

        int iconTint = isActive ? R.color.ch_on_primary_container
                : (ExtraActionsPrefs.ACT_OMNI_REBOOT.equals(def.id) ? R.color.ch_status_offline : R.color.ch_text_primary);
        h.ivIcon.setImageTintList(ColorStateList.valueOf(
                ContextCompat.getColor(h.itemView.getContext(), iconTint)));

        h.itemView.setOnClickListener(v -> listener.onActionClick(def.id));
        h.itemView.setOnLongClickListener(v -> listener.onActionLongClick(def.id));
    }

    @Override
    public int getItemCount() {
        return visibleItems.size();
    }

    private boolean isActionActive(String id) {
        if (omniState == null) return false;
        switch (id) {
            case ExtraActionsPrefs.ACT_OMNI_DIMMER: return omniState.dimmerEnabled;
            case ExtraActionsPrefs.ACT_OMNI_BLUE_LIGHT: return omniState.blueLightEnabled;
            case ExtraActionsPrefs.ACT_OMNI_GRAYSCALE: return omniState.grayscaleEnabled;
            case ExtraActionsPrefs.ACT_OMNI_CINE_MODE: return omniState.cineModeEnabled;
            case ExtraActionsPrefs.ACT_OMNI_BLACK_SCREEN: return omniState.blackScreenActive;
            case ExtraActionsPrefs.ACT_OMNI_CLOCK: return omniState.clockEnabled;
            case ExtraActionsPrefs.ACT_OMNI_OLED_SAVER: return omniState.oledSaverEnabled;
            case ExtraActionsPrefs.ACT_OMNI_NIGHT_SCHEDULE: return omniState.nightScheduleEnabled;
            case ExtraActionsPrefs.ACT_OMNI_STILL_WATCHING: return omniState.stillWatchingEnabled;
            case ExtraActionsPrefs.ACT_OMNI_SLEEP_TIMER: return omniState.sleepTimerRemainingSec > 0;
            case ExtraActionsPrefs.ACT_OMNI_VOT: return omniState.votEnabled;
            case ExtraActionsPrefs.ACT_OMNI_ADB_WIFI: return omniState.adbWifiEnabled;
            case ExtraActionsPrefs.ACT_OMNI_FIND_REMOTE: return omniState.remoteFinderRinging;
            default: return false;
        }
    }

    private String resolveBadge(VH h, String id) {
        if (ExtraActionsPrefs.ACT_CAPTIONS.equals(id)) {
            return h.itemView.getContext().getString(R.string.extra_captions_hint);
        }
        if (omniState == null) return null;
        if (ExtraActionsPrefs.ACT_OMNI_DIMMER.equals(id) || ExtraActionsPrefs.ACT_OMNI_CYCLE_BRIGHTNESS.equals(id)) {
            return omniState.dimmerPct + "%";
        }
        if (ExtraActionsPrefs.ACT_OMNI_BLUE_LIGHT.equals(id) && omniState.blueLightEnabled) {
            return Math.round(omniState.blueLightDisplayPct) + "%";
        }
        if (ExtraActionsPrefs.ACT_OMNI_SLEEP_TIMER.equals(id) && omniState.sleepTimerRemainingSec > 0) {
            int mins = Math.max(1, omniState.sleepTimerRemainingSec / 60);
            return mins + "m";
        }
        if (ExtraActionsPrefs.ACT_OMNI_ADB_WIFI.equals(id) && omniState.adbWifiEnabled
                && omniState.adbWifiEndpoint != null && !omniState.adbWifiEndpoint.isEmpty()) {
            return omniState.adbWifiEndpoint;
        }
        if (ExtraActionsPrefs.ACT_OMNI_FIND_REMOTE.equals(id) && omniState.remoteFinderRinging) {
            return h.itemView.getContext().getString(R.string.extra_badge_stop);
        }
        return null;
    }

    static final class VH extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final ImageView ivIcon;
        final TextView tvLabel;
        final TextView tvBadge;

        VH(@NonNull View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.cardExtraTile);
            ivIcon = itemView.findViewById(R.id.ivExtraIcon);
            tvLabel = itemView.findViewById(R.id.tvExtraLabel);
            tvBadge = itemView.findViewById(R.id.tvExtraBadge);
        }
    }
}
