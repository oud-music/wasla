package com.wasla.cast;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Serves the chosen video file to the TV over plain HTTP with full Range support.
 * Range handling is what keeps a renderer from stalling or restarting every minute.
 */
public class HttpFileServer {

    private static final String TAG = "Wasla";
    private static final int BASE_PORT = 8790;
    private static final int MAX_CONNECTIONS = 8;

    private final ContentResolver cr;
    private final Context ctx;
    private volatile Uri uri;
    private volatile String mime;
    private volatile long length;

    private ServerSocket server;
    private Thread acceptThread;
    private volatile boolean running = false;
    private volatile RequestLog requestLog;
    private final java.util.concurrent.atomic.AtomicLong served = new java.util.concurrent.atomic.AtomicLong();
    private int port = -1;
    private final AtomicInteger active = new AtomicInteger(0);

    public interface RequestLog {
        void onRequest(String summary, long bytes);
    }

    public void setRequestLog(RequestLog l) {
        requestLog = l;
    }

    public long getServedBytes() {
        return served.get();
    }

    public String getMime() {
        return mime;
    }

    public HttpFileServer(Context ctx, Uri uri) throws IOException {
        this.ctx = ctx.getApplicationContext();
        this.cr = this.ctx.getContentResolver();
        setFile(uri);
    }

    /** Point the same server (same port, same URL shape) at another file. */
    public synchronized void setFile(Uri newUri) throws IOException {
        String type = cr.getType(newUri);
        if (type == null || !type.startsWith("video/")) {
            type = guess(newUri.getLastPathSegment());
        }
        long size = sizeOf(newUri);
        if (size <= 0) {
            throw new IOException("مش قادر أقرا حجم الفيديو");
        }
        this.uri = newUri;
        this.mime = type == null ? "video/mp4" : type;
        this.length = size;
    }

    private long sizeOf(Uri u) {
        ParcelFileDescriptor pfd = null;
        try {
            pfd = cr.openFileDescriptor(u, "r");
            if (pfd == null) return -1;
            long s = pfd.getStatSize();
            if (s > 0) return s;
            return -1;
        } catch (Exception e) {
            return -1;
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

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

    public int getPort() {
        return port;
    }

    public long getLength() {
        return length;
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
                if (active.get() >= MAX_CONNECTIONS) {
                    try {
                        s.close();
                    } catch (IOException ignored) {
                    }
                    continue;
                }
                active.incrementAndGet();
                Thread t = new Thread(() -> {
                    try {
                        handle(s);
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

    private void handle(Socket s) {
        try {
            s.setSoTimeout(20000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String head = readHead(in);
            if (head == null) {
                s.close();
                return;
            }
            String[] lines = head.split("\r\n");
            String method = lines.length > 0 ? lines[0].trim() : "GET";
            long start = 0;
            long end = length - 1;
            boolean partial = false;
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c <= 0) continue;
                String k = lines[i].substring(0, c).trim().toLowerCase(Locale.US);
                String v = lines[i].substring(c + 1).trim();
                if (k.equals("range")) {
                    long[] r = parseRange(v);
                    if (r == null) {
                        writeSimple(s, "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                + "Content-Range: bytes */" + length + "\r\n"
                                + "Content-Length: 0\r\nConnection: close\r\n\r\n");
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
                        .append("/").append(length).append("\r\n");
            }
            h.append("transferMode.dlna.org: Streaming\r\n");
            h.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;"
                    + "DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes("UTF-8"));

            RequestLog rl = requestLog;
            if (rl != null) {
                rl.onRequest(method + (partial ? " range " + start + "-" + end : " full") + " " + len, 0);
            }
            if (!method.toUpperCase(Locale.US).startsWith("HEAD")) {
                ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r");
                if (pfd == null) throw new IOException("can't open video");
                FileInputStream fis = new FileInputStream(pfd.getFileDescriptor());
                try {
                    long skipped = 0;
                    while (skipped < start) {
                        long n = fis.skip(start - skipped);
                        if (n <= 0) {
                            if (fis.read() < 0) break;
                            n = 1;
                        }
                        skipped += n;
                    }
                    byte[] buf = new byte[64 * 1024];
                    long remaining = len;
                    while (remaining > 0 && running) {
                        int r = fis.read(buf, 0, (int) Math.min(buf.length, remaining));
                        if (r < 0) break;
                        out.write(buf, 0, r);
                        remaining -= r;
                    }
                    served.addAndGet(len - remaining);
                } finally {
                    try {
                        fis.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        pfd.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            out.flush();
            s.close();
        } catch (Exception e) {
            Log.w(TAG, "http " + e);
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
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

    private String readHead(InputStream in) throws IOException {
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

    /** "bytes=start-end" / "bytes=start-" / "bytes=-suffix" into {start,end}. Null when unsatisfiable. */
    private long[] parseRange(String value) {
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
                long start = Math.max(0, length - suffix);
                return new long[]{start, length - 1};
            }
            long start = Long.parseLong(a);
            long end = b.isEmpty() ? length - 1 : Long.parseLong(b);
            if (start >= length) return null;
            if (end >= length) end = length - 1;
            if (end < start) return null;
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String guess(String name) {
        if (name == null) return "video/mp4";
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".mp4") || n.endsWith(".m4v")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".ts")) return "video/mp2t";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".flv")) return "video/x-flv";
        return "video/mp4";
    }
}
