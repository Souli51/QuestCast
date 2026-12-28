package fr.questcast;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Mini serveur HTTP : donne la page au spectateur et echange l'offre WebRTC contre une reponse. */
final class HttpHost {
    interface Answerer { String answer(String offerSdp) throws Exception; }

    private static final int MAX_BODY = 200_000;
    private static final int MAX_TRIES = 5;
    private static final long LOCK_MS = 30_000;

    private final byte[] page;
    private final String pin;
    private final Answerer answerer;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private ServerSocket server;
    private int failures;
    private long lockedUntil;

    HttpHost(byte[] page, String pin, Answerer answerer) {
        this.page = page;
        this.pin = pin;
        this.answerer = answerer;
    }

    void start(int port) throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port));
        new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    pool.execute(() -> handle(s));
                } catch (Exception e) {
                    if (server.isClosed()) return;
                }
            }
        }, "http").start();
    }

    void stop() {
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
    }

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String[] request = line(in).split(" ");
            int length = 0;
            String sentPin = "";
            for (String h = line(in); !h.isEmpty(); h = line(in)) {
                int c = h.indexOf(':');
                if (c < 0) continue;
                String name = h.substring(0, c).trim();
                String value = h.substring(c + 1).trim();
                if (name.equalsIgnoreCase("Content-Length")) length = Integer.parseInt(value);
                if (name.equalsIgnoreCase("X-Pin")) sentPin = value;
            }
            OutputStream out = s.getOutputStream();
            String route = request.length < 2 ? "" : request[0] + " " + request[1].split("\\?")[0];
            if (route.equals("GET /")) {
                reply(out, "200 OK", "text/html; charset=utf-8", page);
            } else if (!route.equals("POST /offer")) {
                text(out, "404 Not Found", "Introuvable");
            } else if (length <= 0 || length > MAX_BODY) {
                text(out, "400 Bad Request", "Demande invalide");
            } else {
                byte[] body = new byte[length];
                for (int n = 0; n < length; ) {
                    int r = in.read(body, n, length - n);
                    if (r < 0) return;
                    n += r;
                }
                String refusal = checkPin(sentPin);
                if (refusal != null) {
                    text(out, "403 Forbidden", refusal);
                    return;
                }
                try {
                    String sdp = answerer.answer(new String(body, StandardCharsets.UTF_8));
                    reply(out, "200 OK", "application/sdp", sdp.getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) {
                    text(out, "500 Internal Server Error", "Le casque n'a pas pu lancer la video : " + e.getMessage());
                }
            }
        } catch (Exception ignored) {
            // Connexion coupee ou demande illisible : rien a repondre.
        }
    }

    private synchronized String checkPin(String sent) {
        long now = System.currentTimeMillis();
        if (now < lockedUntil) return "Trop d'essais. Attends 30 secondes.";
        if (pin.equals(sent)) {
            failures = 0;
            return null;
        }
        if (++failures >= MAX_TRIES) {
            failures = 0;
            lockedUntil = now + LOCK_MS;
        }
        return "Code incorrect.";
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c = in.read(); c != '\n'; c = in.read()) {
            if (c < 0 || b.size() > 8192) throw new IOException("ligne invalide");
            if (c != '\r') b.write(c);
        }
        return b.toString("UTF-8");
    }

    private static void text(OutputStream out, String status, String msg) throws IOException {
        reply(out, status, "text/plain; charset=utf-8", msg.getBytes(StandardCharsets.UTF_8));
    }

    private static void reply(OutputStream out, String status, String type, byte[] body) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }
}
