package com.mina.timesheet;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONObject;

/** Home-screen widget: today's status, a running timer while you are clocked in, and one clock button. */
public class Widget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        updateAll(c);
    }

    static void updateAll(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, Widget.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews v = build(c);
            for (int id : ids) m.updateAppWidget(id, v);
        } catch (Exception ignored) { }
    }

    private static long millisToday(String hm) {
        try {
            String d = GeoFence.today() + " " + hm;
            Date t = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(d);
            return t == null ? 0 : t.getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    private static RemoteViews build(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        JSONObject d = GeoFence.day(c, GeoFence.today());
        boolean in = d.optInt("i", 0) == 1, out = d.optInt("o", 0) == 1, away = d.optInt("p", 0) == 1;
        String it = d.optString("it", ""), ot = d.optString("ot", "");
        v.setTextViewText(R.id.w_date, new SimpleDateFormat("EEE d MMM", GeoFence.ar(c) ? new Locale("ar", "EG") : Locale.US).format(new Date()));
        String btn = null, act = null;
        if (!in) {
            v.setTextViewText(R.id.w_status, GeoFence.t(c, "Not clocked in", "مش مسجل حضور"));
            v.setViewVisibility(R.id.w_timer, View.GONE);
            btn = Reminders.actLabel(c, "in"); act = "in";
        } else if (!out) {
            v.setTextViewText(R.id.w_status, away ? GeoFence.t(c, "Stepped out", "خارج بإذن") : GeoFence.t(c, "Clocked in at ", "حضور الساعة ") + it);
            long start = millisToday(it);
            if (start > 0) {
                long base = SystemClock.elapsedRealtime() - Math.max(0, System.currentTimeMillis() - start);
                v.setChronometer(R.id.w_timer, base, null, true);
                v.setViewVisibility(R.id.w_timer, View.VISIBLE);
            } else v.setViewVisibility(R.id.w_timer, View.GONE);
            if (away) { act = "back"; } else { act = "out"; }
            btn = Reminders.actLabel(c, act);
        } else {
            v.setTextViewText(R.id.w_status, GeoFence.t(c, "Done for today · ", "خلصت النهارده · ") + it + " – " + ot);
            v.setViewVisibility(R.id.w_timer, View.GONE);
        }
        if (act != null) {
            v.setTextViewText(R.id.w_btn, btn);
            v.setViewVisibility(R.id.w_btn, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.w_btn, Reminders.actionIntent(c, act, 0));
        } else {
            v.setViewVisibility(R.id.w_btn, View.GONE);
        }
        v.setOnClickPendingIntent(R.id.w_root, Reminders.openApp(c));
        return v;
    }
}
