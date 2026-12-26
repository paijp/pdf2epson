package jp.pdf2epson;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.junit.Test;

public class CoreTest {
    private void roundTrip(boolean urf, boolean color) throws Exception {
        int w = 301, h = 700, bpp = color ? 3 : 1;
        Random rnd = new Random(1);
        byte[][] rows = new byte[h][w * bpp];
        for (int y = 0; y < h; y++) {
            if (y >= 100 && y < 500) { Arrays.fill(rows[y], (byte) 255); continue; }
            for (int x = 0; x < w * bpp; x++) rows[y][x] = (byte) (y % 3 == 0 ? rnd.nextInt(256) : rnd.nextInt(2));
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        Raster r = new Raster(o, urf, color, 1);
        r.beginPage(w, h, 360, 1, Media.A4.ipp, true, true, new int[]{-1, 1});
        for (byte[] row : rows) r.line(row);
        r.endPage();
        ByteBuffer b = ByteBuffer.wrap(o.toByteArray());
        int head = urf ? 12 : 4;
        assertEquals(w, b.getInt(head + (urf ? 12 : 372)));
        assertEquals(h, b.getInt(head + (urf ? 16 : 376)));
        if (urf) assertEquals(2, b.get(head + 2));
        else {
            assertEquals(1, b.getInt(head + 272)); assertEquals(1, b.getInt(head + 368));
            assertEquals(-1, b.getInt(head + 456)); assertEquals(1, b.getInt(head + 460));
        }
        b.position(head + (urf ? 32 : 1796));
        for (int y = 0; y < h; ) {
            int rep = (b.get() & 255) + 1;
            byte[] row = new byte[w * bpp];
            for (int x = 0; x < w; ) {
                int c = b.get() & 255;
                assertNotEquals(128, c);
                if (c < 128) {
                    byte[] p = new byte[bpp]; b.get(p);
                    for (int i = 0; i <= c; i++, x++) System.arraycopy(p, 0, row, x * bpp, bpp);
                } else { int n = 257 - c; b.get(row, x * bpp, n * bpp); x += n; }
            }
            for (int i = 0; i < rep; i++) assertArrayEquals("line " + y, rows[y++], row);
        }
        assertEquals(0, b.remaining());
    }
    @Test public void pwg() throws Exception { roundTrip(false, true); roundTrip(false, false); }
    @Test public void urf() throws Exception { roundTrip(true, true); roundTrip(true, false); }
    @Test public void sheetBack() {
        assertArrayEquals(new int[]{1, -1}, Raster.backTransform("flipped", false));
        assertArrayEquals(new int[]{-1, -1}, Raster.backTransform("rotated", false));
        assertArrayEquals(new int[]{1, 1}, Raster.backTransform("rotated", true));
        assertArrayEquals(new int[]{-1, -1}, Raster.backTransform("manual-tumble", true));
        assertArrayEquals(new int[]{1, 1}, Raster.backTransform("normal", false));
    }
    @Test public void pageRange() {
        assertEquals(Arrays.asList(0, 1, 2), PageRange.parse("", 3));
        assertEquals(Arrays.asList(0, 1, 2, 4), PageRange.parse("1-3, 5", 6));
        assertEquals(Arrays.asList(0, 1, 4, 5), PageRange.parse("１〜２、５-", 6));
        assertEquals(Arrays.asList(4, 0, 1), PageRange.parse("5,-2,1", 6));
        for (String bad : new String[]{"0", "7", "3-2", "a", "1,,2", "1-9", "-", "9-"})
            assertThrows(bad, IllegalArgumentException.class, () -> PageRange.parse(bad, 6));
    }
    @Test public void media() {
        assertEquals(Media.A4, Media.match(595, 842));
        assertEquals(Media.A3, Media.match(1191, 842));
        assertNull(Media.match(300, 300));
        assertEquals(2976, Media.px(210, 360));
    }
    @Test public void ippParse() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(new byte[]{2, 0, 0, 0, 0, 0, 0, 1});
        byte[] q = new Ipp.Request(2, "ipp://x/ipp/print").jobGroup().text(0x44, "a", "one", "two")
            .integer(0x21, "job-id", 7).resolution("res", 360).finish();
        b.write(q, 8, q.length - 8);
        Ipp.Response r = Ipp.parse(new ByteArrayInputStream(b.toByteArray()));
        assertEquals(Arrays.asList("one", "two"), r.all("a"));
        assertEquals("7", r.first("job-id"));
        assertEquals("360x360dpi", r.first("res"));
    }
}
