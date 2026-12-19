package com.wasla.cast;

import android.util.Log;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Finds phones or TVs running Wasla in receiver mode on the same Wi-Fi (UDP broadcast). */
public class LanDiscovery {

    public static final int DISCOVERY_PORT = 8798;
    public static final int CONTROL_PORT = 8799;
    public static final int DATA_PORT = 8800;
    private static final String TAG = "Wasla";

    public static class Receiver {
        public String name = "شاشة";
        public String host;
        public int port = CONTROL_PORT;
    }

    public static List<Receiver> discover(int timeoutMs) {
        final List<Receiver> out = new ArrayList<>();
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setBroadcast(true);
            sock.setSoTimeout(350);
            byte[] msg = "WASLA?1".getBytes("UTF-8");
            List<InetAddress> targets = new ArrayList<>();
            try {
                targets.add(InetAddress.getByName("255.255.255.255"));
                for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        if (ia.getBroadcast() != null) targets.add(ia.getBroadcast());
                    }
                }
            } catch (Exception ignored) {
            }
            long end = System.currentTimeMillis() + Math.max(1200, timeoutMs);
            int rounds = 0;
            while (System.currentTimeMillis() < end) {
                if (rounds < 3) {
                    for (InetAddress t : targets) {
                        try {
                            sock.send(new DatagramPacket(msg, msg.length, t, DISCOVERY_PORT));
                        } catch (Exception ignored) {
                        }
                    }
                    rounds++;
                }
                byte[] buf = new byte[2048];
                DatagramPacket in = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(in);
                    String resp = new String(buf, 0, in.getLength(), "UTF-8");
                    if (!resp.startsWith("WASLA!1")) continue;
                    JSONObject o = new JSONObject(resp.substring(7).trim());
                    Receiver r = new Receiver();
                    r.name = o.optString("name", "شاشة");
                    r.host = in.getAddress().getHostAddress();
                    r.port = o.optInt("port", CONTROL_PORT);
                    boolean dup = false;
                    for (Receiver e : out) {
                        if (e.host.equals(r.host) && e.port == r.port) dup = true;
                    }
                    if (!dup) out.add(r);
                } catch (SocketTimeoutException ignored) {
                    // keep listening until the deadline
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "lan discovery " + e);
        } finally {
            if (sock != null) sock.close();
        }
        return out;
    }
}
