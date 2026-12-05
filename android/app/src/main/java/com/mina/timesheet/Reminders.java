package com.mina.timesheet;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Keeps the list of upcoming reminders and alarms sent by the page, and always keeps exactly one
 * system alarm set for the earliest of them. When it fires, the notification is shown and the
 * next one is scheduled.
 */
final class Reminders {
    static final String CH_REMIND = "remind";
    static final String CH_ALARM = "alarm";
    static final String CH_STATUS = "status";
    private static final String PREFS = "reminders";
    private static final String KEY = "plan";

    private Reminders() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONArray load(Context c) {
        try {
            return new JSONArray(prefs(c).getString(KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static synchronized void setPlan(Context c, String json) {
        try {
            new JSONArray(json); // validate
        } catch (Exception e) {
            return;
        }
        try {
            JSONArray in = new JSONArray(json), old = load(c);
            long now = System.currentTimeMillis();
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o != null && o.optString("id", "").startsWith("snz-") && o.optLong("t", 0) > now) in.put(o);
            }
            json = in.toString();
        } catch (Exception ignored) { }
        prefs(c).edit().putString(KEY, json).apply();
        scheduleNext(c);
    }

    /** Rings the same alarm again in a few minutes. */
    static synchronized void snooze(Context c, String title, String text, int minutes) {
        try {
            long t = System.currentTimeMillis() + minutes * 60000L;
            JSONArray a = load(c);
            a.put(new JSONObject().put("t", t).put("id", "snz-" + t).put("k", "alarm").put("title", title).put("text", text));
            prefs(c).edit().putString(KEY, a.toString()).apply();
        } catch (Exception ignored) { }
        scheduleNext(c);
    }

    /** Removes planned reminders whose id starts with the prefix (e.g. the rest of a break's reminders). */
    static synchronized void dropIds(Context c, String prefix) {
        JSONArray a = load(c), keep = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !o.optString("id", "").startsWith(prefix)) keep.put(o);
        }
        prefs(c).edit().putString(KEY, keep.toString()).apply();
        scheduleNext(c);
    }

    static boolean fullOn(Context c) { return prefs(c).getBoolean("full", true); }
    static void setFull(Context c, boolean on) { prefs(c).edit().putBoolean("full", on).apply(); }

    /** Android 14+ lets the user switch off full-screen reminders for the app. */
    static boolean fullAllowed(Context c) {
        if (Build.VERSION.SDK_INT < 34) return true;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm == null || nm.canUseFullScreenIntent();
    }

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, AlarmReceiver.class);
        return PendingIntent.getBroadcast(c, 4242, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 4243, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static synchronized void scheduleNext(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = alarmIntent(c);
        am.cancel(pi);
        long now = System.currentTimeMillis();
        long best = Long.MAX_VALUE;
        boolean alarm = false;
        JSONArray a = load(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            long t = o.optLong("t", 0);
            if (t > 0 && t < best) {
                best = t;
                alarm = "alarm".equals(o.optString("k"));
            }
        }
        if (best == Long.MAX_VALUE) return;
        if (best < now + 1000) best = now + 1000;
        try {
            if (alarm) {
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(best, openApp(c)), pi);
            } else if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, pi);
        }
    }

    /** Shows everything that is due, drops it from the plan, and schedules the next one. */
    static synchronized void fire(Context c) {
        long now = System.currentTimeMillis();
        JSONArray a = load(c);
        JSONArray keep = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            long t = o.optLong("t", 0);
            if (t <= now + 30000) {
                boolean alarm = "alarm".equals(o.optString("k"));
                long maxLate = alarm ? 15 * 60000L : 45 * 60000L; // do not show stale ones after the phone was off
                if (now - t <= maxLate) show(c, o, alarm);
            } else {
                keep.put(o);
            }
        }
        prefs(c).edit().putString(KEY, keep.toString()).apply();
        scheduleNext(c);
    }

    static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel r = new NotificationChannel(CH_REMIND, "Clock in/out reminders", NotificationManager.IMPORTANCE_HIGH);
        r.setDescription("Daily reminders to clock in and clock out");
        nm.createNotificationChannel(r);

        Uri sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (sound == null) sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        NotificationChannel al = new NotificationChannel(CH_ALARM, GeoFence.t(c, "Alarms", "المنبهات"), NotificationManager.IMPORTANCE_HIGH);
        al.setDescription(GeoFence.t(c, "Your alarms and wake-up alarms for planned work days", "منبهاتك ومنبه الصحيان لأيام الشغل المخططة"));
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        al.setSound(sound, attrs);
        al.enableVibration(true);
        al.setVibrationPattern(new long[]{0, 600, 400, 600, 400, 600});
        al.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(al);

        NotificationChannel st = new NotificationChannel(CH_STATUS, "Clock in/out confirmations", NotificationManager.IMPORTANCE_LOW);
        st.setDescription("Shows that a clock in or out from a notification or the widget was saved");
        nm.createNotificationChannel(st);
    }

    static String actLabel(Context c, String k) {
        if ("in".equals(k)) return GeoFence.t(c, "Clock in", "تسجيل حضور");
        if ("out".equals(k)) return GeoFence.t(c, "Clock out", "تسجيل انصراف");
        if ("back".equals(k)) return GeoFence.t(c, "Back in", "رجوع");
        if ("step".equals(k)) return GeoFence.t(c, "Step out", "خروج بإذن");
        if ("endbrk".equals(k)) return GeoFence.t(c, "End break", "إنهاء الاستراحة");
        return k;
    }

    static PendingIntent actionIntent(Context c, String k, int nid) {
        Intent i = new Intent(c, ActionReceiver.class).putExtra("k", k).putExtra("nid", nid);
        return PendingIntent.getBroadcast(c, (nid * 31 + k.hashCode()) & 0x7fffffff, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent alarmAct(Context c, String k, int nid, String title, String text) {
        Intent i = new Intent(c, ActionReceiver.class).putExtra("k", k).putExtra("nid", nid).putExtra("title", title).putExtra("text", text);
        return PendingIntent.getBroadcast(c, (nid * 31 + k.hashCode()) & 0x7fffffff, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** A quiet note that the clock action was saved; it disappears after a minute. */
    static void confirm(Context c, int nid, String text) {
        try {
            ensureChannels(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH_STATUS) : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle(text).setContentIntent(openApp(c)).setAutoCancel(true);
            if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(60000);
            nm.notify(nid, b.build());
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("deprecation")
    static void show(Context c, JSONObject o, boolean alarm) {
        try {
            ensureChannels(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String title = o.optString("title", "Time Sheet");
            String text = o.optString("text", "");
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(c, alarm ? CH_ALARM : CH_REMIND);
            else b = new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(openApp(c))
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis());
            if (alarm) {
                b.setCategory(Notification.CATEGORY_ALARM);
                b.setFullScreenIntent(openApp(c), true);
                if (Build.VERSION.SDK_INT >= 26) {
                    b.setTimeoutAfter(3 * 60 * 1000L);
                } else {
                    b.setPriority(Notification.PRIORITY_MAX);
                    b.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AudioManager.STREAM_ALARM);
                    b.setVibrate(new long[]{0, 600, 400, 600, 400, 600});
                }
            } else if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
                b.setDefaults(Notification.DEFAULT_ALL);
            }
            int nid = o.optString("id", title).hashCode();
            String act = o.optString("act", "");
            if (!alarm && fullOn(c) && ("in".equals(act) || "out".equals(act) || "back".equals(act) || "endbrk".equals(act))) {
                // clock in / out reminders take the whole screen (over the lock screen too)
                Intent fi = ReminderActivity.intent(c, title, text, act, o.optString("act2", ""), nid);
                PendingIntent fp = PendingIntent.getActivity(c, nid & 0x7fffffff, fi, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.setCategory(Notification.CATEGORY_ALARM);
                b.setFullScreenIntent(fp, true);
                b.setContentIntent(fp);
                if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_MAX);
            }
            if (!act.isEmpty() && !alarm) {
                b.addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, actLabel(c, act), actionIntent(c, act, nid)).build());
                String act2 = o.optString("act2", "");
                if (!act2.isEmpty()) b.addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, actLabel(c, act2), actionIntent(c, act2, nid)).build());
            }
            if (alarm) {
                b.addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, GeoFence.t(c, "Stop", "إيقاف"), alarmAct(c, "astop", nid, title, text)).build());
                b.addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, GeoFence.t(c, "Snooze 10 min", "غفوة ١٠ دقايق"), alarmAct(c, "asnz", nid, title, text)).build());
            }
            Notification n = b.build();
            if (alarm) n.flags |= Notification.FLAG_INSISTENT; // keep ringing until dismissed
            nm.notify(nid, n);
        } catch (Exception ignored) {
            // notifications may be switched off by the user
        }
    }
}
