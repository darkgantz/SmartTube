package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.offline;

import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.source.ConcatenatingMediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.ui.PlayerView;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineMusicStore;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineTrack;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Full screen player for downloaded videos (and songs, when they are part of a playlist with videos).
 * Plays a queue in order, without network.
 */
public class MobileOfflineVideoActivity extends AppCompatActivity {
    private static final String EXTRA_KEYS = "keys";
    private static final String EXTRA_INDEX = "index";
    private SimpleExoPlayer mPlayer;
    private PlayerView mPlayerView;
    private TextView mTitle;
    private final List<OfflineTrack> mQueue = new ArrayList<>();

    public static void start(Context context, List<OfflineTrack> queue, int index) {
        ArrayList<String> keys = new ArrayList<>();
        for (OfflineTrack track : queue) {
            keys.add(track.getKey());
        }
        context.startActivity(new Intent(context, MobileOfflineVideoActivity.class)
                .putStringArrayListExtra(EXTRA_KEYS, keys)
                .putExtra(EXTRA_INDEX, index));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.mobile_activity_offline_video);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemBars();

        mPlayerView = findViewById(R.id.mobile_video_player);
        mTitle = findViewById(R.id.mobile_video_title);
        findViewById(R.id.mobile_video_back).setOnClickListener(v -> finish());
        mPlayerView.setControllerVisibilityListener(visibility -> {
            findViewById(R.id.mobile_video_top_bar).setVisibility(visibility);
            if (visibility != View.VISIBLE) {
                hideSystemBars();
            }
        });

        OfflineMusicStore store = OfflineMusicStore.instance(this);
        ArrayList<String> keys = getIntent().getStringArrayListExtra(EXTRA_KEYS);
        int index = getIntent().getIntExtra(EXTRA_INDEX, 0);

        if (keys != null) {
            for (String key : keys) {
                OfflineTrack track = store.findByKey(key);
                if (track != null) {
                    mQueue.add(track);
                } else if (keys.indexOf(key) < index) {
                    index--; // deleted meanwhile
                }
            }
        }

        if (mQueue.isEmpty()) {
            finish();
            return;
        }

        // Only one player at a time: pause the background music
        OfflinePlayerService service = OfflinePlayerService.getInstance();
        if (service != null && service.isPlaying()) {
            OfflinePlayerService.sendAction(this, OfflinePlayerService.actionToggle());
        }

        mPlayer = ExoPlayerFactory.newSimpleInstance(this);
        mPlayer.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.CONTENT_TYPE_MOVIE)
                .build(), true);
        mPlayerView.setPlayer(mPlayer);

        DefaultDataSourceFactory dataSourceFactory = new DefaultDataSourceFactory(this, "DarkGantzTube");
        ConcatenatingMediaSource sources = new ConcatenatingMediaSource();
        for (OfflineTrack track : mQueue) {
            sources.addMediaSource(new ProgressiveMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(Uri.fromFile(track.getAudioFile())));
        }

        mPlayer.addListener(new Player.EventListener() {
            @Override
            public void onPositionDiscontinuity(int reason) {
                showCurrent();
            }

            @Override
            public void onPlayerStateChanged(boolean playWhenReady, int playbackState) {
                if (playbackState == Player.STATE_ENDED) {
                    finish(); // the queue is over
                }
            }
        });

        mPlayer.prepare(sources);
        mPlayer.seekTo(Math.max(0, Math.min(index, mQueue.size() - 1)), 0);
        mPlayer.setPlayWhenReady(true);
        showCurrent();
    }

    private void showCurrent() {
        int index = mPlayer.getCurrentWindowIndex();
        if (index < 0 || index >= mQueue.size()) {
            return;
        }

        OfflineTrack track = mQueue.get(index);
        mTitle.setText(track.title);

        // Songs have no picture: show their cover
        File thumbnail = track.getThumbnailFile();
        mPlayerView.setDefaultArtwork(!track.isVideo() && thumbnail != null && thumbnail.exists()
                ? new android.graphics.drawable.BitmapDrawable(getResources(), BitmapFactory.decodeFile(thumbnail.getAbsolutePath()))
                : null);
    }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (mPlayer != null) {
            mPlayer.setPlayWhenReady(false);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mPlayer != null) {
            mPlayer.release();
            mPlayer = null;
        }
    }
}
