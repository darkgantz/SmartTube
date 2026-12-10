package com.liskovsoft.smartyoutubetv2.common.offline;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.liskovsoft.sharedutils.mylogger.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Downloaded songs and videos, and the user's offline playlists: files live in the app's private storage
 * (removed with the app), the lists are kept in small JSON files next to them.
 */
public class OfflineMusicStore {
    private static final String TAG = OfflineMusicStore.class.getSimpleName();
    private static final String DIR_NAME = "offline_music";
    private static final String INDEX_NAME = "index.json";
    private static final String PLAYLISTS_NAME = "playlists.json";
    private static OfflineMusicStore sInstance;
    private final File mDir;
    private final List<OfflineTrack> mTracks = new ArrayList<>();
    private final List<OfflinePlaylist> mPlaylists = new ArrayList<>();
    private final List<Runnable> mListeners = new CopyOnWriteArrayList<>();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    /**
     * A playlist made by the user from downloads. Items are track keys, see {@link OfflineTrack#getKey()}.
     */
    public static class OfflinePlaylist {
        public final String id;
        public final String name;
        public final List<String> keys;

        OfflinePlaylist(String id, String name, List<String> keys) {
            this.id = id;
            this.name = name;
            this.keys = keys;
        }
    }

    private OfflineMusicStore(Context context) {
        mDir = new File(context.getFilesDir(), DIR_NAME);
        //noinspection ResultOfMethodCallIgnored
        mDir.mkdirs();
        load();
        loadPlaylists();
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

    // ---------------- Downloads ----------------

    /**
     * Newest first.
     */
    public synchronized List<OfflineTrack> getTracks() {
        return new ArrayList<>(mTracks);
    }

    public synchronized List<OfflineTrack> getTracks(boolean videos) {
        List<OfflineTrack> result = new ArrayList<>();
        for (OfflineTrack track : mTracks) {
            if (track.isVideo() == videos) {
                result.add(track);
            }
        }
        return result;
    }

    public synchronized OfflineTrack findByKey(String key) {
        for (OfflineTrack track : mTracks) {
            if (track.getKey().equals(key)) {
                return track;
            }
        }
        return null;
    }

    public synchronized boolean contains(String videoId, boolean isVideo) {
        OfflineTrack track = findByKey(OfflineTrack.key(videoId, isVideo));
        return track != null && track.getAudioFile().exists();
    }

    public void add(OfflineTrack track) {
        synchronized (this) {
            removeFromList(track.getKey());
            mTracks.add(0, track);
            save();
        }
        notifyChanged();
    }

    public void delete(OfflineTrack track) {
        boolean thumbnailInUse = false;

        synchronized (this) {
            removeFromList(track.getKey());
            for (OfflineTrack other : mTracks) {
                if (other.videoId.equals(track.videoId)) {
                    thumbnailInUse = true; // the song and the video of the same clip share it
                }
            }
            for (OfflinePlaylist playlist : mPlaylists) {
                playlist.keys.remove(track.getKey());
            }
            save();
            savePlaylists();
        }

        deleteFile(track.getAudioFile());
        if (!thumbnailInUse) {
            deleteFile(track.getThumbnailFile());
        }
        notifyChanged();
    }

    // ---------------- Playlists ----------------

    public synchronized List<OfflinePlaylist> getPlaylists() {
        List<OfflinePlaylist> result = new ArrayList<>();
        for (OfflinePlaylist playlist : mPlaylists) {
            result.add(new OfflinePlaylist(playlist.id, playlist.name, new ArrayList<>(playlist.keys)));
        }
        return result;
    }

    public synchronized OfflinePlaylist getPlaylist(String id) {
        for (OfflinePlaylist playlist : mPlaylists) {
            if (playlist.id.equals(id)) {
                return new OfflinePlaylist(playlist.id, playlist.name, new ArrayList<>(playlist.keys));
            }
        }
        return null;
    }

    /**
     * The downloads in a playlist, in its order.
     */
    public synchronized List<OfflineTrack> getPlaylistTracks(String id) {
        List<OfflineTrack> result = new ArrayList<>();
        OfflinePlaylist playlist = findPlaylist(id);
        if (playlist != null) {
            for (String key : playlist.keys) {
                OfflineTrack track = findByKey(key);
                if (track != null) {
                    result.add(track);
                }
            }
        }
        return result;
    }

    public OfflinePlaylist createPlaylist(String name) {
        OfflinePlaylist playlist = new OfflinePlaylist(UUID.randomUUID().toString(), name, new ArrayList<>());
        synchronized (this) {
            mPlaylists.add(playlist);
            savePlaylists();
        }
        notifyChanged();
        return playlist;
    }

    public void renamePlaylist(String id, String name) {
        synchronized (this) {
            for (int i = 0; i < mPlaylists.size(); i++) {
                OfflinePlaylist playlist = mPlaylists.get(i);
                if (playlist.id.equals(id)) {
                    mPlaylists.set(i, new OfflinePlaylist(id, name, playlist.keys));
                }
            }
            savePlaylists();
        }
        notifyChanged();
    }

    public void deletePlaylist(String id) {
        synchronized (this) {
            OfflinePlaylist playlist = findPlaylist(id);
            if (playlist != null) {
                mPlaylists.remove(playlist);
            }
            savePlaylists();
        }
        notifyChanged();
    }

    /**
     * @return false if it was already there
     */
    public boolean addToPlaylist(String id, OfflineTrack track) {
        synchronized (this) {
            OfflinePlaylist playlist = findPlaylist(id);
            if (playlist == null || playlist.keys.contains(track.getKey())) {
                return false;
            }
            playlist.keys.add(track.getKey());
            savePlaylists();
        }
        notifyChanged();
        return true;
    }

    public void removeFromPlaylist(String id, OfflineTrack track) {
        synchronized (this) {
            OfflinePlaylist playlist = findPlaylist(id);
            if (playlist != null) {
                playlist.keys.remove(track.getKey());
            }
            savePlaylists();
        }
        notifyChanged();
    }

    private OfflinePlaylist findPlaylist(String id) {
        for (OfflinePlaylist playlist : mPlaylists) {
            if (playlist.id.equals(id)) {
                return playlist;
            }
        }
        return null;
    }

    // ---------------- Listeners ----------------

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

    // ---------------- Persistence ----------------

    private void removeFromList(String key) {
        for (int i = mTracks.size() - 1; i >= 0; i--) {
            if (mTracks.get(i).getKey().equals(key)) {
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
            JSONArray array = new JSONArray(new String(readAll(index), StandardCharsets.UTF_8));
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

    private void loadPlaylists() {
        File file = new File(mDir, PLAYLISTS_NAME);

        if (!file.exists()) {
            return;
        }

        try {
            JSONArray array = new JSONArray(new String(readAll(file), StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                List<String> keys = new ArrayList<>();
                JSONArray items = item.optJSONArray("items");
                if (items != null) {
                    for (int j = 0; j < items.length(); j++) {
                        keys.add(items.getString(j));
                    }
                }
                mPlaylists.add(new OfflinePlaylist(item.getString("id"), item.optString("name"), keys));
            }
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Can't read the playlists: %s", e.getMessage());
        }
    }

    private void save() {
        try {
            JSONArray array = new JSONArray();
            for (OfflineTrack track : mTracks) {
                array.put(track.toJson());
            }
            writeAtomically(INDEX_NAME, array.toString());
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Can't save the downloads index: %s", e.getMessage());
        }
    }

    private void savePlaylists() {
        try {
            JSONArray array = new JSONArray();
            for (OfflinePlaylist playlist : mPlaylists) {
                array.put(new JSONObject()
                        .put("id", playlist.id)
                        .put("name", playlist.name)
                        .put("items", new JSONArray(playlist.keys)));
            }
            writeAtomically(PLAYLISTS_NAME, array.toString());
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Can't save the playlists: %s", e.getMessage());
        }
    }

    /**
     * Replaces the file atomically so a crash can't leave it half written.
     */
    private void writeAtomically(String name, String content) throws IOException {
        File target = new File(mDir, name);
        File temp = new File(mDir, name + ".tmp");

        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }

        if (!temp.renameTo(target)) {
            deleteFile(target);
            //noinspection ResultOfMethodCallIgnored
            temp.renameTo(target);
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
