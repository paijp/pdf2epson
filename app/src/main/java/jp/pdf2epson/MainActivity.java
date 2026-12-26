package jp.pdf2epson;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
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
    private final ExecutorService previewer = Executors.newSingleThreadExecutor(); // 印刷中でも表示できるよう分ける
    private final StringBuilder logText = new StringBuilder();
    private SharedPreferences prefs;
    private LinearLayout root;
    private TextView logView, fileView, status;
    private Spinner printer, media, sides, color, quality;
    private EditText host, copies, range;
    private Button print, test;
    private volatile File pdf;
    private int current;
    private volatile int page, pageCount;
    private LinearLayout previewBox;
    private ImageView preview;
    private TextView pageView;
    private Button prevPage, nextPage;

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
        previewBox = new LinearLayout(this);
        previewBox.setOrientation(LinearLayout.VERTICAL);
        previewBox.setVisibility(View.GONE);
        root.addView(previewBox);
        LinearLayout main = root;
        root = previewBox;
        preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setMaxHeight((int) (320 * getResources().getDisplayMetrics().density));
        preview.setBackgroundColor(Color.LTGRAY);
        preview.setPadding(2, 2, 2, 2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(preview, lp);
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER);
        previewBox.addView(nav);
        root = nav;
        prevPage = button("◀", v -> showPage(page - 1));
        prevPage.setContentDescription("前のページ");
        pageView = label("");
        nextPage = button("▶", v -> showPage(page + 1));
        nextPage.setContentDescription("次のページ");
        root = previewBox;
        range = edit("印刷するページ", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        range.setHint("すべて (例: 1-3,5)");
        root = main;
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
    @Override protected void onDestroy() { worker.shutdown(); previewer.shutdown(); super.onDestroy(); }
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
            int count;
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer r = new PdfRenderer(fd)) { count = r.getPageCount(); }
            catch (Exception e) {
                f.delete();
                throw new IOException(e instanceof SecurityException ? "パスワード付きの PDF は開けません" : "PDF を読み取れません", e);
            }
            runOnUiThread(() -> { if (pdf != null) pdf.delete(); pdf = f; pageCount = count; range.setText(""); showPage(0); fileView.setText("PDF: 読み込み済み (" + f.length() / 1024 + " KB)"); });
        });
    }

    private void showPage(int n) {
        if (pdf == null || n < 0 || n >= pageCount) return;
        page = n;
        prevPage.setEnabled(n > 0);
        nextPage.setEnabled(n < pageCount - 1);
        pageView.setText((n + 1) + " / " + pageCount);
        File f = pdf;
        previewer.execute(() -> {
            if (f != pdf || n != page) return; // すでに別のページへ移動した
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer r = new PdfRenderer(fd); PdfRenderer.Page p = r.openPage(n)) {
                float k = 1200f / Math.max(p.getWidth(), p.getHeight());
                Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(p.getWidth() * k)), Math.max(1, Math.round(p.getHeight() * k)), Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);
                p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                String size = String.format(Locale.US, "%d / %d  (%.0f x %.0f mm)", n + 1, pageCount, p.getWidth() * 25.4 / 72, p.getHeight() * 25.4 / 72);
                runOnUiThread(() -> {
                    if (f != pdf || n != page) return;
                    preview.setImageBitmap(b); pageView.setText(size); previewBox.setVisibility(View.VISIBLE);
                });
            } catch (Throwable e) { log("プレビュー失敗: " + e); runOnUiThread(() -> previewBox.setVisibility(View.VISIBLE)); }
        });
    }

    private void start(boolean testPage) {
        save();
        String h = hostText();
        if (h == null) return;
        if (!testPage && pdf == null) { toast("PDF を選んでください"); return; }
        if (!testPage) try { PageRange.parse(range.getText().toString(), pageCount); }
        catch (IllegalArgumentException e) { toast(e.getMessage()); return; }
        PrintJob j = new PrintJob();
        j.range = range.getText().toString();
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
