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
        StringBuilder report = new StringBuilder("Read-only RTSP diagnostic (no credentials sent)\n");
        String stage = "Preparing connection";
        try {
            URI uri = Protocol.playbackUri(Protocol.stripUserInfo(Protocol.endpoint(camera.rtsp, "rtsp", "rtsps")));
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
                if (describe.code == 401) report.append("Authentication: ").append(describe.auth).append("\nCamera requires authentication for this unauthenticated probe.\n");
                if (describe.code == 200) report.append(sdpSummary(describe.body));
                if (describe.code >= 300 && describe.code < 400) report.append("Camera requested a redirect; not followed.\n");
            }
        } catch (Exception e) {
            report.append("Failed at: ").append(stage).append("\n").append(playbackError(e)).append("\n");
        }
        return report.toString();
    }

    private static void send(OutputStream out, String method, URI uri, int seq) throws IOException {
        String request = method + " " + uri.toASCIIString() + " RTSP/1.0\r\nCSeq: " + seq + "\r\nUser-Agent: TrueViewConnect-Diagnostic/0.1.3\r\n" +
            ("DESCRIBE".equals(method) ? "Accept: application/sdp\r\n" : "") + "\r\n";
        out.write(request.getBytes(StandardCharsets.US_ASCII)); out.flush();
    }

    static final class Response {
        final int code;
        final String auth, body;
        Response(int code, String auth, String body) { this.code = code; this.auth = auth; this.body = body; }
    }

    static Response readResponse(InputStream in) throws IOException {
        Matcher status = STATUS.matcher(line(in));
        if (!status.matches()) throw new IOException("Unexpected RTSP status");
        int size = 0;
        String auth = "not advertised";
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
                if (lower.startsWith("digest")) auth = "Digest";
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
        return new Response(Integer.parseInt(status.group(1)), auth, new String(data,StandardCharsets.UTF_8));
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
        int count = 0;
        for (String line : body.split("\\r?\\n")) {
            String l = line.trim();
            if (l.startsWith("m=")) {
                String[] parts = l.substring(2).split("\\s+");
                if (parts.length >= 3 && parts[0].matches("video|audio|application|text|message") && parts[2].matches("[A-Za-z0-9/.-]{1,60}")) {
                    s.append("Media: ").append(parts[0]).append(" / ").append(parts[2]).append("\n");
                    srtp |= parts[2].toUpperCase(Locale.ROOT).contains("SAVP");
                    if (++count >= 20) break;
                }
            } else if (l.startsWith("a=rtpmap:")) {
                Matcher m = Pattern.compile("^a=rtpmap:\\d+\\s+([A-Za-z0-9_.-]{1,32})/\\d+(?:/\\d+)?$").matcher(l);
                if (m.matches()) s.append("Codec: ").append(m.group(1)).append("\n");
            } else if (l.startsWith("a=crypto:")) crypto = true;
            else if (l.startsWith("a=fingerprint:")) fingerprint = true;
            if (s.length() > 3000) break;
        }
        s.append("SRTP transport advertised: ").append(srtp ? "yes" : "not detected").append("\n");
        s.append("SDP crypto attribute: ").append(crypto ? "present (key omitted)" : "not detected").append("\n");
        s.append("SDP fingerprint attribute: ").append(fingerprint ? "present" : "not detected").append("\n");
        return s.toString();
    }
}
