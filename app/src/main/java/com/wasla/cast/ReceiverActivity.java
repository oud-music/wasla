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

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * The TV side: sits ready, receives a video from the phone over the LAN, plays it
 * full screen with no on-screen controls, and reports its position every half second
 * so the phone can line its own audio up with the picture.
 */
public class ReceiverActivity extends Activity {

    private static final int BG = 0xFF000000;
    private static final int TEXT = 0xFFF2F3F5;
    private static final int FAINT = 0xFF6A6F77;
    private static final int ACCENT = 0xFF4CD08A;

    private TextView tvName, tvState, tvHint;
    private SurfaceView surfaceView;
    private SurfaceHolder holder;

    private MediaPlayer player;
    private volatile float volume = 0.8f;
    private String deviceName;

    private volatile boolean running = false;
    private DatagramSocket udp;
    private ServerSocket tcp;
    private volatile Socket client;
    private volatile Writer clientOut;
    private Thread udpThread, tcpThread, statusThread;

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

    @Override
    protected void onStart() {
        super.onStart();
        running = true;
        startUdp();
        startTcp();
        startStatusLoop();
    }

    @Override
    protected void onStop() {
        running = false;
        closeQuietly();
        stopPlayer();
        super.onStop();
    }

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
            if (!url.isEmpty()) runOnUiThread(() -> startVideo(url));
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

    private void startVideo(String url) {
        stopPlayer();
        surfaceView.setVisibility(View.VISIBLE);
        tvName.setVisibility(View.GONE);
        tvState.setVisibility(View.GONE);
        tvHint.setVisibility(View.GONE);
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            mp.setDataSource(url);
            mp.setOnPreparedListener(p -> {
                try {
                    if (holder != null && holder.getSurface() != null && holder.getSurface().isValid()) {
                        p.setSurface(holder.getSurface());
                    }
                    p.setVolume(volume, volume);
                    p.start();
                } catch (Exception ignored) {
                }
            });
            mp.setOnCompletionListener(p -> runOnUiThread(this::showIdle));
            mp.setOnErrorListener((p, what, extra) -> {
                runOnUiThread(() -> {
                    showIdle();
                    tvState.setText("مش قادر أشغل الفيديو");
                });
                return true;
            });
            player = mp;
            mp.prepareAsync();
        } catch (Exception e) {
            showIdle();
            tvState.setText("مش قادر أفتح الفيديو");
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
                Writer w = clientOut;
                if (w == null) continue;
                MediaPlayer mp = player;
                try {
                    JSONObject o = new JSONObject();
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
                    w.write(o.toString());
                    w.write("\n");
                    w.flush();
                } catch (Exception e) {
                    clientOut = null;
                }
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
            if (client != null) client.close();
        } catch (Exception ignored) {
        }
        client = null;
        clientOut = null;
    }
}
