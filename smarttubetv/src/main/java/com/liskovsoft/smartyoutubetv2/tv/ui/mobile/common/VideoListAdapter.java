package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.common;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Touch counterpart of the TV VideoGroupObjectAdapter.<br/>
 * Keeps the same add/remove/sync rules, because the presenters re-send the same (growing) groups.
 */
public class VideoListAdapter extends RecyclerView.Adapter<VideoListAdapter.ViewHolder> {
    public static final int STYLE_FEED = 0;    // full width card (vertical lists)
    public static final int STYLE_CARD = 1;    // fixed width card (horizontal rows)
    public static final int STYLE_SHORT = 2;   // vertical thumbnail
    public static final int STYLE_CHANNEL = 3; // round avatar
    private static final int NEAR_END_THRESHOLD = 6;

    public interface Callback {
        void onItemClicked(Video item);
        void onItemLongClicked(Video item);
        void onNearEnd(Video lastItem);
    }

    private final List<Video> mItems = new ArrayList<>();
    private final List<VideoGroup> mGroups = new ArrayList<>();
    private final int mStyle;
    private final int mFixedWidthDp;
    private final Callback mCallback;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private Video mLastNearEndItem;

    /**
     * @param fixedWidthDp card width inside horizontal rows, 0 to fill the parent (grid)
     */
    public VideoListAdapter(int style, int fixedWidthDp, Callback callback) {
        mStyle = style;
        mFixedWidthDp = fixedWidthDp;
        mCallback = callback;
    }

    public int getStyle() {
        return mStyle;
    }

    // ---------------- Data ----------------

    public void add(VideoGroup group) {
        if (group == null || group.getVideos() == null) {
            return;
        }

        int begin = mItems.size();

        if (group.getAction() == VideoGroup.ACTION_PREPEND) {
            if (mGroups.contains(group)) {
                int count = group.getVideos().size();
                if (begin < count) {
                    mItems.addAll(0, group.getVideos().subList(begin, count));
                }
            } else {
                mItems.addAll(0, group.getVideos());
                mGroups.add(0, group);
            }
            notifyItemRangeInserted(0, mItems.size() - begin);
            return;
        }

        if (mGroups.contains(group)) {
            // The same group comes back with more videos: add only the new ones
            int end = group.getVideos().size();
            if (begin > end) {
                mItems.addAll(group.getVideos());
            } else {
                mItems.addAll(group.getVideos().subList(begin, end));
            }
        } else {
            mItems.addAll(group.getVideos());
            mGroups.add(group);
        }

        notifyItemRangeInserted(begin, mItems.size() - begin);
    }

    public void remove(VideoGroup group) {
        if (group == null || group.getVideos() == null) {
            return;
        }

        for (Video video : group.getVideos()) {
            int index;
            // remove all occurrences of the same element (if present)
            while ((index = mItems.indexOf(video)) != -1) {
                mItems.remove(index);
                notifyItemRemoved(index);
                if (video != null && video.getGroup() != null) {
                    video.getGroup().remove(video);
                }
            }
        }
    }

    public void removeAuthor(VideoGroup group) {
        if (group == null || group.getVideos() == null || group.getVideos().isEmpty()) {
            return;
        }

        String author = group.getVideos().get(0).getAuthor(); // assume same author
        List<Video> result = Helpers.filter(mItems, video -> Helpers.equals(author, video.getAuthor()));
        if (result != null) {
            remove(VideoGroup.from(result));
        }
    }

    public void sync(VideoGroup group) {
        if (group == null || group.getVideos() == null) {
            return;
        }

        for (Video video : group.getVideos()) {
            for (int i = 0; i < mItems.size(); i++) {
                Video origin = mItems.get(i);
                if (origin.equals(video)) {
                    origin.sync(video);
                    notifyItemChanged(i);
                }
            }
        }
    }

    public void clear() {
        int count = mItems.size();
        mItems.clear();
        mGroups.clear();
        mLastNearEndItem = null;
        if (count != 0) {
            notifyItemRangeRemoved(0, count);
        }
    }

    public boolean isEmpty() {
        return mItems.isEmpty();
    }

    public Video get(int index) {
        return index >= 0 && index < mItems.size() ? mItems.get(index) : null;
    }

    public int indexOfAlt(Video item) {
        return mItems.indexOf(item);
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    // ---------------- Views ----------------

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        int layout;
        switch (mStyle) {
            case STYLE_SHORT:
                layout = R.layout.mobile_item_short;
                break;
            case STYLE_CHANNEL:
                layout = R.layout.mobile_item_channel;
                break;
            default:
                layout = R.layout.mobile_item_video;
                break;
        }

        View view = LayoutInflater.from(parent.getContext()).inflate(layout, parent, false);

        if (mFixedWidthDp > 0) {
            ViewGroup.LayoutParams params = view.getLayoutParams();
            params.width = dpToPx(parent.getContext(), mFixedWidthDp);
            view.setLayoutParams(params);
        }

        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Video video = mItems.get(position);
        Context context = holder.itemView.getContext();

        holder.title.setText(video.getTitle());

        if (holder.meta != null) {
            holder.meta.setText(video.getSecondTitle());
        }

        if (holder.badge != null) {
            String badge = video.hasNewContent ? context.getString(R.string.badge_new_content) :
                    video.isLive ? context.getString(R.string.badge_live) :
                    video.badge;
            holder.badge.setVisibility(badge != null && !badge.isEmpty() ? View.VISIBLE : View.GONE);
            holder.badge.setText(badge);
            holder.badge.setBackgroundColor(ContextCompat.getColor(context,
                    video.isLive || video.isUpcoming ? R.color.mobile_badge_live : R.color.mobile_badge_background));
        }

        if (holder.watched != null) {
            int progress = video.percentWatched > 0 && video.percentWatched < 1 ? 1 : Math.round(video.percentWatched);
            holder.watched.setVisibility(progress > 0 ? View.VISIBLE : View.GONE);
            holder.watched.setProgress(progress);
        }

        String imageUrl = video.cardImageUrl != null ? video.cardImageUrl : video.altCardImageUrl;
        Glide.with(holder.thumbnail)
                .load(imageUrl)
                .into(holder.thumbnail);

        holder.itemView.setOnClickListener(v -> {
            if (mCallback != null) {
                mCallback.onItemClicked(video);
            }
        });
        holder.itemView.setOnLongClickListener(v -> {
            if (mCallback != null) {
                mCallback.onItemLongClicked(video);
            }
            return true;
        });

        checkNearEnd(position);
    }

    @Override
    public void onViewRecycled(@NonNull ViewHolder holder) {
        Glide.with(holder.thumbnail).clear(holder.thumbnail);
    }

    /**
     * Ask for the next page once the user gets close to the end of the list.
     */
    private void checkNearEnd(int position) {
        if (mCallback == null || position < mItems.size() - NEAR_END_THRESHOLD) {
            return;
        }

        Video last = mItems.get(mItems.size() - 1);

        if (last == mLastNearEndItem) {
            return; // already requested for this page
        }

        mLastNearEndItem = last;
        // Don't change the adapter while RecyclerView is binding
        mHandler.post(() -> mCallback.onNearEnd(last));
    }

    private static int dpToPx(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView thumbnail;
        final TextView title;
        final TextView meta;
        final TextView badge;
        final ProgressBar watched;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            thumbnail = itemView.findViewById(R.id.mobile_thumbnail);
            title = itemView.findViewById(R.id.mobile_title);
            meta = itemView.findViewById(R.id.mobile_meta);
            badge = itemView.findViewById(R.id.mobile_badge);
            watched = itemView.findViewById(R.id.mobile_watched);
        }
    }
}
