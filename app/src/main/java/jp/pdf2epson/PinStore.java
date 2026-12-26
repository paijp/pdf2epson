package jp.pdf2epson;

import android.content.SharedPreferences;
import java.util.*;

/** 証明書の指紋を設定に保存する Map。 */
final class PinStore extends AbstractMap<String, String> {
    private final SharedPreferences prefs;
    PinStore(SharedPreferences prefs) { this.prefs = prefs; }
    @Override public String get(Object host) { return prefs.getString("pin:" + host, null); }
    @Override public String put(String host, String pin) {
        String old = get(host); prefs.edit().putString("pin:" + host, pin).apply(); return old;
    }
    @Override public String remove(Object host) {
        String old = get(host); prefs.edit().remove("pin:" + host).apply(); return old;
    }
    @Override public Set<Entry<String, String>> entrySet() { throw new UnsupportedOperationException(); }
}
