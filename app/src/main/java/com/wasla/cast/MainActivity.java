package com.wasla.cast;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements CastService.Listener {

    private static final int REQ_PICK = 41;
    private static final int REQ_NOTIF = 42;
    private static final int REQ_BROWSER = 43;

    private static final int BG = 0xFF0B0C0E;
    private static final int CARD = 0xFF14161A;
    private static final int STROKE = 0xFF23262B;
    private static final int TEXT = 0xFFF2F3F5;
    private static final int MUTED = 0xFF9BA0A8;
    private static final int FAINT = 0xFF6A6F77;
    private static final int ACCENT = 0xFF4CD08A;

    /** One selectable screen: a DLNA renderer or a TV running Wasla in receiver mode. */
    static class Target {
        String label;
        String sub;
        boolean app;
        Renderer renderer;
        LanDiscovery.Receiver receiver;

        @Override
        public String toString() {
            return label;
        }
    }

    private final List<Target> found = new ArrayList<>();
    private final StringBuilder logBuf = new StringBuilder();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private CastService svc;
    private ArrayAdapter<Target> adapter;
    private Uri videoUri;
    private String videoName;
    private Target selected;
    private boolean phoneAudio = false;
    private boolean playing = false;

    private ArrayList<String> playlistUris = new ArrayList<>();
    private ArrayList<String> playlistNames = new ArrayList<>();
    private int playlistIndex = 0;

    private TextView tvFile, tvTv, tvOffset, tvStatus, tvLog, tvDevicesHint, tvAudioTv, tvAudioPhone;
    private TextView tvTimeNow, tvTimeEnd;
    private ImageView btnToggle, btnNext, btnPrev;
    private ProgressBar progress;
    private ListView lvDevices;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            svc = ((CastService.LocalBinder) binder).get();
            if (svc == null) return;
            svc.setListener(MainActivity.this);
            if (videoUri != null) {
                svc.setVideo(videoUri, videoName);
            }
            if (videoUri == null && svc.getVideoUri() != null) {
                videoUri = svc.getVideoUri();
                videoName = svc.getVideoName();
                tvFile.setText(videoName);
                tvFile.setTextColor(MUTED);
            }
            setPhoneAudio("phone".equals(svc.getAudioMode()), false);
            tvOffset.setText(offsetText(svc.getOffsetMs()));
            playing = !svc.isPaused();
            refreshToggle();
            refreshSkip();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            svc = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        if (savedInstanceState != null) {
            String uri = savedInstanceState.getString("videoUri");
            if (uri != null) videoUri = Uri.parse(uri);
            videoName = savedInstanceState.getString("videoName");
            ArrayList<String> uris = savedInstanceState.getStringArrayList("playlist");
            ArrayList<String> names = savedInstanceState.getStringArrayList("names");
            if (uris != null) playlistUris = uris;
            if (names != null) playlistNames = names;
            playlistIndex = savedInstanceState.getInt("index", 0);
            if (videoUri != null) {
                tvFile.setText(fileLine());
                tvFile.setTextColor(MUTED);
            }
        }
        askNotifications();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (videoUri != null) out.putString("videoUri", videoUri.toString());
        out.putString("videoName", videoName);
        out.putStringArrayList("playlist", playlistUris);
        out.putStringArrayList("names", playlistNames);
        out.putInt("index", playlistIndex);
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, CastService.class), conn, BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        if (svc != null) svc.setListener(null);
        try {
            unbindService(conn);
        } catch (Exception ignored) {
        }
        svc = null;
        super.onStop();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(34), dp(18), dp(34));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(root);

        root.addView(view("وصلة", 27, Fonts.bold(this), TEXT));
        TextView sub = view("الفيديو على التليفزيون، والصوت من التليفزيون ولا من الموبايل", 13, Fonts.light(this), MUTED);
        sub.setPadding(0, dp(8), 0, dp(26));
        root.addView(sub);

        root.addView(sectionLabel("الفيديو"));
        LinearLayout fileCard = card();
        fileCard.setOnClickListener(v -> openBrowser());
        fileCard.addView(view("اختار فيديو من الموبايل", 15, Fonts.demi(this), TEXT));
        tvFile = view("مفيش فيديو مختار", 13, Fonts.regular(this), FAINT);
        tvFile.setPadding(0, dp(6), 0, 0);
        fileCard.addView(tvFile);
        root.addView(fileCard);

        root.addView(sectionLabel("التليفزيون"));
        LinearLayout tvCard = card();
        tvTv = view("لسه بدوّر", 15, Fonts.demi(this), TEXT);
        tvCard.addView(tvTv);
        tvDevicesHint = view("دوّر على التليفزيون على نفس الواي فاي", 13, Fonts.regular(this), FAINT);
        tvDevicesHint.setPadding(0, dp(6), 0, 0);
        tvCard.addView(tvDevicesHint);
        lvDevices = new ListView(this);
        lvDevices.setDivider(null);
        lvDevices.setBackgroundColor(Color.TRANSPARENT);
        adapter = new ArrayAdapter<Target>(this, android.R.layout.simple_list_item_1, found) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView v = (TextView) super.getView(position, convertView, parent);
                Target t = getItem(position);
                v.setText(t != null && t.sub != null ? t.label + "  ·  " + t.sub : (t == null ? "" : t.label));
                v.setTextColor(TEXT);
                v.setTextSize(15);
                v.setTypeface(Fonts.regular(MainActivity.this));
                v.setPadding(dp(2), dp(14), dp(2), dp(14));
                return v;
            }
        };
        lvDevices.setAdapter(adapter);
        lvDevices.setOnItemClickListener((parent, v, position, id) -> select(found.get(position)));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(140));
        listLp.topMargin = dp(6);
        lvDevices.setVisibility(View.GONE);
        tvCard.addView(lvDevices, listLp);
        TextView find = ghost("دوّر تاني");
        find.setOnClickListener(v -> discover());
        LinearLayout.LayoutParams findLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        findLp.topMargin = dp(14);
        tvCard.addView(find, findLp);
        root.addView(tvCard);

        root.addView(sectionLabel("تطبيق وصلة على التليفزيون"));
        LinearLayout appCard = card();
        appCard.addView(view("الأسرع والأنضف: التليفزيون يفتح تطبيق وصلة ويستقبل", 13, Fonts.regular(this), MUTED));
        TextView appBtn = view("شغّل على تطبيق وصلة", 15, Fonts.demi(this), ACCENT);
        appBtn.setGravity(Gravity.CENTER);
        appBtn.setBackground(drawable(0x00000000, ACCENT, 14));
        appBtn.setOnClickListener(v -> playOnAppReceiver());
        LinearLayout.LayoutParams appLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        appLp.topMargin = dp(14);
        appCard.addView(appBtn, appLp);
        root.addView(appCard);

        root.addView(sectionLabel("الصوت من"));
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(drawable(CARD, STROKE, 18));
        seg.setPadding(dp(5), dp(5), dp(5), dp(5));
        tvAudioTv = segment("التليفزيون");
        tvAudioPhone = segment("الموبايل (هيدفون)");
        seg.addView(tvAudioTv, new LinearLayout.LayoutParams(0, dp(48), 1f));
        seg.addView(tvAudioPhone, new LinearLayout.LayoutParams(0, dp(48), 1f));
        tvAudioTv.setOnClickListener(v -> setPhoneAudio(false, true));
        tvAudioPhone.setOnClickListener(v -> setPhoneAudio(true, true));
        root.addView(seg);

        root.addView(sectionLabel("التحكم"));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        View back30 = circle(R.drawable.ic_rewind, 40, () -> seek(-30000));
        View fwd30 = circle(R.drawable.ic_forward, 40, () -> seek(30000));
        View volUp = circle(R.drawable.ic_volume_up, 40, () -> volume(10));
        View volDown = circle(R.drawable.ic_volume_down, 40, () -> volume(-10));
        btnToggle = (ImageView) circle(R.drawable.ic_pause, 40, () -> {
            if (svc != null) svc.togglePlay();
        });
        btnNext = (ImageView) circle(R.drawable.ic_next, 40, () -> {
            if (svc != null) svc.next();
        });
        btnPrev = (ImageView) circle(R.drawable.ic_prev, 40, () -> {
            if (svc != null) svc.previous();
        });
        buttons.addView(back30, tight());
        buttons.addView(fwd30, tight());
        buttons.addView(volUp, tight());
        buttons.addView(volDown, tight());
        buttons.addView(btnToggle, tight());
        buttons.addView(btnNext, tight());
        buttons.addView(btnPrev, tight());
        root.addView(buttons);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(ACCENT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(STROKE));
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        progLp.topMargin = dp(18);
        root.addView(progress, progLp);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        times.setPadding(0, dp(8), 0, dp(4));
        tvTimeNow = view("0:00", 11, Fonts.light(this), MUTED);
        tvTimeEnd = view("0:00", 11, Fonts.light(this), FAINT);
        tvTimeEnd.setGravity(Gravity.LEFT);
        times.addView(tvTimeNow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(tvTimeEnd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(times);

        root.addView(sectionLabel("تظبيط الصوت والصورة"));
        LinearLayout syncRow = new LinearLayout(this);
        syncRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView earlier = ghost("بدري ثانية");
        TextView later = ghost("متأخر ثانية");
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, dp(44), 1f);
        sl.leftMargin = dp(4);
        sl.rightMargin = dp(4);
        syncRow.addView(earlier, sl);
        syncRow.addView(later, new LinearLayout.LayoutParams(0, dp(44), 1f));
        earlier.setOnClickListener(v -> nudge(-1000));
        later.setOnClickListener(v -> nudge(1000));
        root.addView(syncRow);
        tvOffset = view("التظبيط التلقائي شغّال · ٠ ثانية", 12, Fonts.regular(this), FAINT);
        tvOffset.setPadding(0, dp(10), 0, dp(0));
        root.addView(tvOffset);

        TextView play = primary("شغّل على التليفزيون");
        play.setOnClickListener(v -> play());
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        playLp.topMargin = dp(26);
        root.addView(play, playLp);

        TextView test = view("اختبار سريع بملف صغير", 12, Fonts.regular(this), MUTED);
        test.setGravity(Gravity.CENTER);
        test.setPadding(0, dp(12), 0, 0);
        test.setOnClickListener(v -> quickTest());
        root.addView(test);

        TextView close = view("اقفل البث", 12, Fonts.regular(this), FAINT);
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, dp(14), 0, 0);
        close.setOnClickListener(v -> {
            if (svc != null) svc.stopEverything();
        });
        root.addView(close);

        tvStatus = view("", 13, Fonts.regular(this), ACCENT);
        tvStatus.setPadding(0, dp(22), 0, dp(6));
        root.addView(tvStatus);

        tvLog = view("", 11, Fonts.light(this), FAINT);
        root.addView(tvLog);

        TextView tvMode = view("وضع التليفزيون: استقبال البث", 11, Fonts.light(this), FAINT);
        tvMode.setGravity(Gravity.CENTER);
        tvMode.setPadding(0, dp(30), 0, 0);
        tvMode.setOnClickListener(v -> startActivity(new Intent(this, ReceiverActivity.class)));
        root.addView(tvMode);

        setContentView(scroll);
        refreshSkip();
    }

    private TextView view(String s, float size, Typeface face, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTypeface(face);
        t.setTextColor(color);
        return t;
    }

    private TextView sectionLabel(String s) {
        TextView t = view(s, 12, Fonts.light(this), FAINT);
        t.setPadding(0, dp(24), 0, dp(10));
        return t;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(drawable(CARD, STROKE, 18));
        l.setPadding(dp(18), dp(18), dp(18), dp(18));
        return l;
    }

    private TextView primary(String s) {
        TextView t = view(s, 16, Fonts.demi(this), 0xFF08120C);
        t.setGravity(Gravity.CENTER);
        t.setBackground(drawable(ACCENT, 0, 16));
        return t;
    }

    private TextView ghost(String s) {
        TextView t = view(s, 13, Fonts.regular(this), TEXT);
        t.setGravity(Gravity.CENTER);
        t.setBackground(drawable(0x00000000, STROKE, 14));
        return t;
    }

    private TextView segment(String s) {
        TextView t = view(s, 14, Fonts.regular(this), MUTED);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private View circle(int iconRes, int sizeDp, Runnable onClick) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(sizeDp / 5);
        iv.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(CARD);
        bg.setStroke(dp(1), STROKE);
        iv.setBackground(bg);
        iv.setOnClickListener(v -> onClick.run());
        return iv;
    }

    private LinearLayout.LayoutParams tight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(40));
        lp.leftMargin = dp(2);
        lp.rightMargin = dp(2);
        return lp;
    }

    private GradientDrawable drawable(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void setPhoneAudio(boolean phone, boolean notifyService) {
        phoneAudio = phone;
        tvAudioTv.setBackground(phone ? drawable(0x00000000, 0, 14) : drawable(0xFF1F2329, 0, 14));
        tvAudioTv.setTextColor(phone ? MUTED : TEXT);
        tvAudioPhone.setBackground(phone ? drawable(0xFF1F2329, 0, 14) : drawable(0x00000000, 0, 14));
        tvAudioPhone.setTextColor(phone ? TEXT : MUTED);
        if (notifyService && svc != null) {
            svc.setAudioMode(phone ? "phone" : "tv");
        }
    }

    private void refreshToggle() {
        if (btnToggle != null) {
            btnToggle.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        }
    }

    private void refreshSkip() {
        boolean hasList = playlistUris.size() > 1;
        boolean canNext = hasList && playlistIndex + 1 < playlistUris.size();
        boolean canPrev = hasList && playlistIndex > 0;
        if (btnNext != null) {
            btnNext.setAlpha(canNext ? 1f : 0.28f);
            btnNext.setEnabled(canNext);
        }
        if (btnPrev != null) {
            btnPrev.setAlpha(canPrev ? 1f : 0.28f);
            btnPrev.setEnabled(canPrev);
        }
    }

    private void openBrowser() {
        startActivityForResult(new Intent(this, BrowserActivity.class), REQ_BROWSER);
    }

    private void pickVideo() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast("مفيش تطبيق بيفتح الملفات");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if ((requestCode == REQ_PICK || requestCode == REQ_BROWSER)
                && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            videoUri = u;
            String given = data.getStringExtra("name");
            videoName = given != null && !given.isEmpty() ? given : nameOf(u);
            tvFile.setText(fileLine());
            tvFile.setTextColor(MUTED);
            if (svc != null) svc.setVideo(videoUri, videoName);

            ArrayList<String> uris = data.getStringArrayListExtra("playlist");
            ArrayList<String> names = data.getStringArrayListExtra("names");
            playlistUris = uris == null ? new ArrayList<>() : uris;
            playlistNames = names == null ? new ArrayList<>() : names;
            playlistIndex = Math.max(0, data.getIntExtra("index", 0));
            refreshSkip();

            if (found.isEmpty()) discover();
        }
    }

    private String fileLine() {
        if (videoUri == null) return "مفيش فيديو مختار";
        long size = 0;
        Cursor c = null;
        try {
            c = getContentResolver().query(videoUri, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst() && !c.isNull(0)) size = c.getLong(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (size <= 0) return videoName;
        long mb = size / (1024 * 1024);
        return videoName + " · " + (mb >= 1024 ? (mb / 1024) + " جيجا" : Math.max(1, mb) + " ميجا");
    }

    private String nameOf(Uri u) {
        ContentResolver cr = getContentResolver();
        Cursor c = null;
        try {
            c = cr.query(u, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String n = c.getString(idx);
                    if (n != null && !n.isEmpty()) return n;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = u.getLastPathSegment();
        return last == null ? "فيديو" : last;
    }

    private void discover() {
        status("بدوّر على الشاشات…", null);
        found.clear();
        adapter.notifyDataSetChanged();
        lvDevices.setVisibility(View.GONE);
        tvDevicesHint.setVisibility(View.VISIBLE);
        tvDevicesHint.setText("بدوّر…");
        new Thread(() -> {
            final List<Renderer> dlna = Ssdp.discover(MainActivity.this, 4000);
            final List<LanDiscovery.Receiver> apps = LanDiscovery.discover(2500);
            final Target previous = selected;
            ui.post(() -> {
                found.clear();
                for (LanDiscovery.Receiver r : apps) {
                    Target t = new Target();
                    t.app = true;
                    t.receiver = r;
                    t.label = r.name;
                    t.sub = "تطبيق وصلة";
                    found.add(t);
                }
                for (Renderer r : dlna) {
                    Target t = new Target();
                    t.app = false;
                    t.renderer = r;
                    t.label = r.friendlyName;
                    t.sub = "DLNA";
                    found.add(t);
                }
                adapter.notifyDataSetChanged();
                if (found.isEmpty()) {
                    tvDevicesHint.setVisibility(View.VISIBLE);
                    tvDevicesHint.setText("مفيش شاشة اتلاقت. اتأكد إن الموبايل والتليفزيون على نفس الواي فاي.");
                    tvTv.setText("لسه بدوّر");
                    status("", null);
                } else {
                    tvDevicesHint.setVisibility(View.GONE);
                    lvDevices.setVisibility(View.VISIBLE);
                    select(keepSelection(previous));
                    status("", null);
                }
            });
        }, "wasla-discover").start();
    }

    /** After a rescan: the same screen stays selected; otherwise the app receiver wins. */
    private Target keepSelection(Target previous) {
        if (previous != null) {
            for (Target t : found) {
                if (previous.app && t.app
                        && previous.receiver.host.equals(t.receiver.host)) return t;
                if (!previous.app && !t.app
                        && previous.renderer.location.equals(t.renderer.location)) return t;
            }
        }
        for (Target t : found) {
            if (t.app) return t;
        }
        return found.get(0);
    }

    private void select(Target t) {
        selected = t;
        tvTv.setText(t.label);
        status("الشاشة: " + (t.app ? "تطبيق وصلة — " : "DLNA — ") + t.label, null);
    }

    private Intent castIntent() {
        Intent i = new Intent(this, CastService.class);
        i.setAction(CastService.ACTION_START);
        if (selected.app) {
            i.putExtra("kind", "app");
            i.putExtra("recvHost", selected.receiver.host);
            i.putExtra("recvPort", selected.receiver.port);
            i.putExtra("tvName", selected.receiver.name);
        } else {
            i.putExtra("kind", "dlna");
            i.putExtra("tvName", selected.renderer.friendlyName);
            i.putExtra("av", selected.renderer.avControl);
            i.putExtra("avType", selected.renderer.avType);
            i.putExtra("rc", selected.renderer.rcControl);
            i.putExtra("rcType", selected.renderer.rcType);
        }
        i.putExtra("mode", phoneAudio ? "phone" : "tv");
        i.putStringArrayListExtra("playlist", playlistUris);
        i.putStringArrayListExtra("names", playlistNames);
        i.putExtra("index", playlistIndex);
        return i;
    }

    private void play() {
        if (videoUri == null) {
            toast("اختار فيديو الأول");
            status("مفيش فيديو مختار — اختار فيديو الأول", null);
            return;
        }
        if (selected == null) {
            toast("اختار شاشة الأول");
            status("مفيش شاشة مختارة — اختار شاشة الأول", null);
            return;
        }
        Intent i = castIntent();
        i.putExtra("uri", videoUri.toString());
        i.putExtra("name", videoName);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        status("ببعت " + videoName + " على " + selected.label + "…", null);
    }

    /** One tap on the app receiver: the route that does not depend on the TV's DLNA at all. */
    private void playOnAppReceiver() {
        if (videoUri == null) {
            toast("اختار فيديو الأول");
            return;
        }
        Target app = null;
        for (Target t : found) {
            if (t.app) {
                app = t;
                break;
            }
        }
        if (app == null) {
            status("مفيش تطبيق وصلة ظاهر على الشبكة — ثبّت الـAPK على التليفزيون وافتحه، وبعدين دوّر تاني.", null);
            return;
        }
        select(app);
        play();
    }

    /** Cast a tiny bundled clip: the quickest way to tell a TV problem from a file problem. */
    private void quickTest() {
        if (selected == null) {
            toast("دوّر على الشاشة واختارها الأول");
            return;
        }
        try {
            java.io.File out = new java.io.File(getCacheDir(), "test.mp4");
            if (!out.exists() || out.length() == 0) {
                java.io.InputStream in = getAssets().open("test.mp4");
                java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
                fos.close();
                in.close();
            }
            Intent i = castIntent();
            i.putStringArrayListExtra("playlist", new ArrayList<String>());
            i.putStringArrayListExtra("names", new ArrayList<String>());
            i.putExtra("index", 0);
            i.putExtra("testPath", out.getAbsolutePath());
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            status("ببعت ملف الاختبار الصغير على " + selected.label + "…", null);
        } catch (Exception e) {
            toast("مش قادر أجهّز ملف الاختبار");
        }
    }

    private void seek(long deltaMs) {
        if (svc == null) {
            toast("استنى ثانية وجرب تاني");
            return;
        }
        svc.seekBy(deltaMs);
    }

    private void volume(int delta) {
        if (svc == null) {
            toast("استنى ثانية وجرب تاني");
            return;
        }
        svc.volumeBy(delta);
    }

    private void nudge(long deltaMs) {
        if (svc == null) {
            toast("استنى ثانية وجرب تاني");
            return;
        }
        svc.nudge(deltaMs);
        tvOffset.setText(offsetText(svc.getOffsetMs()));
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    @Override
    public void onUpdate(String statusText, String logLine) {
        if (statusText != null) tvStatus.setText(statusText);
        if (svc != null) {
            playlistIndex = svc.getIndex();
            refreshSkip();
        }
        if (logLine != null) {
            logBuf.append(logLine).append('\n');
            String[] lines = logBuf.toString().split("\n");
            StringBuilder tail = new StringBuilder();
            int from = Math.max(0, lines.length - 4);
            for (int i = from; i < lines.length; i++) {
                tail.append(lines[i]).append('\n');
            }
            tvLog.setText(tail.toString());
        }
    }

    @Override
    public void onPosition(long positionMs, long durationMs) {
        if (durationMs > 0 && positionMs >= 0) {
            progress.setProgress((int) Math.min(1000, positionMs * 1000 / durationMs));
            tvTimeNow.setText(clock(positionMs));
            tvTimeEnd.setText(clock(durationMs));
        }
    }

    @Override
    public void onPlaying(boolean isPlaying) {
        playing = isPlaying;
        refreshToggle();
    }

    private String clock(long ms) {
        if (ms < 0) ms = 0;
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private void status(String s, String ignored) {
        tvStatus.setText(s);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private String offsetText(long ms) {
        long s = ms / 1000;
        if (s == 0) return "التظبيط التلقائي شغّال · ٠ ثانية";
        return "التظبيط التلقائي شغّال · " + (s > 0 ? "+" : "−") + Math.abs(s) + " ثانية";
    }
}
