package com.nitsutech.casthub.ui;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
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
import com.nitsutech.casthub.companion.YoutubeQueueClient;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class YoutubeQueueAdapter extends RecyclerView.Adapter<YoutubeQueueAdapter.ViewHolder> {
    public interface Listener {
        void onQueueItemClick(YoutubeQueueClient.QueueItem item);
        void onStartDrag(RecyclerView.ViewHolder holder);
        void onOrderChanged();
    }

    private final List<YoutubeQueueClient.QueueItem> items = new ArrayList<>();
    private final Listener listener;
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(60);
    private boolean reorderEnabled;

    public YoutubeQueueAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setReorderEnabled(boolean reorderEnabled) {
        this.reorderEnabled = reorderEnabled;
        notifyDataSetChanged();
    }

    public void submitItems(List<YoutubeQueueClient.QueueItem> newItems) {
        items.clear();
        if (newItems != null) {
            items.addAll(newItems);
        }
        notifyDataSetChanged();
    }

    public List<YoutubeQueueClient.QueueItem> getItems() {
        return new ArrayList<>(items);
    }

    public boolean moveItem(int fromPosition, int toPosition) {
        if (fromPosition < 0 || toPosition < 0
                || fromPosition >= items.size() || toPosition >= items.size()
                || fromPosition == toPosition) {
            return false;
        }
        if (fromPosition < toPosition) {
            for (int i = fromPosition; i < toPosition; i++) {
                Collections.swap(items, i, i + 1);
            }
        } else {
            for (int i = fromPosition; i > toPosition; i--) {
                Collections.swap(items, i, i - 1);
            }
        }
        for (int i = 0; i < items.size(); i++) {
            items.get(i).index = i;
        }
        notifyItemMoved(fromPosition, toPosition);
        if (listener != null) {
            listener.onOrderChanged();
        }
        return true;
    }

    public void shutdown() {
        imageExecutor.shutdownNow();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_youtube_queue, parent, false);
        return new ViewHolder(view);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        YoutubeQueueClient.QueueItem item = items.get(position);
        holder.tvTitle.setText(item.title);
        holder.tvChannel.setText(item.channel);
        if (item.duration != null && !item.duration.isEmpty()) {
            holder.tvDuration.setVisibility(View.VISIBLE);
            holder.tvDuration.setText(item.duration);
        } else {
            holder.tvDuration.setVisibility(View.GONE);
        }

        holder.ivDragHandle.setVisibility(reorderEnabled ? View.VISIBLE : View.GONE);
        holder.ivDragHandle.setOnTouchListener((v, event) -> {
            if (reorderEnabled && event.getActionMasked() == MotionEvent.ACTION_DOWN && listener != null) {
                listener.onStartDrag(holder);
            }
            return false;
        });

        holder.tvNowBadge.setVisibility(item.current ? View.VISIBLE : View.GONE);
        int strokeColor = ContextCompat.getColor(
                holder.itemView.getContext(),
                item.current ? R.color.ch_primary : R.color.ch_outline);
        int bgColor = ContextCompat.getColor(
                holder.itemView.getContext(),
                item.current ? R.color.ch_surface_pressed : R.color.ch_surface_elevated);
        holder.card.setStrokeColor(strokeColor);
        holder.card.setCardBackgroundColor(bgColor);

        bindThumbnail(holder.ivThumb, item.thumbnailUrl, item.videoId);
        holder.card.setOnClickListener(v -> {
            if (listener != null) {
                listener.onQueueItemClick(item);
            }
        });
    }

    private void bindThumbnail(ImageView iv, String url, String videoId) {
        iv.setTag(videoId);
        if (url == null || url.isEmpty()) {
            iv.setImageResource(R.drawable.ic_tv);
            return;
        }
        Bitmap cached = thumbCache.get(videoId);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageResource(R.drawable.ic_tv);
        imageExecutor.execute(() -> {
            Bitmap bmp = downloadBitmap(url);
            if (bmp != null) {
                thumbCache.put(videoId, bmp);
                mainHandler.post(() -> {
                    if (videoId.equals(iv.getTag())) {
                        iv.setImageBitmap(bmp);
                    }
                });
            }
        });
    }

    private static Bitmap downloadBitmap(String rawUrl) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(rawUrl).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            if (conn.getResponseCode() == 200) {
                try (InputStream is = conn.getInputStream()) {
                    return BitmapFactory.decodeStream(is);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final ImageView ivDragHandle;
        final ImageView ivThumb;
        final TextView tvDuration;
        final TextView tvTitle;
        final TextView tvChannel;
        final TextView tvNowBadge;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.cardQueueItem);
            ivDragHandle = itemView.findViewById(R.id.ivQueueDragHandle);
            ivThumb = itemView.findViewById(R.id.ivQueueThumb);
            tvDuration = itemView.findViewById(R.id.tvQueueDuration);
            tvTitle = itemView.findViewById(R.id.tvQueueTitle);
            tvChannel = itemView.findViewById(R.id.tvQueueChannel);
            tvNowBadge = itemView.findViewById(R.id.tvQueueNowBadge);
        }
    }
}
