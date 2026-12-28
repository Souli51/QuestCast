package fr.questcast;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Capture l'ecran du casque et l'envoie en WebRTC. Continue quand un jeu passe au premier plan. */
public class CastService extends Service {
    static final int PORT = 8080;
    static final String EXTRA_TOKEN = "token";
    static final String EXTRA_HEIGHT = "height";
    static final String ACTION_STATE = "fr.questcast.STATE";
    private static final String TAG = "QuestCast";
    private static final int FPS = 60;

    // Lus par MainActivity pour l'affichage.
    static volatile boolean running;
    static volatile boolean watching;
    static volatile String pin = "";
    static volatile String error = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private EglBase egl;
    private PeerConnectionFactory factory;
    private SurfaceTextureHelper textures;
    private ScreenCapturerAndroid capturer;
    private VideoSource source;
    private VideoTrack track;
    private PeerConnection viewer;
    private AudioSender audio;
    private HttpHost http;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private int maxBitrate;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (running) return START_NOT_STICKY;
        // Android exige la notification AVANT d'utiliser l'autorisation de capture.
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("cast", "Diffusion", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "cast")
                .setContentTitle("QuestCast diffuse l'écran")
                .setSmallIcon(R.drawable.icon).setOngoing(true).build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        error = "";
        try {
            startCast(intent.getParcelableExtra(EXTRA_TOKEN), intent.getIntExtra(EXTRA_HEIGHT, 720));
            running = true;
        } catch (Exception e) {
            Log.e(TAG, "demarrage", e);
            error = "Impossible de démarrer : " + e.getMessage();
            stopSelf();
        }
        notifyUi();
        return START_NOT_STICKY;
    }

    private void startCast(Intent token, int height) throws IOException {
        int width = height * 16 / 9;
        maxBitrate = height >= 1080 ? 20_000_000 : 12_000_000;
        pin = String.format(Locale.ROOT, "%06d", new SecureRandom().nextInt(1_000_000));

        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QuestCast:cast");
        wake.acquire(4 * 60 * 60 * 1000L);
        wifi = ((WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE))
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "QuestCast");
        wifi.acquire();

        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                .builder(getApplicationContext()).createInitializationOptions());
        egl = EglBase.create();
        factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, false))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();

        source = factory.createVideoSource(false); // false = privilegie la fluidite
        textures = SurfaceTextureHelper.create("capture", egl.getEglBaseContext());
        capturer = new ScreenCapturerAndroid(token, new MediaProjection.Callback() {
            @Override public void onStop() { main.post(CastService.this::stopSelf); }
        });
        capturer.initialize(textures, getApplicationContext(), source.getCapturerObserver());
        capturer.startCapture(width, height, FPS);
        track = factory.createVideoTrack("ecran", source);

        startAudio();

        http = new HttpHost(readPage(), pin, this::answer);
        http.start(PORT);
    }

    /** Sans autorisation ou en cas d'erreur, la video continue sans le son. */
    private void startAudio() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        try {
            AudioSender a = new AudioSender(capturer.getMediaProjection());
            a.start();
            audio = a;
        } catch (Exception e) {
            Log.e(TAG, "son", e);
        }
    }

    /** Appele par le serveur HTTP. Un seul spectateur : le nouveau remplace l'ancien. */
    private synchronized String answer(String offer) throws Exception {
        closeViewer();
        CountDownLatch gathered = new CountDownLatch(1);
        PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(new ArrayList<>());
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        PeerConnection pc = factory.createPeerConnection(cfg, new Observer(gathered));
        if (pc == null) throw new IllegalStateException("connexion refusee");
        viewer = pc;
        RtpSender sender = pc.addTrack(track, Collections.singletonList("quest"));

        Sdp remote = new Sdp();
        pc.setRemoteDescription(remote, new SessionDescription(SessionDescription.Type.OFFER, offer));
        remote.await();
        Sdp created = new Sdp();
        pc.createAnswer(created, new MediaConstraints());
        SessionDescription answer = created.await();
        Sdp local = new Sdp();
        pc.setLocalDescription(local, answer);
        local.await();

        RtpParameters p = sender.getParameters();
        p.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
        for (RtpParameters.Encoding e : p.encodings) {
            e.maxBitrateBps = maxBitrate;
            e.maxFramerate = FPS;
        }
        sender.setParameters(p);
        pc.setBitrate(1_000_000, 6_000_000, maxBitrate);

        gathered.await(3, TimeUnit.SECONDS);
        return pc.getLocalDescription().description;
    }

    private void closeViewer() {
        if (audio != null) audio.setChannel(null);
        if (viewer != null) viewer.dispose();
        viewer = null;
        watching = false;
    }

    private byte[] readPage() throws IOException {
        try (InputStream in = getAssets().open("index.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n = in.read(buf); n > 0; n = in.read(buf)) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private void notifyUi() {
        sendBroadcast(new Intent(ACTION_STATE).setPackage(getPackageName()));
    }

    @Override public void onDestroy() {
        if (http != null) http.stop();
        synchronized (this) { closeViewer(); }
        if (audio != null) audio.stop();
        if (capturer != null) {
            capturer.stopCapture();
            capturer.dispose();
        }
        if (track != null) track.dispose();
        if (source != null) source.dispose();
        if (textures != null) textures.dispose();
        if (factory != null) factory.dispose();
        if (egl != null) egl.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        if (wake != null && wake.isHeld()) wake.release();
        running = false;
        notifyUi();
        super.onDestroy();
    }

    /** Transforme les rappels SDP de WebRTC en appel bloquant. */
    private static final class Sdp implements SdpObserver {
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile SessionDescription result;
        private volatile String failure;

        SessionDescription await() throws Exception {
            if (!done.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("delai depasse");
            if (failure != null) throw new IllegalStateException(failure);
            return result;
        }
        @Override public void onCreateSuccess(SessionDescription d) { result = d; done.countDown(); }
        @Override public void onSetSuccess() { done.countDown(); }
        @Override public void onCreateFailure(String e) { failure = e; done.countDown(); }
        @Override public void onSetFailure(String e) { failure = e; done.countDown(); }
    }

    private final class Observer implements PeerConnection.Observer {
        private final CountDownLatch gathered;
        Observer(CountDownLatch gathered) { this.gathered = gathered; }

        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
            if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown();
        }
        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
            Log.i(TAG, "ICE " + s);
            watching = s == PeerConnection.IceConnectionState.CONNECTED
                    || s == PeerConnection.IceConnectionState.COMPLETED;
            notifyUi();
        }
        @Override public void onSignalingChange(PeerConnection.SignalingState s) { }
        @Override public void onIceConnectionReceivingChange(boolean b) { }
        @Override public void onIceCandidate(IceCandidate c) { }
        @Override public void onIceCandidatesRemoved(IceCandidate[] c) { }
        @Override public void onAddStream(MediaStream s) { }
        @Override public void onRemoveStream(MediaStream s) { }
        @Override public void onDataChannel(DataChannel c) {
            if (audio != null) audio.setChannel(c);
        }
        @Override public void onRenegotiationNeeded() { }
        public void onAddTrack(RtpReceiver r, MediaStream[] s) { }
    }
}
