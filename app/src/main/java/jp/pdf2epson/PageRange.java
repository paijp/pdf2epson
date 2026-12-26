package jp.pdf2epson;

import java.text.Normalizer;
import java.util.*;

/** "1-3,5,8-" のようなページ指定。空ならすべて。 */
final class PageRange {
    /** 0 始まりのページ番号。指定順、重複は除く。 */
    static List<Integer> parse(String text, int count) {
        String s = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("[、､]", ",").replaceAll("[~〜−–ー]", "-").replaceAll("\\s", "");
        if (s.isEmpty()) s = "1-";
        Set<Integer> r = new LinkedHashSet<>();
        for (String part : s.split(",", -1)) {
            if (!part.matches("\\d{1,6}(-\\d{0,6})?|-\\d{1,6}"))
                throw new IllegalArgumentException("ページ範囲を読み取れません: " + text + " (例: 1-3,5)");
            int d = part.indexOf('-');
            int a = d == 0 ? 1 : Integer.parseInt(d < 0 ? part : part.substring(0, d));
            int b = d < 0 ? a : d == part.length() - 1 ? Math.max(a, count) : Integer.parseInt(part.substring(d + 1));
            if (a < 1 || b < a || b > count)
                throw new IllegalArgumentException("ページ範囲は 1〜" + count + " で指定してください: " + part);
            for (int i = a; i <= b; i++) r.add(i - 1);
        }
        return new ArrayList<>(r);
    }
}
