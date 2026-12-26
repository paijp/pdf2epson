package jp.pdf2epson;

import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/** PDF を等倍で画像化し、IPP でプリンタへ直接送る。 */
final class PrintJob {
    String host; File pdf; /* null ならテストページ */ File cacheDir;
    Media media; /* null なら自動 */ boolean color = true, high; int copies = 1;
    String sides = "one-sided"; /* または two-sided-long-edge, two-sided-short-edge */
    String range = ""; /* 空ならすべて */
    private String sheetBack = "normal";
    private List<Integer> selected;
    Consumer<String> log;

    /** 接続確認ボタン用。証明書を登録し直し、つながらないときはポートごとの状態を記録する。 */
    static void check(String host, Consumer<String> log) throws IOException {
        log.accept("接続先 " + host);
        String old = Ipp.tls.pin(host);
        Ipp.tls.forget(host);
        try {
            query(host, log);
            String now = Ipp.tls.pin(host);
            if (old != null && now != null && !old.equals(now)) log.accept("注意: 証明書が前回から変わったので登録し直しました");
        } catch (IOException e) {
            String name = host.split(":")[0];
            for (int port : new int[]{631, 80, 443, 9100, 515}) {
                try (java.net.Socket s = new java.net.Socket()) {
                    s.connect(new java.net.InetSocketAddress(name, port), 2000);
                    log.accept("  ポート " + port + ": 接続可");
                } catch (IOException x) {
                    log.accept("  ポート " + port + ": " + x.getMessage() + (x.getCause() == null ? "" : " / " + x.getCause().getMessage()));
                }
            }
            throw e;
        }
    }

    static Ipp.Response query(String host, Consumer<String> log) throws IOException {
        try { return query1(host, log); }
        catch (Ipp.TlsRequired e) {
            log.accept(e.getMessage() + " -> TLS で再接続");
            Ipp.tlsHosts.add(host);
            return query1(host, log);
        }
    }
    private static Ipp.Response query1(String host, Consumer<String> log) throws IOException {
        Ipp.Request q = new Ipp.Request(Ipp.GET_PRINTER, Ipp.uri(host));
        q.text(0x44, "requested-attributes", KEYS);
        Ipp.Response r = Ipp.send(host, q.finish(), null);
        log.accept("Get-Printer-Attributes status=0x" + Integer.toHexString(r.status));
        for (String k : KEYS) if (r.attrs.containsKey(k)) log.accept("  " + k + " = " + String.join(", ", r.all(k)));
        if (r.status >= 0x400) throw new IOException("プリンタ情報を取得できません (0x" + Integer.toHexString(r.status) + ")");
        return r;
    }
    private static final String[] KEYS = {"printer-make-and-model", "printer-state", "printer-state-reasons",
        "document-format-supported", "media-supported", "media-ready", "print-scaling-supported", "print-color-mode-supported",
        "print-quality-supported", "printer-resolution-supported", "pwg-raster-document-resolution-supported",
        "pwg-raster-document-type-supported", "pwg-raster-document-sheet-back", "sides-supported", "urf-supported", "media-left-margin-supported", "media-top-margin-supported",
        "media-right-margin-supported", "media-bottom-margin-supported"};

    void run() throws Exception {
        Ipp.Response info = query(host, log);
        List<String> formats = info.all("document-format-supported");
        String fmt = formats.contains("image/pwg-raster") ? "image/pwg-raster"
            : formats.contains("image/urf") ? "image/urf" : formats.contains("image/jpeg") ? "image/jpeg" : null;
        if (fmt == null) throw new IOException("対応する送信形式がありません: " + formats);
        int dpi = pickDpi(info, fmt);
        log.accept("形式=" + fmt + " 解像度=" + dpi + " 面=" + sides);
        if (duplex()) {
            if (!info.all("sides-supported").contains(sides)) throw new IOException("このプリンタはこの両面印刷に対応していません");
            if (fmt.equals("image/jpeg")) throw new IOException("このプリンタへの送信形式 (JPEG) では両面印刷できません");
            sheetBack = sheetBack(info, fmt);
            log.accept("裏面の向き=" + sheetBack);
        }

        ParcelFileDescriptor fd = pdf == null ? null : ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer renderer = null;
        try {
            if (fd != null) renderer = new PdfRenderer(fd);
            selected = PageRange.parse(renderer == null ? "" : range, renderer == null ? (duplex() ? 2 : 1) : renderer.getPageCount());
            int pages = selected.size();
            log.accept("印刷ページ数=" + pages);
            // 用紙ごとに連続ページをまとめる。JPEG は 1 ページ 1 ジョブ。
            List<Media> sizes = new ArrayList<>();
            for (int i = 0; i < pages; i++) sizes.add(mediaFor(renderer, selected.get(i)));
            List<String> supported = info.all("media-supported");
            for (Media m : new LinkedHashSet<>(sizes)) if (!supported.isEmpty() && !supported.contains(m.ipp))
                throw new IOException("このプリンタは用紙 " + m + " に対応していません");
            for (int i = 0; i < pages; ) {
                int end = i + 1;
                if (!fmt.equals("image/jpeg")) while (end < pages && sizes.get(end) == sizes.get(i)) end++;
                File doc = File.createTempFile("job", ".bin", cacheDir);
                try {
                    write(doc, fmt, dpi, renderer, i, end, sizes.get(i));
                    submit(info, fmt, dpi, doc, sizes.get(i));
                } finally { doc.delete(); }
                i = end;
            }
        } finally {
            if (renderer != null) renderer.close(); else if (fd != null) fd.close();
        }
    }

    private boolean duplex() { return !sides.equals("one-sided"); }
    private static String sheetBack(Ipp.Response info, String fmt) {
        if (fmt.equals("image/pwg-raster")) {
            String s = info.first("pwg-raster-document-sheet-back");
            return s.isEmpty() ? "normal" : s;
        }
        List<String> urf = info.all("urf-supported");
        return urf.contains("DM2") ? "flipped" : urf.contains("DM3") ? "rotated" : urf.contains("DM4") ? "manual-tumble" : "normal";
    }

    private int pickDpi(Ipp.Response info, String fmt) {
        List<Integer> have = new ArrayList<>();
        if (fmt.equals("image/urf")) {
            for (String s : info.all("urf-supported")) if (s.matches("RS\\d+(-\\d+)*"))
                for (String n : s.substring(2).split("-")) have.add(Integer.parseInt(n));
        } else {
            String key = fmt.equals("image/pwg-raster") ? "pwg-raster-document-resolution-supported" : "printer-resolution-supported";
            for (String s : info.all(key)) if (s.matches("(\\d+)x\\1dpi")) have.add(Integer.parseInt(s.substring(0, s.indexOf('x'))));
        }
        for (int d : new int[]{360, 300, 600, 720}) if (have.contains(d)) return d;
        return have.isEmpty() ? (fmt.equals("image/jpeg") ? 300 : 360) : have.get(0);
    }

    private Media mediaFor(PdfRenderer r, int i) throws IOException {
        if (r == null) return media == null ? Media.A4 : media;
        try (PdfRenderer.Page p = r.openPage(i)) {
            Media m = media != null ? media : Media.match(p.getWidth(), p.getHeight());
            log.accept(String.format(Locale.US, "ページ%d: %.1f x %.1f mm -> %s", i + 1,
                p.getWidth() * 25.4 / 72, p.getHeight() * 25.4 / 72, m));
            if (m == null) throw new IOException("ページ" + (i + 1) + "は定形サイズではありません。用紙を手動で選んでください");
            return m;
        }
    }

    private void write(File doc, String fmt, int dpi, PdfRenderer r, int from, int to, Media m) throws IOException {
        int w = Media.px(m.w, dpi), h = Media.px(m.h, dpi);
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(doc), 1 << 16)) {
            boolean jpeg = fmt.equals("image/jpeg");
            Raster raster = jpeg ? null : new Raster(out, fmt.equals("image/urf"), color, to - from);
            int band = jpeg ? h : Math.min(h, 512);
            Bitmap bmp = Bitmap.createBitmap(w, band, Bitmap.Config.ARGB_8888);
            int[] px = new int[w];
            byte[] row = new byte[w * (color ? 3 : 1)];
            try {
                for (int n = from; n < to; n++) {
                    PdfRenderer.Page page = r == null ? null : r.openPage(selected.get(n));
                    try {
                        Matrix base = matrix(page, dpi, w, h, m);
                        boolean tumble = sides.equals("two-sided-short-edge");
                        int[] flip = duplex() && (n - from) % 2 == 1 ? Raster.backTransform(sheetBack, tumble) : new int[]{1, 1};
                        base.postScale(flip[0], flip[1], w / 2f, h / 2f);
                        if (raster != null) raster.beginPage(w, h, dpi, to - from, m.ipp, duplex(), tumble, flip);
                        for (int y = 0; y < h; y += band) {
                            bmp.eraseColor(Color.WHITE);
                            Matrix mt = new Matrix(base);
                            mt.postTranslate(0, -y);
                            if (page != null) page.render(bmp, null, mt, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                            else drawTest(new Canvas(bmp), mt, m, n);
                            if (raster == null) break;
                            for (int l = 0; l < Math.min(band, h - y); l++) {
                                bmp.getPixels(px, 0, w, 0, l, w, 1);
                                for (int x = 0, o = 0; x < w; x++) {
                                    int c = px[x], R = c >> 16 & 255, G = c >> 8 & 255, B = c & 255;
                                    if (color) { row[o++] = (byte) R; row[o++] = (byte) G; row[o++] = (byte) B; }
                                    else row[o++] = (byte) ((R * 299 + G * 587 + B * 114 + 500) / 1000);
                                }
                                raster.line(row);
                            }
                        }
                        if (raster != null) raster.endPage(); else bmp.compress(Bitmap.CompressFormat.JPEG, 95, out);
                    } finally { if (page != null) page.close(); }
                    log.accept("画像化 " + (selected.get(n) + 1) + " ページ目 " + w + "x" + h + "px");
                }
            } finally { bmp.recycle(); }
        }
    }

    /** ポイント座標を用紙ピクセルへ。倍率は dpi/72 のみ。中央合わせ、横向きは 90 度回転。 */
    private Matrix matrix(PdfRenderer.Page p, int dpi, int w, int h, Media m) {
        double pw = p == null ? m.w * 72 / 25.4 : p.getWidth(), ph = p == null ? m.h * 72 / 25.4 : p.getHeight();
        Matrix t = new Matrix();
        t.postTranslate((float) (-pw / 2), (float) (-ph / 2));
        if (pw > ph) t.postRotate(90);
        t.postScale(dpi / 72f, dpi / 72f);
        t.postTranslate(w / 2f, h / 2f);
        return t;
    }

    /** 縦横 100mm (小さい用紙では 50mm) の線。 */
    private void drawTest(Canvas c, Matrix t, Media m, int page) {
        c.setMatrix(t);
        float mm = 72 / 25.4f, cx = (float) m.w / 2, cy = (float) m.h / 2;
        int len = m.w >= 140 ? 100 : 50;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStrokeWidth(0.2f * mm);
        float x0 = cx - len / 2f, y0 = cy - len / 2f;
        c.drawLine(x0 * mm, y0 * mm, (x0 + len) * mm, y0 * mm, p);
        c.drawLine(x0 * mm, y0 * mm, x0 * mm, (y0 + len) * mm, p);
        for (int i = 0; i <= len; i += 10) {
            c.drawLine((x0 + i) * mm, y0 * mm, (x0 + i) * mm, (y0 + 4) * mm, p);
            c.drawLine(x0 * mm, (y0 + i) * mm, (x0 + 4) * mm, (y0 + i) * mm, p);
        }
        p.setTextSize(4 * mm);
        c.drawText("X / Y = " + len + " mm  (" + m + (page == 0 ? ")" : ") BACK"), (x0 + 10) * mm, (y0 + 15) * mm, p);
    }

    private void submit(Ipp.Response info, String fmt, int dpi, File doc, Media m) throws Exception {
        Ipp.Request q = new Ipp.Request(Ipp.PRINT_JOB, Ipp.uri(host));
        q.text(0x42, "job-name", "pdf2epson");
        q.text(0x49, "document-format", fmt);
        q.jobGroup();
        q.integer(0x21, "copies", copies);
        q.text(0x44, "media", m.ipp);
        q.text(0x44, "sides", sides);
        q.integer(0x23, "print-quality", high ? 5 : 4);
        q.text(0x44, "print-color-mode", color ? "color" : "monochrome");
        if (info.all("print-scaling-supported").contains("none")) q.text(0x44, "print-scaling", "none");
        else log.accept("注意: print-scaling=none は非対応と申告されています");
        if (fmt.equals("image/jpeg")) q.resolution("printer-resolution", dpi);
        log.accept("送信 " + doc.length() / 1024 + " KB");
        Ipp.Response r = Ipp.send(host, q.finish(), doc);
        log.accept("Print-Job status=0x" + Integer.toHexString(r.status) + " " + r.attrs);
        if (r.status >= 0x400) throw new IOException("印刷が拒否されました (0x" + Integer.toHexString(r.status) + ")");
        String id = r.first("job-id");
        if (id.isEmpty()) return;
        String last = "";
        for (int i = 0; i < 60; i++) {
            Ipp.Request g = new Ipp.Request(Ipp.GET_JOB, Ipp.uri(host));
            g.integer(0x21, "job-id", Integer.parseInt(id));
            Ipp.Response j = Ipp.send(host, g.finish(), null);
            String s = "job-state=" + j.first("job-state") + " " + j.all("job-state-reasons");
            if (!s.equals(last)) log.accept(last = s);
            if (j.status >= 0x400) return;
            String st = j.first("job-state");
            if (st.equals("9")) return;
            if (st.equals("7") || st.equals("8")) throw new IOException("プリンタがジョブを中止しました " + j.all("job-state-reasons"));
            Thread.sleep(3000);
        }
    }
}
