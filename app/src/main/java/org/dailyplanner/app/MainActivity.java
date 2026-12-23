package org.dailyplanner.app;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.util.AtomicFile;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int CAL = 1, NOTIFY = 2, EXPORT = 3, IMPORT = 4;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private WebView web;
    private Vault vault;
    private String exporting = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        vault = new Vault(this);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setBlockNetworkLoads(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override protected void onResume() {
        super.onResume();
        tell("resume", "null");
    }

    @Override protected void onDestroy() {
        work.shutdown();
        web.destroy();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("window.goBack?goBack():false", r -> { if (!"true".equals(r)) moveTaskToBack(true); });
    }

    private void tell(String type, String json) {
        runOnUiThread(() -> {
            if (!isDestroyed()) web.evaluateJavascript("window.onNative&&onNative(" + JSONObject.quote(type) + "," + json + ")", null);
        });
    }

    private void error(String type, String code) { tell(type, "{\"error\":" + JSONObject.quote(code) + "}"); }

    private void run(String type, Runnable r) {
        work.execute(() -> {
            try { r.run(); } catch (RuntimeException e) { error(type, "failed"); }
        });
    }

    private AtomicFile store() { return new AtomicFile(new File(getFilesDir(), "planner.json")); }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        boolean ok = r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED;
        if (code == CAL) { if (ok) run("cal", this::readCalendar); else error("cal", "denied"); }
        if (code == NOTIFY && !ok) error("notify", "denied");
    }

    @Override protected void onActivityResult(int code, int result, Intent d) {
        super.onActivityResult(code, result, d);
        if (result != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        if (code == EXPORT) run("export", () -> {
            try (OutputStream o = getContentResolver().openOutputStream(u, "wt")) {
                o.write(exporting.getBytes(StandardCharsets.UTF_8));
                tell("export", "{}");
            } catch (IOException e) { error("export", "failed"); }
        });
        if (code == IMPORT) run("import", () -> {
            try (InputStream i = getContentResolver().openInputStream(u)) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = i.read(buf)) > 0; ) {
                    o.write(buf, 0, n);
                    if (o.size() > 20000000) throw new IOException("Too big");
                }
                tell("import", new JSONObject(new String(o.toByteArray(), StandardCharsets.UTF_8)).toString());
            } catch (IOException | JSONException e) { error("import", "failed"); }
        });
    }

    private void readCalendar() {
        long now = System.currentTimeMillis(), day = 86400000L;
        Uri.Builder ub = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(ub, now - day);
        ContentUris.appendId(ub, now + 120 * day);
        String[] cols = {CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS};
        JSONArray a = new JSONArray();
        try (Cursor c = getContentResolver().query(ub.build(), cols, CalendarContract.Instances.VISIBLE + "=1", null, CalendarContract.Instances.BEGIN + " ASC")) {
            while (c != null && c.moveToNext() && a.length() < 1000) {
                if (c.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue;
                if (!c.isNull(7) && c.getInt(7) == CalendarContract.Events.STATUS_CANCELED) continue;
                boolean all = c.getInt(3) == 1;
                Date at = new Date(c.getLong(1));
                SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
                if (all) f.setTimeZone(TimeZone.getTimeZone("UTC")); // all-day events are stored as UTC midnight
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("date", f.format(at));
                o.put("time", all ? "" : new SimpleDateFormat("HH:mm", Locale.ROOT).format(at));
                o.put("title", c.isNull(2) ? "Calendar event" : c.getString(2));
                o.put("place", c.isNull(4) ? "" : c.getString(4));
                o.put("cal", c.isNull(5) ? "" : c.getString(5));
                a.put(o);
            }
            if (c == null) { error("cal", "failed"); return; }
            String from = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(now));
            tell("cal", new JSONObject().put("from", from).put("events", a).toString());
        } catch (JSONException e) { error("cal", "failed"); }
    }

    private void readMail(String user, String pass, boolean save) {
        try (Mail m = Mail.gmail(user, pass)) {
            if (save) vault.set(user, pass);
            JSONArray a = new JSONArray();
            for (Mail.Msg x : m.recent("newer_than:21d -category:promotions -category:social", 60))
                a.put(new JSONObject().put("id", x.id).put("from", x.from).put("subject", x.subject).put("text", x.text).put("date", x.date));
            tell("mail", new JSONObject().put("user", user).put("messages", a).toString());
        } catch (Mail.AuthException e) { error("mail", "login");
        } catch (IOException e) { error("mail", "offline");
        } catch (java.security.GeneralSecurityException | JSONException e) { error("mail", "failed"); }
    }

    /** Everything the page can ask for. The page is only ever the copy inside the app. */
    private final class Bridge {
        @JavascriptInterface public String load() {
            try { return new String(store().readFully(), StandardCharsets.UTF_8); } catch (IOException e) { return ""; }
        }

        @JavascriptInterface public boolean save(String json) {
            AtomicFile f = store();
            FileOutputStream o = null;
            try {
                o = f.startWrite();
                o.write(json.getBytes(StandardCharsets.UTF_8));
                f.finishWrite(o);
                return true;
            } catch (IOException e) {
                if (o != null) f.failWrite(o);
                return false;
            }
        }

        @JavascriptInterface public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return ""; }
        }

        @JavascriptInterface public void bar(String hex) {
            runOnUiThread(() -> getWindow().setStatusBarColor(Color.parseColor(hex)));
        }

        @JavascriptInterface public void calendar(boolean ask) {
            if (checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) run("cal", MainActivity.this::readCalendar);
            else if (ask) runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.READ_CALENDAR}, CAL));
            else error("cal", "denied");
        }

        @JavascriptInterface public String mailUser() { return vault.user(); }

        @JavascriptInterface public void mailConnect(String user, String pass) { run("mail", () -> readMail(user, pass, true)); }

        @JavascriptInterface public void mailCheck() {
            run("mail", () -> {
                try { readMail(vault.user(), vault.pass(), false); }
                catch (java.security.GeneralSecurityException | IOException e) { error("mail", "login"); }
            });
        }

        @JavascriptInterface public void mailRemove() { vault.clear(); }

        @JavascriptInterface public void remind(String json) { Reminders.set(MainActivity.this, json); }

        @JavascriptInterface public void askNotify() {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY));
        }

        @JavascriptInterface public void exportData(String json) {
            exporting = json;
            pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").putExtra(Intent.EXTRA_TITLE, "daily-planner-backup.json"), EXPORT);
        }

        @JavascriptInterface public void importData() { pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), IMPORT); }

        private void pick(Intent i, int code) {
            runOnUiThread(() -> {
                try { startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), code); }
                catch (ActivityNotFoundException e) { error(code == EXPORT ? "export" : "import", "failed"); }
            });
        }

        @JavascriptInterface public void open(String page) {
            String u = page.equals("password") ? "https://myaccount.google.com/apppasswords"
                    : page.equals("twostep") ? "https://myaccount.google.com/signinoptions/twosv"
                    : "https://github.com/theboyjones-oss/daily-planner/releases/latest/download/DailyPlanner.apk";
            runOnUiThread(() -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); } catch (ActivityNotFoundException ignored) { }
            });
        }
    }
}
