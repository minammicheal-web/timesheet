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
        if ("astop".equals(k) || "asnz".equals(k)) { // buttons on a ringing alarm
            NotificationManager nm0 = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm0 != null && nid != 0) nm0.cancel(nid);
            if ("asnz".equals(k)) {
                String title = intent.getStringExtra("title"), text = intent.getStringExtra("text");
                Reminders.snooze(c, title == null ? "Alarm" : title, text == null ? "" : text, 10);
                Reminders.confirm(c, 4261, GeoFence.t(c, "Snoozed — rings again in 10 minutes", "غفوة — هيرن تاني بعد ١٠ دقايق"));
            }
            return;
        }
        long t = System.currentTimeMillis();
        String date = GeoFence.dateOf(t), time = GeoFence.nowHm(t);
        JSONObject d = GeoFence.day(c, date);
        boolean in = d.optInt("i", 0) == 1, out = d.optInt("o", 0) == 1, away = d.optInt("p", 0) == 1;
        String msg;
        boolean ok = false;
        if ("in".equals(k)) {
            if (in) msg = GeoFence.t(c, "Already clocked in at ", "مسجل حضور من ") + d.optString("it", "");
            else { msg = GeoFence.t(c, "Clocked in at ", "حضور الساعة ") + time; ok = true; }
        } else if ("out".equals(k)) {
            if (!in) msg = GeoFence.t(c, "You are not clocked in today", "مش مسجل حضور النهارده");
            else if (out) msg = GeoFence.t(c, "Already clocked out at ", "مسجل انصراف من ") + d.optString("ot", "");
            else { msg = GeoFence.t(c, "Clocked out at ", "انصراف الساعة ") + time; ok = true; }
        } else if ("step".equals(k)) {
            if (!in || out) msg = GeoFence.t(c, "You are not clocked in", "مش مسجل حضور");
            else if (away) msg = GeoFence.t(c, "Already stepped out", "انت خارج بإذن فعلاً");
            else { msg = GeoFence.t(c, "Stepped out at " + time + " — tap Back in when you return", "خرجت بإذن الساعة " + time + " — دوس «رجعت» لما ترجع"); ok = true; }
        } else if ("endbrk".equals(k)) {
            if (!in || out) msg = GeoFence.t(c, "You are not clocked in", "مش مسجل حضور");
            else { msg = GeoFence.t(c, "Break ended at ", "خلصت الاستراحة الساعة ") + time; ok = true; }
            Reminders.dropIds(c, "brk-");
        } else if ("back".equals(k)) {
            if (!away) msg = GeoFence.t(c, "You are already in", "انت جوه فعلاً");
            else { msg = GeoFence.t(c, "Back in at ", "رجعت الساعة ") + time; ok = true; }
        } else return;
        if (ok) {
            add(c, k, t);
            if (!"endbrk".equals(k)) GeoFence.mark(c, date, k, time);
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
