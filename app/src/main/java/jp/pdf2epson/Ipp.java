package jp.pdf2epson;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.HttpsURLConnection;

/** 必要最小限の IPP クライアント (RFC 8010/8011)。Android に依存しない。 */
final class Ipp {
    static final int PRINT_JOB = 0x0002, GET_JOB = 0x0009, GET_PRINTER = 0x000B;

    static final class Response {
        int status;
        final Map<String, List<String>> attrs = new LinkedHashMap<>();
        List<String> all(String k) { return attrs.getOrDefault(k, Collections.emptyList()); }
        String first(String k) { List<String> v = all(k); return v.isEmpty() ? "" : v.get(0); }
    }

    static final class Request {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private final DataOutputStream out = new DataOutputStream(buf);
        Request(int op, String printerUri) throws IOException {
            out.writeShort(0x0200); out.writeShort(op); out.writeInt(1);
            out.writeByte(0x01);
            text(0x47, "attributes-charset", "utf-8");
            text(0x48, "attributes-natural-language", "en");
            text(0x45, "printer-uri", printerUri);
            text(0x42, "requesting-user-name", "pdf2epson");
        }
        Request text(int tag, String name, String... values) throws IOException {
            for (int i = 0; i < values.length; i++) {
                byte[] n = (i == 0 ? name : "").getBytes(StandardCharsets.UTF_8);
                byte[] v = values[i].getBytes(StandardCharsets.UTF_8);
                out.writeByte(tag); out.writeShort(n.length); out.write(n);
                out.writeShort(v.length); out.write(v);
            }
            return this;
        }
        Request integer(int tag, String name, int v) throws IOException {
            byte[] n = name.getBytes(StandardCharsets.UTF_8);
            out.writeByte(tag); out.writeShort(n.length); out.write(n);
            out.writeShort(4); out.writeInt(v);
            return this;
        }
        Request resolution(String name, int dpi) throws IOException {
            byte[] n = name.getBytes(StandardCharsets.UTF_8);
            out.writeByte(0x32); out.writeShort(n.length); out.write(n);
            out.writeShort(9); out.writeInt(dpi); out.writeInt(dpi); out.writeByte(3);
            return this;
        }
        Request jobGroup() throws IOException { out.writeByte(0x02); return this; }
        byte[] finish() throws IOException { out.writeByte(0x03); return buf.toByteArray(); }
    }

    static Response parse(InputStream in) throws IOException {
        DataInputStream d = new DataInputStream(new BufferedInputStream(in));
        Response r = new Response();
        d.readShort(); r.status = d.readUnsignedShort(); d.readInt();
        String name = "";
        int depth = 0;
        while (true) {
            int tag = d.readUnsignedByte();
            if (tag == 0x03) return r;
            if (tag < 0x10) continue;
            byte[] n = new byte[d.readUnsignedShort()]; d.readFully(n);
            byte[] v = new byte[d.readUnsignedShort()]; d.readFully(v);
            if (tag == 0x37) { depth--; continue; }
            if (depth == 0 && n.length > 0) name = new String(n, StandardCharsets.UTF_8);
            if (tag == 0x34) { depth++; continue; }
            if (depth > 0) continue; // collection の中身は使わない
            r.attrs.computeIfAbsent(name, k -> new ArrayList<>()).add(value(tag, v));
        }
    }

    private static String value(int tag, byte[] v) {
        if ((tag == 0x21 || tag == 0x23) && v.length == 4) return "" + i32(v, 0);
        if (tag == 0x22 && v.length == 1) return v[0] != 0 ? "true" : "false";
        if (tag == 0x32 && v.length == 9) return i32(v, 0) + "x" + i32(v, 4) + (v[8] == 3 ? "dpi" : "dpcm");
        if (tag == 0x33 && v.length == 8) return i32(v, 0) + "-" + i32(v, 4);
        if (tag < 0x20) return "(none)";
        return new String(v, StandardCharsets.UTF_8);
    }
    private static int i32(byte[] b, int o) {
        return (b[o] & 255) << 24 | (b[o + 1] & 255) << 16 | (b[o + 2] & 255) << 8 | (b[o + 3] & 255);
    }

    /** HTTP 426: プリンタが TLS を要求している。 */
    static final class TlsRequired extends IOException {
        TlsRequired() { super("プリンタが暗号化通信を要求しています (HTTP 426)"); }
    }
    /** TLS が必要と分かった接続先。 */
    static final Set<String> tlsHosts = ConcurrentHashMap.newKeySet();
    static PinnedTls tls = new PinnedTls(new ConcurrentHashMap<>());

    static Response send(String host, byte[] head, File doc) throws IOException {
        String h = host.contains(":") ? host : host + ":631";
        HttpURLConnection c = (HttpURLConnection) new URL((tlsHosts.contains(host) ? "https://" : "http://") + h + "/ipp/print").openConnection();
        if (c instanceof HttpsURLConnection) tls.apply((HttpsURLConnection) c, host);
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(180000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/ipp");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setFixedLengthStreamingMode(head.length + (doc == null ? 0L : doc.length()));
            try (OutputStream o = c.getOutputStream()) {
                o.write(head);
                if (doc != null) Files.copy(doc.toPath(), o);
            }
            if (c.getResponseCode() == 426 && !tlsHosts.contains(host)) throw new TlsRequired();
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode() + " " + c.getResponseMessage());
            try (InputStream in = c.getInputStream()) { return parse(in); }
        } finally { c.disconnect(); }
    }
    static String uri(String host) { return (tlsHosts.contains(host) ? "ipps://" : "ipp://") + host + "/ipp/print"; }
}
