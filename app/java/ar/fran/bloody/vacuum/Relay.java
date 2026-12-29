package ar.fran.bloody.vacuum;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** HTTPS to the one server whose certificate was in the pairing code. Nothing else is trusted, nothing is logged. */
final class Relay {
    static final class Reply {
        int status;
        byte[] body;
        String etag;
    }

    /** The request never left the phone. */
    static final class NotSent extends IOException {
        NotSent(IOException cause) { super(cause); }
    }

    static final class WrongPin extends CertificateException {}

    private final String base, secret;
    private final byte[] pin;
    private final SSLSocketFactory sockets;

    Relay(String host, int port, String pinHex, String secret) {
        base = "https://" + (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port;
        this.secret = secret;
        pin = new byte[32];
        for (int i = 0; i < 32; i++) pin[i] = (byte) Integer.parseInt(pinHex.substring(2 * i, 2 * i + 2), 16);
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                    throw new CertificateException();
                }

                @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                    if (chain == null || chain.length == 0 || !pinned(chain[0])) throw new WrongPin();
                }

                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            sockets = context.getSocketFactory();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean pinned(Certificate c) {
        try {
            return MessageDigest.isEqual(pin, MessageDigest.getInstance("SHA-256").digest(c.getEncoded()));
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    static boolean wrongPin(Throwable e) {
        for (int i = 0; e != null && i < 10; i++, e = e.getCause()) if (e instanceof WrongPin) return true;
        return false;
    }

    private static final java.util.concurrent.ScheduledThreadPoolExecutor DEADLINES = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "deadline");
        t.setDaemon(true);
        return t;
    });
    static { DEADLINES.setRemoveOnCancelPolicy(true); }

    interface Opened { void opened(HttpsURLConnection c); }

    /** {@code body} null is a GET. {@code etag} may be null. */
    Reply call(String path, String body, String etag, int timeoutMs, int max, Opened opened) throws IOException {
        HttpsURLConnection c;
        byte[] send = body == null ? null : body.getBytes("UTF-8");
        try {
            c = (HttpsURLConnection) new URL(base + path).openConnection(Proxy.NO_PROXY);
            c.setSSLSocketFactory(sockets);
            // The certificate is the identity: the name it was reached by does not matter.
            c.setHostnameVerifier((host, session) -> {
                try {
                    return pinned(session.getPeerCertificates()[0]);
                } catch (IOException e) {
                    return false;
                }
            });
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(5000);
            c.setReadTimeout(timeoutMs);
            if (secret != null) c.setRequestProperty("Authorization", "Bearer " + secret);
            if (etag != null) c.setRequestProperty("If-None-Match", etag);
            if (send != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                // Also keeps the system from resending an order on its own.
                c.setFixedLengthStreamingMode(send.length);
            }
            if (opened != null) opened.opened(c);
            c.connect();
        } catch (IOException e) {
            throw new NotSent(e);
        } catch (RuntimeException e) {
            throw new NotSent(new IOException("Bad address"));
        }
        java.util.concurrent.ScheduledFuture<?> cut = DEADLINES.schedule(c::disconnect, timeoutMs + 1000L, java.util.concurrent.TimeUnit.MILLISECONDS);
        long end = System.nanoTime() + (timeoutMs + 1000L) * 1_000_000;
        try {
            if (send != null) try (OutputStream out = c.getOutputStream()) { out.write(send); }
            Reply r = new Reply();
            r.status = c.getResponseCode();
            r.etag = c.getHeaderField("ETag");
            InputStream in = r.status < 400 ? c.getInputStream() : c.getErrorStream();
            r.body = new byte[0];
            if (in != null) try (InputStream i = in) {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                for (int n; (n = i.read(chunk)) > 0; ) {
                    if (System.nanoTime() - end > 0) throw new IOException("Too slow");
                    if (all.size() + n > max) throw new IOException("Too big");
                    all.write(chunk, 0, n);
                }
                r.body = all.toByteArray();
            }
            return r;
        } catch (RuntimeException e) {
            // The platform's HTTP code can throw these on a broken answer.
            throw new IOException("Bad answer");
        } finally {
            cut.cancel(false);
        }
    }
}
