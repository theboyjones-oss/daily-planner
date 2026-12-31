package org.dailyplanner.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Holds the list of coming reminders and keeps one alarm set, for the next of them. */
public class Reminders extends BroadcastReceiver {
    private static final String CHANNEL = "tasks";

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("reminders", Context.MODE_PRIVATE); }

    static synchronized void set(Context c, String json) {
        prefs(c).edit().putString("list", json).commit();
        next(c, System.currentTimeMillis());
    }

    @Override public void onReceive(Context c, Intent i) {
        fire(c);
        TodayWidget.refresh(c);
    }

    private static synchronized void fire(Context c) {
        long now = System.currentTimeMillis();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("list", "[]")), keep = new JSONArray();
            for (int k = 0; k < a.length(); k++) {
                JSONObject o = a.getJSONObject(k);
                long at = o.getLong("at");
                if (at > now + 20000) keep.put(o);
                else if (at > now - 2 * 3600000L) show(c, o);
            }
            prefs(c).edit().putString("list", keep.toString()).commit();
        } catch (JSONException ignored) { }
        next(c, now);
    }

    private static void next(Context c, long now) {
        long first = Long.MAX_VALUE;
        try {
            JSONArray a = new JSONArray(prefs(c).getString("list", "[]"));
            for (int k = 0; k < a.length(); k++) {
                long at = a.getJSONObject(k).getLong("at");
                if (at > now) first = Math.min(first, at);
            }
        } catch (JSONException ignored) { }
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent p = PendingIntent.getBroadcast(c, 1, new Intent(c, Reminders.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(p);
        if (first == Long.MAX_VALUE) return;
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, first, p);
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, first, p);
    }

    private static void show(Context c, JSONObject o) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Task reminders", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        nm.notify(o.optString("id").hashCode(), new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_note).setColor(0xFF086B67)
                .setContentTitle(o.optString("title")).setContentText(o.optString("text")).setContentIntent(open).setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE).build());
    }
}
