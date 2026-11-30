package com.mina.timesheet;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import java.lang.ref.WeakReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Clock in / clock out / step out / back in pressed on a notification or the home-screen widget.
 * The page owns the records, so the action is queued with its exact time and the page applies it
 * the next time it runs (right away if the app is open).
 */
public class ActionReceiver extends BroadcastReceiver {
    private static final String PREFS = "actions";
    static WeakReference<MainActivity> live = new WeakReference<>(null);

    @Override
    public void onReceive(Context c, Intent intent) {
        String k = intent.getStringExtra("k");
        int nid = intent.getIntExtra("nid", 0);
        if (k == null) return;
        long t = System.currentTimeMillis();
        String date = GeoFence.dateOf(t), time = GeoFence.nowHm(t);
        JSONObject d = GeoFence.day(c, date);
        boolean in = d.optInt("i", 0) == 1, out = d.optInt("o", 0) == 1, away = d.optInt("p", 0) == 1;
        String msg;
        if ("in".equals(k)) {
            if (in) msg = "Already clocked in at " + d.optString("it", "");
            else msg = "Clocked in at " + time;
        } else if ("out".equals(k)) {
            if (!in) msg = "You are not clocked in today";
            else if (out) msg = "Already clocked out at " + d.optString("ot", "");
            else msg = "Clocked out at " + time;
        } else if ("step".equals(k)) {
            if (!in || out) msg = "You are not clocked in";
            else if (away) msg = "Already stepped out";
            else msg = "Stepped out at " + time + " — tap Back in when you return";
        } else if ("back".equals(k)) {
            if (!away) msg = "You are already in";
            else msg = "Back in at " + time;
        } else return;
        boolean ok = msg.startsWith("Clocked") || msg.startsWith("Stepped") || msg.startsWith("Back in");
        if (ok) {
            add(c, k, t);
            GeoFence.mark(c, date, k, time);
            Widget.updateAll(c);
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nid != 0) nm.cancel(nid);
        Reminders.confirm(c, nid != 0 ? nid : 4260, (ok ? "✓ " : "") + msg);
        MainActivity a = live.get();
        if (a != null) a.pokeActions();
    }

    static synchronized void add(Context c, String k, long t) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray a = new JSONArray(p.getString("q", "[]"));
            a.put(new JSONObject().put("k", k).put("t", t));
            p.edit().putString("q", a.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Hands the waiting actions to the page and empties the queue. */
    static synchronized String take(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String q = p.getString("q", "[]");
        p.edit().putString("q", "[]").commit();
        return q;
    }
}
