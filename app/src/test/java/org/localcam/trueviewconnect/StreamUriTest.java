package org.localcam.trueviewconnect;

import org.junit.Test;
import static org.junit.Assert.*;

public class StreamUriTest {
    private static final String DEVICE = "http://192.168.1.19:8888/onvif/device_service";

    @Test public void validRtspUnchanged() {
        assertEquals("rtsp://192.168.1.19:554/live/0?stream=1", StreamUri.resolve(DEVICE, "rtsp://192.168.1.19:554/live/0?stream=1").toString());
    }
    @Test public void repairsWildcardAddress() {
        assertEquals("rtsp://192.168.1.19:554/live/0", StreamUri.resolve(DEVICE, "rtsp://0.0.0.0:554/live/0").toString());
    }
    @Test public void repairsMissingHost() {
        assertEquals("rtsp://192.168.1.19:554/live/0", StreamUri.resolve(DEVICE, "rtsp://:554/live/0").toString());
    }
    @Test public void usesRtspDefaultPortNotOnvifPort() {
        assertEquals("rtsp://192.168.1.19/live/0", StreamUri.resolve(DEVICE, "/live/0").toString());
    }
    @Test public void escapesInvalidPathCharacters() {
        assertEquals("rtsp://192.168.1.19:554/live%20stream?x=%7B1%7D&y=%20", StreamUri.resolve(DEVICE, "rtsp://192.168.1.19:554/live stream?x={1}&y=%20").toString());
    }
    @Test public void embeddedCredentialsKeptForPrivateImport() {
        assertEquals("user:p%40ss", StreamUri.resolve(DEVICE, "rtsp://user:p%40ss@192.168.1.19:554/live").getRawUserInfo());
    }
    @Test public void quotedAddressAccepted() {
        assertEquals("rtsp://192.168.1.19/live", StreamUri.resolve(DEVICE, "\"rtsp://localhost/live\"").toString());
    }
    @Test(expected=StreamUri.Invalid.class) public void refusesDifferentHost() {
        StreamUri.resolve(DEVICE, "rtsp://192.168.1.20:554/live");
    }
    @Test(expected=StreamUri.Invalid.class) public void refusesNetworkPath() {
        StreamUri.resolve(DEVICE, "//other-device/live");
    }
    @Test(expected=StreamUri.Invalid.class) public void refusesNonRtsp() {
        StreamUri.resolve(DEVICE, "http://192.168.1.19/live");
    }
    @Test(expected=StreamUri.Invalid.class) public void refusesBadPort() {
        StreamUri.resolve(DEVICE, "rtsp://192.168.1.19:99999/live");
    }
    @Test(expected=StreamUri.Invalid.class) public void refusesEmpty() {
        StreamUri.resolve(DEVICE, "rtsp://");
    }
}
