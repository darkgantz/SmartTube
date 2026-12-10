package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.common;

import android.os.Parcelable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Vertical list of titled horizontal rows (touch counterpart of the TV MultipleRowsFragment).
 */
public class RowsAdapter extends RecyclerView.Adapter<RowsAdapter.RowHolder> {
    private static final int CARD_WIDTH_DP = 260;
    private static final int SHORT_WIDTH_DP = 140;
    private final List<Row> mRows = new ArrayList<>();
    private final VideoListAdapter.Callback mCallback;
    private final RecyclerView.RecycledViewPool mVideoPool = new RecyclerView.RecycledViewPool();
    private final RecyclerView.RecycledViewPool mShortsPool = new RecyclerView.RecycledViewPool();

    private static class Row {
        final int groupId;
        final String title;
        final VideoListAdapter adapter;
        Parcelable scrollState;

        Row(int groupId, String title, VideoListAdapter adapter) {
            this.groupId = groupId;
            this.title = title;
            this.adapter = adapter;
        }
    }

    public RowsAdapter(VideoListAdapter.Callback callback) {
        mCallback = callback;
    }

    public void update(VideoGroup group) {
        if (group == null) {
            return;
        }

        int action = group.getAction();

        if (action == VideoGroup.ACTION_REPLACE) {
            if (group.getPosition() == -1) {
                clear();
            } else {
                removeById(group.getId());
            }
        } else if (action == VideoGroup.ACTION_REMOVE) {
            Row row = findRow(group.getId());
            if (row != null) {
                row.adapter.remove(group);
            }
            return;
        } else if (action == VideoGroup.ACTION_REMOVE_AUTHOR) {
            for (Row row : mRows) {
                row.adapter.removeAuthor(group);
            }
            return;
        } else if (action == VideoGroup.ACTION_SYNC) {
            Row row = findRow(group.getId());
            if (row != null) {
                row.adapter.sync(group);
            }
            return;
        }

        if (group.isEmpty()) {
            return;
        }

        Row existing = findRow(group.getId());

        if (existing != null) {
            existing.adapter.add(group); // continue the row
            return;
        }

        boolean shorts = group.isShorts();
        VideoListAdapter adapter = new VideoListAdapter(
                shorts ? VideoListAdapter.STYLE_SHORT : VideoListAdapter.STYLE_CARD,
                shorts ? SHORT_WIDTH_DP : CARD_WIDTH_DP,
                mCallback);
        adapter.add(group);

        Row row = new Row(group.getId(), group.getTitle(), adapter);
        int position = group.getPosition();

        if (position < 0 || position > mRows.size()) {
            mRows.add(row);
            notifyItemInserted(mRows.size() - 1);
        } else {
            mRows.add(position, row);
            notifyItemInserted(position);
        }
    }

    public void clear() {
        int count = mRows.size();
        mRows.clear();
        if (count != 0) {
            notifyItemRangeRemoved(0, count);
        }
    }

    public boolean isEmpty() {
        return mRows.isEmpty();
    }

    private void removeById(int groupId) {
        for (int i = 0; i < mRows.size(); i++) {
            if (mRows.get(i).groupId == groupId) {
                mRows.remove(i);
                notifyItemRemoved(i);
                return;
            }
        }
    }

    private Row findRow(int groupId) {
        for (Row row : mRows) {
            if (row.groupId == groupId) {
                return row;
            }
        }

        return null;
    }

    @Override
    public int getItemCount() {
        return mRows.size();
    }

    @Override
    public int getItemViewType(int position) {
        return mRows.get(position).adapter.getStyle();
    }

    @NonNull
    @Override
    public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.mobile_item_row, parent, false);
        RowHolder holder = new RowHolder(view);
        LinearLayoutManager layoutManager = new LinearLayoutManager(parent.getContext(), LinearLayoutManager.HORIZONTAL, false);
        layoutManager.setRecycleChildrenOnDetach(true);
        holder.list.setLayoutManager(layoutManager);
        holder.list.setRecycledViewPool(viewType == VideoListAdapter.STYLE_SHORT ? mShortsPool : mVideoPool);
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull RowHolder holder, int position) {
        Row row = mRows.get(position);
        holder.row = row;
        holder.title.setText(row.title);
        holder.title.setVisibility(row.title != null && !row.title.isEmpty() ? View.VISIBLE : View.GONE);
        holder.list.setAdapter(row.adapter);

        if (row.scrollState != null && holder.list.getLayoutManager() != null) {
            holder.list.getLayoutManager().onRestoreInstanceState(row.scrollState);
        } else {
            holder.list.scrollToPosition(0);
        }
    }

    @Override
    public void onViewRecycled(@NonNull RowHolder holder) {
        // Remember the horizontal position of the row
        if (holder.row != null && holder.list.getLayoutManager() != null) {
            holder.row.scrollState = holder.list.getLayoutManager().onSaveInstanceState();
        }
        holder.list.setAdapter(null);
        holder.row = null;
    }

    static class RowHolder extends RecyclerView.ViewHolder {
        final TextView title;
        final RecyclerView list;
        Row row;

        RowHolder(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.mobile_row_title);
            list = itemView.findViewById(R.id.mobile_row_list);
        }
    }
}
