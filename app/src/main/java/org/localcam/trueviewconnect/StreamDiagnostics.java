package org.localcam.trueviewconnect;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import javax.net.ssl.SSLSocket;

final class StreamDiagnostics {
    private static final Pattern STATUS = Pattern.compile("^RTSP/\\d\\.\\d\\s+(\\d{3})(?:\\s.*)?$");
    private static final Pattern METHOD_ERROR = Pattern.compile("\\b(OPTIONS|DESCRIBE|SETUP|PLAY|PAUSE|TEARDOWN|GET_PARAMETER)\\s+([1-5]\\d\\d)\\b", Pattern.CASE_INSENSITIVE);
    private StreamDiagnostics() {}

    static String playbackError(Throwable error) {
        StringBuilder result = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = error; cause != null && seen.add(cause) && seen.size() <= 12; cause = cause.getCause()) {
            if (result.length() > 0) result.append("\n");
            result.append(cause.getClass().getSimpleName());
            String msg = cause.getMessage();
            if (msg == null) continue;
            Matcher method = METHOD_ERROR.matcher(msg);
            if (method.find()) {
                result.append(": ").append(method.group(1).toUpperCase(Locale.ROOT)).append(" ").append(method.group(2));
                if (method.group(2).equals("401")) result.append(" (authentication required or rejected)");
                else if (method.group(2).equals("461")) result.append(" (transport unsupported)");
                else if (method.group(2).equals("404")) result.append(" (stream not found)");
            } else if (msg.contains("No playable track")) result.append(": No playable track");
            else if (msg.contains("DESCRIBE not supported")) result.append(": DESCRIBE not supported");
            else if (msg.contains("missing attribute fmtp")) result.append(": missing SDP fmtp attribute");
            else if (msg.contains("sprop-parameter-sets")) result.append(": H.264 parameter sets issue");
            else if (msg.toLowerCase(Locale.ROOT).contains("eof") || cause instanceof EOFException) result.append(": connection ended");
            // Do not reveal URLs, SDP keys, authentication headers, or arbitrary exception text.
        }
        return result.toString();
    }

    static String probe(CameraRecord camera) {
        StringBuilder report = new StringBuilder("Read-only RTSP diagnostic (stored credentials used only over verified TLS; secrets omitted)\n");
        String stage = "Preparing connection";
        try {
            URI supplied = Protocol.playbackUri(Protocol.withCredentials(camera.rtsp, camera.user, camera.password));
            URI uri = URI.create(Protocol.stripUserInfo(supplied));
            String username = camera.user, password = camera.password;
            if (username.isEmpty() && supplied.getUserInfo() != null) {
                String[] info = supplied.getUserInfo().split(":", 2);
                username = info[0]; password = info.length > 1 ? info[1] : "";
            }
            boolean secure = "rtsps".equalsIgnoreCase(uri.getScheme());
            int port = uri.getPort() < 0 ? 554 : uri.getPort();
            report.append("Endpoint: ").append(uri.getHost()).append(":").append(port).append("\nProtocol: ").append(uri.getScheme()).append("\n");
            stage = secure ? "TLS handshake / certificate verification" : "TCP connection";
            Socket opened;
            if (secure) {
                String endpoint = Protocol.tlsEndpoint(uri.toString());
                String pin = endpoint.equals(camera.tlsPinEndpoint) ? camera.tlsPin : "";
                CameraTlsSocketFactory factory = new CameraTlsSocketFactory(uri, pin);
                try { opened = factory.createSocket(uri.getHost(), port); }
                catch (IOException e) {
                    if (factory.certificateRejected) report.append("Certificate rejected; verify the camera fingerprint in live view before continuing.\n");
                    throw e;
                }
            } else {
                Socket tcp = new Socket();
                try { tcp.connect(new InetSocketAddress(uri.getHost(), port), 7000); opened = tcp; }
                catch (IOException e) { try { tcp.close(); } catch(IOException ignored) {} throw e; }
            }
            try (Socket socket = opened) {
                socket.setSoTimeout(8000);
                report.append("TCP connected\n");
                if (socket instanceof SSLSocket) {
                    SSLSocket ssl = (SSLSocket)socket;
                    report.append("TLS verified: ").append(ssl.getSession().getProtocol()).append("\n");
                }
                BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                stage = "OPTIONS";
                send(out, "OPTIONS", uri, 1);
                Response options = readResponse(in);
                report.append("OPTIONS: ").append(options.code).append("\n");
                if (options.code == 401) {
                    report.append("OPTIONS authentication: ").append(options.auth).append("\n");
                }
                stage = "DESCRIBE";
                send(out, "DESCRIBE", uri, 2);
                Response describe = readResponse(in);
                report.append("DESCRIBE: ").append(describe.code).append("\n");
                if (describe.code == 401) {
                    report.append("Authentication: ").append(describe.auth).append("\n");
                    if (!secure) report.append("Authenticated diagnostics require verified TLS; no credentials sent.\n");
                    else if (username.isEmpty()) report.append("No camera username is configured. Enter the legitimate camera credentials to obtain authenticated SDP.\n");
                    else if (describe.challenge.isEmpty()) report.append("Digest challenge missing or unsupported; no credentials sent.\n");
                    else {
                        stage = "Authenticated DESCRIBE";
                        String authorization = H264Compat.digest(describe.challenge, username, password, "DESCRIBE", uri.toASCIIString(), 1);
                        send(out, "DESCRIBE", uri, 3, authorization);
                        describe = readResponse(in);
                        report.append("Authenticated DESCRIBE: ").append(describe.code).append("\n");
                        if (describe.code == 401) report.append("Configured camera credentials rejected.\n");
                    }
                }
                if (describe.code == 200) report.append(sdpSummary(describe.body));
                if (describe.code >= 300 && describe.code < 400) report.append("Camera requested a redirect; not followed.\n");
            }
        } catch (Exception e) {
            report.append("Failed at: ").append(stage).append("\n").append(playbackError(e)).append("\n");
        }
        return report.toString();
    }

    private static void send(OutputStream out, String method, URI uri, int seq) throws IOException {
        send(out, method, uri, seq, "");
    }
    private static void send(OutputStream out, String method, URI uri, int seq, String authorization) throws IOException {
        String request = method + " " + uri.toASCIIString() + " RTSP/1.0\r\nCSeq: " + seq + "\r\nUser-Agent: TrueViewConnect-Diagnostic/0.1.5\r\n" +
            (authorization.isEmpty() ? "" : "Authorization: " + authorization + "\r\n") +
            ("DESCRIBE".equals(method) ? "Accept: application/sdp\r\n" : "") + "\r\n";
        out.write(request.getBytes(StandardCharsets.UTF_8)); out.flush();
    }

    static final class Response {
        final int code;
        final String auth, body, challenge;
        Response(int code, String auth, String body, String challenge) { this.code = code; this.auth = auth; this.body = body; this.challenge = challenge; }
    }

    static Response readResponse(InputStream in) throws IOException {
        Matcher status = STATUS.matcher(line(in));
        if (!status.matches()) throw new IOException("Unexpected RTSP status");
        int size = 0;
        String auth = "not advertised", challenge = "";
        for (int n=0;;n++) {
            if (n >= 100) throw new IOException("Too many headers");
            String h = line(in);
            if (h.isEmpty()) break;
            int colon = h.indexOf(':');
            if (colon < 1) continue;
            String key = h.substring(0,colon).trim().toLowerCase(Locale.ROOT);
            String value = h.substring(colon+1).trim();
            if (key.equals("content-length")) {
                try { size = Integer.parseInt(value); } catch (NumberFormatException e) { throw new IOException("Invalid content length"); }
                if (size < 0 || size > 262144) throw new IOException("Unexpected content length");
            } else if (key.equals("www-authenticate")) {
                String lower = value.toLowerCase(Locale.ROOT);
                if (lower.startsWith("digest ")) { auth = "Digest"; challenge = value; }
                else if (lower.startsWith("basic") && !auth.equals("Digest")) auth = "Basic";
                else if (auth.equals("not advertised")) auth = "Other";
            }
        }
        byte[] data = new byte[size];
        for (int n=0;n<size;) {
            int k = in.read(data,n,size-n);
            if (k < 0) throw new EOFException();
            n += k;
        }
        return new Response(Integer.parseInt(status.group(1)), auth, new String(data,StandardCharsets.UTF_8), challenge);
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i=0;i<8192;i++) {
            int c = in.read();
            if (c < 0) throw new EOFException();
            if (c == '\n') return new String(b.toByteArray(),StandardCharsets.US_ASCII).replaceFirst("\\r$","");
            b.write(c);
        }
        throw new IOException("RTSP header line too long");
    }

    static String sdpSummary(String body) {
        StringBuilder s = new StringBuilder();
        boolean srtp = false, crypto = false, fingerprint = false;
        int media = 0, maps = 0, fmtps = 0, controls = 0;
        String[] lines = body.split("\\r\\n|\\n|\\r");
        s.append("SDP body: ").append(body.getBytes(StandardCharsets.UTF_8).length).append(" bytes; ").append(lines.length).append(" lines\n");
        for (String line : lines) {
            String l = line.trim(), lower = l.toLowerCase(Locale.ROOT);
            if (lower.startsWith("m=")) {
                String[] parts = l.substring(2).trim().split("\\s+");
                if (parts.length >= 3 && parts[0].matches("[A-Za-z0-9_.-]{1,32}") && parts[2].matches("[A-Za-z0-9/.-]{1,60}")) {
                    s.append("Media: ").append(parts[0]).append(" / ").append(parts[2]).append(" / payloads:");
                    for (int i=3;i<Math.min(parts.length,20);i++) if (parts[i].matches("\\d{1,3}")) s.append(" ").append(parts[i]);
                    s.append("\n");
                    srtp |= parts[2].toUpperCase(Locale.ROOT).contains("SAVP");
                    if (++media >= 20) break;
                }
            } else if (lower.startsWith("a=rtpmap:")) {
                Matcher m = Pattern.compile("(?i)^a=rtpmap:\\s*(\\d{1,3})\\s+([A-Za-z0-9_.+-]{1,32})\\s*/\\s*(\\d{1,9})(?:\\s*/\\s*(\\d{1,3}))?$").matcher(l);
                if (m.matches()) {
                    maps++;
                    s.append("Codec: ").append(m.group(2)).append(" / payload ").append(m.group(1)).append(" / clock ").append(m.group(3));
                    if (m.group(4) != null) s.append(" / channels ").append(m.group(4));
                    s.append("\n");
                } else s.append("Malformed/nonstandard rtpmap attribute (value omitted)\n");
            } else if (lower.startsWith("a=fmtp:")) {
                fmtps++;
                Matcher m = Pattern.compile("(?i)^a=fmtp:\\s*(\\d{1,3})(?:\\s+.*)?$").matcher(l);
                s.append("fmtp: payload ").append(m.matches() ? m.group(1) : "unknown");
                for (String key : new String[]{"sprop-parameter-sets", "sprop-vps", "sprop-sps", "sprop-pps", "profile-level-id", "packetization-mode", "config", "mode"}) {
                    if (Pattern.compile("(?:^|[;\\s])" + key + "\\s*=", Pattern.CASE_INSENSITIVE).matcher(l).find()) s.append(" / ").append(key).append(" present");
                }
                s.append("\n");
            } else if (lower.startsWith("a=control:")) { controls++; s.append("Control attribute: present (URI omitted)\n"); }
            else if (lower.startsWith("a=crypto:")) crypto = true;
            else if (lower.startsWith("a=fingerprint:")) fingerprint = true;
            else if (lower.startsWith("a=key-mgmt:")) crypto = true;
            if (s.length() > 5000) { s.append("Summary truncated\n"); break; }
        }
        s.append("Media sections: ").append(media).append("; codec mappings: ").append(maps).append("; fmtp attributes: ").append(fmtps).append("; control attributes: ").append(controls).append("\n");
        s.append("SRTP transport advertised: ").append(srtp ? "yes" : "not detected").append("\n");
        s.append("SDP crypto attribute: ").append(crypto ? "present (key omitted)" : "not detected").append("\n");
        s.append("SDP fingerprint attribute: ").append(fingerprint ? "present" : "not detected").append("\n");
        return s.toString();
    }
}
