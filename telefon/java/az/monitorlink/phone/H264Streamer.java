package az.monitorlink.phone;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import az.monitorlink.common.Link;
import az.monitorlink.common.Out;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Encodes a screen to H.264 and sends it, following rotation and connection speed. */
final class H264Streamer {
    private static final String MIME = "video/avc";

    private final Screen screen;
    private final Link link;
    private final int fps, maxBitrate, minBitrate;
    private final double bitsPerPixel;
    private int boxW, boxH;
    private volatile boolean running = true;
    private volatile boolean wantKey, slow;
    private Runnable onFailure;
    private Thread thread;

    /** boxW x boxH is the monitor's usable area; maxBitrate bounds what the connection may carry. */
    H264Streamer(Screen screen, Link link, int boxW, int boxH, int fps, double bitsPerPixel, int maxBitrate) {
        this.screen = screen;
        this.link = link;
        this.boxW = boxW;
        this.boxH = boxH;
        this.fps = fps;
        this.bitsPerPixel = bitsPerPixel;
        this.maxBitrate = maxBitrate;
        this.minBitrate = Math.min(300000, maxBitrate);
    }

    /** onFailure is called when this phone's encoder cannot be made to work. */
    void start(Runnable onFailure) {
        this.onFailure = onFailure;
        thread = new Thread(this::loop, "ml-video");
        thread.start();
    }

    void requestKey() { wantKey = true; }

    /** A frame was lost because the connection is too slow. */
    void congested() {
        wantKey = true;
        slow = true;
    }

    void stop() {
        running = false;
        try { thread.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void loop() {
        int failures = 0;
        while (running && !link.isClosed()) {
            MediaCodec codec = null;
            Surface surface = null;
            int[] out = null;
            try {
                int[] phone = screen.size();
                out = Screen.fit(phone, boxW, boxH);
                int bitrate = (int) Math.max(minBitrate,
                        Math.min(maxBitrate, out[0] * (long) out[1] * fps * bitsPerPixel));
                codec = open(out[0], out[1], bitrate);
                surface = codec.createInputSurface();
                codec.start();
                screen.attach(surface, out[0], out[1]);
                drain(codec, phone, out, bitrate);
                failures = 0;
            } catch (IOException | RuntimeException e) {
                Log.w("MonitorLink", "encoder", e);
                if (++failures > 4) {
                    onFailure.run();
                    return;
                }
                // Some encoders refuse large pictures; a smaller one usually works.
                if (out != null) {
                    // The box may be far larger than the picture, so it is shrunk from the picture's size.
                    double k = 0.75 * Math.min(1, Math.max(out[0] / (double) boxW, out[1] / (double) boxH));
                    boxW = Math.max(480, (int) (boxW * k));
                    boxH = Math.max(270, (int) (boxH * k));
                }
                SystemClock.sleep(200);
            } finally {
                screen.detach();
                if (codec != null) {
                    try { codec.stop(); } catch (RuntimeException ignored) { }
                    codec.release();
                }
                if (surface != null) surface.release();
            }
        }
    }

    private MediaCodec open(int w, int h, int bitrate) throws IOException {
        MediaFormat f = MediaFormat.createVideoFormat(MIME, w, h);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5);
        // A still screen produces no frames; repeating the last one keeps its quality improving.
        f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200000L);
        f.setFloat("max-fps-to-encoder", fps);
        MediaCodec c = MediaCodec.createEncoderByType(MIME);
        try {
            try {
                f.setInteger(MediaFormat.KEY_PRIORITY, 0);
                f.setInteger("latency", 1);
                c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            } catch (RuntimeException e) {
                c.reset();
                MediaFormat plain = MediaFormat.createVideoFormat(MIME, w, h);
                plain.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                plain.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                plain.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                plain.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5);
                c.configure(plain, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            }
            return c;
        } catch (RuntimeException e) {
            c.release();
            throw e;
        }
    }

    /** Sends encoder output until the phone is rotated or streaming stops. */
    private void drain(MediaCodec codec, int[] phone, int[] out, int target) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int bitrate = target;
        long lastKeyRequest = 0, lastSizeCheck = 0, lastRateChange = SystemClock.elapsedRealtime();
        while (running && !link.isClosed()) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastSizeCheck > 150) {
                lastSizeCheck = now;
                if (!Arrays.equals(phone, screen.size())) return;
            }
            if (wantKey && now - lastKeyRequest > 400) {
                wantKey = false;
                lastKeyRequest = now;
                Bundle b = new Bundle();
                b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                codec.setParameters(b);
            }
            if (slow && now - lastRateChange > 1000) {
                slow = false;
                lastRateChange = now;
                bitrate = Math.max(minBitrate, bitrate * 7 / 10);
                rate(codec, bitrate);
            }
            if (bitrate < target && now - lastRateChange > 5000) {
                lastRateChange = now;
                bitrate = Math.min(target, bitrate + bitrate / 6);
                rate(codec, bitrate);
            }
            int i = codec.dequeueOutputBuffer(info, 50000);
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = codec.getOutputFormat();
                link.sendVideoConfig(new Out(256).i32(out[0]).i32(out[1])
                        .bytes(copy(f.getByteBuffer("csd-0"))).bytes(copy(f.getByteBuffer("csd-1"))).done());
            } else if (i >= 0) {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    ByteBuffer b = codec.getOutputBuffer(i);
                    b.position(info.offset);
                    b.limit(info.offset + info.size);
                    byte[] body = new Out(info.size + 9).u8(key ? 1 : 0).i64(info.presentationTimeUs).raw(b).done();
                    if (!link.sendVideo(body, key)) congested();
                }
                codec.releaseOutputBuffer(i, false);
            }
        }
    }

    private static void rate(MediaCodec codec, int bitrate) {
        Bundle b = new Bundle();
        b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrate);
        codec.setParameters(b);
    }

    private static byte[] copy(ByteBuffer b) {
        if (b == null) return new byte[0];
        ByteBuffer d = b.duplicate();
        d.rewind();
        byte[] a = new byte[d.remaining()];
        d.get(a);
        return a;
    }
}
