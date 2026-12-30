package org.dailyplanner.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.AtomicFile;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/** Home screen widget: what is left today. Tapping it opens the planner. */
public class TodayWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { m.updateAppWidget(ids, build(c)); }

    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        ComponentName me = new ComponentName(c, TodayWidget.class);
        if (m.getAppWidgetIds(me).length > 0) m.updateAppWidget(me, build(c));
    }

    private static RemoteViews build(Context c) {
        Date now = new Date();
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(now);
        List<String> tasks = new ArrayList<>(), routines = new ArrayList<>();
        try {
            JSONObject j = new JSONObject(new String(new AtomicFile(new File(c.getFilesDir(), "planner.json")).readFully(), StandardCharsets.UTF_8));
            JSONObject items = j.optJSONObject("items");
            if (items != null) for (Iterator<String> k = items.keys(); k.hasNext(); ) {
                JSONObject t = items.getJSONObject(k.next());
                String d = t.optString("date");
                if (d.isEmpty() || d.compareTo(today) > 0 || t.optBoolean("done") || t.optBoolean("cleared") || t.optString("kind").equals("holiday")) continue;
                String time = d.equals(today) ? t.optString("time") : "";
                // the sort key goes in front of a tab: timed tasks first, in order
                tasks.add((time.isEmpty() ? "99" : time) + "\t" + (time.isEmpty() ? "" : time + "  ") + t.optString("title"));
            }
            JSONArray r = j.optJSONArray("rout");
            JSONObject log = j.optJSONObject("log"), done = log == null ? null : log.optJSONObject(today);
            int dow = (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7;
            for (int i = 0; r != null && i < r.length(); i++) {
                JSONObject x = r.getJSONObject(i);
                if (done != null && done.has(x.optString("id"))) continue;
                JSONArray days = x.optJSONArray("days");
                for (int n = 0; days != null && n < days.length(); n++) if (days.optInt(n) == dow) routines.add(x.optString("title"));
            }
        } catch (IOException | JSONException ignored) { }
        Collections.sort(tasks);
        StringBuilder b = new StringBuilder();
        for (String t : tasks) b.append(t.substring(t.indexOf('\t') + 1)).append('\n');
        for (String t : routines) b.append(t).append('\n');
        int n = tasks.size() + routines.size();
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        v.setTextViewText(R.id.day, new SimpleDateFormat("EEE d MMM", Locale.UK).format(now));
        v.setTextViewText(R.id.count, n == 0 ? "All clear" : n + " to do");
        v.setTextViewText(R.id.list, n == 0 ? "Tap to see what is coming up" : b.toString().trim());
        v.setOnClickPendingIntent(R.id.box, PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        return v;
    }
}
