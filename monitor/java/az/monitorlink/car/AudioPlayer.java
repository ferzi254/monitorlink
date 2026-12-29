package az.monitorlink.car;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Plays the phone's sound. Takes the audio focus only while there is something to hear. */
final class AudioPlayer {
    private static final int MAX_QUEUED = 12; // 20 ms each
    /** More than this for a whole second is delay left over from a stall, not a reserve. */
    private static final int USUAL = 4;

    private final AudioManager manager;
    private final AudioManager.OnAudioFocusChangeListener focus = change -> { };
    private LinkedBlockingQueue<byte[]> queue;
    private Thread thread;

    AudioPlayer(Context c) { manager = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE); }

    synchronized void config(final int rate, final int channels) {
        stop();
        if (rate < 8000 || rate > 96000 || channels < 1 || channels > 2) return;
        final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
        queue = q;
        thread = new Thread(() -> loop(q, rate, channels), "ml-play");
        thread.start();
    }

    synchronized void play(byte[] pcm) {
        if (queue == null) return;
        // A growing queue means growing delay between picture and sound.
        while (queue.size() >= MAX_QUEUED) queue.poll();
        queue.add(pcm);
    }

    synchronized void stop() {
        if (thread != null) thread.interrupt();
        thread = null;
        queue = null;
    }

    @SuppressWarnings("deprecation")
    private void loop(LinkedBlockingQueue<byte[]> q, int rate, int channels) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        int mask = channels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
        AudioTrack track = null;
        boolean playing = false;
        int behind = 0;
        try {
            int min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack(AudioManager.STREAM_MUSIC, rate, mask, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min, rate * channels * 2 / 10), AudioTrack.MODE_STREAM);
            while (!Thread.currentThread().isInterrupted()) {
                byte[] pcm = q.poll(1500, TimeUnit.MILLISECONDS);
                if (pcm == null) {
                    if (playing) {
                        track.pause();
                        track.flush();
                        manager.abandonAudioFocus(focus);
                        playing = false;
                    }
                    continue;
                }
                behind = q.size() > USUAL ? behind + 1 : 0;
                if (behind > 50) {
                    while (q.size() > USUAL / 2) q.poll();
                    behind = 0;
                }
                if (!playing) {
                    manager.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
                    track.play();
                    playing = true;
                }
                if (track.write(pcm, 0, pcm.length) < 0) break;
            }
        } catch (InterruptedException ignored) {
        } catch (RuntimeException e) {
            Log.w("MonitorLink", "audio", e);
        } finally {
            if (playing) manager.abandonAudioFocus(focus);
            if (track != null) track.release();
        }
    }
}
