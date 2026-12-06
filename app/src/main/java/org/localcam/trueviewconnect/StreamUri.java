package org.localcam.trueviewconnect;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Normalize only camera-provided RTSP addresses, never arbitrary manual input. */
final class StreamUri {
    private StreamUri() {}

    static final class Invalid extends IllegalArgumentException {
        final String raw;
        Invalid(String reason, String raw) { super(reason); this.raw = raw; }
    }

    static URI resolve(String deviceEndpoint, String returned) {
        URI device = Protocol.endpoint(deviceEndpoint, "http", "https");
        String raw = returned == null ? "" : returned.trim();
        if (raw.length() > 8192) throw new Invalid("Camera returned an unusually long stream URL.", "");
        if (raw.isEmpty()) throw new Invalid("Camera did not return an RTSP address.", raw);
        if (raw.length() >= 2 && raw.charAt(0) == '"' && raw.charAt(raw.length()-1) == '"')
            raw = raw.substring(1, raw.length()-1).trim();
        for (int i=0; i<raw.length(); i++)
            if (Character.isISOControl(raw.charAt(i))) throw new Invalid("Camera stream address contains control characters.", raw);

        String lower = raw.toLowerCase(Locale.ROOT);
        String authority, tail;
        String scheme = lower.startsWith("rtsps:") ? "rtsps" : "rtsp";
        if (lower.startsWith("rtsp://") || lower.startsWith("rtsps://")) {
            String remainder = raw.substring(scheme.length()+3);
            int split = remainder.length();
            int slash = remainder.indexOf('/'), query = remainder.indexOf('?');
            if (slash >= 0) split = Math.min(split, slash);
            if (query >= 0) split = Math.min(split, query);
            authority = remainder.substring(0, split);
            tail = remainder.substring(split);
        } else if (lower.startsWith("rtsp:/") || lower.startsWith("rtsps:/")) {
            authority = ""; tail = raw.substring(scheme.length()+1);
        } else if (raw.startsWith("/") && !raw.startsWith("//")) {
            authority = ""; tail = raw;
        } else {
            throw new Invalid("Camera did not return a recognized RTSP address or absolute stream path.", raw);
        }

        String userInfo = null;
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            userInfo = authority.substring(0, at);
            authority = authority.substring(at+1);
            try {
                URI u = URI.create("rtsp://" + userInfo + "@127.0.0.1/");
                if (u.getRawUserInfo() == null || userInfo.contains("@")) throw new IllegalArgumentException();
            } catch (IllegalArgumentException e) {
                throw new Invalid("Camera returned malformed embedded RTSP credentials.", raw);
            }
        }

        String host = device.getHost(), portText = "";
        String advertisedHost;
        if (authority.startsWith("[")) {
            int end = authority.indexOf(']');
            if (end < 0) throw new Invalid("Camera returned an invalid IPv6 stream address.", raw);
            advertisedHost = authority.substring(0, end+1);
            portText = authority.substring(end+1);
        } else {
            int colon = authority.indexOf(':');
            advertisedHost = colon < 0 ? authority : authority.substring(0, colon);
            if (colon >= 0) portText = authority.substring(colon);
        }
        if (!portText.isEmpty()) {
            if (!portText.matches(":[0-9]{1,5}")) throw new Invalid("Camera returned an invalid RTSP port.", raw);
            int port = Integer.parseInt(portText.substring(1));
            if (port < 1 || port > 65535) throw new Invalid("Camera returned an out-of-range RTSP port.", raw);
            portText = ":" + port;
        }
        String h = advertisedHost.toLowerCase(Locale.ROOT);
        boolean placeholder = h.isEmpty() || h.equals("0.0.0.0") || h.equals("127.0.0.1") ||
            h.equals("localhost") || h.equals("[::]") || h.equals("[::1]") ||
            h.equals("<ip>") || h.equals("{ip}") || h.equals("%s");
        if (!placeholder && !advertisedHost.equalsIgnoreCase(host))
            throw new Invalid("Camera advertised a different RTSP host. For safety, use a manually verified stream URL.", raw);
        if (authority.isEmpty() && tail.isEmpty())
            throw new Invalid("Camera returned an empty RTSP address.", raw);
        if (scheme.equals("rtsps") && portText.isEmpty()) portText = ":322";
        String normalized = scheme + "://" + (userInfo == null ? "" : userInfo + "@") + host + portText + escapeTail(tail);
        try { return Protocol.endpoint(normalized, "rtsp", "rtsps"); }
        catch (IllegalArgumentException e) { throw new Invalid("Camera returned an RTSP address that could not be normalized.", raw); }
    }

    private static String escapeTail(String tail) {
        StringBuilder out = new StringBuilder();
        for (int i=0; i<tail.length();) {
            int cp = tail.codePointAt(i);
            if (cp == '%' && i+2 < tail.length() && Character.digit(tail.charAt(i+1),16) >= 0 &&
                Character.digit(tail.charAt(i+2),16) >= 0) {
                out.append(tail, i, i+3); i+=3; continue;
            }
            String ch = new String(Character.toChars(cp));
            if ((cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') ||
                (cp >= '0' && cp <= '9') || "-._~!$&'()*+,;=:@/?".indexOf(cp) >= 0)
                out.append(ch);
            else for (byte b : ch.getBytes(StandardCharsets.UTF_8))
                out.append(String.format(Locale.ROOT, "%%%02X", b & 255));
            i += Character.charCount(cp);
        }
        return out.toString();
    }
}
