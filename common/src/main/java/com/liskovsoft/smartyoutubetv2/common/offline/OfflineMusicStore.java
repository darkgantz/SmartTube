package com.liskovsoft.smartyoutubetv2.common.offline;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.liskovsoft.sharedutils.mylogger.Log;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Downloaded tracks: files live in the app's private storage (removed with the app),
 * the list is kept in a small JSON index next to them.
 */
public class OfflineMusicStore {
    private static final String TAG = OfflineMusicStore.class.getSimpleName();
    private static final String DIR_NAME = "offline_music";
    private static final String INDEX_NAME = "index.json";
    private static OfflineMusicStore sInstance;
    private final File mDir;
    private final List<OfflineTrack> mTracks = new ArrayList<>();
    private final List<Runnable> mListeners = new CopyOnWriteArrayList<>();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private OfflineMusicStore(Context context) {
        mDir = new File(context.getFilesDir(), DIR_NAME);
        //noinspection ResultOfMethodCallIgnored
        mDir.mkdirs();
        load();
    }

    public static synchronized OfflineMusicStore instance(Context context) {
        if (sInstance == null) {
            sInstance = new OfflineMusicStore(context.getApplicationContext());
        }

        return sInstance;
    }

    public File getDir() {
        return mDir;
    }

    /**
     * Newest first.
     */
    public synchronized List<OfflineTrack> getTracks() {
        return new ArrayList<>(mTracks);
    }

    public synchronized OfflineTrack find(String videoId) {
        for (OfflineTrack track : mTracks) {
            if (track.videoId.equals(videoId)) {
                return track;
            }
        }

        return null;
    }

    public synchronized boolean contains(String videoId) {
        OfflineTrack track = find(videoId);
        return track != null && track.getAudioFile().exists();
    }

    public void add(OfflineTrack track) {
        synchronized (this) {
            removeFromList(track.videoId);
            mTracks.add(0, track);
            save();
        }

        notifyChanged();
    }

    public void delete(OfflineTrack track) {
        synchronized (this) {
            removeFromList(track.videoId);
            save();
        }

        deleteFile(track.getAudioFile());
        deleteFile(track.getThumbnailFile());

        notifyChanged();
    }

    /**
     * Listeners run on the main thread.
     */
    public void addListener(Runnable listener) {
        mListeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        mListeners.remove(listener);
    }

    private void notifyChanged() {
        mMainHandler.post(() -> {
            for (Runnable listener : mListeners) {
                listener.run();
            }
        });
    }

    private void removeFromList(String videoId) {
        for (int i = mTracks.size() - 1; i >= 0; i--) {
            if (mTracks.get(i).videoId.equals(videoId)) {
                mTracks.remove(i);
            }
        }
    }

    private void load() {
        File index = new File(mDir, INDEX_NAME);

        if (!index.exists()) {
            return;
        }

        try {
            byte[] data = readAll(index);
            JSONArray array = new JSONArray(new String(data, StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                OfflineTrack track = OfflineTrack.fromJson(array.getJSONObject(i));
                if (track.getAudioFile().exists()) { // skip files removed outside of the app
                    mTracks.add(track);
                }
            }
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Can't read the downloads index: %s", e.getMessage());
        }
    }

    private void save() {
        File index = new File(mDir, INDEX_NAME);
        File temp = new File(mDir, INDEX_NAME + ".tmp");

        try {
            JSONArray array = new JSONArray();
            for (OfflineTrack track : mTracks) {
                array.put(track.toJson());
            }

            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(array.toString().getBytes(StandardCharsets.UTF_8));
            }

            // Replace atomically so a crash can't leave a half written index
            if (!temp.renameTo(index)) {
                deleteFile(index);
                //noinspection ResultOfMethodCallIgnored
                temp.renameTo(index);
            }
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Can't save the downloads index: %s", e.getMessage());
        }
    }

    private static byte[] readAll(File file) throws IOException {
        byte[] data = new byte[(int) file.length()];
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            int offset = 0;
            int read;
            while (offset < data.length && (read = in.read(data, offset, data.length - offset)) != -1) {
                offset += read;
            }
        }
        return data;
    }

    private static void deleteFile(File file) {
        if (file != null && file.exists() && !file.delete()) {
            Log.e(TAG, "Can't delete %s", file);
        }
    }
}
