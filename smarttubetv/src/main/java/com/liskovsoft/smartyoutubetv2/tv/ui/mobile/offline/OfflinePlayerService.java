package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.offline;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlaybackException;
import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.offline.OfflineTrack;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Plays downloaded tracks with the screen off: foreground service, media notification
 * and lock screen / headset controls through a media session.
 */
public class OfflinePlayerService extends Service {
    private static final String CHANNEL_ID = "offline_player";
    private static final int NOTIFICATION_ID = 42_001;
    private static final String ACTION_TOGGLE = "uy.darkgantz.tube.offline.TOGGLE";
    private static final String ACTION_NEXT = "uy.darkgantz.tube.offline.NEXT";
    private static final String ACTION_PREVIOUS = "uy.darkgantz.tube.offline.PREVIOUS";
    private static final String ACTION_STOP = "uy.darkgantz.tube.offline.STOP";
    private static final String ACTION_START = "uy.darkgantz.tube.offline.START";

    /** Queue handed over by {@link #play(Context, List, int)}, read once by the service. */
    private static List<OfflineTrack> sPendingQueue;
    private static int sPendingIndex;
    private static OfflinePlayerService sInstance;
    private static final List<Runnable> sListeners = new CopyOnWriteArrayList<>();

    private final List<OfflineTrack> mQueue = new ArrayList<>();
    private int mIndex = -1;
    private SimpleExoPlayer mPlayer;
    private MediaSessionCompat mSession;
    private PowerManager.WakeLock mWakeLock;
    private boolean mNoisyReceiverRegistered;

    private final BroadcastReceiver mNoisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Headphones unplugged: pause instead of playing out loud
            if (mPlayer != null) {
                mPlayer.setPlayWhenReady(false);
            }
        }
    };

    // ---------------- Public API (used by the Downloads screen) ----------------

    public static void play(Context context, List<OfflineTrack> queue, int index) {
        sPendingQueue = new ArrayList<>(queue);
        sPendingIndex = index;
        Intent intent = new Intent(context, OfflinePlayerService.class).setAction(ACTION_START);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void sendAction(Context context, String action) {
        if (sInstance != null) {
            sInstance.handleAction(action);
        }
    }

    @Nullable
    public static OfflinePlayerService getInstance() {
        return sInstance;
    }

    public static void addListener(Runnable listener) {
        sListeners.add(listener);
    }

    public static void removeListener(Runnable listener) {
        sListeners.remove(listener);
    }

    public static String actionToggle() {
        return ACTION_TOGGLE;
    }

    public static String actionNext() {
        return ACTION_NEXT;
    }

    public static String actionPrevious() {
        return ACTION_PREVIOUS;
    }

    @Nullable
    public OfflineTrack getCurrentTrack() {
        return mIndex >= 0 && mIndex < mQueue.size() ? mQueue.get(mIndex) : null;
    }

    public boolean isPlaying() {
        return mPlayer != null && mPlayer.getPlayWhenReady() && mPlayer.getPlaybackState() != Player.STATE_ENDED;
    }

    public long getPositionMs() {
        return mPlayer != null ? mPlayer.getCurrentPosition() : 0;
    }

    public long getDurationMs() {
        long duration = mPlayer != null ? mPlayer.getDuration() : C.TIME_UNSET;
        return duration == C.TIME_UNSET ? 0 : duration;
    }

    public void seekTo(long positionMs) {
        if (mPlayer != null) {
            mPlayer.seekTo(positionMs);
        }
    }

    // ---------------- Service ----------------

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;

        mPlayer = ExoPlayerFactory.newSimpleInstance(this);
        mPlayer.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.CONTENT_TYPE_MUSIC)
                .build(), true); // handle audio focus (calls, other apps)
        mPlayer.addListener(new Player.EventListener() {
            @Override
            public void onPlayerStateChanged(boolean playWhenReady, int playbackState) {
                if (playbackState == Player.STATE_ENDED) {
                    if (mIndex < mQueue.size() - 1) {
                        playIndex(mIndex + 1);
                        return;
                    }
                    mPlayer.setPlayWhenReady(false);
                }
                onStateChanged();
            }

            @Override
            public void onPlayerError(ExoPlaybackException error) {
                OfflineTrack track = getCurrentTrack();
                MessageHelpers.showMessage(OfflinePlayerService.this, track != null ? track.title + ": " + error.getMessage() : error.getMessage());
                if (mIndex < mQueue.size() - 1) {
                    playIndex(mIndex + 1); // skip the broken file
                } else {
                    onStateChanged();
                }
            }
        });

        mSession = new MediaSessionCompat(this, "DarkGantzTubeOffline");
        mSession.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                setPlaying(true);
            }

            @Override
            public void onPause() {
                setPlaying(false);
            }

            @Override
            public void onSkipToNext() {
                handleAction(ACTION_NEXT);
            }

            @Override
            public void onSkipToPrevious() {
                handleAction(ACTION_PREVIOUS);
            }

            @Override
            public void onStop() {
                handleAction(ACTION_STOP);
            }

            @Override
            public void onSeekTo(long pos) {
                seekTo(pos);
            }
        });
        mSession.setActive(true);

        PowerManager powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager != null) {
            mWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DarkGantzTube:offline");
            mWakeLock.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;

        if (ACTION_START.equals(action)) {
            // Must go foreground right away when started with startForegroundService()
            startForegroundCompat(buildNotification());
        }

        if (ACTION_START.equals(action) && sPendingQueue != null) {
            mQueue.clear();
            mQueue.addAll(sPendingQueue);
            sPendingQueue = null;
            playIndex(sPendingIndex);
        } else if (action != null) {
            handleAction(action);
        }

        return START_NOT_STICKY;
    }

    private void handleAction(String action) {
        if (mPlayer == null) {
            return;
        }

        switch (action) {
            case ACTION_TOGGLE:
                setPlaying(!isPlaying());
                break;
            case ACTION_NEXT:
                if (mIndex < mQueue.size() - 1) {
                    playIndex(mIndex + 1);
                }
                break;
            case ACTION_PREVIOUS:
                // Like most players: restart the track unless it just began
                if (mPlayer.getCurrentPosition() > 3_000 || mIndex == 0) {
                    mPlayer.seekTo(0);
                } else {
                    playIndex(mIndex - 1);
                }
                break;
            case ACTION_STOP:
                stopSelf();
                break;
        }
    }

    private void playIndex(int index) {
        if (index < 0 || index >= mQueue.size()) {
            return;
        }

        mIndex = index;
        File file = mQueue.get(index).getAudioFile();

        ProgressiveMediaSource source = new ProgressiveMediaSource.Factory(new DefaultDataSourceFactory(this, "DarkGantzTube"))
                .createMediaSource(Uri.fromFile(file));
        mPlayer.prepare(source);
        setPlaying(true);
    }

    private void setPlaying(boolean playing) {
        if (mPlayer == null || getCurrentTrack() == null) {
            return;
        }

        if (playing && mPlayer.getPlaybackState() == Player.STATE_ENDED) {
            mPlayer.seekTo(0);
        }

        mPlayer.setPlayWhenReady(playing);
        onStateChanged();
    }

    private void onStateChanged() {
        boolean playing = isPlaying();

        updateWakeLock(playing);
        updateNoisyReceiver(playing);
        updateSession(playing);

        Notification notification = buildNotification();
        if (playing) {
            startForegroundCompat(notification);
        } else {
            // Paused: let the user swipe the notification away
            stopForeground(false);
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, notification);
            }
        }

        for (Runnable listener : sListeners) {
            listener.run();
        }
    }

    private void updateSession(boolean playing) {
        OfflineTrack track = getCurrentTrack();

        mSession.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY | PlaybackStateCompat.ACTION_PAUSE | PlaybackStateCompat.ACTION_PLAY_PAUSE
                        | PlaybackStateCompat.ACTION_SKIP_TO_NEXT | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackStateCompat.ACTION_STOP | PlaybackStateCompat.ACTION_SEEK_TO)
                .setState(playing ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED, getPositionMs(), 1f)
                .build());

        if (track != null) {
            MediaMetadataCompat.Builder metadata = new MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.author)
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, getDurationMs() > 0 ? getDurationMs() : track.durationMs);
            Bitmap art = loadArtwork(track);
            if (art != null) {
                metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art);
            }
            mSession.setMetadata(metadata.build());
        }
    }

    private Notification buildNotification() {
        createChannel();

        OfflineTrack track = getCurrentTrack();
        boolean playing = isPlaying();

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.mobile_ic_music)
                .setContentTitle(track != null ? track.title : getString(R.string.offline_downloads))
                .setContentText(track != null ? track.author : null)
                .setLargeIcon(track != null ? loadArtwork(track) : null)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MobileDownloadsActivity.class), pendingFlags()))
                .setDeleteIntent(actionIntent(ACTION_STOP, 4))
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(R.drawable.mobile_ic_previous, getString(R.string.offline_previous), actionIntent(ACTION_PREVIOUS, 1))
                .addAction(playing ? R.drawable.mobile_ic_pause : R.drawable.mobile_ic_play,
                        getString(playing ? R.string.offline_pause : R.string.offline_play), actionIntent(ACTION_TOGGLE, 2))
                .addAction(R.drawable.mobile_ic_next, getString(R.string.offline_next), actionIntent(ACTION_NEXT, 3))
                .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                        .setMediaSession(mSession != null ? mSession.getSessionToken() : null)
                        .setShowActionsInCompactView(0, 1, 2));

        return builder.build();
    }

    private PendingIntent actionIntent(String action, int requestCode) {
        Intent intent = new Intent(this, OfflinePlayerService.class).setAction(action);
        return PendingIntent.getService(this, requestCode, intent, pendingFlags());
    }

    private static int pendingFlags() {
        return Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_UPDATE_CURRENT;
    }

    private Bitmap loadArtwork(OfflineTrack track) {
        File file = track.getThumbnailFile();
        return file != null && file.exists() ? BitmapFactory.decodeFile(file.getAbsolutePath()) : null;
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                        getString(R.string.offline_channel_player), NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private void updateWakeLock(boolean playing) {
        if (mWakeLock == null) {
            return;
        }

        if (playing && !mWakeLock.isHeld()) {
            mWakeLock.acquire(4 * 60 * 60 * 1000L); // safety timeout: 4 hours
        } else if (!playing && mWakeLock.isHeld()) {
            mWakeLock.release();
        }
    }

    private void updateNoisyReceiver(boolean playing) {
        if (playing && !mNoisyReceiverRegistered) {
            registerReceiver(mNoisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            mNoisyReceiverRegistered = true;
        } else if (!playing && mNoisyReceiverRegistered) {
            unregisterReceiver(mNoisyReceiver);
            mNoisyReceiverRegistered = false;
        }
    }

    @Override
    public void onDestroy() {
        sInstance = null;

        updateWakeLock(false);
        updateNoisyReceiver(false);

        if (mPlayer != null) {
            mPlayer.release();
            mPlayer = null;
        }

        if (mSession != null) {
            mSession.setActive(false);
            mSession.release();
        }

        stopForeground(true);

        for (Runnable listener : sListeners) {
            listener.run();
        }

        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
