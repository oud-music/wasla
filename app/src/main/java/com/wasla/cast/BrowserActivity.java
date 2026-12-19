package com.wasla.cast;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The app's own file browser: the phone's video folders (Download, Movies, DCIM,
 * WhatsApp, ...) read from MediaStore, so picking a video never leaves the app.
 */
public class BrowserActivity extends Activity {

    private static final int REQ_SYS = 51;
    private static final int REQ_PERM = 52;

    private static final int BG = 0xFF0B0C0E;
    private static final int CARD = 0xFF14161A;
    private static final int STROKE = 0xFF23262B;
    private static final int TEXT = 0xFFF2F3F5;
    private static final int MUTED = 0xFF9BA0A8;
    private static final int FAINT = 0xFF6A6F77;

    private static final String[] VIDEO_EXT = {
            ".mp4", ".mkv", ".avi", ".mov", ".webm", ".3gp", ".m4v", ".ts",
            ".flv", ".wmv", ".mpg", ".mpeg", ".m2ts", ".mts", ".divx"
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, List<Row>> byFolder = new LinkedHashMap<>();

    private ArrayAdapter<Row> adapter;
    private TextView tvTitle, tvHint;
    private String folderKey = null;
    private int videoCount = 0;

    static class Row {
        String label;
        String sub;
        Uri uri;
        String key;
        boolean isFolder;

        @Override
        public String toString() {
            return label;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        if (!hasPermission()) {
            requestPermissions(permissions(), REQ_PERM);
        } else {
            load();
        }
    }

    private String[] permissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_VIDEO};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean hasPermission() {
        if (Build.VERSION.SDK_INT < 23) return true;
        for (String p : permissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_PERM) {
            if (hasPermission()) {
                load();
            } else {
                tvHint.setText("من غير إذن الفيديوهات مش هقدر أقرا الملفات. تقدر تفتح متصفح النظام تحت.");
                systemPicker();
            }
        }
    }

    // ---- screen ----

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(dp(18), dp(26), dp(18), dp(18));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        ImageView back = new ImageView(this);
        back.setImageResource(android.R.drawable.ic_media_previous);
        back.setAlpha(0.85f);
        back.setPadding(dp(6), dp(6), dp(6), dp(6));
        back.setOnClickListener(v -> onBack());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        backLp.leftMargin = dp(2);
        header.addView(back, backLp);

        tvTitle = view("الفيديوهات", 20, Fonts.demi(this), TEXT);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.rightMargin = dp(10);
        header.addView(tvTitle, titleLp);
        root.addView(header);

        tvHint = view("", 12, Fonts.light(this), FAINT);
        tvHint.setPadding(0, dp(8), 0, dp(12));
        root.addView(tvHint);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setBackgroundColor(Color.TRANSPARENT);
        adapter = new ArrayAdapter<Row>(this, android.R.layout.simple_list_item_1, rows) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row = new LinearLayout(BrowserActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(rowBg());
                row.setPadding(dp(16), dp(13), dp(16), dp(13));
                Row r = getItem(position);
                TextView name = view(r == null ? "" : r.label, 15, Fonts.regular(BrowserActivity.this), TEXT);
                name.setSingleLine(true);
                row.addView(name);
                if (r != null && r.sub != null && !r.sub.isEmpty()) {
                    TextView sub = view(r.sub, 12, Fonts.light(BrowserActivity.this), FAINT);
                    sub.setPadding(0, dp(4), 0, 0);
                    row.addView(sub);
                }
                LinearLayout wrap = new LinearLayout(BrowserActivity.this);
                wrap.setPadding(0, dp(3), 0, dp(3));
                wrap.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return wrap;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, v, position, id) -> {
            Row r = rows.get(position);
            if (r.isFolder) {
                showFolder(r.key);
            } else {
                pick(r);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView sys = view("متصفح النظام", 13, Fonts.regular(this), MUTED);
        sys.setGravity(Gravity.CENTER);
        sys.setBackground(strokeBg());
        sys.setOnClickListener(v -> systemPicker());
        LinearLayout.LayoutParams sysLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        sysLp.topMargin = dp(12);
        root.addView(sys, sysLp);

        setContentView(root);
    }

    private TextView view(String s, float size, android.graphics.Typeface face, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTypeface(face);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable rowBg() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(CARD);
        d.setCornerRadius(dp(16));
        d.setStroke(dp(1), STROKE);
        return d;
    }

    private GradientDrawable strokeBg() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x00000000);
        d.setCornerRadius(dp(14));
        d.setStroke(dp(1), STROKE);
        return d;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void onBack() {
        if (folderKey != null) {
            showFolders();
        } else {
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        onBack();
    }

    // ---- data ----

    private void load() {
        tvHint.setText("بقرا الفيديوهات…");
        new Thread(() -> {
            final Map<String, List<Row>> grouped = new LinkedHashMap<>();
            final int[] total = {0};
            Cursor c = null;
            try {
                Uri collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                String[] proj;
                if (Build.VERSION.SDK_INT >= 29) {
                    proj = new String[]{
                            MediaStore.Video.Media._ID,
                            MediaStore.Video.Media.DISPLAY_NAME,
                            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                            MediaStore.Video.Media.RELATIVE_PATH,
                            MediaStore.Video.Media.SIZE
                    };
                } else {
                    proj = new String[]{
                            MediaStore.Video.Media._ID,
                            MediaStore.Video.Media.DISPLAY_NAME,
                            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                            MediaStore.Video.Media.SIZE
                    };
                }
                c = getContentResolver().query(collection, proj, null, null,
                        MediaStore.Video.Media.DATE_ADDED + " DESC");
                if (c != null) {
                    int idCol = c.getColumnIndex(MediaStore.Video.Media._ID);
                    int nameCol = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME);
                    int bucketCol = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME);
                    int pathCol = Build.VERSION.SDK_INT >= 29
                            ? c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH) : -1;
                    int sizeCol = c.getColumnIndex(MediaStore.Video.Media.SIZE);
                    while (c.moveToNext()) {
                        String name = nameCol >= 0 ? c.getString(nameCol) : null;
                        if (name == null || !isVideo(name)) continue;
                        long id = idCol >= 0 ? c.getLong(idCol) : -1;
                        if (id < 0) continue;
                        String path = pathCol >= 0 ? c.getString(pathCol) : null;
                        String bucket = bucketCol >= 0 ? c.getString(bucketCol) : null;
                        String key = folderKeyOf(path, bucket);
                        Row r = new Row();
                        r.label = name;
                        r.uri = ContentUris.withAppendedId(collection, id);
                        long size = sizeCol >= 0 ? c.getLong(sizeCol) : 0;
                        r.sub = size > 0 ? sizeText(size) : null;
                        r.key = key;
                        List<Row> bucketRows = grouped.get(key);
                        if (bucketRows == null) {
                            bucketRows = new ArrayList<>();
                            grouped.put(key, bucketRows);
                        }
                        bucketRows.add(r);
                        total[0]++;
                    }
                }
            } catch (Exception e) {
                // shown as an empty list with the system browser underneath
            } finally {
                if (c != null) c.close();
            }
            final int count = total[0];
            ui.post(() -> {
                byFolder.clear();
                byFolder.putAll(grouped);
                videoCount = count;
                showFolders();
            });
        }, "wasla-media").start();
    }

    /**
     * The folder name he sees: the top folder (Download, Movies, DCIM, ...) so the list
     * reads like the phone's own storage. Media apps bury their videos under Android/media,
     * and there the last folder is the useful name (WhatsApp Video, Telegram, ...).
     */
    private static String folderKeyOf(String relativePath, String bucket) {
        if (relativePath != null && !relativePath.trim().isEmpty()) {
            String p = relativePath.trim();
            while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
            String[] parts = p.split("/");
            if (parts.length == 0) return "الملفات";
            if (parts.length == 1) return parts[0];
            if ("android".equalsIgnoreCase(parts[0])) return parts[parts.length - 1];
            return parts[0];
        }
        return bucket == null || bucket.trim().isEmpty() ? "الملفات" : bucket.trim();
    }

    private static boolean isVideo(String name) {
        String n = name.toLowerCase(Locale.US);
        for (String ext : VIDEO_EXT) {
            if (n.endsWith(ext)) return true;
        }
        return false;
    }

    private static String sizeText(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1024) return String.format(Locale.US, "%.1f جيجا", mb / 1024.0);
        return String.format(Locale.US, "%.0f ميجا", Math.max(1, mb));
    }

    private void showFolders() {
        folderKey = null;
        rows.clear();
        for (Map.Entry<String, List<Row>> e : byFolder.entrySet()) {
            Row r = new Row();
            r.isFolder = true;
            r.key = e.getKey();
            r.label = e.getKey();
            int n = e.getValue().size();
            r.sub = n + " فيديو";
            rows.add(r);
        }
        tvTitle.setText("الفيديوهات");
        tvHint.setText(videoCount == 0
                ? "مفيش فيديوهات ظاهرة للتطبيق. جرّب متصفح النظام تحت."
                : videoCount + " فيديو في " + byFolder.size() + " مجلد");
        adapter.notifyDataSetChanged();
    }

    private void showFolder(String key) {
        folderKey = key;
        rows.clear();
        List<Row> vids = byFolder.get(key);
        if (vids != null) rows.addAll(vids);
        tvTitle.setText(key);
        tvHint.setText(vids == null ? "" : vids.size() + " فيديو");
        adapter.notifyDataSetChanged();
    }

    private void pick(Row r) {
        Intent out = new Intent();
        out.setData(r.uri);
        out.putExtra("name", r.label);
        List<Row> siblings = byFolder.get(r.key);
        if (siblings != null && siblings.size() > 1) {
            List<Row> sorted = new ArrayList<>(siblings);
            Collections.sort(sorted, (a, b) -> a.label.compareToIgnoreCase(b.label));
            ArrayList<String> uris = new ArrayList<>();
            ArrayList<String> names = new ArrayList<>();
            int index = 0;
            for (int i = 0; i < sorted.size(); i++) {
                Row row = sorted.get(i);
                uris.add(row.uri.toString());
                names.add(row.label);
                if (row == r) index = i;
            }
            out.putStringArrayListExtra("playlist", uris);
            out.putStringArrayListExtra("names", names);
            out.putExtra("index", index);
        }
        setResult(RESULT_OK, out);
        finish();
    }

    private void systemPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_SYS);
        } catch (Exception e) {
            Toast.makeText(this, "مفيش متصفح ملفات على الجهاز", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SYS && resultCode == RESULT_OK && data != null) {
            setResult(RESULT_OK, data);
            finish();
        }
    }
}
