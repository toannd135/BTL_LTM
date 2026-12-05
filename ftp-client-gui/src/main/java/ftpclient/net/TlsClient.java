package ftpclient.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.Properties;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class TlsClient {

    private static final String[] PROTOCOLS = {"TLSv1.3", "TLSv1.2"};
    private static final String FINGERPRINT_ALGORITHM = "SHA-256";
    private static final Path DEFAULT_STORE = Path.of(System.getProperty("user.home"), ".ftpclient", "known_hosts");

    private final SSLSocketFactory factory;
    private final PinTrustManager trust;

    TlsClient(String host, int port) throws GeneralSecurityException {
        this(host, port, DEFAULT_STORE);
    }

    TlsClient(String host, int port, Path store) throws GeneralSecurityException {
        this.trust = new PinTrustManager(host + ":" + port, store);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[] {trust}, null);
        this.factory = ctx.getSocketFactory();
    }

    String fingerprint() {
        return trust.lastFingerprint;
    }

    boolean firstUse() {
        return trust.firstUse;
    }

    SSLSocket wrap(Socket plain, String host, int port) throws IOException {
        SSLSocket ssl = (SSLSocket) factory.createSocket(plain, host, port, true);
        ssl.setEnabledProtocols(PROTOCOLS);
        ssl.startHandshake();
        return ssl;
    }

    private static final class PinTrustManager implements X509TrustManager {
        private final String key;
        private final Path store;
        private volatile String lastFingerprint;
        private volatile boolean firstUse;

        PinTrustManager(String key, Path store) {
            this.key = key;
            this.store = store;
        }

        @Override
        public synchronized void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            String fingerprint;
            try {
                fingerprint = HexFormat.of().formatHex(
                        MessageDigest.getInstance(FINGERPRINT_ALGORITHM).digest(chain[0].getEncoded()));
            } catch (GeneralSecurityException e) {
                throw new CertificateException(e);
            }
            lastFingerprint = fingerprint;
            Properties known = load();
            String pinned = known.getProperty(key);
            firstUse = pinned == null;
            if (pinned == null) {
                known.setProperty(key, fingerprint);
                save(known);
            } else if (!pinned.equals(fingerprint)) {
                throw new CertificateException("Chứng chỉ của " + key + " khác với lần kết nối trước. "
                        + "Có thể máy chủ đã đổi chứng chỉ hoặc đang bị nghe lén. Nếu bạn tin tưởng máy chủ, xóa dòng "
                        + key + " trong " + store);
            }
        }

        private Properties load() {
            Properties p = new Properties();
            if (Files.exists(store)) {
                try (InputStream in = Files.newInputStream(store)) {
                    p.load(in);
                } catch (IOException ignored) {
                }
            }
            return p;
        }

        private void save(Properties p) {
            try {
                Files.createDirectories(store.getParent());
                try (OutputStream out = Files.newOutputStream(store)) {
                    p.store(out, "FTP client - dau van tay chung chi da tin (SHA-256)");
                }
            } catch (IOException ignored) {
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("client không dùng chứng chỉ");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
