package com.liskovsoft.smartyoutubetv2.common.offline;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.liskovsoft.googlecommon.common.helpers.DefaultHeaders;
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Downloads the audio of a video for offline listening.<br/>
 * Picks the best AAC (m4a) audio-only stream, falls back to any audio stream (webm/opus),
 * and fetches it in chunks, like the player does, to avoid server throttling.
 */
public class OfflineMusicManager {
    /**
     * Shows the download entry points (phone interface only).
     */
    public static final boolean ENABLED = true;

    private static final String TAG = OfflineMusicManager.class.getSimpleName();
    public static final String CHANNEL_ID = "offline_downloads";
    private static final int MAX_ATTEMPTS = 3;
    private static final long CHUNK_SIZE = 9_500_000; // bytes per request
    private static final int NOTIFICATION_ID_BASE = 41_000;
    private static OfflineMusicManager sInstance;
    private final Context mContext;
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Set<String> mQueued = new HashSet<>();

    private OfflineMusicManager(Context context) {
        mContext = context.getApplicationContext();
    }

    public static synchronized OfflineMusicManager instance(Context context) {
        if (sInstance == null) {
            sInstance = new OfflineMusicManager(context);
        }

        return sInstance;
    }

    public void download(Video video) {
        download(video, false);
    }

    /**
     * @param asVideo the video (up to 720p) with its audio, instead of the audio only
     */
    public void download(Video video, boolean asVideo) {
        if (video == null || video.videoId == null) {
            return;
        }

        String title = video.getTitle() != null ? video.getTitle() : video.videoId;

        if (OfflineMusicStore.instance(mContext).contains(video.videoId, asVideo)) {
            MessageHelpers.showMessage(mContext, mContext.getString(R.string.offline_already_downloaded, title));
            return;
        }

        synchronized (mQueued) {
            if (!mQueued.add(OfflineTrack.key(video.videoId, asVideo))) {
                return; // already in the queue
            }
        }

        MessageHelpers.showMessage(mContext, mContext.getString(asVideo ? R.string.offline_download_video_queued : R.string.offline_download_queued, title));

        String videoId = video.videoId;
        String author = video.getAuthor();
        String thumbnailUrl = video.cardImageUrl;

        mExecutor.execute(() -> {
            try {
                downloadBlocking(videoId, title, author, thumbnailUrl, asVideo);
            } finally {
                synchronized (mQueued) {
                    mQueued.remove(OfflineTrack.key(videoId, asVideo));
                }
            }
        });
    }

    private void downloadBlocking(String videoId, String title, String author, String thumbnailUrl, boolean asVideo) {
        int notificationId = NOTIFICATION_ID_BASE + (OfflineTrack.key(videoId, asVideo).hashCode() & 0xfff);
        NotificationCompat.Builder notification = createNotification(title);
        showNotification(notificationId, notification.setProgress(0, 0, true));

        File temp = null;

        try {
            OfflineMusicStore store = OfflineMusicStore.instance(mContext);
            MediaItemFormatInfo formatInfo = null;
            MediaFormat format = null;
            String mimeType = "audio/mp4";
            File audioFile = null;
            long size = 0;
            long durationMs = 0;
            IOException lastError = null;

            for (int attempt = 1; attempt <= MAX_ATTEMPTS && audioFile == null; attempt++) {
                if (attempt > 1) {
                    Thread.sleep(2_000L * attempt);
                }

                try {
                    // Fresh info each attempt: YouTube may answer differently (bot check, expired SABR session)
                    formatInfo = YouTubeServiceManager.instance().getMediaItemService().getFormatInfo(videoId);

                    if (formatInfo == null || formatInfo.isUnplayable()) {
                        String reason = formatInfo != null ? formatInfo.getPlayabilityReason() : null;
                        throw new IOException(reason != null ? reason : mContext.getString(R.string.offline_no_audio_stream));
                    }

                    if (title == null || title.equals(videoId)) {
                        title = formatInfo.getTitle();
                    }
                    if (author == null) {
                        author = formatInfo.getAuthor();
                    }

                    format = asVideo ? null : pickAudioFormat(formatInfo.getAdaptiveFormats()); // videos: SABR only

                    if (format != null) { // direct link
                        mimeType = format.getMimeType();
                        String extension = mimeType.startsWith("audio/webm") ? ".webm" : ".m4a";
                        temp = new File(store.getDir(), videoId + extension + ".part");
                        size = downloadFile(format.getUrl(), parseLong(format.getClen()), temp, notificationId, notification);
                        durationMs = formatInfo.getMediaDurationMs();
                        audioFile = new File(store.getDir(), videoId + extension);
                    } else if (formatInfo.containsSabrFormats()) {
                        String extension = asVideo ? ".mp4" : ".m4a";
                        mimeType = asVideo ? "video/mp4" : "audio/mp4";
                        temp = new File(store.getDir(), videoId + extension + ".part");
                        durationMs = new SabrDownloader(mContext).download(formatInfo, temp, asVideo, (doneMs, totalMs) -> {
                            if (totalMs > 0) {
                                showNotification(notificationId, notification.setProgress(100, (int) Math.min(100, doneMs * 100 / totalMs), false));
                            }
                        });
                        size = temp.length();
                        audioFile = new File(store.getDir(), videoId + extension);
                    } else {
                        Log.e(TAG, "No audio for %s. dash=%s urlFormats=%s formats=%s", videoId,
                                formatInfo.containsDashFormats(), formatInfo.containsUrlFormats(),
                                describeFormats(formatInfo.getAdaptiveFormats()));
                        throw new IOException(mContext.getString(R.string.offline_no_audio_stream));
                    }
                } catch (IOException e) {
                    Log.e(TAG, "Attempt %s for %s failed: %s", attempt, videoId, e.getMessage());
                    lastError = e;
                    if (temp != null && temp.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        temp.delete();
                    }
                }
            }

            if (audioFile == null) {
                throw lastError != null ? lastError : new IOException(mContext.getString(R.string.offline_no_audio_stream));
            }

            if (audioFile.exists() && !audioFile.delete()) {
                throw new IOException("Can't replace " + audioFile);
            }
            if (!temp.renameTo(audioFile)) {
                throw new IOException("Can't save " + audioFile);
            }

            File thumbnail = downloadThumbnail(videoId, thumbnailUrl, store.getDir());

            store.add(new OfflineTrack(videoId, title, author, audioFile.getAbsolutePath(),
                    thumbnail != null ? thumbnail.getAbsolutePath() : null,
                    mimeType, size, durationMs > 0 ? durationMs : formatInfo.getMediaDurationMs(), System.currentTimeMillis()));

            showNotification(notificationId, createNotification(mContext.getString(R.string.offline_download_done, title))
                    .setOngoing(false).setAutoCancel(true));
            MessageHelpers.showMessage(mContext, mContext.getString(R.string.offline_download_done, title));
        } catch (Throwable e) { // network, parsing or storage errors: report, never crash the app
            Log.e(TAG, "Download of %s failed: %s", videoId, e.getMessage());

            if (temp != null && temp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }

            String message = mContext.getString(R.string.offline_download_failed, title);
            showNotification(notificationId, createNotification(message)
                    .setContentText(e.getMessage()).setOngoing(false).setAutoCancel(true));
            MessageHelpers.showMessage(mContext, message);
        }
    }

    /**
     * Best AAC stream (plays everywhere), otherwise the best of any audio stream.
     * Skips "dynamic range compressed" variants when a normal one exists.
     */
    private static MediaFormat pickAudioFormat(List<MediaFormat> formats) {
        if (formats == null) {
            return null;
        }

        MediaFormat bestAac = null;
        MediaFormat bestAny = null;

        for (MediaFormat format : formats) {
            String mime = format.getMimeType();

            if (mime == null || !mime.startsWith("audio/") || format.getUrl() == null) {
                continue;
            }

            if (format.isDrc() && hasNonDrc(formats)) {
                continue;
            }

            if (mime.startsWith("audio/mp4") && isBetter(format, bestAac)) {
                bestAac = format;
            }

            if (isBetter(format, bestAny)) {
                bestAny = format;
            }
        }

        return bestAac != null ? bestAac : bestAny;
    }

    private static String describeFormats(List<MediaFormat> formats) {
        if (formats == null) {
            return "null";
        }

        StringBuilder result = new StringBuilder();
        for (MediaFormat format : formats) {
            if (format.getMimeType() != null && format.getMimeType().startsWith("audio/")) {
                result.append(format.getITag()).append(':').append(format.getMimeType())
                        .append(":type=").append(format.getFormatType())
                        .append(":url=").append(format.getUrl() != null).append(' ');
            }
        }
        return formats.size() + " total, audio: " + result;
    }

    private static boolean hasNonDrc(List<MediaFormat> formats) {
        for (MediaFormat format : formats) {
            if (format.getMimeType() != null && format.getMimeType().startsWith("audio/") && !format.isDrc()) {
                return true;
            }
        }

        return false;
    }

    private static boolean isBetter(MediaFormat candidate, MediaFormat current) {
        return current == null || parseLong(candidate.getBitrate()) > parseLong(current.getBitrate());
    }

    private long downloadFile(String url, long totalSize, File target, int notificationId, NotificationCompat.Builder notification) throws IOException {
        OkHttpClient client = OkHttpManager.instance().getClient();
        long downloaded = 0;
        long lastUpdateMs = 0;
        byte[] buffer = new byte[64 * 1024];

        try (FileOutputStream out = new FileOutputStream(target)) {
            while (true) {
                Request.Builder request = new Request.Builder()
                        .url(url)
                        .header("User-Agent", DefaultHeaders.APP_USER_AGENT);

                if (totalSize > 0) {
                    long end = Math.min(downloaded + CHUNK_SIZE, totalSize) - 1;
                    request.header("Range", "bytes=" + downloaded + "-" + end);
                }

                try (Response response = client.newCall(request.build()).execute()) {
                    ResponseBody body = response.body();

                    if (!response.isSuccessful() || body == null) {
                        throw new IOException("HTTP " + response.code());
                    }

                    try (InputStream in = body.byteStream()) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            out.write(buffer, 0, read);
                            downloaded += read;

                            long now = System.currentTimeMillis();
                            if (now - lastUpdateMs > 1_000) {
                                lastUpdateMs = now;
                                if (totalSize > 0) {
                                    showNotification(notificationId, notification.setProgress(100, (int) (downloaded * 100 / totalSize), false));
                                }
                            }
                        }
                    }

                    // Size unknown: one request, the server sends everything
                    if (totalSize <= 0 || response.code() != 206) {
                        break;
                    }
                }

                if (downloaded >= totalSize) {
                    break;
                }
            }
        }

        if (downloaded == 0) {
            throw new IOException("Empty response");
        }

        return downloaded;
    }

    private static File downloadThumbnail(String videoId, String url, File dir) {
        if (url == null) {
            url = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
        }

        File file = new File(dir, videoId + ".jpg");

        try (Response response = OkHttpManager.instance().getClient().newCall(new Request.Builder().url(url).build()).execute()) {
            ResponseBody body = response.body();

            if (!response.isSuccessful() || body == null) {
                return null;
            }

            try (InputStream in = body.byteStream(); FileOutputStream out = new FileOutputStream(file)) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }

            return file;
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Thumbnail download failed: %s", e.getMessage());
            return null; // the track is still usable without a picture
        }
    }

    private NotificationCompat.Builder createNotification(String title) {
        createChannel();

        return new NotificationCompat.Builder(mContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = mContext.getSystemService(NotificationManager.class);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                        mContext.getString(R.string.offline_channel_downloads), NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private void showNotification(int id, NotificationCompat.Builder builder) {
        try {
            NotificationManagerCompat.from(mContext).notify(id, builder.build());
        } catch (SecurityException e) {
            // Android 13+: notifications not allowed by the user. The toasts still report the result.
        }
    }

    private static long parseLong(String value) {
        if (value == null) {
            return 0;
        }

        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
