package com.liskovsoft.smartyoutubetv2.common.cast;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Casting to a TV from the phone interface: finds TVs, connects to one, plays videos on it and tracks
 * what it is playing. All public methods are called on the main thread; listeners run on the main thread.
 */
public class CastManager {
    private static final String TAG = CastManager.class.getSimpleName();
    private static final long SEARCH_DURATION_MS = 6_000;

    public enum State {DISCONNECTED, CONNECTING, CONNECTED}

    public static final int PLAYER_IDLE = 0;
    public static final int PLAYER_PLAYING = 1;
    public static final int PLAYER_PAUSED = 2;
    public static final int PLAYER_BUFFERING = 3;

    private static CastManager sInstance;
    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mCommands = Executors.newSingleThreadExecutor();
    private final ExecutorService mBackground = Executors.newCachedThreadPool();
    private final List<Runnable> mListeners = new CopyOnWriteArrayList<>();
    private final Map<String, CastDevice> mFound = new LinkedHashMap<>();
    private final Map<String, String[]> mKnownVideos = new HashMap<>(); // videoId -> {title, author}
    private final String mDeviceId;
    private final String mDeviceName;

    private State mState = State.DISCONNECTED;
    private boolean mSearching;
    private LoungeSession mSession;
    private CastDevice mDevice;
    private String mVideoId;
    private String mTitle;
    private String mAuthor;
    private int mPlayerState = PLAYER_IDLE;
    private long mPositionMs;
    private long mDurationMs;
    private long mPositionUpdatedAt;

    private CastManager(Context context) {
        mContext = context.getApplicationContext();
        SharedPreferences prefs = mContext.getSharedPreferences("cast_devices", Context.MODE_PRIVATE);
        String deviceId = prefs.getString("device_id", null);
        if (deviceId == null) {
            deviceId = UUID.randomUUID().toString();
            prefs.edit().putString("device_id", deviceId).apply();
        }
        mDeviceId = deviceId;
        mDeviceName = String.format("%s (%s)", mContext.getString(R.string.app_name), Helpers.getUserDeviceName(mContext));
    }

    public static CastManager instance(Context context) {
        if (sInstance == null) {
            sInstance = new CastManager(context);
        }
        return sInstance;
    }

    // ---------------- Listeners ----------------

    public void addListener(Runnable listener) {
        mListeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        mListeners.remove(listener);
    }

    private void notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            for (Runnable listener : mListeners) {
                listener.run();
            }
        } else {
            mHandler.post(this::notifyChanged);
        }
    }

    // ---------------- Devices ----------------

    /**
     * TVs to show in the picker: the ones on the network first, then the ones linked before.
     */
    public List<CastDevice> getDevices() {
        List<CastDevice> result = new ArrayList<>(mFound.values());
        List<String> foundNames = new ArrayList<>();
        for (CastDevice device : mFound.values()) {
            foundNames.add(device.name);
        }
        for (CastDevice saved : CastDevice.loadSaved(mContext)) {
            if (!foundNames.contains(saved.name)) { // the same TV found on the network
                result.add(saved);
            }
        }
        return result;
    }

    public boolean isSearching() {
        return mSearching;
    }

    public void search() {
        if (mSearching) {
            return;
        }

        mSearching = true;
        notifyChanged();

        mBackground.execute(() -> {
            new DialDiscovery(mContext).search(SEARCH_DURATION_MS, device -> mHandler.post(() -> {
                mFound.put(device.id, device);
                notifyChanged();
            }));
            mHandler.post(() -> {
                mSearching = false;
                notifyChanged();
            });
        });
    }

    public void forget(CastDevice device) {
        if (device.screenId != null) {
            CastDevice.forget(mContext, device.screenId);
            notifyChanged();
        }
    }

    // ---------------- Connection ----------------

    public State getState() {
        return mState;
    }

    public boolean isConnected() {
        return mState == State.CONNECTED;
    }

    public CastDevice getDevice() {
        return mDevice;
    }

    public void connect(CastDevice device) {
        disconnectSession();
        mDevice = device;
        setState(State.CONNECTING);

        mBackground.execute(() -> {
            try {
                String screenId;
                String token;
                String name = device.name;

                if (device.isOnNetwork()) {
                    String[] screen = new DialDiscovery(mContext).launch(device); // also opens YouTube on the TV
                    screenId = screen[0];
                    token = screen[1];
                } else {
                    screenId = device.screenId;
                    token = LoungeSession.getLoungeToken(screenId);
                }

                startSession(screenId, token, name);
            } catch (IOException e) {
                onConnectFailed(device.name, e);
            }
        });
    }

    /**
     * Links a TV with the code it shows in its YouTube app (Settings → Link with TV code).
     */
    public void connectWithCode(String code) {
        String digits = code.replaceAll("[^0-9]", "");
        disconnectSession();
        mDevice = CastDevice.screen("code", mContext.getString(R.string.cast_tv));
        setState(State.CONNECTING);

        mBackground.execute(() -> {
            try {
                String[] screen = LoungeSession.getScreen(digits);
                if (screen == null) {
                    throw new IOException(mContext.getString(R.string.cast_wrong_code));
                }
                startSession(screen[0], screen[1], screen[2] != null ? screen[2] : mContext.getString(R.string.cast_tv));
            } catch (IOException e) {
                onConnectFailed(mContext.getString(R.string.cast_tv), e);
            }
        });
    }

    private void startSession(String screenId, String token, String name) throws IOException {
        LoungeSession session = new LoungeSession(mDeviceId, mDeviceName, token, new LoungeSession.Listener() {
            @Override
            public void onEvent(String type, JSONObject args) {
                mHandler.post(() -> handleEvent(type, args));
            }

            @Override
            public void onClosed(String reason) {
                mHandler.post(() -> onSessionClosed(reason));
            }
        });
        session.connect();
        CastDevice.save(mContext, screenId, name);

        mHandler.post(() -> {
            if (mState != State.CONNECTING) {
                session.close(); // cancelled meanwhile
                return;
            }
            mSession = session;
            mDevice = CastDevice.screen(screenId, name);
            setState(State.CONNECTED);
            MessageHelpers.showMessage(mContext, mContext.getString(R.string.cast_connected_to, name));
            send("getNowPlaying", null);
        });
    }

    private void onConnectFailed(String name, IOException e) {
        Log.e(TAG, "Can't connect to %s: %s", name, e.getMessage());
        mHandler.post(() -> {
            if (mState == State.CONNECTING) {
                mDevice = null;
                setState(State.DISCONNECTED);
                MessageHelpers.showLongMessage(mContext, mContext.getString(R.string.cast_connect_failed, name) + ": " + e.getMessage());
            }
        });
    }

    private void onSessionClosed(String reason) {
        if (mSession == null || !mSession.isClosed()) {
            return;
        }
        String name = mDevice != null ? mDevice.name : "";
        mSession = null;
        mDevice = null;
        resetPlayback();
        setState(State.DISCONNECTED);
        MessageHelpers.showMessage(mContext, mContext.getString(R.string.cast_disconnected_from, name));
    }

    public void disconnect() {
        disconnectSession();
        mDevice = null;
        resetPlayback();
        setState(State.DISCONNECTED);
    }

    private void disconnectSession() {
        if (mSession != null) {
            mSession.close();
            mSession = null;
        }
    }

    private void setState(State state) {
        mState = state;
        notifyChanged();
    }

    // ---------------- Playback ----------------

    /**
     * Plays a video on the TV, optionally inside its playlist (so "next" follows it).
     */
    public void cast(String videoId, String playlistId, int playlistIndex, String title, String author) {
        if (!isConnected() || videoId == null) {
            return;
        }

        mKnownVideos.put(videoId, new String[] {title, author});
        mVideoId = videoId;
        mTitle = title;
        mAuthor = author;
        mPlayerState = PLAYER_BUFFERING;
        mPositionMs = 0;
        mDurationMs = 0;
        mPositionUpdatedAt = SystemClock.elapsedRealtime();
        notifyChanged();

        Map<String, String> params = LoungeSession.params(
                "videoId", videoId,
                "currentTime", "0",
                "audioOnly", "false");
        if (playlistId != null && !playlistId.isEmpty()) {
            params.put("listId", playlistId);
            params.put("currentIndex", String.valueOf(Math.max(playlistIndex, 0)));
        } else {
            params.put("currentIndex", "0");
            params.put("videoIds", videoId);
        }

        send("setPlaylist", params);
        MessageHelpers.showMessage(mContext, mContext.getString(R.string.cast_playing_on, mDevice != null ? mDevice.name : ""));
    }

    public void togglePlay() {
        if (mPlayerState == PLAYER_PLAYING) {
            mPositionMs = getPositionMs();
            mPlayerState = PLAYER_PAUSED;
            send("pause", null);
        } else {
            mPositionUpdatedAt = SystemClock.elapsedRealtime();
            mPlayerState = PLAYER_PLAYING;
            send("play", null);
        }
        notifyChanged();
    }

    public void next() {
        send("next", null);
    }

    public void previous() {
        send("previous", null);
    }

    public void seekTo(long positionMs) {
        mPositionMs = positionMs;
        mPositionUpdatedAt = SystemClock.elapsedRealtime();
        send("seekTo", LoungeSession.params("newTime", String.valueOf(positionMs / 1000)));
        notifyChanged();
    }

    public void stopVideo() {
        send("stopVideo", null);
        resetPlayback();
        notifyChanged();
    }

    private void send(String command, Map<String, String> params) {
        LoungeSession session = mSession;
        if (session == null) {
            return;
        }

        mCommands.execute(() -> {
            try {
                session.send(command, params);
            } catch (IOException e) {
                Log.e(TAG, "Command %s failed: %s", command, e.getMessage());
                if (e instanceof LoungeSession.TokenExpiredException) {
                    mHandler.post(() -> onSessionClosed("token"));
                }
            }
        });
    }

    // ---------------- TV state ----------------

    public boolean hasVideo() {
        return isConnected() && mVideoId != null;
    }

    public String getVideoId() {
        return mVideoId;
    }

    public String getTitle() {
        return mTitle;
    }

    public String getAuthor() {
        return mAuthor;
    }

    public int getPlayerState() {
        return mPlayerState;
    }

    public long getDurationMs() {
        return mDurationMs;
    }

    /**
     * Interpolated between the TV's reports while playing.
     */
    public long getPositionMs() {
        if (mPlayerState == PLAYER_PLAYING) {
            long position = mPositionMs + SystemClock.elapsedRealtime() - mPositionUpdatedAt;
            return mDurationMs > 0 ? Math.min(position, mDurationMs) : position;
        }
        return mPositionMs;
    }

    private void handleEvent(String type, JSONObject args) {
        switch (type) {
            case "nowPlaying":
                String videoId = args.optString("videoId", "");
                if (videoId.isEmpty()) {
                    if (args.length() == 0) {
                        break; // nothing playing yet
                    }
                } else if (!videoId.equals(mVideoId)) {
                    setVideo(videoId);
                }
                updatePlayback(args);
                break;
            case "onStateChange":
                updatePlayback(args);
                break;
            case "loungeScreenDisconnected":
                onSessionClosed("screen");
                return;
            default:
                Log.d(TAG, "Event %s: %s", type, args);
                return;
        }

        notifyChanged();
    }

    private void updatePlayback(JSONObject args) {
        if (args.has("currentTime")) {
            mPositionMs = (long) (parseDouble(args.optString("currentTime")) * 1000);
            mPositionUpdatedAt = SystemClock.elapsedRealtime();
        }
        if (args.has("duration")) {
            long duration = (long) (parseDouble(args.optString("duration")) * 1000);
            if (duration > 0) {
                mDurationMs = duration;
            }
        }
        if (args.has("state")) {
            switch (args.optString("state")) {
                case "1":
                    mPlayerState = PLAYER_PLAYING;
                    break;
                case "2":
                    mPlayerState = PLAYER_PAUSED;
                    break;
                case "3":
                    mPlayerState = PLAYER_BUFFERING;
                    break;
                default:
                    mPlayerState = PLAYER_IDLE;
            }
        }
    }

    private void setVideo(String videoId) {
        mVideoId = videoId;
        mDurationMs = 0;
        String[] known = mKnownVideos.get(videoId);

        if (known != null) {
            mTitle = known[0];
            mAuthor = known[1];
            return;
        }

        // Started on the TV, or the next one of a playlist: look up its title
        mTitle = null;
        mAuthor = null;
        mBackground.execute(() -> {
            try {
                MediaItemMetadata metadata = YouTubeServiceManager.instance().getMediaItemService().getMetadata(videoId);
                if (metadata != null) {
                    mHandler.post(() -> {
                        mKnownVideos.put(videoId, new String[] {metadata.getTitle(), metadata.getAuthor()});
                        if (videoId.equals(mVideoId)) {
                            mTitle = metadata.getTitle();
                            mAuthor = metadata.getAuthor();
                            notifyChanged();
                        }
                    });
                }
            } catch (Exception e) {
                Log.d(TAG, "No metadata for %s: %s", videoId, e.getMessage());
            }
        });
    }

    private void resetPlayback() {
        mVideoId = null;
        mTitle = null;
        mAuthor = null;
        mPlayerState = PLAYER_IDLE;
        mPositionMs = 0;
        mDurationMs = 0;
    }

    private static double parseDouble(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
