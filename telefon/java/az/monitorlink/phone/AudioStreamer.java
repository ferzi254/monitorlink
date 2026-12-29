package az.monitorlink.phone;

import android.Manifest;
import android.annotation.TargetApi;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import az.monitorlink.common.Link;
import az.monitorlink.common.Out;
import az.monitorlink.common.Proto;
import java.util.Arrays;

/** Sends the sound that the phone's applications play (Android 10 and newer). */
@TargetApi(29)
final class AudioStreamer {
    private static final int RATE = 48000;
    private static final int CHUNK = RATE / 50 * 4; // 20 ms, 16-bit stereo

    /** Opens the recorder; may throw a RuntimeException when this phone refuses. */
    interface Source { AudioRecord open(AudioFormat format, int bytes); }

    static final String FAILED = "Telefonun səsi monitora ötürülə bilmədi. Səs telefonun özündən gələcək";

    private final Source source;
    private final Link link;
    private final Runnable onFailure;
    private volatile boolean running = true;
    private Thread thread;

    /** onFailure is called when this phone does not let its sound be recorded. */
    AudioStreamer(Source source, Link link, Runnable onFailure) {
        this.source = source;
        this.link = link;
        this.onFailure = onFailure;
    }

    /** What the applications play, recorded with the user's screen capture permission. */
    static Source playback(MediaProjection projection) {
        return (format, bytes) -> {
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            return new AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(format)
                    .setBufferSizeInBytes(bytes).build();
        };
    }

    static boolean possible(Context c) {
        return Build.VERSION.SDK_INT >= 29
                && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    void start() {
        thread = new Thread(this::loop, "ml-audio");
        thread.start();
    }

    void stop() {
        running = false;
        try { thread.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        int failures = 0;
        while (running && !link.isClosed()) {
            // The phone's audio service may restart, so recording that has worked is worth another try.
            failures = record() ? 1 : failures + 1;
            if (!running || link.isClosed()) return;
            if (failures > 3) {
                onFailure.run();
                return;
            }
            SystemClock.sleep(500);
        }
    }

    /** Records until something ends it; false when there was no sound at all. */
    private boolean record() {
        boolean worked = false;
        AudioRecord rec = null;
        try {
            AudioFormat fmt = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build();
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            rec = source.open(fmt, Math.max(min, CHUNK * 4));
            rec.startRecording();
            // Refusal is not reported by an exception.
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("not recording");
            link.send(Proto.AUDIO_CONFIG, new Out().i32(RATE).u8(2).done());
            byte[] buf = new byte[CHUNK];
            int silent = 0;
            while (running && !link.isClosed()) {
                int n = rec.read(buf, 0, CHUNK);
                if (n <= 0) {
                    Log.w("MonitorLink", "audio read " + n);
                    break;
                }
                worked = true;
                // Silence is not worth the traffic, but half a second of it is let through so that
                // the monitor's player drains cleanly.
                silent = allZero(buf, n) ? silent + 1 : 0;
                if (silent < 25) link.sendAudio(Arrays.copyOf(buf, n));
            }
        } catch (RuntimeException e) {
            Log.w("MonitorLink", "audio", e);
        } finally {
            if (rec != null) rec.release();
        }
        return worked;
    }

    private static boolean allZero(byte[] b, int n) {
        for (int i = 0; i < n; i++) if (b[i] != 0) return false;
        return true;
    }
}
