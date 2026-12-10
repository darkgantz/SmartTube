package com.liskovsoft.smartyoutubetv2.common.offline;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/**
 * A song (audio only) or a video saved on the device to play without network.
 */
public class OfflineTrack {
    public final String videoId;
    public final String title;
    public final String author;
    public final String audioPath;
    public final String thumbnailPath; // may be null
    public final String mimeType;
    public final long sizeBytes;
    public final long durationMs;
    public final long downloadedAtMs;

    public OfflineTrack(String videoId, String title, String author, String audioPath, String thumbnailPath,
                        String mimeType, long sizeBytes, long durationMs, long downloadedAtMs) {
        this.videoId = videoId;
        this.title = title;
        this.author = author;
        this.audioPath = audioPath;
        this.thumbnailPath = thumbnailPath;
        this.mimeType = mimeType;
        this.sizeBytes = sizeBytes;
        this.durationMs = durationMs;
        this.downloadedAtMs = downloadedAtMs;
    }

    public boolean isVideo() {
        return mimeType != null && mimeType.startsWith("video/");
    }

    /**
     * Unique per download: the same video can be saved as a song and as a video.
     */
    public String getKey() {
        return key(videoId, isVideo());
    }

    public static String key(String videoId, boolean isVideo) {
        return isVideo ? videoId + "#video" : videoId;
    }

    public File getAudioFile() {
        return new File(audioPath);
    }

    public File getThumbnailFile() {
        return thumbnailPath != null ? new File(thumbnailPath) : null;
    }

    JSONObject toJson() throws JSONException {
        JSONObject json = new JSONObject();
        json.put("videoId", videoId);
        json.put("title", title);
        json.put("author", author);
        json.put("audioPath", audioPath);
        json.put("thumbnailPath", thumbnailPath);
        json.put("mimeType", mimeType);
        json.put("sizeBytes", sizeBytes);
        json.put("durationMs", durationMs);
        json.put("downloadedAtMs", downloadedAtMs);
        return json;
    }

    static OfflineTrack fromJson(JSONObject json) {
        return new OfflineTrack(
                json.optString("videoId"),
                json.optString("title"),
                json.optString("author"),
                json.optString("audioPath"),
                json.isNull("thumbnailPath") ? null : json.optString("thumbnailPath", null),
                json.optString("mimeType"),
                json.optLong("sizeBytes"),
                json.optLong("durationMs"),
                json.optLong("downloadedAtMs"));
    }
}
