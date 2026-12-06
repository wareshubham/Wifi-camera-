package org.localcam.trueviewconnect;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.io.StringReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

final class Protocol {
    private Protocol() {}
    static String wifiQr(String ssid, String password, String security, boolean hidden) {
        if (ssid == null || ssid.isEmpty() || ssid.getBytes(StandardCharsets.UTF_8).length > 32)
            throw new IllegalArgumentException("SSID must be 1 to 32 UTF-8 bytes");
        if (!security.equals("WPA") && !security.equals("WEP") && !security.equals("nopass"))
            throw new IllegalArgumentException("Unknown Wi-Fi security type");
        if (security.equals("WPA") && (password.length() < 8 || password.length() > 63) && !password.matches("[0-9a-fA-F]{64}"))
            throw new IllegalArgumentException("WPA password must be 8-63 characters or 64 hexadecimal digits");
        if (security.equals("WEP") && password.isEmpty()) throw new IllegalArgumentException("Enter WEP key");
        return "WIFI:T:" + security + ";S:" + qrEscape(ssid) + ";P:" + (security.equals("nopass") ? "" : qrEscape(password)) + ";H:" + hidden + ";;";
    }
    static String qrEscape(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"");
    }
    static String xml(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;"); }
    static URI endpoint(String text, String... allowed) {
        try {
            URI u = new URI(text.trim());
            if (u.getHost() == null || u.getFragment() != null || u.getPort() == 0 || u.getPort() > 65535) throw new IllegalArgumentException();
            for (String s : allowed) if (s.equalsIgnoreCase(u.getScheme())) return u;
        } catch (Exception ignored) {}
        throw new IllegalArgumentException("Enter a valid " + String.join("/", allowed) + " URL, including a host or IP address");
    }
    static String stripUserInfo(URI u) {
        String authority = u.getRawAuthority(); int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        return u.getScheme() + "://" + authority + (u.getRawPath() == null ? "" : u.getRawPath()) + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
    }
    static String withCredentials(String url, String user, String pass) {
        URI u = endpoint(url, "rtsp", "rtsps");
        if (user.isEmpty()) return u.toASCIIString();
        try {
            String auth = encodeUserInfo(user) + ":" + encodeUserInfo(pass);
            String clean = stripUserInfo(u); int split = clean.indexOf("://") + 3;
            return clean.substring(0, split) + auth + "@" + clean.substring(split);
        } catch (Exception e) { throw new IllegalArgumentException("Invalid camera credentials"); }
    }
    static URI playbackUri(String url) {
        URI u = endpoint(url, "rtsp", "rtsps");
        if (!u.getScheme().equalsIgnoreCase("rtsps") || u.getPort() >= 0) return u;
        String clean = u.toASCIIString();
        int end = clean.indexOf("://") + 3 + u.getRawAuthority().length();
        return URI.create(clean.substring(0, end) + ":322" + clean.substring(end));
    }
    static String tlsEndpoint(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            URI u = playbackUri(url);
            return u.getScheme().equalsIgnoreCase("rtsps") ? u.getHost().toLowerCase(Locale.ROOT) + ":" + u.getPort() : "";
        } catch (IllegalArgumentException e) { return ""; }
    }
    private static String encodeUserInfo(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int v = b & 255;
            if ((v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z') || (v >= '0' && v <= '9') || v == '-' || v == '_' || v == '.' || v == '~') out.append((char)v);
            else out.append(String.format(Locale.ROOT, "%%%02X", v));
        }
        return out.toString();
    }
    static URI sameHostEndpoint(String base, String returned, String... schemes) {
        URI root = endpoint(base, "http", "https"); URI uri = endpoint(root.resolve(returned).toString(), schemes);
        if (uri.getUserInfo() != null || !root.getHost().equalsIgnoreCase(uri.getHost())) throw new IllegalArgumentException("Camera advertised an endpoint on another host; use manual setup");
        if (root.getScheme().equalsIgnoreCase("https") && uri.getScheme().equalsIgnoreCase("http")) throw new IllegalArgumentException("Camera advertised an insecure HTTP endpoint");
        return uri;
    }
    static Document parseXml(String text) throws Exception {
        if (text.length() > 1_048_576 || text.toUpperCase(Locale.ROOT).contains("<!DOCTYPE") || text.toUpperCase(Locale.ROOT).contains("<!ENTITY")) throw new IOException("Rejected oversized or unsafe XML");
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance(); f.setNamespaceAware(true); f.setExpandEntityReferences(false);
        javax.xml.parsers.DocumentBuilder builder = f.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> { throw new org.xml.sax.SAXException("External entities not allowed"); });
        return builder.parse(new InputSource(new StringReader(text)));
    }
    static String readLimited(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream stream = in; ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[4096]; int n;
            while ((n = stream.read(bytes)) != -1) { if (buffer.size() + n > 1_048_576) throw new IOException("Oversized camera response"); buffer.write(bytes, 0, n); }
            return buffer.toString("UTF-8");
        }
    }
    static String first(Element root, String name) {
        if (root == null) return "";
        NodeList n = root.getElementsByTagNameNS("*", name); return n.getLength() == 0 ? "" : n.item(0).getTextContent().trim();
    }
    static Element firstElement(Element root, String name) {
        if (root == null) return null; NodeList n = root.getElementsByTagNameNS("*", name);
        return n.getLength() == 0 ? null : (Element)n.item(0);
    }
}
