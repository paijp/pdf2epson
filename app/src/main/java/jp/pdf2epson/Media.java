package jp.pdf2epson;

enum Media {
    A4("iso_a4_210x297mm", 210, 297), A3("iso_a3_297x420mm", 297, 420),
    A5("iso_a5_148x210mm", 148, 210), B5("jis_b5_182x257mm", 182, 257),
    B4("jis_b4_257x364mm", 257, 364), HAGAKI("jpn_hagaki_100x148mm", 100, 148),
    LETTER("na_letter_8.5x11in", 215.9, 279.4);

    final String ipp; final double w, h;
    Media(String ipp, double w, double h) { this.ipp = ipp; this.w = w; this.h = h; }

    /** PDF ページ (ポイント) と一致する用紙。向きは問わず 2mm まで許容。なければ null。 */
    static Media match(double wPt, double hPt) {
        double a = Math.min(wPt, hPt) * 25.4 / 72, b = Math.max(wPt, hPt) * 25.4 / 72;
        for (Media m : values()) if (Math.abs(m.w - a) <= 2 && Math.abs(m.h - b) <= 2) return m;
        return null;
    }
    static int px(double mm, int dpi) { return (int) Math.round(mm / 25.4 * dpi); }
}
