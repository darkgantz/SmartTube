package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.offline;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;
import com.liskovsoft.smartyoutubetv2.common.cast.CastManager;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineMusicStore;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineMusicStore.OfflinePlaylist;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineTrack;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.mobile.cast.CastUi;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Downloads, without network: songs, videos and the user's playlists. Tap to play (the queue is the list shown),
 * long press for options (add to a playlist, remove from it, delete).
 */
public class MobileDownloadsActivity extends AppCompatActivity {
    private static final int TAB_MUSIC = 0;
    private static final int TAB_VIDEOS = 1;
    private static final int TAB_PLAYLISTS = 2;
    private static final String STATE_TAB = "tab";
    private static final String STATE_PLAYLIST = "playlist";
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final List<OfflineTrack> mTracks = new ArrayList<>();
    private final List<OfflinePlaylist> mPlaylists = new ArrayList<>();
    private int mTab = TAB_MUSIC;
    private String mOpenPlaylistId;
    private OfflineMusicStore mStore;
    private TracksAdapter mAdapter;
    private TextView mTitleView;
    private View mAddButton;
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
    private String mShownTrackKey;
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

        if (savedInstanceState != null) {
            mTab = savedInstanceState.getInt(STATE_TAB, TAB_MUSIC);
            mOpenPlaylistId = savedInstanceState.getString(STATE_PLAYLIST);
        }

        mStore = OfflineMusicStore.instance(this);
        mTitleView = findViewById(R.id.mobile_downloads_title);
        mAddButton = findViewById(R.id.mobile_add_button);
        mEmpty = findViewById(R.id.mobile_downloads_empty);
        mPlayerPanel = findViewById(R.id.mobile_player_panel);
        mPlayerArt = findViewById(R.id.mobile_player_art);
        mPlayerTitle = findViewById(R.id.mobile_player_title);
        mPlayerAuthor = findViewById(R.id.mobile_player_author);
        mPlayerToggle = findViewById(R.id.mobile_player_toggle);
        mSeek = findViewById(R.id.mobile_player_seek);
        mPosition = findViewById(R.id.mobile_player_position);
        mDuration = findViewById(R.id.mobile_player_duration);

        findViewById(R.id.mobile_back_button).setOnClickListener(v -> onBackPressed());
        mAddButton.setOnClickListener(v -> askPlaylistName(null, null));
        mCastUi = new CastUi(this, findViewById(R.id.mobile_cast_button), findViewById(R.id.mobile_cast_controller));

        RecyclerView list = findViewById(R.id.mobile_downloads_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        mAdapter = new TracksAdapter();
        list.setAdapter(mAdapter);

        TabLayout tabs = findViewById(R.id.mobile_downloads_tabs);
        tabs.addTab(tabs.newTab().setText(R.string.offline_tab_music), mTab == TAB_MUSIC);
        tabs.addTab(tabs.newTab().setText(R.string.offline_tab_videos), mTab == TAB_VIDEOS);
        tabs.addTab(tabs.newTab().setText(R.string.offline_tab_playlists), mTab == TAB_PLAYLISTS);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                mTab = tab.getPosition();
                mOpenPlaylistId = null;
                reloadTracks();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
                if (mOpenPlaylistId != null) {
                    mOpenPlaylistId = null;
                    reloadTracks();
                }
            }
        });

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
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_TAB, mTab);
        outState.putString(STATE_PLAYLIST, mOpenPlaylistId);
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

    @Override
    public void onBackPressed() {
        if (mOpenPlaylistId != null) {
            mOpenPlaylistId = null;
            reloadTracks();
            return;
        }

        super.onBackPressed();
    }

    private boolean isShowingPlaylists() {
        return mTab == TAB_PLAYLISTS && mOpenPlaylistId == null;
    }

    private void reloadTracks() {
        mTracks.clear();
        mPlaylists.clear();
        String title = getString(R.string.offline_downloads);
        int emptyText;

        if (mTab == TAB_PLAYLISTS) {
            OfflinePlaylist playlist = mOpenPlaylistId != null ? mStore.getPlaylist(mOpenPlaylistId) : null;
            if (playlist != null) {
                title = playlist.name;
                mTracks.addAll(mStore.getPlaylistTracks(playlist.id));
                emptyText = R.string.offline_playlist_empty;
            } else {
                mOpenPlaylistId = null; // deleted meanwhile
                mPlaylists.addAll(mStore.getPlaylists());
                emptyText = R.string.offline_playlists_empty;
            }
        } else {
            mTracks.addAll(mStore.getTracks(mTab == TAB_VIDEOS));
            emptyText = mTab == TAB_VIDEOS ? R.string.offline_videos_empty : R.string.offline_downloads_empty;
        }

        mTitleView.setText(title);
        mAddButton.setVisibility(isShowingPlaylists() ? View.VISIBLE : View.GONE);
        mAdapter.notifyDataSetChanged();
        boolean empty = isShowingPlaylists() ? mPlaylists.isEmpty() : mTracks.isEmpty();
        mEmpty.setText(emptyText);
        mEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    private void play(int index) {
        if (index < 0 || index >= mTracks.size()) {
            return;
        }

        if (mCastUi.isCasting()) {
            // Connected to a TV: play it there (it streams from YouTube)
            OfflineTrack track = mTracks.get(index);
            OfflinePlayerService service = OfflinePlayerService.getInstance();
            if (service != null && service.isPlaying()) {
                OfflinePlayerService.sendAction(this, OfflinePlayerService.actionToggle());
            }
            CastManager.instance(this).cast(track.videoId, null, 0, track.title, track.author);
            return;
        }

        boolean hasVideo = false;
        for (OfflineTrack track : mTracks) {
            hasVideo |= track.isVideo();
        }

        if (hasVideo) {
            // Videos need the screen: full screen player with the same queue
            MobileOfflineVideoActivity.start(this, mTracks, index);
        } else {
            OfflinePlayerService.play(this, mTracks, index);
        }
    }

    // ---------------- Options ----------------

    private void showTrackOptions(OfflineTrack track) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(getString(R.string.offline_add_to_playlist));
        actions.add(() -> pickPlaylist(track));

        if (mOpenPlaylistId != null) {
            String playlistId = mOpenPlaylistId;
            labels.add(getString(R.string.offline_remove_from_playlist));
            actions.add(() -> mStore.removeFromPlaylist(playlistId, track));
        }

        labels.add(getString(R.string.offline_delete_download));
        actions.add(() -> confirmDelete(track));

        new MaterialAlertDialogBuilder(this)
                .setTitle(track.title)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
                .show();
    }

    private void pickPlaylist(OfflineTrack track) {
        List<OfflinePlaylist> playlists = mStore.getPlaylists();
        String[] labels = new String[playlists.size() + 1];
        labels[0] = "+ " + getString(R.string.offline_new_playlist);
        for (int i = 0; i < playlists.size(); i++) {
            labels[i + 1] = playlists.get(i).name;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.offline_add_to_playlist)
                .setItems(labels, (dialog, which) -> {
                    if (which == 0) {
                        askPlaylistName(null, track);
                    } else {
                        addToPlaylist(playlists.get(which - 1), track);
                    }
                })
                .show();
    }

    private void addToPlaylist(OfflinePlaylist playlist, OfflineTrack track) {
        boolean added = mStore.addToPlaylist(playlist.id, track);
        Toast.makeText(this, getString(added ? R.string.offline_added_to : R.string.offline_already_in, playlist.name),
                Toast.LENGTH_SHORT).show();
    }

    /**
     * Creates a playlist (and adds the track to it, if one is given), or renames one.
     */
    private void askPlaylistName(OfflinePlaylist toRename, OfflineTrack track) {
        EditText input = new EditText(this);
        input.setHint(R.string.offline_playlist_name);
        input.setSingleLine(true);
        if (toRename != null) {
            input.setText(toRename.name);
            input.setSelection(toRename.name.length());
        }
        FrameLayout container = new FrameLayout(this);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);
        container.addView(input);

        new MaterialAlertDialogBuilder(this)
                .setTitle(toRename != null ? R.string.offline_rename : R.string.offline_new_playlist)
                .setView(container)
                .setPositiveButton(toRename != null ? R.string.offline_save : R.string.offline_create, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        return;
                    }
                    if (toRename != null) {
                        mStore.renamePlaylist(toRename.id, name);
                    } else {
                        OfflinePlaylist playlist = mStore.createPlaylist(name);
                        if (track != null) {
                            addToPlaylist(playlist, track);
                        }
                    }
                })
                .setNegativeButton(R.string.offline_cancel, null)
                .show();
    }

    private void showPlaylistOptions(OfflinePlaylist playlist) {
        String[] labels = {getString(R.string.offline_rename), getString(R.string.offline_delete_playlist)};

        new MaterialAlertDialogBuilder(this)
                .setTitle(playlist.name)
                .setItems(labels, (dialog, which) -> {
                    if (which == 0) {
                        askPlaylistName(playlist, null);
                    } else {
                        new MaterialAlertDialogBuilder(this)
                                .setTitle(R.string.offline_delete_playlist)
                                .setMessage(playlist.name)
                                .setPositiveButton(R.string.offline_delete, (d, w) -> mStore.deletePlaylist(playlist.id))
                                .setNegativeButton(R.string.offline_cancel, null)
                                .show();
                    }
                })
                .show();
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
            mShownTrackKey = null;
            return;
        }

        mPlayerPanel.setVisibility(View.VISIBLE);
        mPlayerToggle.setImageResource(service.isPlaying() ? R.drawable.mobile_ic_pause : R.drawable.mobile_ic_play);
        mPlayerToggle.setContentDescription(getString(service.isPlaying() ? R.string.offline_pause : R.string.offline_play));

        if (!track.getKey().equals(mShownTrackKey)) {
            mShownTrackKey = track.getKey();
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
            if (isShowingPlaylists()) {
                bindPlaylist(holder, mPlaylists.get(position));
                return;
            }

            OfflineTrack track = mTracks.get(position);
            boolean current = track.getKey().equals(mShownTrackKey);

            holder.title.setText(track.title);
            holder.title.setTextColor(getColor(current ? R.color.mobile_primary : R.color.mobile_on_background));
            String meta = "";
            if (track.isVideo() && mTab != TAB_VIDEOS) {
                meta += getString(R.string.offline_video_label) + " • ";
            }
            if (track.author != null && !track.author.isEmpty()) {
                meta += track.author + " • ";
            }
            if (track.durationMs > 0) {
                meta += formatTime(track.durationMs) + " • ";
            }
            holder.meta.setText(meta + Formatter.formatShortFileSize(MobileDownloadsActivity.this, track.sizeBytes));
            loadThumbnail(holder.thumbnail, track);

            holder.itemView.setOnClickListener(v -> play(holder.getAdapterPosition()));
            holder.itemView.setOnLongClickListener(v -> {
                showTrackOptions(track);
                return true;
            });
        }

        private void bindPlaylist(Holder holder, OfflinePlaylist playlist) {
            List<OfflineTrack> tracks = mStore.getPlaylistTracks(playlist.id);
            holder.title.setText(playlist.name);
            holder.title.setTextColor(getColor(R.color.mobile_on_background));
            holder.meta.setText(getResources().getQuantityString(R.plurals.offline_items_count, tracks.size(), tracks.size()));

            if (!tracks.isEmpty()) {
                loadThumbnail(holder.thumbnail, tracks.get(0));
            } else {
                Glide.with(holder.thumbnail).clear(holder.thumbnail);
                holder.thumbnail.setImageResource(R.drawable.mobile_ic_playlist);
            }

            holder.itemView.setOnClickListener(v -> {
                mOpenPlaylistId = playlist.id;
                reloadTracks();
            });
            holder.itemView.setOnLongClickListener(v -> {
                showPlaylistOptions(playlist);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return isShowingPlaylists() ? mPlaylists.size() : mTracks.size();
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
