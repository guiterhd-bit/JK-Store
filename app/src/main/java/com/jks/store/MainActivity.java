package com.jks.store;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.DialogInterface;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

public class MainActivity extends Activity {

    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean busy = false;
    private volatile boolean destroyed = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        web.requestFocus();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    /** Ẩn thanh trạng thái/thanh điều hướng để giao diện phủ kín màn hình (điện thoại). */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && Build.VERSION.SDK_INT >= 19) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    private void js(final String code) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                web.evaluateJavascript(code, null);
            }
        });
    }

    private void status(String text) {
        js("setStatus(" + JSONObject.quote(text) + ")");
    }

    /** Mở kết nối, tự theo chuyển hướng (kể cả http -> https). */
    private HttpURLConnection open(String url) throws IOException {
        for (int n = 0; n < 6; n++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "JKStore/1.0");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Chuyển hướng bị lỗi");
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new IOException("Máy chủ trả về mã " + code);
            }
            return c;
        }
        throw new IOException("Quá nhiều lần chuyển hướng");
    }

    private String readText(String url) throws IOException {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private DownloadManager dm() {
        return (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
    }

    /** Tên file APK an toàn, suy ra từ đường dẫn của link tải. */
    private String apkFileName(String url) {
        String raw = Uri.parse(url).getLastPathSegment();
        if (raw == null || raw.length() == 0) raw = "application.apk";
        String n = ("JKStore-" + raw).replaceAll("[^A-Za-z0-9._-]", "_");
        if (!n.toLowerCase(Locale.ROOT).endsWith(".apk")) n = n + ".apk";
        return n;
    }

    /** Giống MiHD Store: giao việc tải cho DownloadManager của hệ thống (tự theo chuyển hướng, có thông báo). */
    private long startDownload(String url, String name) throws IOException {
        Uri uri = Uri.parse(url);
        String sch = uri.getScheme();
        if (!"https".equalsIgnoreCase(sch) && !"http".equalsIgnoreCase(sch)) {
            throw new IOException("Link tải không hợp lệ");
        }
        File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) throw new IOException("Không truy cập được bộ nhớ để lưu APK");
        dir.mkdirs();
        String fileName = apkFileName(url);
        new File(dir, fileName).delete(); // tránh DownloadManager tự đổi tên thành "-1.apk"

        DownloadManager.Request r = new DownloadManager.Request(uri)
                .setTitle("JK Store")
                .setDescription("Đang tải " + name)
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, fileName);
        try {
            return dm().enqueue(r);
        } catch (RuntimeException e) {
            throw new IOException("Không bắt đầu được việc tải: " + e.getMessage());
        }
    }

    /** Chờ tải xong, báo phần trăm lên giao diện. */
    private void waitDownload(long id, String name) throws IOException, InterruptedException {
        String last = "";
        while (!destroyed) {
            Cursor c = dm().query(new DownloadManager.Query().setFilterById(id));
            try {
                if (c == null || !c.moveToFirst()) throw new IOException("Việc tải đã bị hủy");
                int st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                if (st == DownloadManager.STATUS_SUCCESSFUL) return;
                if (st == DownloadManager.STATUS_FAILED) {
                    int reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                    throw new IOException("Tải thất bại (mã " + reason + "). Kiểm tra mạng hoặc link tải.");
                }
                long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                String t;
                if (st == DownloadManager.STATUS_PAUSED) t = "Đang chờ kết nối mạng…";
                else if (total > 0) t = "Đang tải " + name + ": " + (int) (done * 100 / total) + "%";
                else t = "Đang tải " + name + ": " + (done / 1048576) + " MB";
                if (!t.equals(last)) {
                    last = t;
                    status(t);
                }
            } finally {
                if (c != null) c.close();
            }
            Thread.sleep(400);
        }
        throw new IOException("Đã hủy");
    }

    /** File APK thật là file zip, bắt đầu bằng "PK". Nếu không đọc được thì bỏ qua bước kiểm tra. */
    private void checkIsApk(long id) throws IOException {
        int a, b;
        InputStream in = null;
        try {
            ParcelFileDescriptor pfd = dm().openDownloadedFile(id);
            in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            a = in.read();
            b = in.read();
        } catch (Exception e) {
            return;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
        if (a != 'P' || b != 'K') {
            try {
                dm().remove(id);
            } catch (Exception ignored) {
            }
            throw new IOException("Link này không phải file APK tải trực tiếp");
        }
    }

    /** Mở trình cài đặt của Android bằng uri do DownloadManager cấp (giống MiHD Store). */
    private void openInstaller(long id) {
        Uri apkUri = dm().getUriForDownloadedFile(id);
        if (apkUri == null) {
            status("Không tìm thấy tệp APK đã tải.");
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(apkUri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            i.setClipData(ClipData.newUri(getContentResolver(), "JK Store APK", apkUri));
            startActivity(i);
            status("Đã mở trình cài đặt.");
        } catch (Exception ex) {
            status("Không mở được trình cài đặt: " + ex.getMessage());
            showPermissionDialog();
        }
    }

    /** Thử lần lượt nhiều màn hình cài đặt; TV Xiaomi nội địa thường thiếu màn hình chuẩn của Android. */
    private boolean openInstallPermissionScreen() {
        Intent[] tries = new Intent[] {
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())),
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                new Intent(Settings.ACTION_SECURITY_SETTINGS),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())),
                new Intent(Settings.ACTION_SETTINGS)
        };
        for (Intent i : tries) {
            try {
                startActivity(i);
                return true;
            } catch (ActivityNotFoundException ignored) {
            } catch (SecurityException ignored) {
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private void showPermissionDialog() {
        String msg = "Để cài ứng dụng, cần bật quyền cài đặt cho JK Store.\n\n"
                + "Bấm \"Mở cài đặt\" rồi bật \"Cho phép cài ứng dụng\" / \"Nguồn không xác định\".\n\n"
                + "Nếu TV không mở được màn hình đó, vào: Cài đặt > Tài khoản và bảo mật > Bảo mật > Cài ứng dụng không rõ nguồn "
                + "(hoặc cài đặt có tên tương tự), bật cho \"JK Store\".";
        new AlertDialog.Builder(this)
                .setTitle("Cần cấp quyền cài đặt")
                .setMessage(msg)
                .setPositiveButton("Mở cài đặt", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (!openInstallPermissionScreen()) {
                            status("TV không mở được cài đặt. Hãy vào Cài đặt > Bảo mật và bật thủ công.");
                        }
                    }
                })
                .setNegativeButton("Đóng", null)
                .show();
    }

    private class Bridge {

        /** true nếu là điện thoại/máy tính bảng cảm ứng (không phải TV hay TV box). */
        @JavascriptInterface
        public boolean isPhone() {
            UiModeManager um = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
            boolean tv = um != null && um.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
            PackageManager pm = getPackageManager();
            boolean leanback = pm.hasSystemFeature("android.software.leanback");
            boolean touch = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
            return touch && !tv && !leanback;
        }

        @JavascriptInterface
        public void loadCatalog() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String text = readText(getString(R.string.catalog_url));
                        js("onCatalog(" + JSONObject.quote(text) + ")");
                    } catch (Exception e) {
                        js("onCatalogError(" + JSONObject.quote(String.valueOf(e.getMessage())) + ")");
                    }
                }
            }).start();
        }

        /** Hỏi GitHub Releases xem có bản mới hơn bản đang cài không. */
        @JavascriptInterface
        public void checkUpdate() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        int current = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
                        JSONObject o = new JSONObject(readText(getString(R.string.update_api_url)));
                        String tag = o.optString("tag_name", "").replaceAll("[^0-9]", "");
                        if (tag.length() == 0) return;
                        int latest = Integer.parseInt(tag);
                        if (latest <= current) return;
                        JSONArray assets = o.getJSONArray("assets");
                        String url = null;
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject a = assets.getJSONObject(i);
                            if (a.optString("name", "").endsWith(".apk")) {
                                url = a.getString("browser_download_url");
                                break;
                            }
                        }
                        if (url == null) return;
                        js("onUpdate(" + latest + "," + JSONObject.quote(url) + ")");
                    } catch (Exception ignored) {
                        // không có mạng hoặc chưa có bản phát hành: bỏ qua, không báo lỗi
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public void install(final String url, final String name) {
            if (busy) {
                status("Đang tải, vui lòng đợi…");
                return;
            }
            busy = true;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        status("Đang bắt đầu tải " + name + "…");
                        final long id = startDownload(url, name);
                        waitDownload(id, name);
                        checkIsApk(id);
                        status("Đã tải xong. Đang mở trình cài đặt…");
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                openInstaller(id);
                            }
                        });
                    } catch (Exception e) {
                        status("Lỗi: " + e.getMessage());
                    } finally {
                        busy = false;
                    }
                }
            }).start();
        }
    }
}
