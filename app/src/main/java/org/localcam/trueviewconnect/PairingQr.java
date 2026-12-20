package org.localcam.trueviewconnect;

import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

final class PairingQr {
    // Match only the observed layout. The second '=' and the literal '+' are significant.
    private static final Pattern FORMAT = Pattern.compile(
        "(l=[0-9]&s=[A-Za-z0-9_]{2}=[A-Za-z0-9_]{16}&E=)([A-Za-z0-9+/]+=*)&P=([A-Za-z0-9+/]+=*)(&T=[+][0-9]{4}&L=[a-zA-Z]{2})");

    static String rewrite(String source, String ssid, String password) {
        if (source.length() > 512) throw new IllegalArgumentException();
        Matcher m = FORMAT.matcher(source);
        if (!m.matches()) throw new IllegalArgumentException();
        Base64.Decoder decoder = Base64.getDecoder();
        Base64.Encoder encoder = Base64.getEncoder();
        for (int i = 2; i <= 3; i++) {
            byte[] bytes = decoder.decode(m.group(i));
            if (!encoder.encodeToString(bytes).equals(m.group(i))
                    || bytes.length > (i == 2 ? 32 : 64)) throw new IllegalArgumentException();
        }
        byte[] name = ssid.getBytes(UTF_8);
        if (name.length < 1 || name.length > 32 || ssid.contains("\0")
                || !password.matches("[ -~]{8,63}")) throw new IllegalArgumentException();
        return m.group(1) + encoder.encodeToString(name) + "&P="
            + encoder.encodeToString(password.getBytes(UTF_8)) + m.group(4);
    }
}
