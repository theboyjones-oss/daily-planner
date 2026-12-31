package org.dailyplanner.app;

import android.Manifest;
import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.google.android.gms.auth.api.identity.AuthorizationClient;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.ClearTokenRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.RevokeAccessRequest;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Tasks;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class MainActivity extends Activity {
    private static final int CAL = 1, NOTIFY = 2, EXPORT = 3, IMPORT = 4, PICK = 5, CONSENT = 6;
    private static final List<Scope> READ_MAIL = Collections.singletonList(new Scope("https://www.googleapis.com/auth/gmail.readonly"));
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService mailWork = Executors.newSingleThreadExecutor(); // a long mail check must not hold up anything else
    private WebView web;
    private String adding = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) adding = b.getString("adding", "");
        deleteSharedPreferences("mail"); // where version 1 kept an app password
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setBlockNetworkLoads(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }

            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                recreate(); // Android closed the page to free memory: open it again instead of crashing
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putString("adding", adding);
    }

    @Override protected void onResume() {
        super.onResume();
        tell("resume", "null");
    }

    @Override protected void onDestroy() {
        work.shutdown();
        mailWork.shutdownNow();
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
        try {
            (type.equals("mail") ? mailWork : work).execute(() -> {
                try { r.run(); } catch (RuntimeException e) { error(type, "failed"); }
            });
        } catch (RejectedExecutionException ignored) { } // the screen is closing
    }

    /** The backup being saved waits in a file, so it survives Android closing the app behind the file picker. */
    private File exportFile() { return new File(getCacheDir(), "export.json"); }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        boolean ok = r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED;
        if (code == CAL) { if (ok) run("cal", this::readCalendar); else error("cal", "denied"); }
        if (code == NOTIFY && !ok) error("notify", "denied");
    }

    @Override protected void onActivityResult(int code, int result, Intent d) {
        super.onActivityResult(code, result, d);
        if (code == PICK) {
            String name = result == RESULT_OK && d != null ? d.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) : null;
            if (name == null) error("mail", "cancelled"); else signIn(name);
            return;
        }
        if (code == CONSENT) {
            if (d == null) { error("mail", "cancelled"); return; }
            run("mail", () -> {
                try {
                    AuthorizationResult r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(d);
                    finishSignIn(r);
                } catch (ApiException e) { googleError(e); }
            });
            return;
        }
        if (result != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        if (code == EXPORT) run("export", () -> {
            try (InputStream i = new FileInputStream(exportFile()); OutputStream o = getContentResolver().openOutputStream(u, "wt")) {
                byte[] buf = new byte[8192];
                for (int n; (n = i.read(buf)) > 0; ) o.write(buf, 0, n);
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

    private JSONArray accounts() {
        try { return new JSONArray(getSharedPreferences("google", MODE_PRIVATE).getString("accounts", "[]")); } catch (JSONException e) { return new JSONArray(); }
    }

    private void setAccount(String name, boolean keep) {
        JSONArray old = accounts(), a = new JSONArray();
        for (int i = 0; i < old.length(); i++) if (!old.optString(i).equalsIgnoreCase(name)) a.put(old.optString(i));
        if (keep) a.put(name);
        getSharedPreferences("google", MODE_PRIVATE).edit().putString("accounts", a.toString()).commit();
    }

    private AuthorizationResult authorize(String name) throws IOException, ApiException {
        AuthorizationRequest q = AuthorizationRequest.builder().setRequestedScopes(READ_MAIL).setAccount(new Account(name, "com.google")).build();
        try {
            return Tasks.await(Identity.getAuthorizationClient(this).authorize(q), 60, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ApiException) throw (ApiException) e.getCause();
            throw new IOException(e);
        } catch (TimeoutException | InterruptedException e) { throw new IOException(e); }
    }

    private void signIn(String name) {
        adding = name;
        run("mail", () -> {
            try {
                AuthorizationResult r = authorize(name);
                if (!r.hasResolution()) { finishSignIn(r); return; }
                runOnUiThread(() -> {
                    try { startIntentSenderForResult(r.getPendingIntent().getIntentSender(), CONSENT, null, 0, 0, 0); }
                    catch (android.content.IntentSender.SendIntentException e) { error("mail", "failed"); }
                });
            } catch (ApiException e) { googleError(e);
            } catch (IOException e) { error("mail", "offline"); }
        });
    }

    private void finishSignIn(AuthorizationResult r) {
        if (r.getAccessToken() == null || !r.getGrantedScopes().contains(READ_MAIL.get(0).getScopeUri())) { error("mail", "scope"); return; }
        setAccount(adding, true);
        tell("mailAdded", JSONObject.quote(adding));
    }

    private void googleError(ApiException e) {
        int c = e.getStatusCode();
        String m = String.valueOf(e.getMessage());
        if (c == 16 || c == 12501) error("mail", "cancelled");
        else if (c == 7) error("mail", "offline");
        else if (c == 10 || m.contains("28444") || m.contains("UNREGISTERED_ON_API_CONSOLE") || m.toLowerCase(Locale.ROOT).contains("developer console")) error("mail", "setup");
        else error("mail", "Google error " + c + ": " + m);
    }

    private static final String INBOX = "in:inbox -category:promotions -category:social";
    private static final String WORDS = "{appointment consultation interview checkup booking reservation reserved itinerary flight \"e-ticket\" eticket departure "
            + "\"boarding pass\" \"check-in\" tickets invoice bill overdue instalment \"payment due\" \"direct debit\" renew renewal renews expires expiry MOT deadline rsvp reminder \"action required\" \"parents evening\"}";

    private static Set<String> with(Set<String> skip, JSONArray got) throws JSONException {
        Set<String> s = new HashSet<>(skip);
        for (int i = 0; i < got.length(); i++) s.add(got.getJSONObject(i).getString("id"));
        return s;
    }

    /** Reads every added account. One that needs signing in again is reported and the others still work. */
    private void readMail(Set<String> skip) {
        JSONArray list = accounts(), all = new JSONArray(), again = new JSONArray();
        String problem = "";
        for (int i = 0; i < list.length(); i++) {
            String name = list.optString(i);
            try {
                for (int go = 0; ; go++) {
                    JSONArray mails;
                    AuthorizationResult r = authorize(name);
                    if (r.hasResolution() || r.getAccessToken() == null) { again.put(name); break; }
                    try {
                        // Everything from the last 3 weeks, then 180 days of anything that mentions a likely word
                        Mail.recent(r.getAccessToken(), INBOX + " newer_than:21d", 300, new HashSet<>(skip), mails = new JSONArray());
                        Mail.recent(r.getAccessToken(), INBOX + " newer_than:180d " + WORDS, 700, with(skip, mails), mails);
                        for (int k = 0; k < mails.length(); k++) all.put(mails.get(k));
                        break;
                    } catch (Mail.HttpException e) {
                        if (e.code == 401 && go == 0) { // an old token was still cached
                            Tasks.await(Identity.getAuthorizationClient(this).clearToken(ClearTokenRequest.builder().setToken(r.getAccessToken()).build()), 20, TimeUnit.SECONDS);
                            continue;
                        }
                        if (e.code == 401) { again.put(name); break; }
                        String b = e.getMessage();
                        problem = b.contains("SERVICE_DISABLED") || b.contains("accessNotConfigured") ? "api" : b.contains("SCOPE") ? "scope" : "Gmail error " + e.code;
                        break;
                    }
                }
            } catch (ApiException e) { problem = e.getStatusCode() == 7 ? "offline" : "Google error " + e.getStatusCode() + ": " + e.getMessage();
            } catch (IOException e) { problem = "offline";
            } catch (JSONException | ExecutionException | TimeoutException | InterruptedException e) { problem = "failed"; }
        }
        try { tell("mail", new JSONObject().put("messages", all).put("again", again).put("problem", problem).toString()); }
        catch (JSONException e) { error("mail", "failed"); }
    }

    /** Everything the page can ask for. The page is only ever the copy inside the app. */
    private final class Bridge {
        @JavascriptInterface public String load() { return Store.load(MainActivity.this); }

        @JavascriptInterface public boolean save(String json) {
            boolean ok = Store.save(MainActivity.this, json);
            if (ok) TodayWidget.refresh(MainActivity.this);
            return ok;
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

        @JavascriptInterface public String mailAccounts() { return accounts().toString(); }

        /** Shows the phone's own list of Google accounts, or goes straight to signing one in again. */
        @JavascriptInterface public void mailAdd(String name) {
            if (!name.isEmpty()) { runOnUiThread(() -> signIn(name)); return; }
            Intent i = AccountManager.newChooseAccountIntent(null, null, new String[]{"com.google"}, null, null, null, null);
            runOnUiThread(() -> {
                try { startActivityForResult(i, PICK); } catch (ActivityNotFoundException e) { error("mail", "failed"); }
            });
        }

        @JavascriptInterface public void mailCheck(String seen) {
            run("mail", () -> {
                Set<String> skip = new HashSet<>();
                try { JSONArray a = new JSONArray(seen); for (int i = 0; i < a.length(); i++) skip.add(a.getString(i)); } catch (JSONException ignored) { }
                readMail(skip);
            });
        }

        @JavascriptInterface public void mailRemove(String name) {
            setAccount(name, false);
            AuthorizationClient c = Identity.getAuthorizationClient(MainActivity.this);
            c.revokeAccess(RevokeAccessRequest.builder().setAccount(new Account(name, "com.google")).setScopes(READ_MAIL).build());
        }

        @JavascriptInterface public void remind(String json) { Reminders.set(MainActivity.this, json); }

        @JavascriptInterface public void askNotify() {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY));
        }

        @JavascriptInterface public void exportData(String json) {
            try (FileOutputStream o = new FileOutputStream(exportFile())) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            catch (IOException e) { error("export", "failed"); return; }
            pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").putExtra(Intent.EXTRA_TITLE, "daily-planner-backup.json"), EXPORT);
        }

        @JavascriptInterface public void importData() { pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), IMPORT); }

        private void pick(Intent i, int code) {
            runOnUiThread(() -> {
                try { startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), code); }
                catch (ActivityNotFoundException e) { error(code == EXPORT ? "export" : "import", "failed"); }
            });
        }

        @JavascriptInterface public void weather(double lat, double lon) {
            fetch("wx", "https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon + "&timezone=auto&forecast_days=7"
                    + "&current=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max");
        }

        @JavascriptInterface public void findPlace(String q) {
            fetch("place", "https://geocoding-api.open-meteo.com/v1/search?count=5&language=en&name=" + Uri.encode(q));
        }

        private void fetch(String type, String url) {
            new Thread(() -> {
                try { tell(type, Mail.get("", url).toString()); } catch (IOException | JSONException | RuntimeException e) { error(type, "offline"); }
            }).start();
        }

        @JavascriptInterface public void pinWidget() {
            runOnUiThread(() -> {
                AppWidgetManager m = getSystemService(AppWidgetManager.class);
                if (m == null || !m.isRequestPinAppWidgetSupported() || !m.requestPinAppWidget(new ComponentName(MainActivity.this, TodayWidget.class), null, null)) tell("widget", "{}");
            });
        }

        @JavascriptInterface public void openLatest() {
            String u = "https://github.com/theboyjones-oss/daily-planner/releases/latest/download/DailyPlanner.apk";
            runOnUiThread(() -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); } catch (ActivityNotFoundException ignored) { }
            });
        }
    }
}
