package com.wasla.cast;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;

/**
 * The TV side: sits ready, receives a video from the phone, plays it full screen with
 * no on-screen controls, and reports its position every half second so the phone can
 * line its own audio up with the picture.
 *
 * Pull first (the TV fetches from the phone), push if that fails (the phone sends the
 * bytes), and a small status line that says exactly what is happening.
 */
public class ReceiverActivity extends Activity {

    private static final int BG = 0xFF000000;
    private static final int TEXT = 0xFFF2F3F5;
    private static final int FAINT = 0xFF6A6F77;
    private static final int ACCENT = 0xFF4CD08A;
    private static final int ERROR = 0xFFFF7A6B;

    private TextView tvName, tvState, tvHint, tvInfo;
    private SurfaceView surfaceView;
    private SurfaceHolder holder;

    private MediaPlayer player;
    private volatile float volume = 0.8f;
    private String deviceName;

    private volatile boolean running = false;
    private DatagramSocket udp;
    private ServerSocket tcp;
    private ServerSocket dataServer;
    private ServerSocket localServer;
    private volatile Socket client;
    private volatile Writer clientOut;
    private Thread udpThread, tcpThread, dataThread, localThread, statusThread;

    private volatile File streamFile;
    private volatile long downloaded = 0;
    private volatile long expected = -1;
    private volatile boolean receiving = false;
    private volatile boolean playedLocalFile = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        deviceName = deviceName();
        buildUi();
    }

    private String deviceName() {
        String model = android.os.Build.MODEL;
        if (model == null || model.trim().isEmpty()) return "شاشة";
        return model.trim();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        surfaceView = new SurfaceView(this);
        surfaceView.setBackgroundColor(Color.BLACK);
        holder = surfaceView.getHolder();
        holder.addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder h) {
                MediaPlayer mp = player;
                if (mp != null) {
                    try {
                        mp.setSurface(h.getSurface());
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder h) {
            }
        });
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout idle = new LinearLayout(this);
        idle.setOrientation(LinearLayout.VERTICAL);
        idle.setGravity(Gravity.CENTER);
        tvName = view(deviceName, 26, Fonts.demi(this), TEXT);
        tvName.setGravity(Gravity.CENTER);
        tvState = view("مستعد", 16, Fonts.regular(this), ACCENT);
        tvState.setGravity(Gravity.CENTER);
        tvState.setPadding(0, dp(10), 0, 0);
        tvHint = view("افتح وصلة على الموبايل واختار الشاشة دي", 12, Fonts.light(this), FAINT);
        tvHint.setGravity(Gravity.CENTER);
        tvHint.setPadding(0, dp(26), 0, 0);
        idle.addView(tvName);
        idle.addView(tvState);
        idle.addView(tvHint);
        root.addView(idle, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        tvInfo = view("", 12, Fonts.light(this), FAINT);
        tvInfo.setPadding(dp(24), dp(14), dp(24), dp(18));
        FrameLayout.LayoutParams infoLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        infoLp.gravity = Gravity.BOTTOM;
        root.addView(tvInfo, infoLp);

        setContentView(root);
        surfaceView.setVisibility(View.GONE);
    }

    private TextView view(String s, float size, Typeface face, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTypeface(face);
        t.setTextColor(color);
        return t;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void setInfo(final String line, final boolean error) {
        runOnUiThread(() -> {
            tvInfo.setText(line);
            tvInfo.setTextColor(error ? ERROR : FAINT);
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        running = true;
        startUdp();
        startTcp();
        startDataServer();
        startLocalServer();
        startStatusLoop();
    }

    @Override
    protected void onStop() {
        running = false;
        closeQuietly();
        stopPlayer();
        super.onStop();
    }

    // ---- discovery ----

    private void startUdp() {
        udpThread = new Thread(() -> {
            try {
                udp = new DatagramSocket(null);
                udp.setReuseAddress(true);
                udp.bind(new InetSocketAddress(LanDiscovery.DISCOVERY_PORT));
                byte[] buf = new byte[512];
                while (running) {
                    DatagramPacket in = new DatagramPacket(buf, buf.length);
                    udp.receive(in);
                    String msg = new String(in.getData(), 0, in.getLength(), "UTF-8");
                    if (!msg.startsWith("WASLA?")) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", deviceName);
                    o.put("port", LanDiscovery.CONTROL_PORT);
                    byte[] reply = ("WASLA!1 " + o.toString()).getBytes("UTF-8");
                    udp.send(new DatagramPacket(reply, reply.length, in.getAddress(), in.getPort()));
                }
            } catch (Exception ignored) {
            }
        }, "wasla-recv-udp");
        udpThread.setDaemon(true);
        udpThread.start();
    }

    // ---- control ----

    private void startTcp() {
        tcpThread = new Thread(() -> {
            try {
                tcp = new ServerSocket();
                tcp.setReuseAddress(true);
                tcp.bind(new InetSocketAddress(LanDiscovery.CONTROL_PORT));
                while (running) {
                    Socket s = tcp.accept();
                    s.setTcpNoDelay(true);
                    Socket previous = client;
                    if (previous != null) {
                        try {
                            previous.close();
                        } catch (Exception ignored) {
                        }
                    }
                    client = s;
                    clientOut = new OutputStreamWriter(s.getOutputStream(), "UTF-8");
                    handleClient(s);
                }
            } catch (Exception ignored) {
            }
        }, "wasla-recv-tcp");
        tcpThread.setDaemon(true);
        tcpThread.start();
    }

    private void handleClient(Socket s) {
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line;
            while (running && (line = in.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                runCommand(new JSONObject(line));
            }
        } catch (Exception ignored) {
        } finally {
            if (client == s) {
                client = null;
                clientOut = null;
            }
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void runCommand(JSONObject cmd) {
        String c = cmd.optString("cmd", "");
        if ("load".equals(c)) {
            final String url = cmd.optString("url", "");
            if (!url.isEmpty()) {
                runOnUiThread(() -> startVideo(url, "سحب من الموبايل"));
                startPullWatchdog(url);
            }
        } else if ("play".equals(c)) {
            runOnUiThread(() -> {
                if (player != null) {
                    try {
                        player.start();
                    } catch (Exception ignored) {
                    }
                }
            });
        } else if ("pause".equals(c)) {
            runOnUiThread(() -> {
                if (player != null) {
                    try {
                        player.pause();
                    } catch (Exception ignored) {
                    }
                }
            });
        } else if ("seek".equals(c)) {
            final int ms = cmd.optInt("ms", 0);
            runOnUiThread(() -> {
                if (player != null) {
                    try {
                        player.seekTo(ms);
                    } catch (Exception ignored) {
                    }
                }
            });
        } else if ("vol".equals(c)) {
            final float v = (float) cmd.optDouble("v", 0.8);
            volume = Math.max(0f, Math.min(1f, v));
            runOnUiThread(() -> {
                if (player != null) {
                    try {
                        player.setVolume(volume, volume);
                    } catch (Exception ignored) {
                    }
                }
            });
        } else if ("mute".equals(c)) {
            final boolean mute = cmd.optBoolean("on", false);
            runOnUiThread(() -> {
                if (player != null) {
                    try {
                        float v = mute ? 0f : volume;
                        player.setVolume(v, v);
                    } catch (Exception ignored) {
                    }
                }
            });
        } else if ("stop".equals(c)) {
            runOnUiThread(this::stopPlayer);
        }
    }

    private void sendToPhone(JSONObject o) {
        Writer w = clientOut;
        if (w == null) return;
        try {
            synchronized (this) {
                w.write(o.toString());
                w.write("\n");
                w.flush();
            }
        } catch (Exception e) {
            clientOut = null;
        }
    }

    /** If the TV cannot pull the file from the phone, ask the phone to push it instead. */
    private void startPullWatchdog(final String url) {
        new Thread(() -> {
            try {
                Thread.sleep(6000);
            } catch (InterruptedException e) {
                return;
            }
            MediaPlayer mp = player;
            boolean ok = false;
            if (mp != null) {
                try {
                    ok = mp.isPlaying() && mp.getCurrentPosition() > 0;
                } catch (Exception ignored) {
                }
            }
            if (ok || receiving) return;
            JSONObject o = new JSONObject();
            try {
                o.put("need", "push");
                sendToPhone(o);
            } catch (Exception ignored) {
            }
            setInfo("مش قادر أسحب من الموبايل — طلبت منه يبعت الملف", false);
        }, "wasla-pull-watch").start();
    }

    // ---- push: the phone sends the bytes ----

    private void startDataServer() {
        dataThread = new Thread(() -> {
            try {
                dataServer = new ServerSocket();
                dataServer.setReuseAddress(true);
                dataServer.bind(new InetSocketAddress(LanDiscovery.DATA_PORT));
                while (running) {
                    Socket s = dataServer.accept();
                    s.setTcpNoDelay(true);
                    new Thread(() -> receiveStream(s), "wasla-recv-data").start();
                }
            } catch (Exception ignored) {
            }
        }, "wasla-recv-data-accept");
        dataThread.setDaemon(true);
        dataThread.start();
    }

    private void receiveStream(Socket s) {
        FileOutputStream fos = null;
        String name = "video";
        try {
            InputStream in = new BufferedInputStream(s.getInputStream(), 128 * 1024);
            String header = readLine(in);
            long size = -1;
            try {
                JSONObject o = new JSONObject(header);
                size = o.optLong("size", -1);
                name = o.optString("name", name);
            } catch (Exception ignored) {
            }
            expected = size;
            File f = new File(getCacheDir(), "push_stream.mp4");
            if (f.exists()) f.delete();
            streamFile = f;
            downloaded = 0;
            receiving = true;
            playedLocalFile = false;
            setInfo("بيستقبل " + name + " · ٠ / " + mb(size), false);
            fos = new FileOutputStream(f);
            final boolean[] started = {false};
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            long lastInfo = 0;
            int n;
            while (running && (n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                total += n;
                downloaded = total;
                if (total - lastInfo >= 4L * 1024 * 1024) {
                    lastInfo = total;
                    setInfo("بيستقبل " + name + " · " + mb(total) + " / " + mb(size), false);
                }
                if (!started[0] && total >= 4 * 1024 * 1024) {
                    started[0] = true;
                    runOnUiThread(() -> startVideo("http://127.0.0.1:8801/v/1.mp4", "تشغيل من الملف اللي بيوصل"));
                }
            }
            receiving = false;
            setInfo("خلص الاستقبال: " + mb(total) + " · بيشغّل", false);
            if (!started[0] && total > 0) {
                runOnUiThread(() -> startVideo("http://127.0.0.1:8801/v/1.mp4", "تشغيل من الملف الكامل"));
            } else {
                runOnUiThread(this::retryLocalFileIfIdle);
            }
        } catch (Exception e) {
            receiving = false;
            setInfo("الاستقبال وقف: " + e.getClass().getSimpleName() + " " + e.getMessage(), true);
        } finally {
            receiving = false;
            if (fos != null) {
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** After a finished transfer, if the streaming player never started, play the file itself. */
    private void retryLocalFileIfIdle() {
        MediaPlayer mp = player;
        boolean playing = false;
        if (mp != null) {
            try {
                playing = mp.isPlaying() || mp.getCurrentPosition() > 0;
            } catch (Exception ignored) {
            }
        }
        if (playing || playedLocalFile) return;
        File f = streamFile;
        if (f == null || !f.exists() || f.length() == 0) {
            setInfo("مفيش ملف اتستقبل", true);
            return;
        }
        playedLocalFile = true;
        startVideo(f.getAbsolutePath(), "تشغيل الملف مباشرة");
    }

    // ---- local server for the growing file ----

    private void startLocalServer() {
        localThread = new Thread(() -> {
            try {
                localServer = new ServerSocket();
                localServer.setReuseAddress(true);
                localServer.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 8801));
                while (running) {
                    Socket s = localServer.accept();
                    new Thread(() -> serveLocal(s), "wasla-recv-local").start();
                }
            } catch (Exception ignored) {
            }
        }, "wasla-recv-local-accept");
        localThread.setDaemon(true);
        localThread.start();
    }

    private void serveLocal(Socket s) {
        try {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String head = readHead(in);
            if (head == null) {
                s.close();
                return;
            }
            String method = head.startsWith("HEAD") ? "HEAD" : "GET";
            long start = 0;
            long end = -1;
            boolean hasRange = false;
            for (String line : head.split("\r\n")) {
                int c = line.indexOf(':');
                if (c <= 0) continue;
                if (!line.substring(0, c).trim().toLowerCase(Locale.US).equals("range")) continue;
                String v = line.substring(c + 1).trim().toLowerCase(Locale.US);
                if (!v.startsWith("bytes=")) continue;
                hasRange = true;
                v = v.substring(6).trim();
                int dash = v.indexOf('-');
                if (dash < 0) continue;
                String a = v.substring(0, dash).trim();
                String b = v.substring(dash + 1).trim();
                if (!a.isEmpty()) start = Long.parseLong(a);
                if (!b.isEmpty()) end = Long.parseLong(b);
            }
            long waited = 0;
            while (running && downloaded <= start && waited < 20000) {
                Thread.sleep(50);
                waited += 50;
            }
            long avail = downloaded;
            if (avail <= start) {
                s.close();
                return;
            }
            long total = expected > 0 ? expected : avail;
            if (end < 0) end = hasRange ? avail - 1 : Math.max(avail, total) - 1;
            if (end >= total) end = total - 1;
            long len = end - start + 1;
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);
            StringBuilder h = new StringBuilder();
            h.append(hasRange ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            h.append("Content-Type: video/mp4\r\n");
            if (hasRange) {
                h.append("Content-Range: bytes ").append(start).append("-").append(end)
                        .append("/").append(expected > 0 ? String.valueOf(expected) : "*").append("\r\n");
            }
            h.append("Content-Length: ").append(len).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes("UTF-8"));
            if (!"HEAD".equals(method)) {
                File f = streamFile;
                if (f == null) {
                    s.close();
                    return;
                }
                RandomAccessFile raf = new RandomAccessFile(f, "r");
                try {
                    raf.seek(start);
                    byte[] buf = new byte[64 * 1024];
                    long remaining = len;
                    while (remaining > 0 && running) {
                        int r = raf.read(buf, 0, (int) Math.min(buf.length, remaining));
                        if (r < 0) {
                            if (receiving) {
                                Thread.sleep(30);
                                continue;
                            }
                            break;
                        }
                        out.write(buf, 0, r);
                        remaining -= r;
                    }
                } finally {
                    raf.close();
                }
            }
            out.flush();
            s.close();
        } catch (Exception ignored) {
        }
    }

    private String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
            if (bos.size() > 8192) break;
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    private String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int prev = -1;
        int b;
        while ((b = in.read()) >= 0) {
            bos.write(b);
            if (prev == '\n' && b == '\n') break;
            if (bos.size() > 16384) break;
            prev = b;
        }
        if (bos.size() == 0) return null;
        return new String(bos.toByteArray(), "UTF-8");
    }

    // ---- playback ----

    private void startVideo(String source, String how) {
        stopPlayer();
        surfaceView.setVisibility(View.VISIBLE);
        tvName.setVisibility(View.GONE);
        tvState.setVisibility(View.GONE);
        tvHint.setVisibility(View.GONE);
        setInfo(how + " · " + source, false);
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            if (source.startsWith("/")) {
                mp.setDataSource(source);
            } else {
                mp.setDataSource(source);
            }
            mp.setOnPreparedListener(p -> {
                try {
                    if (holder != null && holder.getSurface() != null && holder.getSurface().isValid()) {
                        p.setSurface(holder.getSurface());
                    }
                    p.setVolume(volume, volume);
                    p.start();
                    setInfo(how + " · شغّال · " + p.getDuration() / 1000 + " ثانية", false);
                } catch (Exception e) {
                    setInfo("خطأ في التشغيل: " + e.getClass().getSimpleName() + " " + e.getMessage(), true);
                }
            });
            mp.setOnCompletionListener(p -> runOnUiThread(this::showIdle));
            mp.setOnErrorListener((p, what, extra) -> {
                setInfo("المشغّل رفض (" + what + "/" + extra + ") · " + how, true);
                if (!playedLocalFile && streamFile != null && streamFile.exists()
                        && !receiving && streamFile.length() > 0) {
                    playedLocalFile = true;
                    runOnUiThread(() -> startVideo(streamFile.getAbsolutePath(), "تشغيل الملف مباشرة"));
                }
                return true;
            });
            player = mp;
            mp.prepareAsync();
        } catch (Exception e) {
            setInfo("مش قادر أفتح المصدر: " + e.getClass().getSimpleName() + " " + e.getMessage(), true);
        }
    }

    private void stopPlayer() {
        MediaPlayer mp = player;
        player = null;
        if (mp != null) {
            try {
                mp.stop();
            } catch (Exception ignored) {
            }
            try {
                mp.release();
            } catch (Exception ignored) {
            }
        }
        showIdle();
    }

    private void showIdle() {
        surfaceView.setVisibility(View.GONE);
        tvName.setVisibility(View.VISIBLE);
        tvState.setVisibility(View.VISIBLE);
        tvHint.setVisibility(View.VISIBLE);
        tvState.setText("مستعد");
    }

    private void startStatusLoop() {
        statusThread = new Thread(() -> {
            while (running) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    break;
                }
                if (clientOut == null) continue;
                MediaPlayer mp = player;
                JSONObject o = new JSONObject();
                try {
                    long pos = -1;
                    long dur = -1;
                    boolean isPlaying = false;
                    if (mp != null) {
                        try {
                            pos = mp.getCurrentPosition();
                            dur = mp.getDuration();
                            isPlaying = mp.isPlaying();
                        } catch (Exception ignored) {
                        }
                    }
                    o.put("pos", pos);
                    o.put("dur", dur);
                    o.put("playing", isPlaying);
                    o.put("push", receiving);
                } catch (Exception ignored) {
                }
                sendToPhone(o);
            }
        }, "wasla-recv-status");
        statusThread.setDaemon(true);
        statusThread.start();
    }

    private void closeQuietly() {
        try {
            if (udp != null) udp.close();
        } catch (Exception ignored) {
        }
        try {
            if (tcp != null) tcp.close();
        } catch (Exception ignored) {
        }
        try {
            if (dataServer != null) dataServer.close();
        } catch (Exception ignored) {
        }
        try {
            if (localServer != null) localServer.close();
        } catch (Exception ignored) {
        }
        try {
            if (client != null) client.close();
        } catch (Exception ignored) {
        }
        client = null;
        clientOut = null;
    }

    private static String mb(long bytes) {
        if (bytes <= 0) return "؟";
        return (bytes / (1024 * 1024)) + " ميجا";
    }
}
