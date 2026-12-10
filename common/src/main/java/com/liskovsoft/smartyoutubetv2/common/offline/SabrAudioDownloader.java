package com.liskovsoft.smartyoutubetv2.common.offline;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaMuxer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Pair;

import com.google.android.exoplayer2.BaseRenderer;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.ExoPlaybackException;
import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.FormatHolder;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.Renderer;
import com.google.android.exoplayer2.RendererCapabilities;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.decoder.DecoderInputBuffer;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.util.CodecSpecificDataUtil;
import com.google.android.exoplayer2.util.MediaClock;
import com.google.android.exoplayer2.util.MimeTypes;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.ExoMediaSourceFactory;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Saves the audio of a SABR stream (YouTube's streaming protocol, no direct URLs) to an .m4a file.<br/>
 * Runs the app's own SABR media source in a hidden ExoPlayer whose only renderer is a recorder:
 * it takes the AAC samples as they arrive and muxes them, and is also the player's clock,
 * so the "playback" advances as fast as the network delivers instead of in real time.
 */
class SabrAudioDownloader {
    private static final String TAG = SabrAudioDownloader.class.getSimpleName();
    /** No new audio for this long: the stream is stuck */
    private static final long STALL_TIMEOUT_MS = 60_000;

    interface ProgressListener {
        void onProgress(long doneMs, long totalMs);
    }

    private final Context mContext;

    SabrAudioDownloader(Context context) {
        mContext = context;
    }

    /**
     * Blocking. Writes the audio to the file and returns its duration in ms.
     */
    long download(MediaItemFormatInfo formatInfo, File out, ProgressListener listener) throws IOException {
        HandlerThread thread = new HandlerThread("SabrAudioDownloader");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        RecordingRenderer recorder = new RecordingRenderer(out);
        CountDownLatch finished = new CountDownLatch(1);
        Throwable[] error = new Throwable[1];
        SimpleExoPlayer[] player = new SimpleExoPlayer[1];
        long totalMs = formatInfo.getMediaDurationMs();

        handler.post(() -> {
            try {
                // Small buffer: memory is only needed between the network and the muxer
                DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(30_000, 60_000, 1_000, 1_000)
                        .createDefaultLoadControl();
                player[0] = ExoPlayerFactory.newSimpleInstance(mContext,
                        (eventHandler, video, audio, text, metadata, drm) -> new Renderer[] {recorder},
                        new DefaultTrackSelector(), loadControl);
                player[0].addListener(new Player.EventListener() {
                    @Override
                    public void onPlayerStateChanged(boolean playWhenReady, int playbackState) {
                        if (playbackState == Player.STATE_ENDED) {
                            finished.countDown();
                        }
                    }

                    @Override
                    public void onPlayerError(ExoPlaybackException e) {
                        error[0] = e.getCause() != null ? e.getCause() : e;
                        finished.countDown();
                    }
                });
                MediaSource source = new ExoMediaSourceFactory(mContext).fromSabrFormatInfo(formatInfo);
                player[0].setPlayWhenReady(true);
                player[0].prepare(source);
            } catch (Throwable e) {
                error[0] = e;
                finished.countDown();
            }
        });

        try {
            long lastDoneMs = -1;
            long lastChangeMs = SystemClock.elapsedRealtime();

            while (!finished.await(500, TimeUnit.MILLISECONDS)) {
                long doneMs = recorder.getWrittenMs();

                if (doneMs != lastDoneMs) {
                    lastDoneMs = doneMs;
                    lastChangeMs = SystemClock.elapsedRealtime();
                    if (listener != null) {
                        listener.onProgress(doneMs, totalMs);
                    }
                } else if (SystemClock.elapsedRealtime() - lastChangeMs > STALL_TIMEOUT_MS) {
                    throw new IOException("The audio stream stopped at " + doneMs / 1000 + "s");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        } finally {
            CountDownLatch released = new CountDownLatch(1);
            handler.post(() -> {
                if (player[0] != null) {
                    player[0].release(); // disables the renderer, which closes the muxer
                }
                released.countDown();
            });
            try {
                released.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread.quitSafely();
        }

        if (error[0] != null) {
            throw new IOException(error[0].getMessage() != null ? error[0].getMessage() : error[0].toString(), error[0]);
        }

        IOException recorderError = recorder.getError();
        if (recorderError != null) {
            throw recorderError;
        }

        long writtenMs = recorder.getWrittenMs();
        if (!recorder.isComplete() || writtenMs <= 0) {
            throw new IOException("The audio stream ended early");
        }

        return writtenMs;
    }

    /**
     * Audio "renderer" that writes the encoded AAC samples to an MP4 file instead of playing them.
     */
    private static final class RecordingRenderer extends BaseRenderer implements MediaClock {
        private final File mOut;
        private final FormatHolder mFormatHolder = new FormatHolder();
        private final DecoderInputBuffer mBuffer = new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
        private final MediaCodec.BufferInfo mInfo = new MediaCodec.BufferInfo();
        private MediaMuxer mMuxer;
        private int mTrack = -1;
        private long mStreamOffsetUs;
        private long mPositionUs;
        private long mLastSampleUs = -1;
        private volatile long mWrittenUs;
        private volatile boolean mEnded;
        private volatile IOException mError;
        private PlaybackParameters mParameters = PlaybackParameters.DEFAULT;

        RecordingRenderer(File out) {
            super(C.TRACK_TYPE_AUDIO);
            mOut = out;
        }

        long getWrittenMs() {
            return mWrittenUs / 1000;
        }

        boolean isComplete() {
            return mEnded && mError == null;
        }

        IOException getError() {
            return mError;
        }

        @Override
        public int supportsFormat(Format format) {
            // AAC goes into an .m4a that plays everywhere
            return MimeTypes.AUDIO_AAC.equals(format.sampleMimeType)
                    ? RendererCapabilities.FORMAT_HANDLED | RendererCapabilities.ADAPTIVE_NOT_SEAMLESS
                    : RendererCapabilities.FORMAT_UNSUPPORTED_TYPE;
        }

        @Override
        public MediaClock getMediaClock() {
            return this;
        }

        @Override
        protected void onStreamChanged(Format[] formats, long offsetUs) {
            mStreamOffsetUs = offsetUs;
        }

        @Override
        protected void onPositionReset(long positionUs, boolean joining) {
            mPositionUs = positionUs;
        }

        @Override
        public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            if (mEnded || mError != null) {
                return;
            }

            try {
                if (mMuxer == null) {
                    int result = readSource(mFormatHolder, mBuffer, true);
                    if (result != C.RESULT_FORMAT_READ) {
                        return;
                    }
                    startMuxer(mFormatHolder.format);
                }

                while (true) {
                    mBuffer.clear();
                    int result = readSource(mFormatHolder, mBuffer, false);

                    if (result != C.RESULT_BUFFER_READ) {
                        return; // nothing available yet, or a format change (same codec: ignored)
                    }

                    if (mBuffer.isEndOfStream()) {
                        mEnded = true;
                        return;
                    }

                    mBuffer.flip();
                    long timeUs = Math.max(0, mBuffer.timeUs - mStreamOffsetUs);

                    if (timeUs <= mLastSampleUs || mBuffer.isDecodeOnly()) {
                        continue; // duplicate from a retried segment
                    }

                    ByteBuffer data = mBuffer.data;
                    mInfo.set(data.position(), data.remaining(), timeUs, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                    mMuxer.writeSampleData(mTrack, data, mInfo);
                    mLastSampleUs = timeUs;
                    mWrittenUs = timeUs;
                    mPositionUs = mBuffer.timeUs;
                }
            } catch (IOException | RuntimeException e) {
                mError = e instanceof IOException ? (IOException) e : new IOException("Can't save the audio: " + e.getMessage(), e);
                throw ExoPlaybackException.createForRenderer(mError, getIndex());
            }
        }

        private void startMuxer(Format format) throws IOException {
            if (format.initializationData.isEmpty()) {
                throw new IOException("The audio has no codec config");
            }

            byte[] config = format.initializationData.get(0);
            int sampleRate = format.sampleRate;
            int channels = format.channelCount;

            if (sampleRate == Format.NO_VALUE || channels == Format.NO_VALUE) {
                try {
                    Pair<Integer, Integer> parsed = CodecSpecificDataUtil.parseAacAudioSpecificConfig(config);
                    sampleRate = parsed.first;
                    channels = parsed.second;
                } catch (Exception e) {
                    throw new IOException("Unknown audio config", e);
                }
            }

            android.media.MediaFormat mediaFormat = android.media.MediaFormat.createAudioFormat(MimeTypes.AUDIO_AAC, sampleRate, channels);
            mediaFormat.setByteBuffer("csd-0", ByteBuffer.wrap(config));
            if (format.bitrate != Format.NO_VALUE) {
                mediaFormat.setInteger(android.media.MediaFormat.KEY_BIT_RATE, format.bitrate);
            }

            mMuxer = new MediaMuxer(mOut.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            mTrack = mMuxer.addTrack(mediaFormat);
            mMuxer.start();
            Log.d(TAG, "Recording %s: %s Hz, %s ch, %s bps", format.id, sampleRate, channels, format.bitrate);
        }

        @Override
        protected void onDisabled() {
            if (mMuxer != null) {
                try {
                    mMuxer.stop();
                } catch (RuntimeException e) { // no samples written
                    if (mError == null) {
                        mError = new IOException("No audio was received", e);
                    }
                }
                mMuxer.release();
                mMuxer = null;
            }
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public boolean isEnded() {
            return mEnded;
        }

        // MediaClock: the position is how far the recording got, so the player keeps loading ahead of it

        @Override
        public long getPositionUs() {
            return mPositionUs;
        }

        @Override
        public PlaybackParameters setPlaybackParameters(PlaybackParameters playbackParameters) {
            mParameters = playbackParameters;
            return mParameters;
        }

        @Override
        public PlaybackParameters getPlaybackParameters() {
            return mParameters;
        }
    }
}
