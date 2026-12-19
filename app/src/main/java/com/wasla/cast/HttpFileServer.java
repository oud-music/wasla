package com.wasla.cast;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Serves the chosen video to the TV over plain HTTP with full Range support.
 * The file is opened through the ContentResolver every request, so a content://
 * URI from the system picker works exactly like a real file path.
 */
public class HttpFileServer {

    public interface RequestLog {
        void onRequest(String summary, long bytes);
    }

    private static final String TAG = "Wasla";
    private static final int BASE_PORT = 8790;
    private static final int MAX_CONNECTIONS = 8;

    private final ContentResolver cr;
    private volatile Uri uri;
    private volatile String mime;
    private volatile String displayName;
    private volatile long length;

    private ServerSocket server;
    private Thread acceptThread;
    private volatile boolean running = false;
    private int port = -1;
    private final AtomicInteger active = new AtomicInteger(0);
    private volatile RequestLog requestLog;
    private final AtomicLong served = new AtomicLong();
    private final AtomicLong accepted = new AtomicLong();

    public HttpFileServer(Context ctx, Uri uri) throws IOException {
        this.cr = ctx.getApplicationContext().getContentResolver();
        setFile(uri);
    }

    /** Point the same server (same port, same URL) at another file. */
    public synchronized void setFile(Uri newUri) throws IOException {
        this.uri = newUri;
        this.displayName = queryName(newUri);
        this.mime = queryMime(newUri);
        this.length = querySize(newUri);
        if (length <= 0) {
            throw new IOException("حجم الفيديو مش معروف للتطبيق");
        }
    }

    public long getLength() {
        return length;
    }

    public String getMime() {
        return mime;
    }

    public String getDisplayName() {
        return displayName;
    }

    public long getServedBytes() {
        return served.get();
    }

    public void setRequestLog(RequestLog l) {
        requestLog = l;
    }

    /** A plain ASCII path with no encoding at all: /v/1.mp4 */
    public String getUrlPath() {
        String ext = extensionOf(displayName);
        if (ext == null) ext = extensionForMime(mime);
        return "/v/1." + ext;
    }

    // ---- file facts ----

    private String queryName(Uri u) {
        Cursor c = null;
        try {
            c = cr.query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = u.getLastPathSegment();
        return last == null ? "video" : last;
    }

    private String queryMime(Uri u) {
        String type = null;
        try {
            type = cr.getType(u);
        } catch (Exception ignored) {
        }
        if (type == null || !type.startsWith("video/") || type.contains("octet-stream")) {
            String guessed = mimeForName(displayName);
            if (guessed != null) type = guessed;
        }
        return type == null ? "video/mp4" : type;
    }

    /** Size from the provider's own columns first, then the file descriptor. */
    private long querySize(Uri u) {
        Cursor c = null;
        try {
            c = cr.query(u, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                long s = c.getLong(0);
                if (s > 0) return s;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        ParcelFileDescriptor pfd = null;
        try {
            pfd = cr.openFileDescriptor(u, "r");
            if (pfd != null && pfd.getStatSize() > 0) return pfd.getStatSize();
        } catch (Exception ignored) {
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (IOException ignored) {
                }
            }
        }
        return -1;
    }

    private static String extensionOf(String name) {
        if (name == null) return null;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return null;
        String ext = name.substring(dot + 1).toLowerCase(Locale.US);
        return ext.matches("[a-z0-9]{1,5}") ? ext : null;
    }

    private static String extensionForMime(String m) {
        String t = m == null ? "" : m.toLowerCase(Locale.US);
        if (t.contains("matroska")) return "mkv";
        if (t.contains("webm")) return "webm";
        if (t.contains("x-msvideo")) return "avi";
        if (t.contains("quicktime")) return "mov";
        if (t.contains("mp2t")) return "ts";
        if (t.contains("3gpp")) return "3gp";
        if (t.contains("x-flv")) return "flv";
        if (t.contains("mpeg")) return "mpg";
        return "mp4";
    }

    private static String mimeForName(String name) {
        String ext = extensionOf(name);
        if (ext == null) return null;
        switch (ext) {
            case "mkv":
                return "video/x-matroska";
            case "webm":
                return "video/webm";
            case "avi":
                return "video/x-msvideo";
            case "mov":
                return "video/quicktime";
            case "ts":
                return "video/mp2t";
            case "3gp":
                return "video/3gpp";
            case "flv":
                return "video/x-flv";
            case "mpg":
            case "mpeg":
                return "video/mpeg";
            case "m4v":
            case "mp4":
                return "video/mp4";
            default:
                return null;
        }
    }

    // ---- server ----

    public synchronized int start() throws IOException {
        if (running) return port;
        server = new ServerSocket();
        server.setReuseAddress(true);
        IOException last = null;
        for (int p = BASE_PORT; p < BASE_PORT + 40; p++) {
            try {
                server.bind(new InetSocketAddress(p), 20);
                port = p;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (port < 0) {
            throw last != null ? last : new IOException("مفيش بورت فاضي");
        }
        running = true;
        acceptThread = new Thread(this::acceptLoop, "wasla-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return port;
    }

    public String listenAddress() {
        return "0.0.0.0:" + port;
    }

    public long getAcceptedCount() {
        return accepted.get();
    }

    public synchronized void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
        port = -1;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                long n = accepted.incrementAndGet();
                RequestLog rl = requestLog;
                if (rl != null) {
                    rl.onRequest("اتصال TCP #" + n + " من " + s.getInetAddress().getHostAddress(), 0);
                }
                if (active.get() >= MAX_CONNECTIONS) {
                    try {
                        s.close();
                    } catch (IOException ignored) {
                    }
                    continue;
                }
                active.incrementAndGet();
                final long connNo = n;
                Thread t = new Thread(() -> {
                    try {
                        handle(s, connNo);
                    } finally {
                        active.decrementAndGet();
                    }
                }, "wasla-http-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running) Log.w(TAG, "accept " + e);
            }
        }
    }

    private void handle(Socket s, long connNo) {
        try {
            s.setSoTimeout(5000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            String head = readHead(in, raw);
            if (head == null) {
                logRequest("اتصال #" + connNo + " من " + s.getInetAddress().getHostAddress()
                        + " اتقفل بدون أي بايت", 0);
                s.close();
                return;
            }
            logRequest("اتصال #" + connNo + " أول " + Math.min(300, raw.size()) + " بايت: "
                    + preview(raw.toByteArray()), 0);
            String[] lines = head.split("\r\n");
            String method = lines.length > 0 ? lines[0].trim() : "GET";
            String path = "/";
            if (lines.length > 0 && lines[0].contains(" ")) {
                String[] bits = lines[0].split(" ");
                if (bits.length > 1) path = bits[1];
            }
            long total = length;
            long start = 0;
            long end = total - 1;
            boolean partial = false;
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c <= 0) continue;
                String k = lines[i].substring(0, c).trim().toLowerCase(Locale.US);
                String v = lines[i].substring(c + 1).trim();
                if (k.equals("range")) {
                    long[] r = parseRange(v, total);
                    if (r == null) {
                        writeSimple(s, "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                + "Content-Range: bytes */" + total + "\r\n"
                                + "Content-Length: 0\r\nConnection: close\r\n\r\n");
                        logRequest(method + " " + path + " → 416", 0);
                        return;
                    }
                    start = r[0];
                    end = r[1];
                    partial = true;
                }
            }
            long len = end - start + 1;
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);
            StringBuilder h = new StringBuilder();
            h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            h.append("Content-Type: ").append(mime).append("\r\n");
            h.append("Content-Length: ").append(len).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            if (partial) {
                h.append("Content-Range: bytes ").append(start).append("-").append(end)
                        .append("/").append(total).append("\r\n");
            }
            h.append("Content-Disposition: attachment; filename=\"video.")
                    .append(extensionForMime(mime)).append("\"\r\n");
            h.append("transferMode.dlna.org: Streaming\r\n");
            h.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;"
                    + "DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes("UTF-8"));

            long written = 0;
            if (!method.toUpperCase(Locale.US).startsWith("HEAD")) {
                InputStream file = null;
                try {
                    file = cr.openInputStream(uri);
                    if (file == null) throw new IOException("can't open the video");
                    long skipped = 0;
                    while (skipped < start) {
                        long n = file.skip(start - skipped);
                        if (n <= 0) {
                            if (file.read() < 0) break;
                            n = 1;
                        }
                        skipped += n;
                    }
                    byte[] buf = new byte[64 * 1024];
                    long remaining = len;
                    while (remaining > 0 && running) {
                        int r = file.read(buf, 0, (int) Math.min(buf.length, remaining));
                        if (r < 0) break;
                        out.write(buf, 0, r);
                        remaining -= r;
                        written += r;
                    }
                } finally {
                    if (file != null) {
                        try {
                            file.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            served.addAndGet(written);
            out.flush();
            s.close();
            logRequest(method + " " + path + " → " + (partial ? "206" : "200") + " "
                    + (written / (1024 * 1024)) + " ميجا", written);
        } catch (java.net.SocketTimeoutException e) {
            logRequest("اتصال #" + connNo + ": مفيش أي بيانات خلال ٥ ثواني", 0);
            try {
                s.close();
            } catch (IOException ignored) {
            }
        } catch (Exception e) {
            Log.w(TAG, "http " + e);
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void logRequest(String line, long bytes) {
        RequestLog rl = requestLog;
        if (rl != null) rl.onRequest(line, bytes);
    }

    private void writeSimple(Socket s, String resp) {
        try {
            OutputStream out = s.getOutputStream();
            out.write(resp.getBytes("UTF-8"));
            out.flush();
            s.close();
        } catch (IOException ignored) {
        }
    }

    private String readHead(InputStream in, ByteArrayOutputStream raw) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int prev = -1;
        int b;
        while ((b = in.read()) >= 0) {
            bos.write(b);
            if (raw.size() < 512) raw.write(b);
            if (prev == '\n' && b == '\n') break;
            if (bos.size() > 16384) break;
            prev = b;
        }
        if (bos.size() == 0) return null;
        return new String(bos.toByteArray(), "UTF-8");
    }

    /** Text when it looks like text, hex otherwise. */
    private static String preview(byte[] data) {
        int n = Math.min(data.length, 300);
        boolean text = true;
        for (int i = 0; i < n; i++) {
            int c = data[i] & 0xff;
            if (c != 9 && c != 10 && c != 13 && (c < 32 || c > 126)) {
                text = false;
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        if (text) {
            for (int i = 0; i < n; i++) sb.append((char) (data[i] & 0xff));
            return sb.toString().replace("\r", "\\r").replace("\n", "\\n");
        }
        int hex = Math.min(data.length, 120);
        for (int i = 0; i < hex; i++) {
            sb.append(String.format("%02x", data[i] & 0xff));
            if (i % 2 == 1) sb.append(' ');
        }
        return "hex " + sb;
    }

    /** "bytes=start-end" / "bytes=start-" / "bytes=-suffix" into {start,end}. Null when unsatisfiable. */
    private long[] parseRange(String value, long total) {
        String v = value.trim().toLowerCase(Locale.US);
        if (!v.startsWith("bytes=")) return null;
        v = v.substring(6).trim();
        int comma = v.indexOf(',');
        if (comma > 0) v = v.substring(0, comma);
        int dash = v.indexOf('-');
        if (dash < 0) return null;
        String a = v.substring(0, dash).trim();
        String b = v.substring(dash + 1).trim();
        try {
            if (a.isEmpty()) {
                long suffix = Long.parseLong(b);
                if (suffix <= 0) return null;
                long start = Math.max(0, total - suffix);
                return new long[]{start, total - 1};
            }
            long start = Long.parseLong(a);
            long end = b.isEmpty() ? total - 1 : Long.parseLong(b);
            if (start >= total) return null;
            if (end >= total) end = total - 1;
            if (end < start) return null;
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
