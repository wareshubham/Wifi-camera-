package org.localcam.trueviewconnect;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
public class StreamDiagnosticsTest {
    @Test public void describesRealCodecPayloadAndFmtpWithoutSecrets() {
        String result = StreamDiagnostics.sdpSummary("v=0\rm=video\t0 RTP/AVP 98\ra=rtpmap: 98 H265/90000\ra=fmtp:98 sprop-vps=PRIVATE; sprop-sps=PRIVATE\ra=control:rtsps://user:pass@camera/secret\r");
        assertTrue(result.contains("Codec: H265 / payload 98 / clock 90000"));
        assertTrue(result.contains("sprop-vps present"));
        assertTrue(result.contains("sprop-sps present"));
        assertFalse(result.contains("PRIVATE"));
        assertFalse(result.contains("user:pass"));
    }
    @Test public void noInventedCodecWhenMappingIsAbsent() {
        String result = StreamDiagnostics.sdpSummary("m=video 0 RTP/AVP 96\r\n");
        assertTrue(result.contains("codec mappings: 0"));
        assertFalse(result.contains("H264"));
    }
    @Test public void extractsStatusAndAuthWithoutSecrets() throws Exception {
        String msg = "RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"private\", nonce=\"secret\"\r\nContent-Length: 0\r\n\r\n";
        StreamDiagnostics.Response r = StreamDiagnostics.readResponse(new ByteArrayInputStream(msg.getBytes(StandardCharsets.US_ASCII)));
        assertEquals(401,r.code); assertEquals("Digest",r.auth);
    }
    @Test public void detectsSrtpWithoutDisclosingKeys() {
        String result = StreamDiagnostics.sdpSummary("m=video 0 RTP/SAVP 96\r\na=rtpmap:96 H264/90000\r\na=crypto:1 AES_CM_128_HMAC_SHA1_80 inline:SUPERSECRET\r\na=control:rtsps://user:pass@192.168.1.19/live\r\n");
        assertTrue(result.contains("SRTP transport advertised: yes"));
        assertTrue(result.contains("Codec: H264"));
        assertFalse(result.contains("SUPERSECRET")); assertFalse(result.contains("user:pass"));
    }
    @Test public void identifiesRtspErrorWithoutLeakingUrl() {
        String result = StreamDiagnostics.playbackError(new IOException("DESCRIBE 401 rtsps://user:pass@camera/live"));
        assertTrue(result.contains("DESCRIBE 401")); assertFalse(result.contains("user:pass"));
    }
    @Test public void extractsResponseBody() throws Exception {
        String msg = "RTSP/1.0 200 OK\r\nContent-Length: 5\r\n\r\nhello";
        assertEquals("hello",StreamDiagnostics.readResponse(new ByteArrayInputStream(msg.getBytes(StandardCharsets.US_ASCII))).body);
    }
}
