package com.wasla.cast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Minimal UPnP control point: AVTransport and RenderingControl over SOAP. */
public class Soap {

    private static final int CONNECT_TIMEOUT = 3500;
    private static final int READ_TIMEOUT = 6000;

    public static String call(String controlUrl, String serviceType, String action, String args) throws IOException {
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body><u:" + action + " xmlns:u=\"" + serviceType + "\">"
                + args
                + "</u:" + action + "></s:Body></s:Envelope>";
        HttpURLConnection c = (HttpURLConnection) new URL(controlUrl).openConnection();
        try {
            c.setConnectTimeout(CONNECT_TIMEOUT);
            c.setReadTimeout(READ_TIMEOUT);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPACTION", "\"" + serviceType + "#" + action + "\"");
            c.setRequestProperty("Connection", "close");
            byte[] out = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(out.length);
            OutputStream os = c.getOutputStream();
            os.write(out);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String resp = read(is);
            if (code >= 400) {
                throw new IOException("HTTP " + code + " " + shorten(resp));
            }
            return resp;
        } finally {
            c.disconnect();
        }
    }

    // ---- AVTransport ----

    public static void setUri(Renderer r, String uri) throws IOException {
        call(r.avControl, r.avType, "SetAVTransportURI",
                "<InstanceID>0</InstanceID>"
                        + "<CurrentURI>" + esc(uri) + "</CurrentURI>"
                        + "<CurrentURIMetaData></CurrentURIMetaData>");
    }

    /** Same as setUri but with DIDL-Lite metadata; some renderers only start with it. */
    public static void setUriWithMeta(Renderer r, String uri, String mime, String title) throws IOException {
        String didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>" + esc(title) + "</dc:title>"
                + "<upnp:class>object.item.videoItem</upnp:class>"
                + "<res protocolInfo=\"http-get:*:" + mime + ":*\">" + esc(uri) + "</res>"
                + "</item></DIDL-Lite>";
        call(r.avControl, r.avType, "SetAVTransportURI",
                "<InstanceID>0</InstanceID>"
                        + "<CurrentURI>" + esc(uri) + "</CurrentURI>"
                        + "<CurrentURIMetaData>" + esc(didl) + "</CurrentURIMetaData>");
    }

    /** Metadata with a wildcard protocolInfo, for renderers that reject the specific one. */
    public static void setUriWithMetaAny(Renderer r, String uri, String title) throws IOException {
        String didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>" + esc(title) + "</dc:title>"
                + "<upnp:class>object.item.videoItem</upnp:class>"
                + "<res protocolInfo=\"http-get:*:*:*\">" + esc(uri) + "</res>"
                + "</item></DIDL-Lite>";
        call(r.avControl, r.avType, "SetAVTransportURI",
                "<InstanceID>0</InstanceID>"
                        + "<CurrentURI>" + esc(uri) + "</CurrentURI>"
                        + "<CurrentURIMetaData>" + esc(didl) + "</CurrentURIMetaData>");
    }

    /** Metadata naming a DLNA profile, for renderers that only accept a known PN. */
    public static void setUriWithMetaPn(Renderer r, String uri, String mime, String pn, String title)
            throws IOException {
        String protocolInfo = "http-get:*:" + mime + ":DLNA.ORG_PN=" + pn + ";DLNA.ORG_OP=01;DLNA.ORG_CI=0";
        String didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>" + esc(title) + "</dc:title>"
                + "<upnp:class>object.item.videoItem</upnp:class>"
                + "<res protocolInfo=\"" + esc(protocolInfo) + "\">" + esc(uri) + "</res>"
                + "</item></DIDL-Lite>";
        call(r.avControl, r.avType, "SetAVTransportURI",
                "<InstanceID>0</InstanceID>"
                        + "<CurrentURI>" + esc(uri) + "</CurrentURI>"
                        + "<CurrentURIMetaData>" + esc(didl) + "</CurrentURIMetaData>");
    }

    public static void play(Renderer r) throws IOException {
        call(r.avControl, r.avType, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>");
    }

    public static void pause(Renderer r) throws IOException {
        call(r.avControl, r.avType, "Pause", "<InstanceID>0</InstanceID>");
    }

    public static void stop(Renderer r) throws IOException {
        call(r.avControl, r.avType, "Stop", "<InstanceID>0</InstanceID>");
    }

    public static void seek(Renderer r, long ms) throws IOException {
        call(r.avControl, r.avType, "Seek",
                "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>" + time(ms) + "</Target>");
    }

    /** Current playback position on the TV in milliseconds, or -1 when unknown. */
    public static long position(Renderer r) {
        try {
            String resp = call(r.avControl, r.avType, "GetPositionInfo",
                    "<InstanceID>0</InstanceID>");
            String rel = tag(resp, "RelTime");
            return parseTime(rel);
        } catch (Exception e) {
            return -1;
        }
    }

    /** {position, duration} in milliseconds from one GetPositionInfo call; -1 when unknown. */
    public static long[] positionInfo(Renderer r) {
        try {
            String resp = call(r.avControl, r.avType, "GetPositionInfo", "<InstanceID>0</InstanceID>");
            return new long[]{parseTime(tag(resp, "RelTime")), parseTime(tag(resp, "TrackDuration"))};
        } catch (Exception e) {
            return new long[]{-1, -1};
        }
    }

    /** Current transport state, e.g. PLAYING, PAUSED_PLAYBACK, STOPPED, or "" when unknown. */
    public static String transportState(Renderer r) {
        try {
            String resp = call(r.avControl, r.avType, "GetTransportInfo",
                    "<InstanceID>0</InstanceID>");
            String s = tag(resp, "CurrentTransportState");
            return s == null ? "" : s.trim();
        } catch (Exception e) {
            return "";
        }
    }

    // ---- RenderingControl ----

    public static void setMute(Renderer r, boolean mute) throws IOException {
        if (r.rcControl == null) return;
        call(r.rcControl, r.rcType, "SetMute",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>"
                        + "<DesiredMute>" + (mute ? "1" : "0") + "</DesiredMute>");
    }

    public static int getVolume(Renderer r) {
        if (r.rcControl == null) return -1;
        try {
            String resp = call(r.rcControl, r.rcType, "GetVolume",
                    "<InstanceID>0</InstanceID><Channel>Master</Channel>");
            String v = tag(resp, "CurrentVolume");
            if (v == null) return -1;
            return Integer.parseInt(v.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    public static void setVolume(Renderer r, int volume) throws IOException {
        if (r.rcControl == null) return;
        int v = Math.max(0, Math.min(100, volume));
        call(r.rcControl, r.rcType, "SetVolume",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>"
                        + "<DesiredVolume>" + v + "</DesiredVolume>");
    }

    // ---- helpers ----

    public static String time(long ms) {
        if (ms < 0) ms = 0;
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        return String.format("%02d:%02d:%02d", h, m, s);
    }

    public static long parseTime(String t) {
        if (t == null) return -1;
        t = t.trim();
        if (t.isEmpty() || t.equalsIgnoreCase("NOT_IMPLEMENTED")) return -1;
        long ms = 0;
        String[] parts = t.split(":");
        try {
            for (String p : parts) {
                if (p.contains(".")) {
                    double d = Double.parseDouble(p);
                    ms = ms * 60 + (long) (d * 1000);
                } else {
                    ms = ms * 60 + (long) (Long.parseLong(p) * 1000);
                }
            }
        } catch (Exception e) {
            return -1;
        }
        return ms;
    }

    public static String tag(String xml, String name) {
        if (xml == null) return null;
        Matcher m = Pattern.compile("<(?:[A-Za-z0-9_.-]+:)?" + Pattern.quote(name) + ">([^<]*)</",
                Pattern.DOTALL).matcher(xml);
        if (m.find()) return m.group(1);
        return null;
    }

    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String shorten(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    /** What the renderer says it can receive, from ConnectionManager. */
    public static String getProtocolInfo(Renderer r) {
        if (r.cmControl == null) return "";
        try {
            String resp = call(r.cmControl, r.cmType, "GetProtocolInfo", "");
            String sink = tag(resp, "Sink");
            if (sink == null) return "";
            sink = sink.trim();
            return sink.length() > 300 ? sink.substring(0, 300) : sink;
        } catch (Exception e) {
            return "GetProtocolInfo فشل: " + e.getMessage();
        }
    }
}
