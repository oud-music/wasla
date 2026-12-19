package com.wasla.cast;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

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

    private final List<Renderer> found = new ArrayList<>();
    private final StringBuilder logBuf = new StringBuilder();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private CastService svc;
    private ArrayAdapter<Renderer> adapter;
    private Uri videoUri;
    private String videoName;
    private Renderer selected;
    private boolean phoneAudio = false;

    private TextView tvFile, tvTv, tvOffset, tvStatus, tvLog, tvDevicesHint, tvAudioTv, tvAudioPhone;
    private ListView lvDevices;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            svc = ((CastService.LocalBinder) binder).get();
            if (svc == null) return;
            svc.setListener(MainActivity.this);
            if (videoUri == null && svc.getVideoUri() != null) {
                videoUri = svc.getVideoUri();
                videoName = svc.getVideoName();
                tvFile.setText(videoName);
                tvFile.setTextColor(TEXT);
            }
            setPhoneAudio("phone".equals(svc.getAudioMode()), false);
            tvOffset.setText(offsetText(svc.getOffsetMs()));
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
        askNotifications();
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

    // ---- screen ----

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(36), dp(22), dp(36));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(root);

        TextView title = view("وصلة", 27, Fonts.bold(this), TEXT);
        root.addView(title);
        TextView sub = view("الفيديو على التليفزيون، والصوت من التليفزيون ولا من الموبايل", 13, Fonts.light(this), MUTED);
        sub.setPadding(0, dp(8), 0, dp(30));
        root.addView(sub);

        // 1 - the file
        root.addView(sectionLabel("الفيديو"));
        LinearLayout fileCard = card();
        fileCard.setOnClickListener(v -> openBrowser());
        TextView fileLabel = view("اختار فيديو من الموبايل", 15, Fonts.demi(this), TEXT);
        fileCard.addView(fileLabel);
        tvFile = view("مفيش فيديو مختار", 13, Fonts.regular(this), FAINT);
        tvFile.setPadding(0, dp(6), 0, 0);
        fileCard.addView(tvFile);
        root.addView(fileCard);

        // 2 - the TV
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
        adapter = new ArrayAdapter<Renderer>(this, android.R.layout.simple_list_item_1, found) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView v = (TextView) super.getView(position, convertView, parent);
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

        // 3 - where the sound comes from
        root.addView(sectionLabel("الصوت من"));
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(drawable(CARD, STROKE, 18));
        seg.setPadding(dp(5), dp(5), dp(5), dp(5));
        tvAudioTv = segment("التليفزيون");
        tvAudioPhone = segment("الموبايل (هيدفون)");
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        seg.addView(tvAudioTv, segLp);
        LinearLayout.LayoutParams segLp2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        seg.addView(tvAudioPhone, segLp2);
        tvAudioTv.setOnClickListener(v -> setPhoneAudio(false, true));
        tvAudioPhone.setOnClickListener(v -> setPhoneAudio(true, true));
        root.addView(seg);

        // 4 - sync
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

        // primary action
        TextView play = primary("شغّل على التليفزيون");
        play.setOnClickListener(v -> play());
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        playLp.topMargin = dp(28);
        root.addView(play, playLp);

        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER);
        seekRow.setPadding(0, dp(10), 0, dp(2));

        LinearLayout backCol = new LinearLayout(this);
        backCol.setOrientation(LinearLayout.VERTICAL);
        backCol.setGravity(Gravity.CENTER);
        backCol.addView(circle(R.drawable.ic_rewind, 58, () -> seek(-30000)),
                new LinearLayout.LayoutParams(dp(58), dp(58)));
        TextView backCap = view("٣٠ ثانية", 11, Fonts.light(this), MUTED);
        backCap.setGravity(Gravity.CENTER);
        backCap.setPadding(0, dp(9), 0, 0);
        backCol.addView(backCap);

        LinearLayout fwdCol = new LinearLayout(this);
        fwdCol.setOrientation(LinearLayout.VERTICAL);
        fwdCol.setGravity(Gravity.CENTER);
        fwdCol.addView(circle(R.drawable.ic_forward, 58, () -> seek(3000)),
                new LinearLayout.LayoutParams(dp(58), dp(58)));
        TextView fwdCap = view("٣ ثواني", 11, Fonts.light(this), MUTED);
        fwdCap.setGravity(Gravity.CENTER);
        fwdCap.setPadding(0, dp(9), 0, 0);
        fwdCol.addView(fwdCap);

        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        seekLp.leftMargin = dp(24);
        seekLp.rightMargin = dp(24);
        seekRow.addView(backCol, seekLp);
        LinearLayout.LayoutParams seekLp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        seekLp2.leftMargin = dp(24);
        seekLp2.rightMargin = dp(24);
        seekRow.addView(fwdCol, seekLp2);
        root.addView(seekRow);

        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER);
        transport.setPadding(0, dp(20), 0, 0);
        transport.addView(circle(R.drawable.ic_pause, 50, () -> {
            if (svc != null) svc.pauseCast();
        }), circleLp());
        transport.addView(circle(R.drawable.ic_play, 50, () -> {
            if (svc != null) svc.resumeCast();
        }), circleLp());
        transport.addView(circle(R.drawable.ic_stop, 50, () -> {
            if (svc != null) svc.stopEverything();
        }), circleLp());
        root.addView(transport);

        tvStatus = view("", 13, Fonts.regular(this), ACCENT);
        tvStatus.setPadding(0, dp(26), 0, dp(6));
        root.addView(tvStatus);

        tvLog = view("", 11, Fonts.light(this), FAINT);
        root.addView(tvLog);

        setContentView(scroll);
    }

    private View circle(int iconRes, int sizeDp, Runnable onClick) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(sizeDp / 4);
        iv.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(CARD);
        bg.setStroke(dp(1), STROKE);
        iv.setBackground(bg);
        iv.setOnClickListener(v -> onClick.run());
        return iv;
    }

    private LinearLayout.LayoutParams circleLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(50), dp(50));
        lp.leftMargin = dp(11);
        lp.rightMargin = dp(11);
        return lp;
    }

    private void seek(long deltaMs) {
        if (svc == null) {
            toast("استنى ثانية وجرب تاني");
            return;
        }
        svc.seekBy(deltaMs);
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
        t.setPadding(0, dp(26), 0, dp(10));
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
        t.setOnClickListener(v -> {
        });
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

    // ---- actions ----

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
            tvFile.setText(videoName);
            tvFile.setTextColor(MUTED);
            if (found.isEmpty()) discover();
        }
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
        status("بدوّر على التليفزيون…", null);
        found.clear();
        adapter.notifyDataSetChanged();
        lvDevices.setVisibility(View.GONE);
        tvDevicesHint.setVisibility(View.VISIBLE);
        tvDevicesHint.setText("بدوّر…");
        new Thread(() -> {
            final List<Renderer> devices = Ssdp.discover(MainActivity.this, 5000);
            ui.post(() -> {
                found.clear();
                found.addAll(devices);
                adapter.notifyDataSetChanged();
                if (found.isEmpty()) {
                    tvDevicesHint.setVisibility(View.VISIBLE);
                    tvDevicesHint.setText("مفيش تليفزيون اتلاقى. اتأكد إن الموبايل والتليفزيون على نفس الواي فاي.");
                    tvTv.setText("لسه بدوّر");
                    status("", null);
                } else {
                    tvDevicesHint.setVisibility(View.GONE);
                    lvDevices.setVisibility(View.VISIBLE);
                    select(found.get(0));
                    status("", null);
                }
            });
        }, "wasla-discover").start();
    }

    private void select(Renderer r) {
        selected = r;
        tvTv.setText(r.friendlyName);
    }

    private void play() {
        if (videoUri == null) {
            toast("اختار فيديو الأول");
            return;
        }
        if (selected == null) {
            toast("دوّر على التليفزيون الأول");
            return;
        }
        Intent i = new Intent(this, CastService.class);
        i.setAction(CastService.ACTION_START);
        i.putExtra("uri", videoUri.toString());
        i.putExtra("name", videoName);
        i.putExtra("tvName", selected.friendlyName);
        i.putExtra("av", selected.avControl);
        i.putExtra("avType", selected.avType);
        i.putExtra("rc", selected.rcControl);
        i.putExtra("rcType", selected.rcType);
        i.putExtra("mode", phoneAudio ? "phone" : "tv");
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        status("ببعت الفيديو على " + selected.friendlyName + "…", null);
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

    // ---- status ----

    @Override
    public void onUpdate(String statusText, String logLine) {
        if (statusText != null) tvStatus.setText(statusText);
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
