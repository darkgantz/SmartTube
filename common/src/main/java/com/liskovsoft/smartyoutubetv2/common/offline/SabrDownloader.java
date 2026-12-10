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
 * Saves a SABR stream (YouTube's streaming protocol, no direct URLs) to an MP4 file: the audio only (.m4a)
 * or the video (H.264, up to 720p) with its audio.<br/>
 * Runs the app's own SABR media source in a hidden ExoPlayer whose renderers are recorders: they take the
 * encoded samples as they arrive and mux them. The audio recorder is also the player's clock, at the position
 * both recorders reached, so the "playback" advances as fast as the network delivers instead of in real time.
 */
class SabrDownloader {
    private static final String TAG = SabrDownloader.class.getSimpleName();
    /** No new media for this long: the stream is stuck */
    private static final long STALL_TIMEOUT_MS = 60_000;
    private static final int MAX_VIDEO_WIDTH = 1280;
    private static final int MAX_VIDEO_HEIGHT = 720;

    interface ProgressListener {
        void onProgress(long doneMs, long totalMs);
    }

    private final Context mContext;

    SabrDownloader(Context context) {
        mContext = context;
    }

    /**
     * Blocking. Writes the media to the file and returns its duration in ms.
     */
    long download(MediaItemFormatInfo formatInfo, File out, boolean withVideo, ProgressListener listener) throws IOException {
        HandlerThread thread = new HandlerThread("SabrDownloader");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        MuxerSink sink = new MuxerSink(out, withVideo ? 2 : 1);
        RecordingRenderer audio = new RecordingRenderer(C.TRACK_TYPE_AUDIO, sink, true);
        RecordingRenderer video = withVideo ? new RecordingRenderer(C.TRACK_TYPE_VIDEO, sink, false) : null;
        Renderer[] renderers = withVideo ? new Renderer[] {video, audio} : new Renderer[] {audio};
        CountDownLatch finished = new CountDownLatch(1);
        Throwable[] error = new Throwable[1];
        SimpleExoPlayer[] player = new SimpleExoPlayer[1];
        long totalMs = formatInfo.getMediaDurationMs();

        handler.post(() -> {
            try {
                // Small buffer: memory is only needed between the network and the muxer
                DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(15_000, 30_000, 1_000, 1_000)
                        .createDefaultLoadControl();
                // One fixed quality: the file can't change format midway
                DefaultTrackSelector trackSelector = new DefaultTrackSelector();
                trackSelector.setParameters(trackSelector.buildUponParameters()
                        .setForceHighestSupportedBitrate(true)
                        .setMaxVideoSize(MAX_VIDEO_WIDTH, MAX_VIDEO_HEIGHT));
                player[0] = ExoPlayerFactory.newSimpleInstance(mContext,
                        (eventHandler, videoListener, audioListener, text, metadata, drm) -> renderers,
                        trackSelector, loadControl);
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
                long doneMs = sink.getWrittenMs();

                if (doneMs != lastDoneMs) {
                    lastDoneMs = doneMs;
                    lastChangeMs = SystemClock.elapsedRealtime();
                    if (listener != null) {
                        listener.onProgress(doneMs, totalMs);
                    }
                } else if (SystemClock.elapsedRealtime() - lastChangeMs > STALL_TIMEOUT_MS) {
                    throw new IOException("The stream stopped at " + doneMs / 1000 + "s");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        } finally {
            CountDownLatch released = new CountDownLatch(1);
            handler.post(() -> {
                if (player[0] != null) {
                    player[0].release(); // disables the renderers
                }
                sink.close();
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

        if (sink.getError() != null) {
            throw sink.getError();
        }

        long writtenMs = sink.getWrittenMs();
        if (!audio.isEnded() || (video != null && !video.isEnded()) || writtenMs <= 0) {
            throw new IOException("The stream ended early");
        }

        return writtenMs;
    }

    /**
     * One MP4 file shared by the recorders: starts once every track is known.
     */
    private static final class MuxerSink {
        private final File mOut;
        private final int mTrackCount;
        private MediaMuxer mMuxer;
        private int mAddedTracks;
        private boolean mStarted;
        private boolean mHasSamples;
        private volatile IOException mError;
        private volatile long mAudioUs = -1;
        private volatile long mVideoUs = -1;
        private volatile boolean mAudioEnded;
        private volatile boolean mVideoEnded;

        MuxerSink(File out, int trackCount) {
            mOut = out;
            mTrackCount = trackCount;
        }

        int addTrack(android.media.MediaFormat format) throws IOException {
            if (mMuxer == null) {
                mMuxer = new MediaMuxer(mOut.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            }
            int index = mMuxer.addTrack(format);
            if (++mAddedTracks == mTrackCount) {
                mMuxer.start();
                mStarted = true;
            }
            return index;
        }

        boolean isStarted() {
            return mStarted;
        }

        void write(int track, ByteBuffer data, MediaCodec.BufferInfo info, boolean isAudio) {
            mMuxer.writeSampleData(track, data, info);
            mHasSamples = true;
            if (isAudio) {
                mAudioUs = info.presentationTimeUs;
            } else {
                mVideoUs = info.presentationTimeUs;
            }
        }

        /** How far every track got */
        long getWrittenMs() {
            long audio = mAudioUs;
            long video = mTrackCount > 1 ? mVideoUs : audio;
            // A track that ended no longer holds the other one back
            if (mAudioEnded && mTrackCount > 1) {
                audio = video;
            } else if (mVideoEnded) {
                video = audio;
            }
            return Math.max(0, Math.min(audio, video)) / 1000;
        }

        void markEnded(boolean isAudio) {
            if (isAudio) {
                mAudioEnded = true;
            } else {
                mVideoEnded = true;
            }
        }

        void setError(IOException error) {
            if (mError == null) {
                mError = error;
            }
        }

        IOException getError() {
            return mError;
        }

        void close() {
            if (mMuxer == null) {
                return;
            }
            try {
                if (mStarted) {
                    mMuxer.stop();
                }
            } catch (RuntimeException e) {
                setError(new IOException(mHasSamples ? "Can't finish the file" : "No media was received", e));
            }
            mMuxer.release();
            mMuxer = null;
        }
    }

    /**
     * "Renderer" that writes the encoded samples of one track to the shared MP4 instead of playing them.
     */
    private static final class RecordingRenderer extends BaseRenderer implements MediaClock {
        private final MuxerSink mSink;
        private final boolean mIsAudio;
        private final boolean mIsClock;
        private final FormatHolder mFormatHolder = new FormatHolder();
        private final DecoderInputBuffer mBuffer = new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
        private final MediaCodec.BufferInfo mInfo = new MediaCodec.BufferInfo();
        private int mTrack = -1;
        private long mStreamOffsetUs;
        private long mLastSampleUs = -1;
        private volatile boolean mEnded;
        private PlaybackParameters mParameters = PlaybackParameters.DEFAULT;

        RecordingRenderer(int trackType, MuxerSink sink, boolean isClock) {
            super(trackType);
            mSink = sink;
            mIsAudio = trackType == C.TRACK_TYPE_AUDIO;
            mIsClock = isClock;
        }

        @Override
        public int supportsFormat(Format format) {
            // AAC and H.264: an MP4 that plays everywhere
            String mime = format.sampleMimeType;
            boolean supported = mIsAudio ? MimeTypes.AUDIO_AAC.equals(mime) : MimeTypes.VIDEO_H264.equals(mime);
            return supported
                    ? RendererCapabilities.FORMAT_HANDLED | RendererCapabilities.ADAPTIVE_NOT_SEAMLESS
                    : RendererCapabilities.FORMAT_UNSUPPORTED_TYPE;
        }

        @Override
        public MediaClock getMediaClock() {
            return mIsClock ? this : null;
        }

        @Override
        protected void onStreamChanged(Format[] formats, long offsetUs) {
            mStreamOffsetUs = offsetUs;
        }

        @Override
        public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            if (mEnded || mSink.getError() != null) {
                return;
            }

            try {
                if (mTrack == -1) {
                    int result = readSource(mFormatHolder, mBuffer, true);
                    if (result != C.RESULT_FORMAT_READ) {
                        return;
                    }
                    mTrack = mSink.addTrack(toMediaFormat(mFormatHolder.format));
                }

                if (!mSink.isStarted()) {
                    return; // waiting for the other track's format
                }

                while (true) {
                    mBuffer.clear();
                    int result = readSource(mFormatHolder, mBuffer, false);

                    if (result != C.RESULT_BUFFER_READ) {
                        return; // nothing available yet, or a format change (same codec: ignored)
                    }

                    if (mBuffer.isEndOfStream()) {
                        mEnded = true;
                        mSink.markEnded(mIsAudio);
                        return;
                    }

                    mBuffer.flip();
                    long timeUs = Math.max(0, mBuffer.timeUs - mStreamOffsetUs);

                    if (timeUs <= mLastSampleUs || mBuffer.isDecodeOnly()) {
                        continue; // duplicate from a retried segment
                    }

                    ByteBuffer data = mBuffer.data;
                    int flags = mIsAudio || mBuffer.isKeyFrame() ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    mInfo.set(data.position(), data.remaining(), timeUs, flags);
                    mSink.write(mTrack, data, mInfo, mIsAudio);
                    mLastSampleUs = timeUs;
                }
            } catch (IOException | RuntimeException e) {
                IOException error = e instanceof IOException ? (IOException) e : new IOException("Can't save the media: " + e.getMessage(), e);
                mSink.setError(error);
                throw ExoPlaybackException.createForRenderer(error, getIndex());
            }
        }

        private android.media.MediaFormat toMediaFormat(Format format) throws IOException {
            if (format.initializationData.isEmpty()) {
                throw new IOException("The stream has no codec config");
            }

            android.media.MediaFormat result;

            if (mIsAudio) {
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

                result = android.media.MediaFormat.createAudioFormat(MimeTypes.AUDIO_AAC, sampleRate, channels);
                result.setByteBuffer("csd-0", ByteBuffer.wrap(config));
            } else {
                if (format.width == Format.NO_VALUE || format.height == Format.NO_VALUE) {
                    throw new IOException("Unknown video size");
                }
                result = android.media.MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, format.width, format.height);
                // SPS and PPS, with start codes
                for (int i = 0; i < format.initializationData.size(); i++) {
                    result.setByteBuffer("csd-" + i, ByteBuffer.wrap(format.initializationData.get(i)));
                }
            }

            if (format.bitrate != Format.NO_VALUE) {
                result.setInteger(android.media.MediaFormat.KEY_BIT_RATE, format.bitrate);
            }

            Log.d(TAG, "Recording %s: %s, %sx%s, %s Hz, %s bps", format.id, format.sampleMimeType,
                    format.width, format.height, format.sampleRate, format.bitrate);
            return result;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public boolean isEnded() {
            return mEnded;
        }

        // MediaClock (audio recorder only): how far every track got, so the player keeps loading ahead of both

        @Override
        public long getPositionUs() {
            return mStreamOffsetUs + mSink.getWrittenMs() * 1000;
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
