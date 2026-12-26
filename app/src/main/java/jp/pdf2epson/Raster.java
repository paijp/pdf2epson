package jp.pdf2epson;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** PWG Raster (PWG 5102.4) と Apple Raster (URF) の書き出し。 */
final class Raster {
    private final OutputStream out;
    private final boolean urf;
    private final int bpp;
    private byte[] prev;
    private int repeat;

    Raster(OutputStream out, boolean urf, boolean color, int pages) throws IOException {
        this.out = out; this.urf = urf; this.bpp = color ? 3 : 1;
        if (urf) {
            out.write("UNIRAST\0".getBytes(StandardCharsets.US_ASCII));
            out.write(ByteBuffer.allocate(4).putInt(pages).array());
        } else out.write("RaS2".getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * 両面の裏ページに必要な変換 {横, 縦} (-1 は反転)。PWG 5102.4 の sheet-back の規定どおり。
     * tumble は短辺とじ。
     */
    static int[] backTransform(String sheetBack, boolean tumble) {
        switch (sheetBack) {
            case "flipped": return tumble ? new int[]{-1, 1} : new int[]{1, -1};
            case "rotated": return tumble ? new int[]{1, 1} : new int[]{-1, -1};
            case "manual-tumble": return tumble ? new int[]{-1, -1} : new int[]{1, 1};
            default: return new int[]{1, 1};
        }
    }

    void beginPage(int w, int h, int dpi, int pages, String media, boolean duplex, boolean tumble, int[] transform) throws IOException {
        prev = null; repeat = 0;
        if (urf) {
            ByteBuffer b = ByteBuffer.allocate(32);
            b.put((byte) (bpp * 8)).put((byte) (bpp == 3 ? 1 : 0)).put((byte) (!duplex ? 1 : tumble ? 2 : 3)).put((byte) 4);
            b.putInt(12, w).putInt(16, h).putInt(20, dpi);
            out.write(b.array());
            return;
        }
        ByteBuffer b = ByteBuffer.allocate(1796);
        str(b, 0, "PwgRaster");
        b.putInt(272, duplex ? 1 : 0).putInt(368, duplex && tumble ? 1 : 0);
        b.putInt(276, dpi).putInt(280, dpi).putInt(340, 1);
        b.putInt(352, Math.round(w * 72f / dpi)).putInt(356, Math.round(h * 72f / dpi));
        b.putInt(372, w).putInt(376, h).putInt(384, 8).putInt(388, bpp * 8).putInt(392, w * bpp);
        b.putInt(400, bpp == 3 ? 19 : 18).putInt(420, bpp);
        b.putInt(452, pages).putInt(456, transform[0]).putInt(460, transform[1]);
        str(b, 1732, media);
        out.write(b.array());
    }
    private static void str(ByteBuffer b, int at, String s) {
        byte[] v = s.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < Math.min(v.length, 63); i++) b.put(at + i, v[i]);
    }

    /** 1 行分のピクセル。同じ行はまとめて出力する。 */
    void line(byte[] row) throws IOException {
        if (prev != null && repeat < 256 && Arrays.equals(prev, row)) { repeat++; return; }
        flush();
        prev = row.clone(); repeat = 1;
    }
    void endPage() throws IOException { flush(); prev = null; }

    private void flush() throws IOException {
        if (prev == null) return;
        out.write(repeat - 1);
        int n = prev.length / bpp, x = 0;
        while (x < n) {
            int run = 1;
            while (run < 128 && x + run < n && same(x, x + run)) run++;
            if (run > 1 || x == n - 1) {
                out.write(run - 1); out.write(prev, x * bpp, bpp); x += run;
                continue;
            }
            int lit = 1;
            while (lit < 128 && x + lit < n && !(x + lit + 1 < n && same(x + lit, x + lit + 1))) lit++;
            out.write(lit == 1 ? 0 : 257 - lit);
            out.write(prev, x * bpp, lit * bpp);
            x += lit;
        }
    }
    private boolean same(int a, int b) {
        for (int i = 0; i < bpp; i++) if (prev[a * bpp + i] != prev[b * bpp + i]) return false;
        return true;
    }
}
