package fr.questcast;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

/** Panneau 2D dans le casque : demarrer, puis lire l'adresse et le code. */
public class MainActivity extends Activity {
    private static final int ASK_CAPTURE = 1;
    private static final int ASK_AUDIO = 2;
    private TextView info;
    private Button smooth, sharp, stop;
    private int height = 720;

    private final BroadcastReceiver updates = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { refresh(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) height = state.getInt("height", 720);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(48, 48, 48, 48);
        root.setBackgroundColor(Color.rgb(16, 33, 28));

        info = new TextView(this);
        info.setTextSize(26);
        info.setTextColor(Color.WHITE);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, 0, 0, 48);
        root.addView(info);

        smooth = button(root, "Démarrer en 720p (latence minimale)", () -> ask(720));
        sharp = button(root, "Démarrer en 1080p (plus net)", () -> ask(1080));
        stop = button(root, "Arrêter", () -> stopService(new Intent(this, CastService.class)));
        setContentView(root);
    }

    private Button button(LinearLayout root, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(20);
        b.setOnClickListener(v -> action.run());
        root.addView(b);
        return b;
    }

    private void ask(int h) {
        height = h;
        // Android range la capture du son des applis sous l'autorisation « micro ». Le micro n'est pas utilise.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) askCapture();
        else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, ASK_AUDIO);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if (request == ASK_AUDIO) askCapture(); // refus : on diffuse sans le son
    }

    private void askCapture() {
        startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), ASK_CAPTURE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != ASK_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            info.setText("Capture refusée par le casque.\nAccepte la demande pour diffuser l'écran.");
            return;
        }
        startForegroundService(new Intent(this, CastService.class)
                .putExtra(CastService.EXTRA_TOKEN, data)
                .putExtra(CastService.EXTRA_HEIGHT, height));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("height", height);
    }

    @Override protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(CastService.ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(updates, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(updates, f);
        refresh();
    }

    @Override protected void onStop() {
        unregisterReceiver(updates);
        super.onStop();
    }

    private void refresh() {
        boolean on = CastService.running;
        smooth.setVisibility(on ? Button.GONE : Button.VISIBLE);
        sharp.setVisibility(on ? Button.GONE : Button.VISIBLE);
        stop.setVisibility(on ? Button.VISIBLE : Button.GONE);
        if (on) {
            String ip = localIp();
            info.setText(ip == null ? "Connecte le casque au Wi-Fi."
                    : "Sur ton téléphone ou ton PC, ouvre :\n\nhttp://" + ip + ":" + CastService.PORT
                    + "\n\nCode : " + CastService.pin
                    + (CastService.watching ? "\n\nSpectateur connecté" : "\n\nEn attente du spectateur"));
        } else if (!CastService.error.isEmpty()) {
            info.setText(CastService.error);
        } else {
            info.setText("QuestCast\n\nLe casque et l'autre appareil doivent être sur le même Wi-Fi.");
        }
    }

    private static String localIp() {
        String found = null;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (n.getName().startsWith("wlan")) return a.getHostAddress();
                    found = a.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return found;
    }
}
