package jp.pdf2epson;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    static final String INSTALL_STATUS = "jp.pdf2epson.INSTALL_STATUS";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StringBuilder logText = new StringBuilder();
    private SharedPreferences prefs;
    private LinearLayout root;
    private TextView logView, fileView, status;
    private Spinner printer, media, sides, color, quality;
    private EditText host, copies;
    private Button print, test;
    private File pdf;
    private int current;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        Ipp.tls = new PinnedTls(new PinStore(prefs));
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.setFitsSystemWindows(true);
        sv.addView(root);
        setContentView(sv);

        label("pdf2epson " + BuildConfig.VERSION_NAME);
        fileView = label("PDF: 未選択");
        button("PDF を選ぶ", v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), 1));
        printer = spinner("プリンタ", "プリンタ1 (5160FT)", "プリンタ2 (634T)");
        List<String> sizes = new ArrayList<>(); sizes.add("自動 (PDF と同じ)");
        for (Media m : Media.values()) sizes.add(m.name());
        media = spinner("用紙", sizes.toArray(new String[0]));
        sides = spinner("両面", "片面", "両面 (長辺とじ)", "両面 (短辺とじ)");
        color = spinner("色", "カラー", "モノクロ");
        quality = spinner("品質", "標準", "きれい");
        copies = edit("部数", InputType.TYPE_CLASS_NUMBER); copies.setText("1");
        print = button("原寸で印刷", v -> start(false));
        status = label("");

        // 普段は使わない項目は畳んでおく
        LinearLayout settings = new LinearLayout(this);
        settings.setOrientation(LinearLayout.VERTICAL);
        settings.setVisibility(View.GONE);
        button("設定・診断", v -> settings.setVisibility(settings.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
        root.addView(settings);
        root = settings;
        host = edit("選択中のプリンタの IP アドレス", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        button("接続確認", v -> { save(); String h = hostText(); if (h != null) run("接続確認", () -> PrintJob.check(h, this::log)); });
        test = button("100mm テストページを印刷", v -> start(true));
        button("更新を確認", v -> checkUpdate(true));
        button("ログをコピー", v -> {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("pdf2epson log", logText));
            toast("ログをコピーしました");
        });
        logView = label("");
        logView.setTextIsSelectable(true);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextSize(11);

        log("pdf2epson " + BuildConfig.VERSION_NAME + " / Android " + Build.VERSION.RELEASE + " / " + Build.MODEL);
        current = prefs.getInt("printer", 0);
        printer.setSelection(current);
        load();
        if (host.length() == 0) settings.setVisibility(View.VISIBLE);
        printer.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos == current) return;
                save(); current = pos; load(); save();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        handle(getIntent());
        checkUpdate(false);
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handle(i); }
    @Override protected void onPause() { super.onPause(); save(); }
    @Override protected void onDestroy() { worker.shutdown(); super.onDestroy(); }
    @Override protected void onActivityResult(int rq, int rs, Intent d) {
        if (rq == 1 && rs == RESULT_OK && d != null && d.getData() != null) open(d.getData());
    }

    @SuppressWarnings("deprecation")
    private void handle(Intent i) {
        if (i == null) return;
        if (INSTALL_STATUS.equals(i.getAction())) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) startActivity((Intent) i.getParcelableExtra(Intent.EXTRA_INTENT));
            else log("更新 status=" + st + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            return;
        }
        Uri u = Intent.ACTION_SEND.equals(i.getAction()) ? (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM) : i.getData();
        if (u != null) open(u);
    }

    private void open(Uri u) {
        run("PDF 読み込み", () -> {
            File f = File.createTempFile("input", ".pdf", getCacheDir());
            try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(f)) {
                if (in == null) throw new IOException("PDF を開けません");
                Updater.copy(in, out);
            }
            runOnUiThread(() -> { if (pdf != null) pdf.delete(); pdf = f; fileView.setText("PDF: 読み込み済み (" + f.length() / 1024 + " KB)"); });
        });
    }

    private void start(boolean testPage) {
        save();
        String h = hostText();
        if (h == null) return;
        if (!testPage && pdf == null) { toast("PDF を選んでください"); return; }
        PrintJob j = new PrintJob();
        j.host = h; j.pdf = testPage ? null : pdf; j.cacheDir = getCacheDir(); j.log = this::log;
        int m = media.getSelectedItemPosition();
        j.media = m == 0 ? null : Media.values()[m - 1];
        j.color = color.getSelectedItemPosition() == 0;
        j.high = quality.getSelectedItemPosition() == 1;
        j.copies = testPage ? 1 : (int) Math.max(1, Math.min(99, number(copies, 1)));
        j.sides = new String[]{"one-sided", "two-sided-long-edge", "two-sided-short-edge"}[sides.getSelectedItemPosition()];
        run(testPage ? "テスト印刷" : "印刷", j::run);
    }

    private void checkUpdate(boolean manual) {
        run("更新確認", () -> {
            Updater.Release r = Updater.latest();
            if (r == null) { if (manual) log("最新版です"); return; }
            runOnUiThread(() -> { if (!isFinishing()) new AlertDialog.Builder(this).setMessage("新しい版 1.0." + r.code + " があります。更新しますか。")
                .setPositiveButton("更新", (d, w) -> run("更新", () -> Updater.install(getApplicationContext(), r)))
                .setNegativeButton("あとで", null).show(); });
        });
    }

    private interface Task { void run() throws Exception; }
    private void run(String name, Task t) {
        boolean show = !name.equals("更新確認"); // 更新確認の結果はログだけに出す
        worker.execute(() -> {
            busy(true);
            try { log("--- " + name); if (show) status(name + "中..."); t.run(); log(name + ": 完了"); if (show) status(name + ": 完了"); }
            catch (Throwable e) {
                StringBuilder s = new StringBuilder(name + ": 失敗");
                for (Throwable x = e; x != null; x = x.getCause()) {
                    s.append("\n").append(x);
                    StackTraceElement[] st = x.getStackTrace();
                    for (int i = 0, n = 0; i < st.length && n < 6; i++)
                        if (i < 2 || st[i].getClassName().startsWith("jp.pdf2epson")) { s.append("\n  at ").append(st[i]); n++; }
                }
                log(s.toString());
                if (show) status(name + ": 失敗\n" + (e.getMessage() == null ? e : e.getMessage()));
            } finally { busy(false); }
        });
    }
    private void status(String s) { runOnUiThread(() -> status.setText(s)); }
    private void busy(boolean b) { runOnUiThread(() -> { print.setEnabled(!b); test.setEnabled(!b); }); }
    private void log(String s) {
        String line = new SimpleDateFormat("HH:mm:ss ", Locale.US).format(new Date()) + s + "\n";
        runOnUiThread(() -> {
            logText.append(line);
            if (logText.length() > 100000) logText.delete(0, logText.length() - 100000);
            logView.setText(logText);
        });
    }

    private void load() {
        host.setText(prefs.getString("host" + current, ""));
    }
    private void save() {
        prefs.edit().putInt("printer", current).putString("host" + current, host.getText().toString().trim()).apply();
    }
    private String hostText() {
        String h = host.getText().toString().trim();
        if (h.matches("[A-Za-z0-9.-]+(:\\d+)?")) return h;
        toast("IP アドレスを入力してください"); return null;
    }
    private static double number(EditText e, double def) {
        try { return Double.parseDouble(e.getText().toString()); } catch (NumberFormatException x) { return def; }
    }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    private TextView label(String s) { TextView v = new TextView(this); v.setText(s); root.addView(v); return v; }
    private EditText edit(String s, int type) { label(s); EditText v = new EditText(this); v.setInputType(type); v.setSingleLine(); root.addView(v); return v; }
    private Button button(String s, View.OnClickListener l) { Button v = new Button(this); v.setText(s); v.setOnClickListener(l); root.addView(v); return v; }
    private Spinner spinner(String s, String... items) {
        label(s); Spinner v = new Spinner(this);
        v.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, items));
        root.addView(v); return v;
    }
}
