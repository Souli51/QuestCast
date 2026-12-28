package fr.questcast;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Process;
import android.util.Log;

import org.webrtc.DataChannel;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Envoie le son des applis du casque en PCM brut (48 kHz, stereo, 16 bits), sans encodage.
 * Paquet : numero (int32) puis 5 ms de son, le tout en little-endian.
 */
final class AudioSender {
    private static final int RATE = 48_000;
    private static final int CHUNK = RATE / 200 * 4;
    private static final int MAX_QUEUED = CHUNK * 8; // au-dela de 40 ms de retard, on jette

    private final AudioRecord record;
    private final Object lock = new Object();
    private DataChannel channel;
    private volatile boolean active = true;
    private final Thread thread = new Thread(this::loop, "son");

    @SuppressLint("MissingPermission") // verifiee par CastService
    AudioSender(MediaProjection projection) {
        AudioPlaybackCaptureConfiguration what = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build();
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        record = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(Math.max(min, CHUNK * 4))
                .setAudioPlaybackCaptureConfig(what)
                .build();
    }

    void start() {
        record.startRecording();
        thread.start();
    }

    void setChannel(DataChannel c) {
        synchronized (lock) { channel = c; }
    }

    void stop() {
        active = false;
        setChannel(null);
        try {
            record.stop();
            thread.join(1000);
        } catch (Exception ignored) { }
        record.release();
    }

    private void loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        byte[] pcm = new byte[CHUNK];
        int number = 0;
        while (active) {
            int n = record.read(pcm, 0, CHUNK);
            if (n < 0) {
                Log.e("QuestCast", "lecture du son : " + n);
                return;
            }
            if (n != CHUNK) continue;
            number++;
            synchronized (lock) {
                try {
                    if (channel == null || channel.state() != DataChannel.State.OPEN
                            || channel.bufferedAmount() > MAX_QUEUED) continue;
                    ByteBuffer b = ByteBuffer.allocateDirect(4 + CHUNK).order(ByteOrder.LITTLE_ENDIAN);
                    b.putInt(number).put(pcm).flip();
                    channel.send(new DataChannel.Buffer(b, true));
                } catch (IllegalStateException e) {
                    channel = null; // canal deja ferme
                }
            }
        }
    }
}
