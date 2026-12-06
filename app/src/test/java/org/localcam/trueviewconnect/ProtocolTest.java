package org.localcam.trueviewconnect;

import org.junit.Test;
import static org.junit.Assert.*;
import java.net.URI;

public class ProtocolTest {
    @Test public void wifiEscapesDelimiters() {
        assertEquals("WIFI:T:WPA;S:Home\\;Lab;P:a\\:b\\,c\\\\def;H:false;;", Protocol.wifiQr("Home;Lab", "a:b,c\\def", "WPA", false));
    }
    @Test public void openWifiOmitsPassword() { assertEquals("WIFI:T:nopass;S:Guest;P:;H:true;;", Protocol.wifiQr("Guest", "ignored", "nopass", true)); }
    @Test(expected=IllegalArgumentException.class) public void rejectsShortWpaPassword() { Protocol.wifiQr("Home", "123", "WPA", false); }
    @Test public void credentialsAreEscapedAndPathPreserved() {
        assertEquals("rtsp://u%40ser:p%3Aa%2Fs%25@192.168.0.8:554/live%20one?x=1", Protocol.withCredentials("rtsp://192.168.0.8:554/live%20one?x=1", "u@ser", "p:a/s%"));
    }
    @Test public void stripCredentials() { assertEquals("rtsp://192.168.0.8:554/path?q=1", Protocol.stripUserInfo(URI.create("rtsp://u:p@192.168.0.8:554/path?q=1"))); }
    @Test(expected=IllegalArgumentException.class) public void refusesCrossHostAdvertisement() { Protocol.sameHostEndpoint("http://192.168.0.8/onvif/device_service", "http://192.168.0.9/onvif/media", "http", "https"); }
    @Test(expected=IllegalArgumentException.class) public void refusesHttpsDowngrade() { Protocol.sameHostEndpoint("https://192.168.0.8/onvif/device_service", "http://192.168.0.8/onvif/media", "http", "https"); }
    @Test public void xmlParsesNamespaces() throws Exception { assertEquals("camera", Protocol.first(Protocol.parseXml("<s:x xmlns:s='urn:example'><s:Name>camera</s:Name></s:x>").getDocumentElement(), "Name")); }
    @Test(expected=java.io.IOException.class) public void xmlRejectsDoctype() throws Exception { Protocol.parseXml("<!DOCTYPE x [<!ENTITY bad SYSTEM 'file:///etc/passwd'>]><x>&bad;</x>"); }
    @Test public void digestAuthHeader() throws Exception {
        String h = Onvif.httpAuth("Digest realm=\"camera\", nonce=\"abc\", qop=\"auth,auth-int\", algorithm=MD5", URI.create("http://192.168.0.8/onvif/device_service"), "user", "pass");
        assertTrue(h.contains("qop=auth")); assertTrue(h.contains("uri=\"/onvif/device_service\"")); assertTrue(h.matches(".*response=\"[a-f0-9]{32}\".*")); assertFalse(h.contains("pass"));
    }
    @Test(expected=java.io.IOException.class) public void rejectsCleartextBasic() throws Exception { Onvif.httpAuth("Basic realm=\"camera\"", URI.create("http://192.168.0.8/onvif"), "user", "pass"); }
}
