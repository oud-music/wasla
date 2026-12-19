package com.wasla.cast;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import org.json.JSONObject;

import java.io.IOException;

import java.util.concurrent.Executors;

/**
 * Runs the cast: serves the file over HTTP, drives the TV over UPnP, and either
 * lets the TV play the sound or mutes it and plays the audio here, kept in step
 * with the TV by polling the TV's own clock.
 */
public class CastService extends Service {

    public interface Listener {
        void onUpdate(String status, String logLine);

        void onPosition(long positionMs, long durationMs);

        void onPlaying(boolean playing);
    }

    public class LocalBinder extends Binder {
        public CastService get() {
            return CastService.INSTANCE;
        }
    }

    static final String ACTION_START = "com.wasla.cast.action.START";
    private static final String TAG = "Wasla";
    private static final int NOTIF_ID = 11;
    private static final String CHANNEL = "wasla-cast";
    static CastService INSTANCE;

    private final IBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();

    private Listener listener;
    private HttpFileServer server;
    private MediaPlayer local;
    private Renderer tv;
    private Uri videoUri;
    private String videoName;

    private ArrayList<String> playlist = new ArrayList<>();
    private ArrayList<String> playlistNames = new ArrayList<>();
    private volatile int index = 0;

    private volatile String mode = "tv";
    private volatile long offsetMs = 0;
    private volatile boolean casting = false;
    private volatile boolean paused = false;
    private volatile boolean syncing = false;
    private volatile boolean tvMuted = false;
    private volatile int savedVolume = -1;
    private volatile float phoneVolume = 1f;
    private volatile String hostIp;
    private volatile int hostPort = -1;

    private AppLink link;
    private boolean appMode = false;
    private String recvHost;
    private int recvPort = LanDiscovery.CONTROL_PORT;
    private volatile long appPos = -1;
    private volatile long appDur = -1;
    private volatile boolean appPlaying = false;
    private volatile float tvVolume = 0.8f;
    private volatile boolean pushing = false;
    private volatile int pushGen = 0;

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    // ---- lifecycle ----

    @Override
    public void onCreate() {
        super.onCreate();
        INSTANCE = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "بث الفيديو", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_START.equals(intent.getAction())) {
            startForeground(NOTIF_ID, buildNotification());
            pushGen++;
            pushing = false;
            String testPath = intent.getStringExtra("testPath");
            String uriStr = testPath != null ? Uri.fromFile(new java.io.File(testPath)).toString()
                    : intent.getStringExtra("uri");
            if (uriStr != null) {
                videoUri = Uri.parse(uriStr);
                videoName = intent.getStringExtra("name");
                if (videoName == null || videoName.isEmpty()) {
                    videoName = videoUri.getLastPathSegment();
                }
            }
            playlist = intent.getStringArrayListExtra("playlist");
            if (playlist == null) playlist = new ArrayList<>();
            playlistNames = intent.getStringArrayListExtra("names");
            if (playlistNames == null) playlistNames = new ArrayList<>();
            index = intent.getIntExtra("index", 0);
            if (index < 0 || index >= playlist.size()) index = 0;

            Renderer r = new Renderer();
            r.friendlyName = intent.getStringExtra("tvName");
            if (r.friendlyName == null) r.friendlyName = "التليفزيون";
            r.avControl = intent.getStringExtra("av");
            String avType = intent.getStringExtra("avType");
            if (avType != null) r.avType = avType;
            r.rcControl = intent.getStringExtra("rc");
            String rcType = intent.getStringExtra("rcType");
            if (rcType != null) r.rcType = rcType;
            tv = r;
            String m = intent.getStringExtra("mode");
            mode = m == null ? "tv" : m;
            appMode = "app".equals(intent.getStringExtra("kind"));
            String h = intent.getStringExtra("recvHost");
            if (h != null) recvHost = h;
            recvPort = intent.getIntExtra("recvPort", LanDiscovery.CONTROL_PORT);
            if (videoUri == null) {
                status("مفيش فيديو مختار — اختار فيديو الأول");
            } else if (!appMode && r.avControl == null) {
                status("الشاشة دي مش بتقبل التحكم المباشر — جرّب تطبيق وصلة على التليفزيون");
            } else {
                startCasting();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopEverything();
        net.shutdownNow();
        INSTANCE = null;
        super.onDestroy();
    }

    // ---- public API for the screen ----

    public void setListener(Listener l) {
        listener = l;
    }

    public Uri getVideoUri() {
        return videoUri;
    }

    /** The screen can hand the video straight to the service, so a missing extra cannot lose it. */
    public void setVideo(Uri uri, String name) {
        if (uri == null) return;
        videoUri = uri;
        videoName = name == null || name.isEmpty() ? uri.getLastPathSegment() : name;
    }

    public String getVideoName() {
        return videoName;
    }

    public String getAudioMode() {
        return mode;
    }

    public long getOffsetMs() {
        return offsetMs;
    }

    public boolean isCasting() {
        return casting;
    }

    public boolean isPaused() {
        return paused;
    }

    public int getIndex() {
        return index;
    }

    public boolean canSkip() {
        return playlist != null && playlist.size() > 1 && index >= 0 && index < playlist.size();
    }

    public boolean canNext() {
        return canSkip() && index + 1 < playlist.size();
    }

    public boolean canPrevious() {
        return canSkip() && index > 0;
    }

    public void pauseCast() {
        net.execute(() -> {
            if (appMode) {
                appCommand("pause", -1);
                MediaPlayer lp = local;
                if (lp != null) {
                    try {
                        if (lp.isPlaying()) lp.pause();
                    } catch (Exception ignored) {
                    }
                }
                paused = true;
                postPlaying(false);
                status("واقف مؤقت");
                return;
            }
            try {
                Soap.pause(tv);
            } catch (Exception e) {
                log("مش عارف أوقف التليفزيون: " + shortMsg(e));
            }
            MediaPlayer mp = local;
            if (mp != null) {
                try {
                    if (mp.isPlaying()) mp.pause();
                } catch (Exception ignored) {
                }
            }
            paused = true;
            postPlaying(false);
            status("واقف مؤقت");
        });
    }

    public void resumeCast() {
        net.execute(() -> {
            if (appMode) {
                appCommand("play", -1);
                if ("phone".equals(mode)) {
                    try {
                        long p = appPos;
                        if (p < 0) p = 0;
                        startLocal(p + offsetMs);
                    } catch (Exception e) {
                        log("مش عارف أشغل الصوت: " + shortMsg(e));
                    }
                }
                paused = false;
                postPlaying(true);
                status("كمّل");
                return;
            }
            try {
                Soap.play(tv);
            } catch (Exception e) {
                log("مش عارف أكمل على التليفزيون: " + shortMsg(e));
            }
            if ("phone".equals(mode)) {
                try {
                    long p = Soap.position(tv);
                    if (p < 0) p = 0;
                    startLocal(p + offsetMs);
                } catch (Exception e) {
                    log("مش عارف أشغل الصوت: " + shortMsg(e));
                }
            }
            paused = false;
            postPlaying(true);
            status("كمّل");
        });
    }

    public void togglePlay() {
        if (paused) {
            resumeCast();
        } else {
            pauseCast();
        }
    }

    public void setAudioMode(final String m) {
        mode = m;
        net.execute(() -> {
            try {
                if (!casting) {
                    status("وضع الصوت: " + (m.equals("phone") ? "الموبايل" : "التليفزيون"));
                    return;
                }
                if ("phone".equals(m)) {
                    long p = Soap.position(tv);
                    if (p < 0) p = 0;
                    muteTv();
                    startLocal(p + offsetMs);
                    status("الصوت من الموبايل (الهيدفون)");
                } else {
                    stopLocal();
                    restoreTvSound();
                    status("الصوت من التليفزيون");
                }
            } catch (Exception e) {
                log("تغيير مصدر الصوت: " + shortMsg(e));
            }
        });
    }

    /** Move the phone audio later (positive) or earlier (negative) by this many milliseconds. */
    public void nudge(final long deltaMs) {
        offsetMs = Math.max(-30000, Math.min(30000, offsetMs + deltaMs));
        status(offsetText(), "التظبيط اليدوي: " + (offsetMs / 1000.0) + " ث");
        net.execute(() -> {
            if (!casting || !"phone".equals(mode)) return;
            try {
                long p = Soap.position(tv);
                if (p < 0) p = 0;
                MediaPlayer mp = local;
                if (mp != null) mp.seekTo((int) Math.max(0, p + offsetMs));
            } catch (Exception ignored) {
            }
        });
    }

    /** Jump the TV (and the phone audio) forward or back by this many milliseconds. */
    public void seekBy(final long deltaMs) {
        net.execute(() -> {
            if (appMode) {
                long base = appPos < 0 ? 0 : appPos;
                long target = Math.max(0, base + deltaMs);
                appCommand("seek", target);
                MediaPlayer lp = local;
                if (lp != null && "phone".equals(mode)) {
                    try {
                        lp.seekTo((int) Math.min(Integer.MAX_VALUE, target + offsetMs));
                    } catch (Exception ignored) {
                    }
                }
                String label = deltaMs < 0 ? "رجعت " + Math.abs(deltaMs) / 1000 + " ثانية"
                        : "قدّمت " + deltaMs / 1000 + " ثانية";
                status(label + " · " + Soap.time(target), "app seek " + target);
                return;
            }
            try {
                long pos = Soap.position(tv);
                if (pos < 0) pos = 0;
                final long target = Math.max(0, pos + deltaMs);
                Soap.seek(tv, target);
                if ("phone".equals(mode)) {
                    MediaPlayer mp = local;
                    if (mp != null) mp.seekTo((int) Math.min(Integer.MAX_VALUE, target + offsetMs));
                }
                String label = deltaMs < 0 ? "رجعت " + Math.abs(deltaMs) / 1000 + " ثانية"
                        : "قدّمت " + deltaMs / 1000 + " ثانية";
                status(label + " · " + Soap.time(target),
                        "seek " + (deltaMs > 0 ? "+" : "") + deltaMs + "ms → " + Soap.time(target));
            } catch (Exception e) {
                log("مش عارف أنقل الوقت: " + shortMsg(e));
            }
        });
    }

    /** Volume of whichever output is playing now: the TV's in TV mode, the phone's in headphone mode. */
    public void volumeBy(final int delta) {
        net.execute(() -> {
            if (appMode && !"phone".equals(mode)) {
                tvVolume = Math.max(0f, Math.min(1f, tvVolume + delta / 10f));
                try {
                    JSONObject vol = new JSONObject();
                    vol.put("cmd", "vol");
                    vol.put("v", tvVolume);
                    link.send(vol);
                } catch (Exception ignored) {
                }
                status("صوت الشاشة " + Math.round(tvVolume * 100) + "٪", "app volume " + tvVolume);
                return;
            }
            if ("phone".equals(mode)) {
                phoneVolume = Math.max(0f, Math.min(1f, phoneVolume + delta / 10f));
                MediaPlayer mp = local;
                if (mp != null) {
                    try {
                        mp.setVolume(phoneVolume, phoneVolume);
                    } catch (Exception ignored) {
                    }
                }
                status("صوت الموبايل " + Math.round(phoneVolume * 100) + "٪",
                        "phone volume " + phoneVolume);
            } else {
                try {
                    int current = Soap.getVolume(tv);
                    if (current < 0) current = 30;
                    int next = Math.max(0, Math.min(100, current + delta));
                    Soap.setVolume(tv, next);
                    status("صوت التليفزيون " + next + "٪", "tv volume " + next);
                } catch (Exception e) {
                    log("مش عارف أظبط صوت التليفزيون: " + shortMsg(e));
                }
            }
        });
    }

    public void next() {
        if (!canNext()) return;
        playAt(index + 1);
    }

    public void previous() {
        if (!canPrevious()) return;
        playAt(index - 1);
    }

    private void playAt(final int target) {
        if (playlist == null || target < 0 || target >= playlist.size()) return;
        index = target;
        videoUri = Uri.parse(playlist.get(target));
        videoName = target < playlistNames.size() ? playlistNames.get(target) : videoUri.getLastPathSegment();
        status("بفتح " + videoName + "…");
        startCasting();
    }

    // ---- the app-to-app link (phone to a TV running Wasla) ----

    private void startAppPlayback(String url) {
        if (link == null) {
            link = new AppLink();
            link.setListener(new AppLink.Listener() {
                @Override
                public void onStatus(long positionMs, long durationMs, boolean isPlaying) {
                    appPos = positionMs;
                    appDur = durationMs;
                    appPlaying = isPlaying;
                    postPosition(positionMs, durationMs);
                    postPlaying(isPlaying);
                }

                @Override
                public void onClosed(String reason) {
                    status(reason);
                }

                @Override
                public void onNeedPush() {
                    startPush();
                }
            });
        }
        if (!link.isOpen() && !link.connect(recvHost, recvPort)) {
            status("مش قادر أوصل للشاشة");
            return;
        }
        try {
            JSONObject load = new JSONObject();
            load.put("cmd", "load");
            load.put("url", url);
            load.put("name", videoName);
            link.send(load);
            Thread.sleep(300);
            JSONObject play = new JSONObject();
            play.put("cmd", "play");
            link.send(play);
            JSONObject mute = new JSONObject();
            mute.put("cmd", "mute");
            mute.put("on", "phone".equals(mode));
            link.send(mute);
            if ("phone".equals(mode)) {
                startLocal(0);
            } else {
                JSONObject vol = new JSONObject();
                vol.put("cmd", "vol");
                vol.put("v", tvVolume);
                link.send(vol);
            }
            casting = true;
            paused = false;
            postPlaying(true);
            startSyncLoop();
        } catch (Exception e) {
            status("مش قادر أبعت للشاشة: " + shortMsg(e));
        }
    }

    /** Push mode: send the file straight down a socket to the TV, so the TV never dials us. */
    private void startPush() {
        if (pushing) return;
        pushing = true;
        final int gen = pushGen;
        final String name = videoName;
        final long declaredSize = server == null ? -1 : server.getLength();
        log("الشاشة طلبت الدفع — هبعت " + name + " (" + (declaredSize / (1024 * 1024)) + " ميجا)");
        new Thread(() -> {
            java.net.Socket s = null;
            try {
                s = new java.net.Socket();
                s.connect(new java.net.InetSocketAddress(recvHost, LanDiscovery.DATA_PORT), 5000);
                s.setTcpNoDelay(true);
                java.io.OutputStream out = s.getOutputStream();
                JSONObject header = new JSONObject();
                header.put("name", videoName);
                header.put("size", server == null ? -1 : server.getLength());
                header.put("mime", server == null ? "video/mp4" : server.getMime());
                out.write((header.toString() + "\n").getBytes("UTF-8"));
                out.flush();
                java.io.InputStream in = getContentResolver().openInputStream(videoUri);
                byte[] buf = new byte[64 * 1024];
                long sent = 0;
                long lastLog = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (gen != pushGen) {
                        log("وقفت دفع قديم بعد " + (sent / (1024 * 1024)) + " ميجا");
                        break;
                    }
                    out.write(buf, 0, n);
                    sent += n;
                    if (sent - lastLog >= 32L * 1024 * 1024) {
                        lastLog = sent;
                        log("دفعت " + (sent / (1024 * 1024)) + " ميجا من "
                                + (declaredSize / (1024 * 1024)) + " ميجا");
                    }
                }
                out.flush();
                in.close();
                log("خلصت الدفع: " + (sent / (1024 * 1024)) + " ميجا"
                        + (declaredSize > 0 ? " من " + (declaredSize / (1024 * 1024)) : ""));
            } catch (Exception e) {
                log("الدفع فشل: " + shortMsg(e));
            } finally {
                pushing = false;
                if (s != null) {
                    try {
                        s.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "wasla-push").start();
    }

    private void appCommand(String name, long ms) {
        if (link == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("cmd", name);
            if (ms >= 0) o.put("ms", ms);
            link.send(o);
        } catch (Exception ignored) {
        }
    }

    public void stopEverything() {
        syncing = false;
        casting = false;
        final Renderer r = tv;
        final int vol = savedVolume;
        net.execute(() -> {
            if (r != null) {
                try {
                    Soap.stop(r);
                } catch (Exception ignored) {
                }
                try {
                    if (tvMuted) {
                        Soap.setMute(r, false);
                        if (vol >= 0) Soap.setVolume(r, vol);
                    }
                } catch (Exception ignored) {
                }
            }
            stopLocal();
        });
        if (appMode && link != null) {
            try {
                JSONObject stop = new JSONObject();
                stop.put("cmd", "stop");
                link.send(stop);
            } catch (Exception ignored) {
            }
            link.close();
        }
        if (server != null) {
            server.stop();
            server = null;
        }
        tvMuted = false;
        releaseLocks();
        stopForeground(true);
        stopSelf();
        status("وقف");
    }

    // ---- the cast itself ----

    private void startCasting() {
        net.execute(() -> {
            try {
                ensureLocks();
                if (server == null) {
                    server = new HttpFileServer(CastService.this, videoUri);
                } else {
                    server.setFile(videoUri);
                }
                hostPort = server.start();
                log("السيرفر بيسمع على " + server.listenAddress()
                        + " · عناوين الموبايل: " + Net.allIpv4());
                hostIp = Net.ipAddress(CastService.this);
                if (hostIp == null) {
                    status("الموبايل مش متوصل بواي فاي", "مفيش IP للواي فاي");
                    return;
                }
                String url = "http://" + hostIp + ":" + hostPort + server.getUrlPath();
                log("الفيديو على: " + url + " (" + (server.getLength() / (1024 * 1024)) + " ميجا)");
                status("بجهّز " + videoName + " على " + tv.friendlyName + "…");
                if (appMode) {
                    startAppPlayback(url);
                } else {
                    server.setRequestLog((summary, bytes) -> log("التليفزيون طلب الملف: " + summary));
                    try {
                        Soap.stop(tv);
                    } catch (Exception ignored) {
                    }
                    Thread.sleep(250);
                    String sink = Soap.getProtocolInfo(tv);
                    if (!sink.isEmpty()) {
                        String[] entries = sink.split(",");
                        String first = entries[0].trim();
                        if (first.length() > 90) first = first.substring(0, 90);
                        log("التليفزيون بيعلن " + entries.length + " بروتوكول، أولها: " + first);
                    }
                    playOnTv(url);
                    watchFetch();
                    casting = true;
                    paused = false;
                    startSyncLoop();
                    if ("phone".equals(mode)) {
                        startPhoneAudio();
                    } else {
                        restoreTvSound();
                    }
                    verifyPlayback();
                }
            } catch (Exception e) {
                Log.w(TAG, "cast " + e);
                status("مش عارف أبعت الفيديو: " + shortMsg(e));
                log("تفاصيل: " + e);
            }
        });
    }

    /**
     * Tries the DIDL shapes a renderer might demand, in order, logging each answer
     * so a fault body tells us exactly what the TV refused.
     */
    private void playOnTv(String url) throws IOException {
        String mime = server.getMime();
        boolean set = false;
        try {
            Soap.setUri(tv, url);
            log("SetAVTransportURI بدون ميتاداتا ✓");
            set = true;
        } catch (Exception e) {
            logError("SetAVTransportURI بدون ميتاداتا رفض: ", e);
        }
        if (!set) {
            try {
                Soap.setUriWithMeta(tv, url, mime, videoName);
                log("SetAVTransportURI بميتاداتا " + mime + " ✓");
                set = true;
            } catch (Exception e) {
                logError("SetAVTransportURI بالميتاداتا رفض: ", e);
            }
        }
        if (!set) {
            try {
                Soap.setUriWithMetaPn(tv, url, mime, "AVC_MP4_HP_HD_AAC", videoName);
                log("SetAVTransportURI ببروفايل DLNA ✓");
                set = true;
            } catch (Exception e) {
                logError("SetAVTransportURI بالبروفايل رفض: ", e);
            }
        }
        if (!set) {
            try {
                Soap.setUriWithMetaAny(tv, url, videoName);
                log("SetAVTransportURI ببروتوكول مفتوح ✓");
                set = true;
            } catch (Exception e) {
                logError("SetAVTransportURI بالمفتوح رفض: ", e);
            }
        }
        if (!set) throw new IOException("كل تركيبات DIDL اترفضت");
        try {
            Soap.play(tv);
            log("Play ✓");
        } catch (Exception e) {
            logError("Play رفض: ", e);
            try {
                Soap.seek(tv, 0);
                Thread.sleep(200);
            } catch (Exception ignored) {
            }
            Soap.play(tv);
            log("Play بعد Seek(0) ✓");
        }
    }

    private void logError(String prefix, Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        if (m.length() > 300) m = m.substring(0, 300);
        log(prefix + m);
    }

    /**
     * The TV is only "playing" once its own clock moves. Saying so before that is
     * what made an empty screen look like a working cast.
     */
    private void verifyPlayback() {
        for (int i = 0; i < 12; i++) {
            try {
                Thread.sleep(800);
            } catch (InterruptedException e) {
                return;
            }
            long pos = Soap.position(tv);
            if (pos > 0) {
                postPlaying(true);
                status("شغّال على " + tv.friendlyName);
                return;
            }
        }
        String state = Soap.transportState(tv);
        long served = server == null ? 0 : server.getServedBytes();
        postPlaying(false);
        status("التليفزيون مش بيشغّل — حالته " + (state.isEmpty() ? "مجهولة" : state)
                + " · اتبعت " + (served / (1024 * 1024)) + " ميجا");
        log("ملف " + (server == null ? 0 : server.getLength() / (1024 * 1024)) + " ميجا · MIME "
                + (server == null ? "?" : server.getMime()));
    }

    /** Nine seconds after Play: did the TV ever pull the file from this phone? */
    private void watchFetch() {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(9000);
            } catch (InterruptedException ignored) {
                return;
            }
            if (casting && !appMode && server != null && server.getServedBytes() == 0) {
                log("التليفزيون مجابش الملف من الموبايل خالص — يا IP غلط، يا عزل بين الأجهزة على الراوتر، يا السيرفر مش واصل.");
            } else if (casting && !appMode && server != null && server.getLength() > 2147483648L
                    && server.getServedBytes() < 1024 * 1024) {
                log("الملف أكبر من ٢ جيجا والتليفزيون وقف بعد أول ميجا — غالباً الريندرر بيفشل في الملفات الكبيرة. جرب الاختبار السريع.");
            }
        }, "wasla-fetch-watch");
        t.setDaemon(true);
        t.start();
    }

    private void startPhoneAudio() {
        long pos = waitForTvStart();
        muteTv();
        try {
            startLocal(pos + offsetMs);
            log("الصوت من الموبايل، بدأ من " + (pos + offsetMs) + " مللي ثانية");
        } catch (Exception e) {
            log("مش عارف أشغل الصوت على الموبايل: " + shortMsg(e));
        }
    }

    /** Wait until the TV's own clock moves, so the phone audio starts near the picture. */
    private long waitForTvStart() {
        long best = -1;
        for (int i = 0; i < 25; i++) {
            long p = Soap.position(tv);
            if (p > 0) {
                best = p;
                break;
            }
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                break;
            }
        }
        if (best < 0) {
            String st = Soap.transportState(tv);
            log("التليفزيون لسه مجابش وقته (" + st + ")، هبدأ الصوت من الأول");
            best = 0;
        }
        return best;
    }

    private void muteTv() {
        try {
            if (savedVolume < 0) {
                int v = Soap.getVolume(tv);
                if (v >= 0) savedVolume = v;
            }
            Soap.setMute(tv, true);
            Soap.setVolume(tv, 0);
            tvMuted = true;
            log("كتمت صوت التليفزيون" + (savedVolume >= 0 ? " (كان " + savedVolume + ")" : ""));
        } catch (Exception e) {
            log("مش عارف أكتم التليفزيون: " + shortMsg(e));
        }
    }

    private void restoreTvSound() {
        if (!tvMuted) return;
        try {
            Soap.setMute(tv, false);
            if (savedVolume >= 0) Soap.setVolume(tv, savedVolume);
            tvMuted = false;
            log("رجّعت صوت التليفزيون");
        } catch (Exception ignored) {
        }
    }

    private void startLocal(long atMs) throws Exception {
        stopLocal();
        MediaPlayer mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build());
        mp.setDataSource(this, videoUri);
        mp.prepare();
        if (atMs > 0) {
            mp.seekTo((int) Math.min(Integer.MAX_VALUE, atMs));
        }
        mp.setVolume(phoneVolume, phoneVolume);
        mp.start();
        local = mp;
    }

    private void stopLocal() {
        MediaPlayer mp = local;
        local = null;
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
    }

    // ---- keeping the phone audio in step with the TV ----

    private void startSyncLoop() {
        if (syncing) return;
        syncing = true;
        Thread t = new Thread(() -> {
            while (syncing) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
                if (!syncing) break;
                try {
                    syncOnce();
                } catch (Exception e) {
                    Log.w(TAG, "sync " + e);
                }
            }
        }, "wasla-sync");
        t.setDaemon(true);
        t.start();
    }

    private void syncOnce() throws Exception {
        if (!casting) return;
        long tvPos;
        long dur;
        if (appMode) {
            tvPos = appPos;
            dur = appDur;
        } else {
            long[] info = Soap.positionInfo(tv);
            tvPos = info[0];
            dur = info[1];
        }
        postPosition(tvPos, dur);
        if (!"phone".equals(mode)) return;
        MediaPlayer mp = local;
        if (mp == null) return;
        if (!appMode) {
            String state = Soap.transportState(tv);
            if (state.contains("PAUSED")) {
                try {
                    if (mp.isPlaying()) mp.pause();
                } catch (Exception ignored) {
                }
                return;
            }
            if (state.contains("STOPPED") || state.contains("NO_MEDIA")) return;
        }
        if (tvPos < 0) return;
        long target = Math.max(0, tvPos + offsetMs);
        long localPos;
        try {
            localPos = mp.getCurrentPosition();
        } catch (Exception e) {
            return;
        }
        long diff = localPos - target;
        long tolerance = appMode ? 120 : 400;
        if (Math.abs(diff) > tolerance) {
            mp.seekTo((int) Math.min(Integer.MAX_VALUE, target));
            log("تظبيط تلقائي: كان في فرق " + diff + " مللي ثانية");
        }
        try {
            if (!mp.isPlaying() && (appMode ? appPlaying : true)) mp.start();
        } catch (Exception ignored) {
        }
    }

    // ---- plumbing ----

    private void ensureLocks() {
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wasla:cast");
                    wake.setReferenceCounted(false);
                }
            }
            if (wake != null && !wake.isHeld()) wake.acquire();
            if (wifi == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm != null) {
                    wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wasla:wifi");
                    wifi.setReferenceCounted(false);
                }
            }
            if (wifi != null && !wifi.isHeld()) wifi.acquire();
        } catch (Exception e) {
            Log.w(TAG, "locks " + e);
        }
    }

    private void releaseLocks() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception ignored) {
        }
        try {
            if (wifi != null && wifi.isHeld()) wifi.release();
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle("وصلة")
                .setContentText("شغّال على التليفزيون")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(pi)
                .setOngoing(true);
        return b.build();
    }

    private void postPlaying(final boolean playing) {
        main.post(() -> {
            if (listener != null) listener.onPlaying(playing);
        });
    }

    private void postPosition(final long pos, final long dur) {
        main.post(() -> {
            if (listener != null) listener.onPosition(pos, dur);
        });
    }

    private void status(String s) {
        status(s, null);
    }

    private void status(final String s, final String logLine) {
        main.post(() -> {
            if (listener != null) listener.onUpdate(s, logLine);
        });
    }

    private void log(String line) {
        status(null, line);
    }

    private String offsetText() {
        long s = offsetMs / 1000;
        if (s == 0) return "التظبيط: ٠ ثانية";
        return "التظبيط: " + (s > 0 ? "+" : "−") + Math.abs(s) + " ثانية";
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        if (m == null) return e.getClass().getSimpleName();
        return m.length() > 90 ? m.substring(0, 90) : m;
    }
}
