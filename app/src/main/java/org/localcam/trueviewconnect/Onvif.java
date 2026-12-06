package org.localcam.trueviewconnect;

import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.w3c.dom.*;

final class Onvif {
    static final String DEVICE = "http://www.onvif.org/ver10/device/wsdl";
    static final String MEDIA = "http://www.onvif.org/ver10/media/wsdl";
    static final String PTZ = "http://www.onvif.org/ver20/ptz/wsdl";
    private static final String TT = "http://www.onvif.org/ver10/schema";
    private static final String SOAP = "http://www.w3.org/2003/05/soap-envelope";
    private static final SecureRandom RNG = new SecureRandom();
    static final class Found {
        final String name, endpoint, ip;
        Found(String name, String endpoint, String ip) { this.name = name; this.endpoint = endpoint; this.ip = ip; }
    }
    static final class Profile {
        final String name, token, encoding, ptz;
        Profile(String name, String token, String encoding, String ptz) { this.name = name; this.token = token; this.encoding = encoding; this.ptz = ptz; }
        @Override public String toString() { return (name.isEmpty() ? token : name) + (encoding.isEmpty() ? "" : " | " + encoding); }
    }
    static final class Services {
        final String media, ptz;
        final List<Profile> profiles;
        Services(String media, String ptz, List<Profile> profiles) { this.media = media; this.ptz = ptz; this.profiles = profiles; }
    }
    static List<Found> discover() throws Exception {
        String id = UUID.randomUUID().toString();
        String probe = "<s:Envelope xmlns:s=\"" + SOAP + "\" xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\"><s:Header><a:MessageID>urn:uuid:" + id + "</a:MessageID><a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To><a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action><a:ReplyTo><a:Address>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</a:Address></a:ReplyTo></s:Header><s:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></s:Body></s:Envelope>";
        Map<String, Found> results = new LinkedHashMap<>();
        byte[] payload = probe.getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(400);
            InetAddress multicast = InetAddress.getByName("239.255.255.250");
            DatagramPacket packet = new DatagramPacket(payload, payload.length, multicast, 3702);
            long begin = System.nanoTime(), end = begin + 4_000_000_000L; boolean repeated = false;
            socket.send(packet);
            while (System.nanoTime() < end && !Thread.currentThread().isInterrupted()) {
                if (!repeated && System.nanoTime() - begin > 700_000_000L) { socket.send(packet); repeated = true; }
                byte[] bytes = new byte[16384]; DatagramPacket reply = new DatagramPacket(bytes, bytes.length);
                try { socket.receive(reply); } catch (SocketTimeoutException e) { continue; }
                String peer = reply.getAddress().getHostAddress();
                try {
                    Document doc = Protocol.parseXml(new String(reply.getData(), reply.getOffset(), reply.getLength(), StandardCharsets.UTF_8));
                    if (!Protocol.first(doc.getDocumentElement(), "RelatesTo").equals("urn:uuid:" + id)) continue;
                    NodeList matches = doc.getElementsByTagNameNS("*", "ProbeMatch");
                    for (int i = 0; i < matches.getLength(); i++) {
                        Element m = (Element) matches.item(i); String name = "ONVIF camera";
                        for (String scope : Protocol.first(m, "Scopes").split("\\s+")) {
                            String prefix = "onvif://www.onvif.org/name/";
                            if (scope.startsWith(prefix)) { name = URLDecoder.decode(scope.substring(prefix.length()), "UTF-8"); break; }
                        }
                        for (String address : Protocol.first(m, "XAddrs").split("\\s+")) {
                            URI u = Protocol.endpoint(address, "http", "https");
                            // Do not trust third-party hosts or embedded credentials in multicast advertisements.
                            if (u.getUserInfo() == null && u.getHost().equalsIgnoreCase(peer)) {
                                results.putIfAbsent(u.toString(), new Found(name, u.toString(), peer)); break;
                            }
                        }
                    }
                } catch (Exception ignored) { /* unrelated or malformed multicast response */ }
                if (results.size() >= 64) break;
            }
        }
        return new ArrayList<>(results.values());
    }
    static Services inspect(CameraRecord camera) throws Exception {
        String media = "", ptz = "";
        try {
            Document d = soap(camera.onvif, DEVICE, "GetCapabilities", "<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>", camera.user, camera.password);
            Element capabilities = Protocol.firstElement(d.getDocumentElement(), "Capabilities");
            media = Protocol.first(Protocol.firstElement(capabilities, "Media"), "XAddr");
            ptz = Protocol.first(Protocol.firstElement(capabilities, "PTZ"), "XAddr");
        } catch (IOException ignored) { /* older devices may require GetServices instead */ }
        if (media.isEmpty()) {
            Document d = soap(camera.onvif, DEVICE, "GetServices", "<tds:GetServices><tds:IncludeCapability>false</tds:IncludeCapability></tds:GetServices>", camera.user, camera.password);
            NodeList services = d.getElementsByTagNameNS("*", "Service");
            for (int i = 0; i < services.getLength(); i++) {
                Element service = (Element) services.item(i); String namespace = Protocol.first(service, "Namespace");
                if (namespace.equals(MEDIA)) media = Protocol.first(service, "XAddr");
                if (namespace.equals(PTZ)) ptz = Protocol.first(service, "XAddr");
            }
        }
        if (media.isEmpty()) throw new IOException("Camera did not advertise an ONVIF Media1 service");
        media = Protocol.sameHostEndpoint(camera.onvif, media, "http", "https").toString();
        if (!ptz.isEmpty()) { try { ptz = Protocol.sameHostEndpoint(camera.onvif, ptz, "http", "https").toString(); } catch (IllegalArgumentException e) { ptz = ""; } }
        Document d = soap(media, MEDIA, "GetProfiles", "<trt:GetProfiles/>", camera.user, camera.password);
        NodeList nodes = d.getElementsByTagNameNS("*", "Profiles"); List<Profile> profiles = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element p = (Element)nodes.item(i); String token = p.getAttribute("token");
            if (!token.isEmpty()) profiles.add(new Profile(Protocol.first(p, "Name"), token,
                Protocol.first(Protocol.firstElement(p, "VideoEncoderConfiguration"), "Encoding"),
                Protocol.firstElement(p, "PTZConfiguration") != null ? ptz : ""));
        }
        if (profiles.isEmpty()) throw new IOException("No ONVIF media profiles found");
        profiles.sort(Comparator.comparing(p -> !p.encoding.equalsIgnoreCase("H264")));
        return new Services(media, ptz, profiles);
    }
    static String stream(CameraRecord camera, Services services, Profile profile) throws Exception {
        String body = "<trt:GetStreamUri><trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup><trt:ProfileToken>" + Protocol.xml(profile.token) + "</trt:ProfileToken></trt:GetStreamUri>";
        Document d = soap(services.media, MEDIA, "GetStreamUri", body, camera.user, camera.password);
        Element mediaUri = Protocol.firstElement(d.getDocumentElement(), "MediaUri");
        String uri = Protocol.first(mediaUri != null ? mediaUri : d.getDocumentElement(), "Uri");
        return StreamUri.resolve(camera.onvif, uri).toString();
    }
    static void move(CameraRecord camera, float x, float y) throws Exception {
        if (camera.ptz.isEmpty() || camera.token.isEmpty()) throw new IOException("This profile does not advertise PTZ");
        String endpoint = Protocol.sameHostEndpoint(camera.onvif, camera.ptz, "http", "https").toString();
        String token = Protocol.xml(camera.token);
        if (x == 0 && y == 0) { stop(camera, endpoint, token); return; }
        String body = "<tptz:ContinuousMove><tptz:ProfileToken>" + token + "</tptz:ProfileToken><tptz:Velocity><tt:PanTilt x=\"" + x + "\" y=\"" + y + "\"/></tptz:Velocity><tptz:Timeout>PT1S</tptz:Timeout></tptz:ContinuousMove>";
        try { soap(endpoint, PTZ, "ContinuousMove", body, camera.user, camera.password); Thread.sleep(350); }
        finally { stop(camera, endpoint, token); }
    }
    private static void stop(CameraRecord camera, String endpoint, String token) throws Exception {
        soap(endpoint, PTZ, "Stop", "<tptz:Stop><tptz:ProfileToken>" + token + "</tptz:ProfileToken><tptz:PanTilt>true</tptz:PanTilt></tptz:Stop>", camera.user, camera.password);
    }
    private static String wsse(String user, String password) throws Exception {
        if (user.isEmpty()) return "";
        byte[] nonce = new byte[16]; RNG.nextBytes(nonce); String created = Instant.now().toString();
        MessageDigest digest = MessageDigest.getInstance("SHA-1"); digest.update(nonce); digest.update(created.getBytes(StandardCharsets.UTF_8));
        String hash = Base64.getEncoder().encodeToString(digest.digest(password.getBytes(StandardCharsets.UTF_8)));
        String ns = "http://docs.oasis-open.org/wss/2004/01/";
        return "<wsse:Security xmlns:wsse=\"" + ns + "oasis-200401-wss-wssecurity-secext-1.0.xsd\" xmlns:wsu=\"" + ns + "oasis-200401-wss-wssecurity-utility-1.0.xsd\"><wsse:UsernameToken><wsse:Username>" + Protocol.xml(user) + "</wsse:Username><wsse:Password Type=\"" + ns + "oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">" + hash + "</wsse:Password><wsse:Nonce EncodingType=\"" + ns + "oasis-200401-wss-soap-message-security-1.0#Base64Binary\">" + Base64.getEncoder().encodeToString(nonce) + "</wsse:Nonce><wsu:Created>" + created + "</wsu:Created></wsse:UsernameToken></wsse:Security>";
    }
    private static Document soap(String address, String namespace, String action, String body, String user, String password) throws Exception {
        URI uri = Protocol.endpoint(address, "http", "https"); if (uri.getUserInfo() != null) throw new IOException("Remove embedded credentials from ONVIF URL");
        String envelope = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><s:Envelope xmlns:s=\"" + SOAP + "\" xmlns:tds=\"" + DEVICE + "\" xmlns:trt=\"" + MEDIA + "\" xmlns:tptz=\"" + PTZ + "\" xmlns:tt=\"" + TT + "\"><s:Header>" + wsse(user, password) + "</s:Header><s:Body>" + body + "</s:Body></s:Envelope>";
        byte[] bytes = envelope.getBytes(StandardCharsets.UTF_8); String authorization = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection c = (HttpURLConnection)uri.toURL().openConnection(Proxy.NO_PROXY);
            try {
                c.setConnectTimeout(5000); c.setReadTimeout(6000); c.setInstanceFollowRedirects(false); c.setRequestMethod("POST"); c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8; action=\"" + namespace + "/" + action + "\"");
                c.setFixedLengthStreamingMode(bytes.length); if (authorization != null) c.setRequestProperty("Authorization", authorization);
                try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
                int status = c.getResponseCode();
                if (status == 401 && attempt == 0 && !user.isEmpty()) {
                    String challenge = c.getHeaderField("WWW-Authenticate");
                    for (Map.Entry<String, List<String>> entry : c.getHeaderFields().entrySet()) if ("WWW-Authenticate".equalsIgnoreCase(entry.getKey()))
                        for (String value : entry.getValue()) if (value.regionMatches(true, 0, "Digest ", 0, 7)) challenge = value;
                    authorization = httpAuth(challenge, uri, user, password); continue;
                }
                if (status == 401 || status == 403) throw new IOException("Camera denied authentication. Check ONVIF user, password and camera time");
                if (status < 200 || status >= 300) throw new IOException("ONVIF " + action + " returned HTTP " + status);
                Document d = Protocol.parseXml(Protocol.readLimited(c.getInputStream()));
                if (d.getElementsByTagNameNS("*", "Fault").getLength() > 0) throw new IOException("Camera rejected ONVIF " + action + "; check compatibility, credentials and device time");
                return d;
            } finally { c.disconnect(); }
        }
        throw new IOException("Authentication failed");
    }
    static String httpAuth(String challenge, URI uri, String user, String password) throws Exception {
        if (challenge == null) throw new IOException("Camera did not offer HTTP authentication");
        // Basic credentials must never be transmitted in cleartext HTTP.
        if (challenge.regionMatches(true, 0, "Basic", 0, 5)) {
            if (!uri.getScheme().equalsIgnoreCase("https")) throw new IOException("Camera requests insecure HTTP Basic authentication; use HTTPS or enable ONVIF digest authentication");
            return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        }
        if (!challenge.regionMatches(true, 0, "Digest ", 0, 7)) throw new IOException("Unsupported camera authentication");
        Map<String, String> fields = new HashMap<>();
        Matcher matcher = Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"((?:\\\\.|[^\"\\\\])*)\"|([^,\\s]+))").matcher(challenge.substring(7));
        while (matcher.find()) fields.put(matcher.group(1).toLowerCase(Locale.ROOT), matcher.group(2) != null ? matcher.group(2).replaceAll("\\\\(.)", "$1") : matcher.group(3));
        String realm = fields.get("realm"), nonce = fields.get("nonce"); if (realm == null || nonce == null) throw new IOException("Invalid digest challenge");
        String algorithm = fields.getOrDefault("algorithm", "MD5"); boolean sess = algorithm.toLowerCase(Locale.ROOT).endsWith("-sess");
        String hash = sess ? algorithm.substring(0, algorithm.length() - 5) : algorithm;
        if (!hash.equalsIgnoreCase("MD5") && !hash.equalsIgnoreCase("SHA-256")) throw new IOException("Unsupported digest algorithm");
        String qop = fields.get("qop"); if (qop != null && Arrays.stream(qop.split(",")).noneMatch(v -> v.trim().equalsIgnoreCase("auth"))) throw new IOException("Unsupported digest qop");
        if (user.contains("\r") || user.contains("\n")) throw new IOException("Invalid username");
        String path = uri.getRawPath(); if (path == null || path.isEmpty()) path = "/"; if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
        byte[] random = new byte[16]; RNG.nextBytes(random); String cnonce = hex(random), nc = "00000001";
        String ha1 = hash(hash, user + ":" + realm + ":" + password); if (sess) ha1 = hash(hash, ha1 + ":" + nonce + ":" + cnonce);
        String ha2 = hash(hash, "POST:" + path);
        String response = hash(hash, ha1 + ":" + nonce + ":" + (qop == null ? "" : nc + ":" + cnonce + ":auth:") + ha2);
        return "Digest username=" + quote(user) + ", realm=" + quote(realm) + ", nonce=" + quote(nonce) + ", uri=" + quote(path) + ", algorithm=" + algorithm + ", response=" + quote(response)
            + (qop == null ? (sess ? ", cnonce=" + quote(cnonce) : "") : ", qop=auth, nc=" + nc + ", cnonce=" + quote(cnonce)) + (fields.containsKey("opaque") ? ", opaque=" + quote(fields.get("opaque")) : "");
    }
    private static String quote(String v) { return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    private static String hash(String algorithm, String text) throws Exception { return hex(MessageDigest.getInstance(algorithm).digest(text.getBytes(StandardCharsets.UTF_8))); }
    private static String hex(byte[] bytes) { StringBuilder b = new StringBuilder(); for (byte v : bytes) b.append(String.format(Locale.ROOT, "%02x", v & 255)); return b.toString(); }
}
