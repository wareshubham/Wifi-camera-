package org.localcam.trueviewconnect;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.*;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;
import androidx.media3.container.NalUnitUtil;

/** Video-only RTSP-over-TLS/TCP compatibility client. No fabricated codec configuration. */
final class H264Compat implements AutoCloseable {
    interface Listener {
        void status(String message);
        void certificate(String endpoint, String fingerprint);
        default void description(String report) {}
    }
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final byte[] START = {0,0,0,1};
    private final CameraRecord camera;
    private final Surface surface;
    private final Listener listener;
    private volatile boolean stopped;
    private volatile Socket socket;
    private Thread thread;
    private MediaCodec codec;
    private long lastPts = -1;
    private byte[] configuredVps, configuredSps, configuredPps;
    private boolean hevc;
    private long videoPackets, videoFrames;
    private boolean displayed;
    private URI endpoint;
    private BufferedInputStream in;
    private OutputStream out;
    private int seq, nc;
    private String session = "";
    private String challenge = "";
    private String user, password;
    private int videoChannel;
    private long sessionKeepaliveMs = 20000;

    H264Compat(CameraRecord camera, Surface surface, Listener listener) {
        this.camera = camera.copy(); this.surface = surface; this.listener = listener;
    }
    void start() {
        thread = new Thread(this::run, "Camera-Video"); thread.start();
    }
    @Override public void close() {
        stopped = true;
        Socket s = socket;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
        if (thread != null) thread.interrupt();
    }
    private void tell(String s) { if (!stopped) listener.status(s); }
    private void run() {
        String stage = "Connection";
        CameraTlsSocketFactory tls = null;
        try {
            URI input = Protocol.playbackUri(Protocol.withCredentials(camera.rtsp,camera.user,camera.password));
            user = camera.user; password = camera.password;
            if (user.isEmpty() && input.getUserInfo() != null) {
                String[] info = input.getUserInfo().split(":",2); user = info[0]; password = info.length > 1 ? info[1] : "";
            }
            endpoint = URI.create(Protocol.stripUserInfo(input));
            // This compatibility mode is restricted to encrypted streams.
            if (!"rtsps".equalsIgnoreCase(endpoint.getScheme())) throw new IOException("Compatibility mode requires RTSPS.");
            String key = Protocol.tlsEndpoint(endpoint.toString());
            String pin = key.equals(camera.tlsPinEndpoint) ? camera.tlsPin : "";
            tls = new CameraTlsSocketFactory(endpoint,pin);
            tell("Compatibility mode: verifying TLS...");
            socket = tls.createSocket(endpoint.getHost(),endpoint.getPort());
            if (stopped) return;
            socket.setSoTimeout(10000);
            in = new BufferedInputStream(socket.getInputStream(),65536); out = socket.getOutputStream();
            tell("TLS verified: " + tls.verifiedProtocol + ". Requesting video description...");
            stage = "DESCRIBE";
            Response description = request("DESCRIBE",endpoint,"Accept: application/sdp\r\n");
            ensureOk(description,stage);
            if (!stopped) listener.description("Playback DESCRIBE: " + description.code + "\n" + StreamDiagnostics.sdpSummary(description.body));
            Video video = selectVideo(description.body);
            hevc = video.hevc;
            URI base = endpoint;
            String advertisedBase = description.headers.get("content-base");
            if (advertisedBase == null) advertisedBase = description.headers.get("content-location");
            if (advertisedBase != null && !advertisedBase.isEmpty()) base = validateTarget(endpoint.resolve(advertisedBase));
            URI track = controlUri(base,video.control);
            URI aggregate = video.aggregate.isEmpty() || video.aggregate.equals("*") ? endpoint : controlUri(base,video.aggregate);
            tell(codecName() + " video found. " + (video.sps == null || video.pps == null || (hevc && video.vps == null) ? "Waiting for in-band decoder parameters." : "Decoder parameters advertised."));
            stage = "SETUP";
            Response setup = request("SETUP",track,"Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n");
            ensureOk(setup,stage);
            String sess = setup.headers.getOrDefault("session","");
            String[] parts = sess.split(";");
            session = parts[0].trim();
            if (session.isEmpty() || session.length() > 256 || !session.matches("[A-Za-z0-9_.+/-]+")) throw new IOException("Camera did not provide a valid session ID.");
            for (int i=1;i<parts.length;i++) {
                Matcher mm = Pattern.compile("(?i)^\\s*timeout\\s*=\\s*(\\d+)\\s*$").matcher(parts[i]);
                if (mm.matches()) try { sessionKeepaliveMs = Math.max(1000,Math.min(20000,Long.parseLong(mm.group(1))*500)); } catch (NumberFormatException ignored) {}
            }
            String transport = setup.headers.getOrDefault("transport","");
            Matcher channels = Pattern.compile("(?i)interleaved\\s*=\\s*(\\d+)-(\\d+)").matcher(transport);
            if (!transport.toUpperCase(Locale.ROOT).contains("RTP/AVP/TCP") || !channels.find()) throw new IOException("Camera did not accept TCP interleaved RTP.");
            videoChannel = Integer.parseInt(channels.group(1));
            if (videoChannel > 255) throw new IOException("Invalid RTP channel.");
            stage = "PLAY";
            ensureOk(request("PLAY",aggregate,"Range: npt=0.000-\r\n"),stage);
            tell("PLAY accepted. Waiting for " + codecName() + " frames...");
            stage = "RTP video";
            Assembler a = new Assembler(video.vps,video.sps,video.pps,video.payload,hevc);
            long firstMedia = System.nanoTime(), nextReport = firstMedia + 4000000000L;
            long nextKeepalive = System.nanoTime() + sessionKeepaliveMs*1000000L;
            while (!stopped) {
                if (System.nanoTime() >= nextKeepalive) {
                    send("OPTIONS",aggregate,"");
                    nextKeepalive = System.nanoTime() + sessionKeepaliveMs*1000000L;
                }
                int first = in.read(); if (first < 0) throw new EOFException();
                if (first == '$') {
                    int ch = readByte(in), n = readByte(in)*256 + readByte(in);
                    byte[] packet = readBytes(in,n);
                    if (ch == videoChannel) {
                        videoPackets++;
                        Frame frame = a.accept(packet);
                        if (frame != null) {
                            videoFrames++;
                            if (a.ready()) decode(frame,a.vps,a.sps,a.pps);
                        }
                        if (!displayed && System.nanoTime() >= nextReport) {
                            tell(codecName() + " RTP packets: " + videoPackets + "; frames: " + videoFrames + "; " + a.parameterStatus());
                            nextReport = System.nanoTime() + 4000000000L;
                        }
                        if (!displayed && System.nanoTime()-firstMedia > 30000000000L) {
                            throw new IOException("Camera video not rendered after 30 seconds. " + a.parameterStatus() + "; RTP packets " + videoPackets + "; frames " + videoFrames);
                        }
                    }
                } else {
                    Response response = readResponse(first);
                    if (response.code >= 400) throw new IOException("RTSP keepalive returned " + response.code);
                }
            }
        } catch (Exception e) {
            if (!stopped) {
                if (tls != null && tls.certificateRejected && camera.tlsPin.isEmpty() && !tls.presentedFingerprint.isEmpty()) listener.certificate(Protocol.tlsEndpoint(camera.rtsp),tls.presentedFingerprint);
                else tell("Compatibility mode failed at " + stage + ": " + safeError(e) + (stage.equals("RTP video") ? " [packets=" + videoPackets + ", frames=" + videoFrames + "]" : ""));
            }
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} try { codec.release(); } catch (Exception ignored) {} codec = null; }
            Socket s = socket; if (s != null) try { s.close(); } catch (IOException ignored) {}
        }
    }
    private static String safeError(Exception e) {
        if (e instanceof SocketTimeoutException) return "camera response timed out.";
        if (e instanceof EOFException) return "camera closed the connection.";
        if (e instanceof javax.net.ssl.SSLException) return "TLS verification or negotiation failed.";
        String m = e.getMessage();
        if (m != null && m.length() <= 200 && m.matches("[A-Za-z0-9 .,:;()/_-]+") &&
            (m.startsWith("Camera ") || m.startsWith("No H.264") || m.startsWith("No supported H.264") || m.startsWith("SRTP") || m.startsWith("Unsupported ") || m.startsWith("RTSP ") || m.startsWith("Invalid ") || m.startsWith("Missing ") || m.startsWith("Compatibility "))) return m;
        return e.getClass().getSimpleName();
    }

    private URI validateTarget(URI u) throws IOException {
        if (u.getHost() == null || !u.getHost().equalsIgnoreCase(endpoint.getHost()) || u.getRawUserInfo() != null ||
            u.getFragment() != null || !("rtsps".equalsIgnoreCase(u.getScheme()) || "rtsp".equalsIgnoreCase(u.getScheme())) ||
            (u.getPort() != -1 && u.getPort() != endpoint.getPort())) throw new IOException("Invalid camera control endpoint.");
        // All requests remain on the already-verified TLS socket, including RTSP control URIs.
        return u;
    }
    private URI controlUri(URI base,String control) throws IOException {
        if (control.equals("*")) return base;
        URI c = URI.create(control);
        if (c.isAbsolute() || control.startsWith("/")) return validateTarget(base.resolve(c));
        String b = base.toASCIIString();
        int q = b.indexOf('?'); if (q >= 0) b = b.substring(0,q);
        return validateTarget(URI.create(b + (b.endsWith("/") ? "" : "/") + control));
    }
    private static void ensureOk(Response r,String method) throws IOException {
        if (r.code != 200) throw new IOException("RTSP " + method + " " + r.code + (r.code == 401 ? " (credentials required or rejected)." : "."));
    }
    private Response request(String method,URI target,String extra) throws Exception {
        send(method,target,extra);
        Response response = nextResponse();
        if (response.code == 401) {
            if (user.isEmpty()) return response;
            challenge = response.headers.getOrDefault("www-authenticate","");
            if (!challenge.regionMatches(true,0,"Digest ",0,7)) throw new IOException("Unsupported RTSP authentication.");
            nc = 0; send(method,target,extra); response = nextResponse();
        }
        return response;
    }
    private void send(String method,URI target,String extra) throws Exception {
        validateTarget(target);
        String uri = target.toASCIIString();
        String auth = challenge.isEmpty() ? "" : "Authorization: " + digest(challenge,user,password,method,uri,++nc) + "\r\n";
        String text = method + " " + uri + " RTSP/1.0\r\nCSeq: " + (++seq) + "\r\nUser-Agent: TrueViewConnect/0.1.6\r\n" +
            (session.isEmpty() ? "" : "Session: " + session + "\r\n") + auth + extra + "\r\n";
        out.write(text.getBytes(StandardCharsets.UTF_8)); out.flush();
    }
    static String digest(String challenge,String user,String pass,String method,String uri,int count) throws Exception {
        Map<String,String> fields = new HashMap<>();
        Matcher m = Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"((?:\\\\.|[^\"\\\\])*)\"|([^,\\s]+))").matcher(challenge.substring(7));
        while(m.find()) fields.put(m.group(1).toLowerCase(Locale.ROOT),m.group(2)!=null?m.group(2).replaceAll("\\\\(.)","$1"):m.group(3));
        String realm=fields.get("realm"), nonce=fields.get("nonce");
        if(realm==null || nonce==null) throw new IOException("Invalid RTSP digest challenge.");
        String algorithm=fields.getOrDefault("algorithm","MD5");
        boolean sess=algorithm.toLowerCase(Locale.ROOT).endsWith("-sess");
        String hash=sess?algorithm.substring(0,algorithm.length()-5):algorithm;
        if(!hash.equalsIgnoreCase("MD5")&&!hash.equalsIgnoreCase("SHA-256")) throw new IOException("Unsupported RTSP digest algorithm.");
        String qop=fields.get("qop");
        if(qop!=null&&!Arrays.stream(qop.split(",")).anyMatch(x->x.trim().equalsIgnoreCase("auth"))) throw new IOException("Unsupported RTSP digest qop.");
        byte[] random=new byte[16];new SecureRandom().nextBytes(random);
        String cnonce=hex(random), nc=String.format(Locale.ROOT,"%08x",count);
        String ha1=hash(hash,user+":"+realm+":"+pass); if(sess)ha1=hash(hash,ha1+":"+nonce+":"+cnonce);
        String ha2=hash(hash,method+":"+uri);
        String response=hash(hash,ha1+":"+nonce+":"+(qop==null?"":nc+":"+cnonce+":auth:")+ha2);
        return "Digest username="+quote(user)+", realm="+quote(realm)+", nonce="+quote(nonce)+", uri="+quote(uri)+", response="+quote(response)+", algorithm="+algorithm+
            (qop==null?(sess?", cnonce="+quote(cnonce):""):", qop=auth, nc="+nc+", cnonce="+quote(cnonce))+
            (fields.containsKey("opaque")?", opaque="+quote(fields.get("opaque")):"");
    }
    private static String quote(String s) throws IOException {
        if(s.indexOf('\r')>=0||s.indexOf('\n')>=0)throw new IOException("Invalid authentication parameter.");
        return "\""+s.replace("\\","\\\\").replace("\"","\\\"")+"\"";
    }
    private static String hash(String alg,String s)throws Exception{return hex(MessageDigest.getInstance(alg).digest(s.getBytes(StandardCharsets.UTF_8)));}
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(String.format(Locale.ROOT,"%02x",v&255));return s.toString();}

    private static class Response {
        int code;
        Map<String,String> headers=new HashMap<>();
        String body="";
    }
    private Response nextResponse() throws IOException {
        for(int i=0;i<1000;i++){
            int b=readByte(in);
            if(b!='$')return readResponse(b);
            readByte(in);readBytes(in,readByte(in)*256+readByte(in));
        }
        throw new IOException("Too many media packets before RTSP response.");
    }
    private Response readResponse(int first) throws IOException {
        Matcher match=Pattern.compile("^RTSP/\\d\\.\\d\\s+(\\d{3})(?:\\s.*)?$").matcher(line(in,first));
        if(!match.matches())throw new IOException("Invalid RTSP response.");
        Response r=new Response();r.code=Integer.parseInt(match.group(1));
        for(int i=0;i<100;i++){
            String line=line(in,readByte(in));
            if(line.isEmpty()){
                int size;
                try{size=Integer.parseInt(r.headers.getOrDefault("content-length","0"));}catch(NumberFormatException e){throw new IOException("Invalid RTSP response length.");}
                if(size<0||size>262144)throw new IOException("Invalid RTSP response length.");
                r.body=new String(readBytes(in,size),StandardCharsets.UTF_8);return r;
            }
            int split=line.indexOf(':');if(split<1)continue;
            String key=line.substring(0,split).trim().toLowerCase(Locale.ROOT), value=line.substring(split+1).trim();
            if(key.equals("www-authenticate") && r.headers.containsKey(key) && !value.regionMatches(true,0,"Digest ",0,7))continue;
            r.headers.put(key,value);
        }
        throw new IOException("Invalid RTSP header count.");
    }
    private static String line(InputStream in,int first)throws IOException{
        ByteArrayOutputStream s=new ByteArrayOutputStream();int b=first;
        for(int i=0;i<8192;i++){
            if(b=='\n')return new String(s.toByteArray(),StandardCharsets.UTF_8).replaceFirst("\\r$","");
            s.write(b);b=readByte(in);
        }
        throw new IOException("Invalid RTSP header length.");
    }
    private static int readByte(InputStream in)throws IOException{int b=in.read();if(b<0)throw new EOFException();return b;}
    private static byte[] readBytes(InputStream in,int n)throws IOException{byte[] b=new byte[n];for(int i=0;i<n;){int k=in.read(b,i,n-i);if(k<0)throw new EOFException();i+=k;}return b;}

    static final class Video {
        int payload; boolean hevc; String control="",aggregate="";byte[] vps,sps,pps;
    }
    static Video selectVideo(String sdp)throws IOException{
        String aggregate="";List<String> section=new ArrayList<>();List<List<String>> tracks=new ArrayList<>();
        boolean media=false;
        for(String raw:sdp.split("\\r\\n|\\n|\\r")){
            String l=raw.trim();
            if(l.regionMatches(true,0,"m=",0,2)){media=true;section=new ArrayList<>();tracks.add(section);}
            if(media)section.add(l);else if(l.regionMatches(true,0,"a=control:",0,10))aggregate=l.substring(10).trim();
            if(!media && (l.regionMatches(true,0,"a=crypto:",0,9)||l.regionMatches(true,0,"a=key-mgmt:",0,11))) throw new IOException("SRTP media encryption is not supported by this compatibility mode.");
        }
        for(List<String> track:tracks){
            if(track.isEmpty()||!track.get(0).regionMatches(true,0,"m=",0,2))continue;
            String[] m=track.get(0).substring(2).trim().split("\\s+");if(m.length<4||!m[0].equalsIgnoreCase("video"))continue;
            for(String l:track){
                Matcher map=Pattern.compile("(?i)^a=rtpmap:\\s*(\\d{1,3})\\s+(H264|H265|HEVC)\\s*/\\s*90000(?:\\s*/\\s*\\d+)?$").matcher(l);
                if(!map.matches())continue;
                if(m[2].toUpperCase(Locale.ROOT).contains("SAVP"))throw new IOException("SRTP media encryption is not supported by this compatibility mode.");
                if(!m[2].equalsIgnoreCase("RTP/AVP")&&!m[2].equalsIgnoreCase("RTP/AVP/TCP"))throw new IOException("Unsupported RTP video transport.");
                Video v=new Video();v.payload=Integer.parseInt(map.group(1));v.aggregate=aggregate;v.hevc=!map.group(2).equalsIgnoreCase("H264");
                if(v.payload>127||!Arrays.asList(m).subList(3,m.length).contains(map.group(1)))continue;
                for(String a:track){
                    String lower=a.toLowerCase(Locale.ROOT);
                    if(lower.startsWith("a=crypto:")||lower.startsWith("a=key-mgmt:"))throw new IOException("SRTP media encryption is not supported by this compatibility mode.");
                    if(lower.startsWith("a=control:"))v.control=a.substring(10).trim();
                    Matcher fmtp=Pattern.compile("(?i)^a=fmtp:\\s*(\\d{1,3})\\s+(.+)$").matcher(a);
                    if(fmtp.matches() && Integer.parseInt(fmtp.group(1))==v.payload){
                        for(String entry:fmtp.group(2).split(";")){
                            String[] kv=entry.trim().split("=",2);
                            if(kv.length!=2)continue;
                            String name=kv[0].trim().toLowerCase(Locale.ROOT), value=kv[1].trim();
                            if(v.hevc && name.equals("sprop-max-don-diff") && !value.equals("0"))
                                throw new IOException("Unsupported HEVC decoding-order interleaving.");
                            if(v.hevc && name.equals("tx-mode") && !value.equalsIgnoreCase("SRST"))
                                throw new IOException("Unsupported multi-stream HEVC transmission mode.");
                            if(!v.hevc && name.equals("packetization-mode") && value.equals("2"))
                                throw new IOException("Unsupported H.264 interleaved packetization.");
                            if((!v.hevc && name.equals("sprop-parameter-sets")) ||
                               (v.hevc && (name.equals("sprop-vps")||name.equals("sprop-sps")||name.equals("sprop-pps")))){
                                for(String encoded:value.split(","))try{
                                    byte[] nal=Base64.getDecoder().decode(encoded.trim());
                                    if(nal.length<(v.hevc?2:1)||nal.length>65536)continue;
                                    int type=v.hevc?(nal[0]&126)>>1:nal[0]&31;
                                    if(v.hevc&&type==32)v.vps=nal;
                                    else if(type==(v.hevc?33:7))v.sps=nal;
                                    else if(type==(v.hevc?34:8))v.pps=nal;
                                }catch(IllegalArgumentException ignored){}
                            }
                        }
                    }
                }
                if(v.control.isEmpty())throw new IOException("Missing video control URI.");
                return v;
            }
        }
        throw new IOException("No supported H.264 or H.265 video track advertised.");
    }

    static final class Frame {
        final byte[] bytes; final long timestamp; final boolean key;
        Frame(byte[] bytes,long timestamp,boolean key){this.bytes=bytes;this.timestamp=timestamp;this.key=key;}
    }
    static final class Assembler {
        byte[] vps,sps,pps;
        final int payload;
        final boolean hevc;
        int fragmentType=-1;
        long timestamp=-1;int sequence=-1;boolean broken, key, hasVcl;
        ByteArrayOutputStream au=new ByteArrayOutputStream(),fragment;
        Assembler(byte[] sps,byte[] pps,int payload){this(null,sps,pps,payload,false);}
        Assembler(byte[] vps,byte[] sps,byte[] pps,int payload,boolean hevc){this.vps=vps;this.sps=sps;this.pps=pps;this.payload=payload;this.hevc=hevc;}
        boolean ready(){return sps!=null&&pps!=null&&(!hevc||vps!=null);}
        String parameterStatus(){return (hevc?"VPS "+(vps==null?"missing":"received")+", ":"")+"SPS "+(sps==null?"missing":"received")+", PPS "+(pps==null?"missing":"received");}
        Frame accept(byte[] b)throws IOException{
            if(b.length<12||(b[0]&0xc0)!=0x80||(b[1]&127)!=payload)return null;
            int pos=12+4*(b[0]&15),end=b.length;
            if(pos>end)return null;
            if((b[0]&16)!=0){if(pos+4>end)return null;int words=(b[pos+2]&255)*256+(b[pos+3]&255);pos+=4+4*words;}
            if((b[0]&32)!=0){int pad=b[end-1]&255;if(pad==0||pad>end-pos)return null;end-=pad;}
            if(pos>=end)return null;
            int seq=(b[2]&255)*256+(b[3]&255);
            long ts=((b[4]&255L)<<24)|((b[5]&255L)<<16)|((b[6]&255L)<<8)|(b[7]&255L);
            boolean gap=sequence!=-1&&seq!=((sequence+1)&65535);
            if(timestamp!=ts){au.reset();fragment=null;broken=false;key=false;hasVcl=false;timestamp=ts;}
            else if(gap){broken=true;fragment=null;}
            sequence=seq;
            int type=hevc?(b[pos]&126)>>1:b[pos]&31;
            if(hevc) {
                if(end-pos<2 || (b[pos]&128)!=0 || (b[pos+1]&7)==0) { broken=true;fragment=null; }
                else if(type<48) { if(fragment!=null){broken=true;fragment=null;} nal(b,pos,end-pos); }
                else if(type==48) {
                    if(fragment!=null){broken=true;fragment=null;}
                    pos+=2;
                    // RFC 7798 AP, without DONL/DOND (the default when SDP omits fmtp).
                    int start=pos, count=0;
                    while(pos+2<=end){
                        int n=(b[pos]&255)*256+(b[pos+1]&255);pos+=2;
                        if(n<2||pos+n>end||((b[pos]&126)>>1)>=48){broken=true;break;}
                        pos+=n;count++;
                    }
                    if(pos!=end||count<2)broken=true;
                    if(!broken){pos=start;while(pos<end){int n=(b[pos]&255)*256+(b[pos+1]&255);pos+=2;nal(b,pos,n);pos+=n;}}
                } else if(type==49 && end-pos>3) {
                    int header=b[pos+2]&255, fuType=header&63;
                    boolean start=(header&128)!=0, finish=(header&64)!=0;
                    if((start&&finish)||fuType>=48){broken=true;fragment=null;}
                    else {
                        if(start){
                            if(fragment!=null)broken=true;
                            fragment=new ByteArrayOutputStream();
                            fragmentType=fuType;
                            fragment.write((b[pos]&129)|(fuType<<1));
                            fragment.write(b[pos+1]&255);
                        }
                        if(fragment==null||fragmentType!=fuType){broken=true;fragment=null;}
                        else {
                            if(fragment.size()+end-pos-3>LIMIT)throw new IOException("Camera video frame exceeds buffer limit.");
                            fragment.write(b,pos+3,end-pos-3);
                            if(finish){byte[] f=fragment.toByteArray();nal(f,0,f.length);fragment=null;}
                        }
                    }
                } else {broken=true;fragment=null;}
            } else if(type>0&&type<24)nal(b,pos,end-pos);
            else if(type==24){
                pos++;while(pos+2<=end){int n=(b[pos]&255)*256+(b[pos+1]&255);pos+=2;if(n==0||pos+n>end){broken=true;break;}nal(b,pos,n);pos+=n;}
                if(pos!=end)broken=true;
            }else if(type==28&&pos+2<end){
                int header=b[pos+1]&255;
                if((header&128)!=0){fragment=new ByteArrayOutputStream();fragment.write((b[pos]&224)|(header&31));}
                if(fragment==null){broken=true;}else{
                    if(fragment.size()+end-pos-2>LIMIT)throw new IOException("Camera video frame exceeds buffer limit.");
                    fragment.write(b,pos+2,end-pos-2);
                    if((header&64)!=0){byte[] f=fragment.toByteArray();nal(f,0,f.length);fragment=null;}
                }
            }else{broken=true;fragment=null;}
            if((b[1]&128)!=0){
                Frame f=!broken&&fragment==null&&hasVcl?new Frame(au.toByteArray(),timestamp,key):null;
                au.reset();fragment=null;broken=false;key=false;hasVcl=false;return f;
            }
            return null;
        }
        private void nal(byte[] b,int offset,int n)throws IOException{
            if(n<=0)return;
            if(hevc && (n<2||(b[offset]&128)!=0||(b[offset+1]&7)==0)){broken=true;return;}
            int type=hevc?(b[offset]&126)>>1:b[offset]&31;
            if(!broken){
                if(hevc&&type==32&&n<=65536)vps=Arrays.copyOfRange(b,offset,offset+n);
                if(type==(hevc?33:7)&&n<=65536)sps=Arrays.copyOfRange(b,offset,offset+n);
                if(type==(hevc?34:8)&&n<=65536)pps=Arrays.copyOfRange(b,offset,offset+n);
            }
            if(hevc?type<=31:type>=1&&type<=5)hasVcl=true;
            if(hevc?(type>=16&&type<=21):type==5)key=true;
            if(au.size()+4+n>LIMIT)throw new IOException("Camera video frame exceeds buffer limit.");
            au.write(START,0,START.length);au.write(b,offset,n);
        }
    }
    private static byte[] annex(byte[] nal){byte[] r=new byte[nal.length+4];System.arraycopy(START,0,r,0,4);System.arraycopy(nal,0,r,4,nal.length);return r;}
    private long previousTimestamp=-1, elapsedTicks=0;
    private String codecName(){return hevc?"H.265/HEVC":"H.264/AVC";}
    private void decode(Frame frame,byte[] vps,byte[] sps,byte[] pps)throws Exception{
        if(stopped||!surface.isValid())return;
        if(codec==null||!Arrays.equals(configuredVps,vps)||!Arrays.equals(configuredSps,sps)||!Arrays.equals(configuredPps,pps)){
            if(!frame.key)return;
            if(codec!=null){try{codec.stop();}finally{codec.release();codec=null;}}
            int width,height;
            if(hevc){
                NalUnitUtil.H265SpsData info=NalUnitUtil.parseH265SpsNalUnit(sps,0,sps.length,null);
                width=info.width;height=info.height;
            }else{
                NalUnitUtil.SpsData info=NalUnitUtil.parseSpsNalUnit(sps,0,sps.length);
                width=info.width;height=info.height;
            }
            if(width<=0||height<=0||width>8192||height>8192)throw new IOException("Invalid video dimensions.");
            String mime=hevc?"video/hevc":"video/avc";
            MediaFormat format=MediaFormat.createVideoFormat(mime,width,height);
            if(hevc){
                ByteArrayOutputStream csd=new ByteArrayOutputStream();
                csd.write(annex(vps));csd.write(annex(sps));csd.write(annex(pps));
                format.setByteBuffer("csd-0",java.nio.ByteBuffer.wrap(csd.toByteArray()));
            }else{
                format.setByteBuffer("csd-0",java.nio.ByteBuffer.wrap(annex(sps)));
                format.setByteBuffer("csd-1",java.nio.ByteBuffer.wrap(annex(pps)));
            }
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,LIMIT);
            codec=MediaCodec.createDecoderByType(mime);codec.configure(format,surface,null,0);codec.start();
            configuredVps=vps==null?null:vps.clone();configuredSps=sps.clone();configuredPps=pps.clone();
            tell(codecName()+" decoder configured: "+width+" x "+height+".");

        }
        if(previousTimestamp!=-1){long delta=(frame.timestamp-previousTimestamp)&0xffffffffL;if(delta<900000)elapsedTicks+=delta;}
        previousTimestamp=frame.timestamp;
        long pts=Math.max(lastPts+1,elapsedTicks*1000000L/90000);lastPts=pts;
        drain();
        int index=codec.dequeueInputBuffer(10000);
        if(index<0)return;
        java.nio.ByteBuffer buffer=codec.getInputBuffer(index);
        if(buffer==null||frame.bytes.length>buffer.capacity())throw new IOException("Camera video frame exceeds decoder buffer.");
        buffer.clear();buffer.put(frame.bytes);
        codec.queueInputBuffer(index,0,frame.bytes.length,pts,frame.key?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
        drain();
    }
    private void drain(){
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        for(int i=0;i<16;i++){
            int idx=codec.dequeueOutputBuffer(info,0);
            if(idx>=0){codec.releaseOutputBuffer(idx,true);if(!displayed){displayed=true;tell("Encrypted "+codecName()+" live video - compatibility mode (video only).");}}
            else if(idx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)continue;else break;
        }
    }
}
