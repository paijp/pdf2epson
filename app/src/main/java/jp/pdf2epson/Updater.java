package jp.pdf2epson;

import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** GitHub Releases の最新版 (タグ v<番号>) を調べて更新する。公開リポジトリが前提。 */
final class Updater {
    static final class Release { int code; String url; }

    static Release latest() throws Exception {
        if (BuildConfig.UPDATE_REPO.isEmpty()) return null;
        HttpURLConnection c = open("https://api.github.com/repos/" + BuildConfig.UPDATE_REPO + "/releases/latest");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            copy(in, b);
            JSONObject o = new JSONObject(new String(b.toByteArray(), StandardCharsets.UTF_8));
            Release r = new Release();
            r.code = Integer.parseInt(o.getString("tag_name").replaceFirst("^v", ""));
            JSONArray a = o.getJSONArray("assets");
            for (int i = 0; i < a.length(); i++)
                if (a.getJSONObject(i).getString("name").endsWith(".apk")) r.url = a.getJSONObject(i).getString("browser_download_url");
            return r.url != null && r.code > BuildConfig.VERSION_CODE ? r : null;
        } finally { c.disconnect(); }
    }

    /** 端末がインストール確認を出す。署名が違う APK は Android が拒否する。 */
    static void install(Context ctx, Release r) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(ctx.getPackageName());
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            HttpURLConnection c = open(r.url);
            try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("apk", 0, -1)) {
                copy(in, out); s.fsync(out);
            } finally { c.disconnect(); }
            Intent i = new Intent(ctx, MainActivity.class).setAction(MainActivity.INSTALL_STATUS);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (android.os.Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getActivity(ctx, id, i, flags).getIntentSender());
        } catch (Exception e) { try { pi.abandonSession(id); } catch (Exception ignored) { } throw e; }
    }
    private static HttpURLConnection open(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "pdf2epson");
        if (c.getResponseCode() != 200) throw new IOException("GitHub HTTP " + c.getResponseCode());
        return c;
    }
    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[65536];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    }
}
