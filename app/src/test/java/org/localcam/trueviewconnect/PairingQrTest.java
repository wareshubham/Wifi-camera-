package org.localcam.trueviewconnect;

import org.junit.Test;
import static org.junit.Assert.*;

public class PairingQrTest {
    private static final String PREFIX = "l=1&s=ab=0123456789abcdef&E=";
    private static final String END = "&T=+0530&L=en";
    private static final String QR = PREFIX + "SG9tZQ==&P=MTIzNDU2Nzg=" + END;

    @Test public void preservesTemplateAndPadding() {
        assertEquals(QR, PairingQr.rewrite(QR, "Home", "12345678"));
        assertEquals(PREFIX + "Q2Ft&P=YWJjZGVmZ2g=" + END, PairingQr.rewrite(QR, "Cam", "abcdefgh"));
    }

    @Test public void rejectsAmbiguityAndInvalidCredentials() {
        for (String input : new String[]{"WIFI:S:test;;", QR + "&P=QQ==", QR.replace("+", " "), QR.replace("SG9tZQ==", "X")})
            assertThrows(IllegalArgumentException.class, () -> PairingQr.rewrite(input, "Cam", "abcdefgh"));
        assertThrows(IllegalArgumentException.class, () -> PairingQr.rewrite(QR, "Cam", "short"));
        assertThrows(IllegalArgumentException.class, () -> PairingQr.rewrite(QR, "1234567890123456789012345678901é", "abcdefgh"));
    }
}
