package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.offline;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineMusicStore;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineTrack;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.common.cast.CastManager;
import com.liskovsoft.smartyoutubetv2.tv.ui.mobile.cast.CastUi;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Downloaded music: works without network. Tap to play (the queue is the whole list), long press to delete.
 */
public class MobileDownloadsActivity extends AppCompatActivity {
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final List<OfflineTrack> mTracks = new ArrayList<>();
    private OfflineMusicStore mStore;
    private TracksAdapter mAdapter;
    private TextView mEmpty;
    private View mPlayerPanel;
    private ImageView mPlayerArt;
    private TextView mPlayerTitle;
    private TextView mPlayerAuthor;
    private ImageButton mPlayerToggle;
    private SeekBar mSeek;
    private TextView mPosition;
    private TextView mDuration;
    private boolean mIsSeeking;
    private String mShownTrackId;
    private CastUi mCastUi;

    private final Runnable mStoreListener = this::reloadTracks;
    private final Runnable mPlayerListener = this::updatePlayer;
    private final Runnable mProgressTick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            mHandler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.mobile_activity_downloads);

        mStore = OfflineMusicStore.instance(this);
        mEmpty = findViewById(R.id.mobile_downloads_empty);
        mPlayerPanel = findViewById(R.id.mobile_player_panel);
        mPlayerArt = findViewById(R.id.mobile_player_art);
        mPlayerTitle = findViewById(R.id.mobile_player_title);
        mPlayerAuthor = findViewById(R.id.mobile_player_author);
        mPlayerToggle = findViewById(R.id.mobile_player_toggle);
        mSeek = findViewById(R.id.mobile_player_seek);
        mPosition = findViewById(R.id.mobile_player_position);
        mDuration = findViewById(R.id.mobile_player_duration);

        findViewById(R.id.mobile_back_button).setOnClickListener(v -> finish());
        mCastUi = new CastUi(this, findViewById(R.id.mobile_cast_button), findViewById(R.id.mobile_cast_controller));

        RecyclerView list = findViewById(R.id.mobile_downloads_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        mAdapter = new TracksAdapter();
        list.setAdapter(mAdapter);

        mPlayerToggle.setOnClickListener(v -> OfflinePlayerService.sendAction(this, OfflinePlayerService.actionToggle()));
        findViewById(R.id.mobile_player_next).setOnClickListener(v -> OfflinePlayerService.sendAction(this, OfflinePlayerService.actionNext()));
        findViewById(R.id.mobile_player_previous).setOnClickListener(v -> OfflinePlayerService.sendAction(this, OfflinePlayerService.actionPrevious()));

        mSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    mPosition.setText(formatTime(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                mIsSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                mIsSeeking = false;
                OfflinePlayerService service = OfflinePlayerService.getInstance();
                if (service != null) {
                    service.seekTo(seekBar.getProgress());
                }
            }
        });

        reloadTracks();
    }

    @Override
    protected void onStart() {
        super.onStart();
        mCastUi.onStart();
        mStore.addListener(mStoreListener);
        OfflinePlayerService.addListener(mPlayerListener);
        reloadTracks();
        updatePlayer();
        mHandler.post(mProgressTick);
    }

    @Override
    protected void onStop() {
        super.onStop();
        mCastUi.onStop();
        mStore.removeListener(mStoreListener);
        OfflinePlayerService.removeListener(mPlayerListener);
        mHandler.removeCallbacks(mProgressTick);
    }

    private void reloadTracks() {
        mTracks.clear();
        mTracks.addAll(mStore.getTracks());
        mAdapter.notifyDataSetChanged();
        mEmpty.setVisibility(mTracks.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void play(int index) {
        if (index < 0 || index >= mTracks.size()) {
            return;
        }

        if (mCastUi.isCasting()) {
            // Connected to a TV: play the song there (it streams from YouTube)
            OfflineTrack track = mTracks.get(index);
            OfflinePlayerService service = OfflinePlayerService.getInstance();
            if (service != null && service.isPlaying()) {
                OfflinePlayerService.sendAction(this, OfflinePlayerService.actionToggle());
            }
            CastManager.instance(this).cast(track.videoId, null, 0, track.title, track.author);
            return;
        }

        OfflinePlayerService.play(this, mTracks, index);
    }

    private void confirmDelete(OfflineTrack track) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.offline_delete_title)
                .setMessage(track.title)
                .setPositiveButton(R.string.offline_delete, (dialog, which) -> mStore.delete(track))
                .setNegativeButton(R.string.offline_cancel, null)
                .show();
    }

    // ---------------- Mini player ----------------

    private void updatePlayer() {
        OfflinePlayerService service = OfflinePlayerService.getInstance();
        OfflineTrack track = service != null ? service.getCurrentTrack() : null;

        if (track == null) {
            mPlayerPanel.setVisibility(View.GONE);
            mShownTrackId = null;
            return;
        }

        mPlayerPanel.setVisibility(View.VISIBLE);
        mPlayerToggle.setImageResource(service.isPlaying() ? R.drawable.mobile_ic_pause : R.drawable.mobile_ic_play);
        mPlayerToggle.setContentDescription(getString(service.isPlaying() ? R.string.offline_pause : R.string.offline_play));

        if (!track.videoId.equals(mShownTrackId)) {
            mShownTrackId = track.videoId;
            mPlayerTitle.setText(track.title);
            mPlayerAuthor.setText(track.author);
            loadThumbnail(mPlayerArt, track);
            mAdapter.notifyDataSetChanged(); // highlight the current track
        }

        updateProgress();
    }

    private void updateProgress() {
        OfflinePlayerService service = OfflinePlayerService.getInstance();

        if (service == null || mIsSeeking || mPlayerPanel.getVisibility() != View.VISIBLE) {
            return;
        }

        long duration = service.getDurationMs();
        long position = service.getPositionMs();
        mSeek.setMax((int) Math.max(duration, 1));
        mSeek.setProgress((int) position);
        mPosition.setText(formatTime(position));
        mDuration.setText(formatTime(duration));
    }

    private static String formatTime(long ms) {
        long seconds = ms / 1000;
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    private static void loadThumbnail(ImageView view, OfflineTrack track) {
        File file = track.getThumbnailFile();
        if (file != null && file.exists()) {
            Glide.with(view).load(file).into(view);
        } else {
            Glide.with(view).clear(view);
            view.setImageResource(R.drawable.mobile_ic_music);
        }
    }

    // ---------------- List ----------------

    private class TracksAdapter extends RecyclerView.Adapter<TracksAdapter.Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.mobile_item_download, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            OfflineTrack track = mTracks.get(position);
            boolean current = track.videoId.equals(mShownTrackId);

            holder.title.setText(track.title);
            holder.title.setTextColor(getColor(current ? R.color.mobile_primary : R.color.mobile_on_background));
            String meta = track.author != null && !track.author.isEmpty() ? track.author + " • " : "";
            if (track.durationMs > 0) {
                meta += formatTime(track.durationMs) + " • ";
            }
            holder.meta.setText(meta + Formatter.formatShortFileSize(MobileDownloadsActivity.this, track.sizeBytes));
            loadThumbnail(holder.thumbnail, track);

            holder.itemView.setOnClickListener(v -> play(holder.getAdapterPosition()));
            holder.itemView.setOnLongClickListener(v -> {
                confirmDelete(track);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return mTracks.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final ImageView thumbnail;
            final TextView title;
            final TextView meta;

            Holder(@NonNull View itemView) {
                super(itemView);
                thumbnail = itemView.findViewById(R.id.mobile_thumbnail);
                title = itemView.findViewById(R.id.mobile_title);
                meta = itemView.findViewById(R.id.mobile_meta);
            }
        }
    }
}
