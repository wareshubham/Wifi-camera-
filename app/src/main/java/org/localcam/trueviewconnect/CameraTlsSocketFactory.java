package org.localcam.trueviewconnect;

import java.io.IOException;
import java.net.*;
import java.security.*;
import java.security.cert.*;
import java.util.Locale;
import javax.net.SocketFactory;
import javax.net.ssl.*;

/** RTSPS transport, restricted to the selected camera's host and port.
 * System trust and hostname validation are used by default; a user-approved
 * exact leaf-certificate pin is the only alternative. Never fall back to cleartext.
 */
final class CameraTlsSocketFactory extends SocketFactory {
    private final String host;
    private final int port;
    private final String pin;
    private final SSLSocketFactory tls;
    volatile String presentedFingerprint = "";
    volatile boolean certificateRejected = false;
    volatile String verifiedProtocol = "not completed";

    CameraTlsSocketFactory(URI uri, String pin) throws GeneralSecurityException {
        host = uri.getHost(); port = uri.getPort(); this.pin = pin == null ? "" : pin;
        if (host == null || port < 1) throw new GeneralSecurityException("Invalid secure camera endpoint");
        if (!this.pin.isEmpty() && !this.pin.matches("[0-9a-f]{64}")) throw new GeneralSecurityException("Invalid certificate pin");
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore)null);
        X509TrustManager system = null;
        for (TrustManager t : tmf.getTrustManagers()) if (t instanceof X509TrustManager) { system = (X509TrustManager)t; break; }
        if (system == null) throw new GeneralSecurityException("No system certificate trust manager");
        final X509TrustManager trusted = system;
        X509TrustManager cameraTrust = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return trusted.getAcceptedIssuers(); }
            @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException { trusted.checkClientTrusted(chain, auth); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing camera certificate");
                presentedFingerprint = fingerprint(chain[0]);
                try {
                    chain[0].checkValidity();
                    if (CameraTlsSocketFactory.this.pin.isEmpty()) trusted.checkServerTrusted(chain, auth);
                    else if (!matches(CameraTlsSocketFactory.this.pin, presentedFingerprint)) throw new CertificateException("Camera certificate pin mismatch");
                } catch (CertificateException e) { certificateRejected = true; throw e; }
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{cameraTrust}, new SecureRandom());
        tls = context.getSocketFactory();
    }

    static String fingerprint(X509Certificate certificate) throws CertificateException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
            StringBuilder result = new StringBuilder(64);
            for (byte b : digest) result.append(String.format(Locale.ROOT, "%02x", b & 255));
            return result.toString();
        } catch (GeneralSecurityException e) { throw new CertificateException("Could not fingerprint certificate", e); }
    }
    static boolean matches(String expected, String actual) {
        return expected != null && actual != null && expected.matches("[0-9a-f]{64}") && actual.matches("[0-9a-f]{64}") &&
            MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII), actual.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
    private static String bareHost(String h) {
        return h != null && h.startsWith("[") && h.endsWith("]") ? h.substring(1,h.length()-1) : h;
    }
    private Socket connect(String requestedHost, int requestedPort, InetAddress local, int localPort) throws IOException {
        if (requestedHost == null || !bareHost(host).equalsIgnoreCase(bareHost(requestedHost)) || port != requestedPort)
            throw new IOException("RTSPS redirect to a different endpoint was blocked");
        Socket tcp = new Socket();
        SSLSocket socket = null;
        try {
            if (local != null || localPort != 0) tcp.bind(new InetSocketAddress(local, localPort));
            tcp.connect(new InetSocketAddress(bareHost(host), port), 7000);
            socket = (SSLSocket)tls.createSocket(tcp, bareHost(host), port, true);
            java.util.List<String> enabled = new java.util.ArrayList<>();
            for (String p : socket.getSupportedProtocols()) if (p.equals("TLSv1.2") || p.equals("TLSv1.3")) enabled.add(p);
            if (enabled.isEmpty()) throw new SSLException("TLS 1.2 or newer is unavailable");
            socket.setEnabledProtocols(enabled.toArray(new String[0]));
            socket.setSoTimeout(8000);
            socket.startHandshake();
            if (pin.isEmpty() && !HttpsURLConnection.getDefaultHostnameVerifier().verify(bareHost(host), socket.getSession())) {
                certificateRejected = true;
                throw new SSLPeerUnverifiedException("Camera certificate does not identify this host");
            }
            verifiedProtocol = socket.getSession().getProtocol();
            socket.setSoTimeout(0);
            return socket;
        } catch (IOException | RuntimeException e) {
            try { if (socket != null) socket.close(); else tcp.close(); } catch (IOException ignored) {}
            throw e;
        }
    }
    @Override public Socket createSocket() throws IOException { throw new IOException("RTSPS requires a specific host and port"); }
    @Override public Socket createSocket(String h, int p) throws IOException { return connect(h,p,null,0); }
    @Override public Socket createSocket(String h, int p, InetAddress local, int lp) throws IOException { return connect(h,p,local,lp); }
    @Override public Socket createSocket(InetAddress h, int p) throws IOException { return connect(h.getHostAddress(),p,null,0); }
    @Override public Socket createSocket(InetAddress h, int p, InetAddress local, int lp) throws IOException { return connect(h.getHostAddress(),p,local,lp); }
}
