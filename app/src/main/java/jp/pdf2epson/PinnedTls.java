package jp.pdf2epson;

import java.io.IOException;
import java.security.*;
import java.security.cert.*;
import java.util.Map;
import javax.net.ssl.*;

/**
 * プリンタの証明書は自己署名なので認証局では検証できない。
 * 初回の証明書の指紋を接続先ごとに記録し、以後は一致するときだけ接続する。
 */
final class PinnedTls {
    private final Map<String, String> pins;
    PinnedTls(Map<String, String> pins) { this.pins = pins; }

    void forget(String host) { pins.remove(host); }
    String pin(String host) { return pins.get(host); }

    void apply(HttpsURLConnection c, String host) throws IOException {
        X509TrustManager tm = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] x, String a) throws CertificateException { throw new CertificateException(); }
            @Override public void checkServerTrusted(X509Certificate[] x, String a) throws CertificateException {
                String now = sha256(x[0]), old = pins.putIfAbsent(host, now);
                if (old != null && !old.equals(now)) throw new CertificateException(
                    "プリンタの証明書が前回と違います。心当たりがあれば「接続確認」で登録し直してください");
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        try {
            SSLContext s = SSLContext.getInstance("TLS");
            s.init(null, new TrustManager[]{tm}, null);
            c.setSSLSocketFactory(s.getSocketFactory());
        } catch (GeneralSecurityException e) { throw new IOException(e); }
        // 名前は IP と一致しないのが普通。相手の確認は上の指紋で行う。
        c.setHostnameVerifier((name, session) -> {
            try { return sha256(session.getPeerCertificates()[0]).equals(pins.get(host)); }
            catch (Exception e) { return false; }
        });
    }
    private static String sha256(java.security.cert.Certificate c) throws CertificateException {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(c.getEncoded())) b.append(String.format("%02x", x));
            return b.toString();
        } catch (NoSuchAlgorithmException e) { throw new CertificateException(e); }
    }
}
