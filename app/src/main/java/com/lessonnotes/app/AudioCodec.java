package com.lessonnotes.app;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Turns raw 16 kHz mono 16-bit audio into a small AAC (.m4a) file, or a WAV file as a fallback. */
final class AudioCodec {
    static final int RATE = 16000;

    private AudioCodec() {}

    static void encodeM4a(File pcm, File out) throws IOException {
        MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1);
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 32000);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        MediaMuxer muxer = null;
        boolean muxing = false;
        try (InputStream in = new FileInputStream(pcm)) {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            muxer = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] buf = new byte[8192];
            long bytesIn = 0;
            int track = -1;
            boolean inputDone = false, outputDone = false;
            int guard = 0;
            while (!outputDone) {
                if (++guard > 200_000) throw new IOException("Audio encoding stalled.");
                if (!inputDone) {
                    int idx = codec.dequeueInputBuffer(10_000);
                    if (idx >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(idx);
                        ib.clear();
                        int max = Math.min(ib.remaining(), buf.length) & ~1;
                        int n = in.read(buf, 0, max);
                        long pts = bytesIn * 1_000_000L / (RATE * 2);
                        if (n <= 0) {
                            codec.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            ib.put(buf, 0, n);
                            codec.queueInputBuffer(idx, 0, n, pts, 0);
                            bytesIn += n;
                        }
                    }
                }
                int o = codec.dequeueOutputBuffer(info, 10_000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxing = true;
                } else if (o >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(o);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                    if (info.size > 0 && muxing && ob != null) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        muxer.writeSampleData(track, ob, info);
                    }
                    codec.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
            }
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new IOException("Audio encoding failed.", e);
        } finally {
            try {
                codec.stop();
            } catch (RuntimeException ignored) {
            }
            codec.release();
            if (muxer != null) {
                try {
                    if (muxing) muxer.stop();
                } catch (RuntimeException ignored) {
                }
                muxer.release();
            }
        }
        if (!out.exists() || out.length() < 100) throw new IOException("Audio encoding produced no output.");
    }

    static void writeWav(File pcm, File out) throws IOException {
        long dataLen = pcm.length();
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes()).putInt((int) (36 + dataLen)).put("WAVE".getBytes())
                .put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt((int) dataLen);
        try (OutputStream o = new FileOutputStream(out); InputStream in = new FileInputStream(pcm)) {
            o.write(h.array());
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        }
    }

    static void writePcm(short[] samples, int count, File out) throws IOException {
        ByteBuffer bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) bb.putShort(samples[i]);
        try (OutputStream o = new FileOutputStream(out)) {
            o.write(bb.array());
        }
    }
}
