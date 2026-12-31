package org.dailyplanner.app;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** The saved planner. One lock, because the page, the widget and the reminders use it from different threads. */
final class Store {
    private static final String MAIN = "planner.json", BACKUP = "planner-backup.json";

    private Store() { }

    /** The saved planner, or the last good daily backup if the file is damaged. Empty when there is nothing yet. */
    static synchronized String load(Context c) {
        String s = good(c, MAIN);
        return s.isEmpty() ? good(c, BACKUP) : s;
    }

    static synchronized boolean save(Context c, String json) {
        File backup = new File(c.getFilesDir(), BACKUP);
        if (System.currentTimeMillis() - backup.lastModified() > 86400000L) { // once a day, keep the last good copy
            String old = good(c, MAIN);
            if (!old.isEmpty()) write(c, BACKUP, old);
        }
        return write(c, MAIN, json);
    }

    private static String good(Context c, String name) {
        try {
            String s = new String(new AtomicFile(new File(c.getFilesDir(), name)).readFully(), StandardCharsets.UTF_8);
            new JSONObject(s);
            return s;
        } catch (IOException | JSONException e) { return ""; }
    }

    private static boolean write(Context c, String name, String text) {
        AtomicFile f = new AtomicFile(new File(c.getFilesDir(), name));
        FileOutputStream o = null;
        try {
            o = f.startWrite();
            o.write(text.getBytes(StandardCharsets.UTF_8));
            f.finishWrite(o);
            return true;
        } catch (IOException e) {
            if (o != null) f.failWrite(o);
            return false;
        }
    }
}
