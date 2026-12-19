package com.wasla.cast;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

/** Finds DLNA media renderers on the local network (SSDP M-SEARCH + device description). */
public class Ssdp {

    private static final String TAG = "Wasla";
    public static final String ST_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1";
    private static final String ST_ALL = "ssdp:all";

    public static List<Renderer> discover(Context ctx, int timeoutMs) {
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = wm == null ? null : wm.createMulticastLock("wasla-ssdp");
        if (lock != null) {
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        Map<String, Renderer> found = new LinkedHashMap<>();
        DatagramSocket sock = null;
        try {
            InetAddress group = InetAddress.getByName("239.255.255.250");
            sock = new DatagramSocket();
            sock.setSoTimeout(600);
            long deadline = System.currentTimeMillis() + Math.max(1500, timeoutMs);
            int round = 0;
            while (System.currentTimeMillis() < deadline) {
                if (round < 3) {
                    String st = round == 0 ? ST_RENDERER : (round == 1 ? ST_RENDERER : ST_ALL);
                    byte[] msg = search(st).getBytes("UTF-8");
                    sock.send(new DatagramPacket(msg, msg.length, group, 1900));
                    round++;
                }
                byte[] buf = new byte[8192];
                DatagramPacket in = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(in);
                    String resp = new String(buf, 0, in.getLength(), "UTF-8");
                    String loc = header(resp, "location");
                    if (loc == null || found.containsKey(loc)) continue;
                    Renderer r = load(loc);
                    if (r != null && r.avControl != null) {
                        found.put(loc, r);
                    }
                } catch (SocketTimeoutException ignored) {
                    // keep listening until the deadline
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "ssdp " + e);
        } finally {
            if (sock != null) sock.close();
            if (lock != null && lock.isHeld()) lock.release();
        }
        return new ArrayList<>(found.values());
    }

    private static String search(String st) {
        return "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: 239.255.255.250:1900\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 2\r\n"
                + "ST: " + st + "\r\n"
                + "\r\n";
    }

    private static String header(String resp, String name) {
        for (String line : resp.split("\r\n")) {
            int c = line.indexOf(':');
            if (c <= 0) continue;
            if (line.substring(0, c).trim().toLowerCase(Locale.US).equals(name)) {
                return line.substring(c + 1).trim();
            }
        }
        return null;
    }

    private static Renderer load(String location) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(location).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(4000);
            c.setRequestProperty("Connection", "close");
            InputStream in = c.getInputStream();
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(false);
            Document doc = f.newDocumentBuilder().parse(in);
            in.close();

            Renderer r = new Renderer();
            r.location = location;
            String friendly = text(doc, "friendlyName");
            String model = text(doc, "modelName");
            r.friendlyName = friendly == null || friendly.trim().isEmpty()
                    ? (model == null ? "TV" : model.trim()) : friendly.trim();
            r.modelName = model == null ? "" : model.trim();

            NodeList services = doc.getElementsByTagName("service");
            for (int i = 0; i < services.getLength(); i++) {
                Element s = (Element) services.item(i);
                String type = child(s, "serviceType");
                String ctl = child(s, "controlURL");
                if (type == null || ctl == null) continue;
                String abs = resolve(location, ctl.trim());
                if (type.contains("AVTransport")) {
                    r.avControl = abs;
                    r.avType = type.trim();
                } else if (type.contains("RenderingControl")) {
                    r.rcControl = abs;
                    r.rcType = type.trim();
                } else if (type.contains("ConnectionManager")) {
                    r.cmControl = abs;
                    r.cmType = type.trim();
                }
            }
            return r;
        } catch (Exception e) {
            Log.w(TAG, "desc " + location + " " + e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String text(Document doc, String tag) {
        NodeList l = doc.getElementsByTagName(tag);
        if (l.getLength() == 0) return null;
        Node n = l.item(0);
        return n == null ? null : n.getTextContent();
    }

    private static String child(Element parent, String tag) {
        NodeList l = parent.getElementsByTagName(tag);
        if (l.getLength() == 0) return null;
        Node n = l.item(0);
        return n == null ? null : n.getTextContent();
    }

    private static String resolve(String base, String path) throws Exception {
        if (path.startsWith("http://") || path.startsWith("https://")) return path;
        URL b = new URL(base);
        if (path.startsWith("/")) {
            return b.getProtocol() + "://" + b.getHost() + (b.getPort() > 0 ? ":" + b.getPort() : "") + path;
        }
        String dir = b.getPath();
        int slash = dir.lastIndexOf('/');
        dir = slash >= 0 ? dir.substring(0, slash + 1) : "/";
        return b.getProtocol() + "://" + b.getHost() + (b.getPort() > 0 ? ":" + b.getPort() : "") + dir + path;
    }
}
