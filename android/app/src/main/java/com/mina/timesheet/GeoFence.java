package com.mina.timesheet;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingClient;
import com.google.android.gms.location.GeofencingEvent;
import com.google.android.gms.location.GeofencingRequest;
import com.google.android.gms.location.LocationServices;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Watches one circle around the work gate. Arriving reminds you to clock in, leaving reminds
 * you to clock out, on any day. The page sends the gate and, for the next few days, whether you
 * already clocked in or out, so the reminders stay quiet when they are not needed.
 */
final class GeoFence {
    private static final String PREFS = "geo";
    private static final String FENCE_ID = "work-gate"; // work-gate-1, work-gate-2
    private static final long COOLDOWN = 20 * 60000L; // do not repeat the same reminder within 20 minutes
    // The circle sits on the gate. Walking in from outside crosses it twice (enter, then exit on the
    // company side), so an exit this soon after an arrival is you walking in, not leaving.
    private static final long ARRIVAL_WINDOW = 30 * 60000L;

    private GeoFence() { }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean hasFine(Context c) {
        return c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasBackground(Context c) {
        if (Build.VERSION.SDK_INT < 29) return hasFine(c);
        return hasFine(c) && c.checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Saves what the page sent: {on, lat, lng, r, days:{"yyyy-MM-dd":{i,o,p}}}. Re-registers when the gate changed. */
    static synchronized void set(Context c, String json) {
        JSONObject o;
        try {
            o = new JSONObject(json);
        } catch (Exception e) {
            return;
        }
        boolean on = o.optBoolean("on", false);
        float r = (float) o.optDouble("r", 150);
        // one circle per gate (a work place can have two); older pages send just lat/lng
        StringBuilder kb = new StringBuilder();
        org.json.JSONArray gs = o.optJSONArray("gates");
        if (gs != null) {
            for (int i = 0; i < gs.length() && i < 2; i++) {
                JSONObject g = gs.optJSONObject(i);
                if (g == null) continue;
                double la = g.optDouble("lat", Double.NaN), ln = g.optDouble("lng", Double.NaN);
                if (Double.isNaN(la) || Double.isNaN(ln)) continue;
                if (kb.length() > 0) kb.append(';');
                kb.append(la).append(',').append(ln).append(',').append(r);
            }
        } else {
            double la = o.optDouble("lat", Double.NaN), ln = o.optDouble("lng", Double.NaN);
            if (!Double.isNaN(la) && !Double.isNaN(ln)) kb.append(la).append(',').append(ln).append(',').append(r);
        }
        JSONObject days = o.optJSONObject("days");
        prefs(c).edit().putBoolean("ar", "ar".equals(o.optString("lang"))).apply();
        String key = on ? kb.toString() : "";
        SharedPreferences p = prefs(c);
        boolean changed = !key.equals(p.getString("key", "")) || p.getBoolean("bg", false) != hasBackground(c);
        p.edit().putString("key", key).putBoolean("bg", hasBackground(c))
                .putString("days", days == null ? "{}" : days.toString()).apply();
        if (changed) register(c);
        Widget.updateAll(c);
    }

    private static PendingIntent intent(Context c) {
        Intent i = new Intent(c, GeoReceiver.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE; // the system adds the event to it
        return PendingIntent.getBroadcast(c, 4250, i, flags);
    }

    /** Adds the circle again (after a restart, an update, or location being switched back on), or removes it. */
    @SuppressLint("MissingPermission")
    static synchronized void register(Context c) {
        try {
            GeofencingClient gc = LocationServices.getGeofencingClient(c);
            String key = prefs(c).getString("key", "");
            if (key.isEmpty() || !hasBackground(c)) {
                gc.removeGeofences(intent(c));
                return;
            }
            gc.removeGeofences(intent(c)); // drop the old circles, then add the current ones
            GeofencingRequest.Builder rb = new GeofencingRequest.Builder()
                    .setInitialTrigger(0); // no reminder just for being there when the gate is saved
            int n = 0;
            for (String part : key.split(";")) {
                String[] k = part.split(",");
                if (k.length < 3) continue;
                rb.addGeofence(new Geofence.Builder()
                        .setRequestId(FENCE_ID + "-" + (++n))
                        .setCircularRegion(Double.parseDouble(k[0]), Double.parseDouble(k[1]), Float.parseFloat(k[2]))
                        .setExpirationDuration(Geofence.NEVER_EXPIRE)
                        .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER | Geofence.GEOFENCE_TRANSITION_EXIT)
                        .setNotificationResponsiveness(30000)
                        .build());
            }
            if (n > 0) gc.addGeofences(rb.build(), intent(c));
        } catch (Exception ignored) {
            // no Google Play services, or location is off: tried again next time the app opens
        }
    }

    /** The app's language is Arabic. */
    static boolean ar(Context c) { return prefs(c).getBoolean("ar", false); }

    /** English or Arabic, following the app's language. */
    static String t(Context c, String en, String ar) { return ar(c) ? ar : en; }

    static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }
    static String nowHm(long t) { return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(t)); }
    static String dateOf(long t) { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(t)); }

    /** Today's clock state as last known: {i,o,p,it,ot}. Never null. */
    static synchronized JSONObject day(Context c, String date) {
        try {
            JSONObject d = new JSONObject(prefs(c).getString("days", "{}")).optJSONObject(date);
            if (d != null) return d;
        } catch (Exception ignored) { }
        return new JSONObject();
    }

    /** Updates the known state right away after a clock action from a notification or the widget. */
    static synchronized void mark(Context c, String date, String kind, String time) {
        try {
            JSONObject all = new JSONObject(prefs(c).getString("days", "{}"));
            JSONObject d = all.optJSONObject(date);
            if (d == null) d = new JSONObject();
            if ("in".equals(kind)) d.put("i", 1).put("it", time).put("o", 0).put("p", 0);
            else if ("out".equals(kind)) d.put("o", 1).put("ot", time).put("p", 0);
            else if ("back".equals(kind)) d.put("p", 0);
            else if ("step".equals(kind)) d.put("p", 1);
            all.put(date, d);
            prefs(c).edit().putString("days", all.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Arrival and leaving times at the gate for the last two weeks: {"yyyy-MM-dd":{"e":["08:02"],"x":["17:41"]}}. */
    static synchronized String gateLog(Context c) { return prefs(c).getString("gatelog", "{}"); }

    private static void logPass(Context c, boolean enter, long t) {
        try {
            JSONObject all = new JSONObject(prefs(c).getString("gatelog", "{}"));
            String d = dateOf(t);
            JSONObject day = all.optJSONObject(d);
            if (day == null) day = new JSONObject();
            String k = enter ? "e" : "x";
            org.json.JSONArray a = day.optJSONArray(k);
            if (a == null) a = new org.json.JSONArray();
            a.put(nowHm(t));
            day.put(k, a);
            all.put(d, day);
            String cut = dateOf(t - 14L * 86400000L);
            JSONObject keep = new JSONObject();
            java.util.Iterator<String> it = all.keys();
            while (it.hasNext()) { String key = it.next(); if (key.compareTo(cut) >= 0) keep.put(key, all.get(key)); }
            prefs(c).edit().putString("gatelog", keep.toString()).apply();
        } catch (Exception ignored) { }
    }

    static synchronized void handle(Context c, Intent intent) {
        GeofencingEvent ev = GeofencingEvent.fromIntent(intent);
        if (ev == null || ev.hasError()) return;
        int t = ev.getGeofenceTransition();
        boolean enter = t == Geofence.GEOFENCE_TRANSITION_ENTER;
        if (!enter && t != Geofence.GEOFENCE_TRANSITION_EXIT) return;

        SharedPreferences p = prefs(c);
        if (p.getString("key", "").isEmpty()) return;
        long when = System.currentTimeMillis();
        android.location.Location loc = ev.getTriggeringLocation();
        if (loc != null && loc.getTime() > 0 && when - loc.getTime() < 15 * 60000L) when = loc.getTime(); // the moment you actually passed
        logPass(c, enter, when);
        String today = today();
        JSONObject day = null;
        try {
            day = new JSONObject(p.getString("days", "{}")).optJSONObject(today);
        } catch (Exception ignored) { }
        // No entry for today means the app was not opened for days: nothing was clocked yet.
        boolean in = day != null && day.optInt("i", 0) == 1, out = day != null && day.optInt("o", 0) == 1, away = day != null && day.optInt("p", 0) == 1;

        long nowMs = System.currentTimeMillis();
        if (enter && !in) p.edit().putLong("arrival", nowMs).apply(); // reached the gate and not clocked in: arriving
        if (!enter && nowMs - p.getLong("arrival", 0) < ARRIVAL_WINDOW) return; // still walking in from the gate

        String id, title, text, act;
        if (enter) {
            if (!in) { // any day, including weekends, holidays and leave days
                id = "in"; act = "in"; title = t(c, "You are at work — clock in", "وصلت الشغل — سجل حضورك");
                text = t(c, "You just reached the gate. Tap Clock in, or open the app.", "لسه واصل البوابة. دوس «تسجيل حضور» أو افتح التطبيق.");
            } else if (in && !out && away) {
                id = "back"; act = "back"; title = t(c, "Back at work — tap Back in", "رجعت الشغل — دوس «رجوع»");
                text = t(c, "You stepped out earlier. Tap Back in to record that you are back.", "كنت خرجت بإذن. دوس «رجوع» عشان يتسجل رجوعك.");
            } else return;
        } else {
            if (!(in && !out && !away)) return;
            id = "out"; act = "out"; title = t(c, "Leaving work — clock out", "خارج من الشغل — سجل انصرافك");
            text = t(c, "You just passed the gate. Tap Clock out — or Step out if you are coming back.", "لسه معدّي البوابة. دوس «تسجيل انصراف»، أو «خروج بإذن» لو راجع.");
        }
        long now = System.currentTimeMillis();
        if (now - p.getLong("last-" + id, 0) < COOLDOWN) return;
        p.edit().putLong("last-" + id, now).apply();
        try {
            JSONObject n = new JSONObject().put("id", "geo-" + id + "-" + today).put("title", title).put("text", text).put("act", act);
            if ("out".equals(act)) n.put("act2", "step");
            Reminders.show(c, n, false);
        } catch (Exception ignored) { }
    }
}
