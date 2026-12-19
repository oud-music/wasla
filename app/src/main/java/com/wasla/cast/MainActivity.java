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
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements CastService.Listener {

    private static final int REQ_PICK = 41;
    private static final int REQ_NOTIF = 42;

    private final List<Renderer> found = new ArrayList<>();
    private final StringBuilder logBuf = new StringBuilder();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private CastService svc;
    private ArrayAdapter<Renderer> adapter;
    private Uri videoUri;
    private String videoName;
    private Renderer selected;

    private TextView tvFile, tvTv, tvOffset, tvStatus, tvLog;
    private ListView lvDevices;
    private RadioButton rbTv, rbPhone;
    private RadioGroup rgAudio;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            svc = ((CastService.LocalBinder) binder).get();
            if (svc == null) return;
            svc.setListener(MainActivity.this);
            if (videoUri == null && svc.getVideoUri() != null) {
                videoUri = svc.getVideoUri();
                videoName = svc.getVideoName();
                tvFile.setText("الفيديو: " + videoName);
            }
            boolean phone = "phone".equals(svc.getAudioMode());
            rgAudio.check(phone ? rbPhone.getId() : rbTv.getId());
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
        scroll.setBackgroundColor(Color.parseColor("#0E0E0E"));
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(root);

        root.addView(text("وصلة", 30, true, "#FFFFFF"));
        TextView sub = text("الفيديو على التليفزيون، والصوت من التليفزيون ولا من الموبايل", 14, false, "#9A9A9A");
        sub.setPadding(0, dp(4), 0, dp(18));
        root.addView(sub);

        Button pick = button("١ · اختار فيديو");
        pick.setOnClickListener(v -> pickVideo());
        root.addView(pick);

        tvFile = text("مفيش فيديو مختار", 13, false, "#BDBDBD");
        tvFile.setPadding(0, dp(8), 0, dp(18));
        root.addView(tvFile);

        Button find = button("٢ · دوّر على التليفزيون");
        find.setOnClickListener(v -> discover());
        root.addView(find);

        lvDevices = new ListView(this);
        lvDevices.setDivider(null);
        adapter = new ArrayAdapter<Renderer>(this, android.R.layout.simple_list_item_1, found) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView v = (TextView) super.getView(position, convertView, parent);
                v.setTextColor(Color.WHITE);
                v.setTextSize(16);
                v.setPadding(dp(8), dp(12), dp(8), dp(12));
                return v;
            }
        };
        lvDevices.setAdapter(adapter);
        lvDevices.setOnItemClickListener((parent, view, position, id) -> select(found.get(position)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150));
        lp.topMargin = dp(6);
        root.addView(lvDevices, lp);

        tvTv = text("التليفزيون: —", 14, false, "#C8C8C8");
        tvTv.setPadding(0, dp(10), 0, dp(14));
        root.addView(tvTv);

        Button play = button("٣ · شغّل على التليفزيون");
        play.setOnClickListener(v -> play());
        root.addView(play);

        TextView audioLabel = text("الصوت يطلع من:", 14, true, "#FFFFFF");
        audioLabel.setPadding(0, dp(18), 0, dp(6));
        root.addView(audioLabel);

        rgAudio = new RadioGroup(this);
        rgAudio.setOrientation(RadioGroup.VERTICAL);
        rbTv = radio("التليفزيون", true);
        rbPhone = radio("الموبايل (هيدفون)", false);
        rgAudio.addView(rbTv);
        rgAudio.addView(rbPhone);
        root.addView(rgAudio);
        rgAudio.setOnCheckedChangeListener((group, checkedId) -> {
            if (svc == null) return;
            svc.setAudioMode(checkedId == rbPhone.getId() ? "phone" : "tv");
        });

        LinearLayout syncRow = new LinearLayout(this);
        syncRow.setOrientation(LinearLayout.HORIZONTAL);
        syncRow.setPadding(0, dp(16), 0, dp(4));
        Button earlier = button("الصوت بدري −١ ث");
        Button later = button("الصوت متأخر +١ ث");
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(48), 1f);
        half.rightMargin = dp(6);
        syncRow.addView(earlier, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        half2.leftMargin = dp(6);
        syncRow.addView(later, half2);
        root.addView(syncRow);

        earlier.setOnClickListener(v -> {
            if (svc != null) {
                svc.nudge(-1000);
                tvOffset.setText(offsetText(svc.getOffsetMs()));
            } else {
                toast("استنى ثانية وجرب تاني");
            }
        });
        later.setOnClickListener(v -> {
            if (svc != null) {
                svc.nudge(1000);
                tvOffset.setText(offsetText(svc.getOffsetMs()));
            } else {
                toast("استنى ثانية وجرب تاني");
            }
        });

        tvOffset = text("التظبيط: ٠ ثانية", 13, false, "#9A9A9A");
        tvOffset.setPadding(0, dp(8), 0, dp(16));
        root.addView(tvOffset);

        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        Button pause = button("وقف مؤقت");
        Button resume = button("كمّل");
        Button stop = button("اقفل");
        LinearLayout.LayoutParams third = new LinearLayout.LayoutParams(0, dp(48), 1f);
        third.rightMargin = dp(5);
        ctl.addView(pause, third);
        LinearLayout.LayoutParams third2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        third2.leftMargin = dp(5);
        third2.rightMargin = dp(5);
        ctl.addView(resume, third2);
        LinearLayout.LayoutParams third3 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        third3.leftMargin = dp(5);
        ctl.addView(stop, third3);
        root.addView(ctl);

        pause.setOnClickListener(v -> {
            if (svc != null) svc.pauseCast();
        });
        resume.setOnClickListener(v -> {
            if (svc != null) svc.resumeCast();
        });
        stop.setOnClickListener(v -> {
            if (svc != null) svc.stopEverything();
        });

        tvStatus = text("", 15, true, "#5BD08A");
        tvStatus.setPadding(0, dp(20), 0, dp(8));
        root.addView(tvStatus);

        tvLog = text("", 11, false, "#6E6E6E");
        tvLog.setTypeface(Typeface.MONOSPACE);
        root.addView(tvLog);

        setContentView(scroll);
    }

    private TextView text(String s, float size, boolean bold, String color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.parseColor(color));
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor("#1F7A4D"));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        return b;
    }

    private RadioButton radio(String s, boolean checked) {
        RadioButton r = new RadioButton(this);
        r.setText(s);
        r.setTextSize(15);
        r.setTextColor(Color.WHITE);
        r.setChecked(checked);
        r.setId(View.generateViewId());
        r.setPadding(0, dp(6), 0, dp(6));
        return r;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    // ---- actions ----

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
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            videoUri = u;
            videoName = nameOf(u);
            tvFile.setText("الفيديو: " + videoName);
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
        status("بيدوّر على التليفزيون…", null);
        found.clear();
        adapter.notifyDataSetChanged();
        new Thread(() -> {
            final List<Renderer> devices = Ssdp.discover(MainActivity.this, 5000);
            ui.post(() -> {
                found.clear();
                found.addAll(devices);
                adapter.notifyDataSetChanged();
                if (found.isEmpty()) {
                    status("مفيش تليفزيون اتلاقى. اتأكد إن الموبايل والتليفزيون على نفس الواي فاي، وجرب تاني.", null);
                } else {
                    status("اتلاقى " + found.size() + " جهاز، اختار التليفزيون.", null);
                    select(found.get(0));
                }
            });
        }, "wasla-discover").start();
    }

    private void select(Renderer r) {
        selected = r;
        tvTv.setText("التليفزيون: " + r.friendlyName);
    }

    private void play() {
        if (videoUri == null) {
            toast("اختار فيديو الأول");
            return;
        }
        if (selected == null) {
            toast("دوّر على التليفزيون واختاره الأول");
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
        i.putExtra("mode", rbPhone.isChecked() ? "phone" : "tv");
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        status("ببعت الفيديو على " + selected.friendlyName + "…", null);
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
            int from = Math.max(0, lines.length - 6);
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
        if (s == 0) return "التظبيط: ٠ ثانية";
        return "التظبيط: " + (s > 0 ? "+" : "−") + Math.abs(s) + " ثانية";
    }
}
