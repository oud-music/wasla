package com.wasla.cast;

import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * The phone's side of the link to a TV running Wasla in receiver mode: newline
 * JSON commands out, a status line (position, duration, playing) back every 500 ms.
 */
public class AppLink {

    public interface Listener {
        void onStatus(long positionMs, long durationMs, boolean playing);

        void onClosed(String reason);

        void onNeedPush();
    }

    private static final String TAG = "Wasla";
    private Socket socket;
    private Writer out;
    private Thread reader;
    private volatile boolean open = false;
    private Listener listener;

    public void setListener(Listener l) {
        listener = l;
    }

    public boolean connect(String host, int port) {
        close();
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 4000);
            s.setTcpNoDelay(true);
            socket = s;
            out = new OutputStreamWriter(s.getOutputStream(), "UTF-8");
            open = true;
            reader = new Thread(() -> {
                try {
                    BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                    String line;
                    while (open && (line = in.readLine()) != null) {
                        if (line.trim().isEmpty()) continue;
                        try {
                            JSONObject o = new JSONObject(line);
                            if ("push".equals(o.optString("need", ""))) {
                                Listener l = listener;
                                if (l != null) l.onNeedPush();
                                continue;
                            }
                            if (o.has("pos")) {
                                Listener l = listener;
                                if (l != null) {
                                    l.onStatus(o.optLong("pos", -1), o.optLong("dur", -1),
                                            o.optBoolean("playing", false));
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "link read " + e);
                } finally {
                    boolean wasOpen = open;
                    open = false;
                    Listener l = listener;
                    if (wasOpen && l != null) l.onClosed("اتقفل الاتصال بالشاشة");
                }
            }, "wasla-link-read");
            reader.setDaemon(true);
            reader.start();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "link connect " + e);
            close();
            return false;
        }
    }

    public synchronized void send(JSONObject command) {
        if (!open || out == null) return;
        try {
            out.write(command.toString());
            out.write("\n");
            out.flush();
        } catch (Exception e) {
            Log.w(TAG, "link send " + e);
        }
    }

    public boolean isOpen() {
        return open;
    }

    public synchronized void close() {
        open = false;
        try {
            if (out != null) out.close();
        } catch (Exception ignored) {
        }
        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {
        }
        socket = null;
        out = null;
    }
}
