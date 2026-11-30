package com.mina.timesheet;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Full-screen clock in / clock out reminder, shown over the lock screen. */
public class ReminderActivity extends Activity {
    private static final int BG = 0xFF0F1C33, ACCENT = 0xFF8DB8FF, INK = 0xFF0F1C33, MUTED = 0xFFB7C4DC;
    private int nid;

    static Intent intent(Context c, String title, String text, String act, String act2, int nid) {
        return new Intent(c, ReminderActivity.class)
                .putExtra("title", title).putExtra("text", text)
                .putExtra("act", act).putExtra("act2", act2).putExtra("nid", nid)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        build(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        build(i);
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void build(Intent in) {
        nid = in.getIntExtra("nid", 0);
        String act = in.getStringExtra("act"), act2 = in.getStringExtra("act2");
        boolean ar = GeoFence.ar(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(28), dp(64), dp(28), dp(36));
        root.setLayoutDirection(ar ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);

        TextView clock = text(new SimpleDateFormat("HH:mm", Locale.US).format(new Date()), 72, Color.WHITE, true);
        root.addView(clock);
        TextView date = text(new SimpleDateFormat("EEEE d MMMM", ar ? new Locale("ar", "EG") : Locale.US).format(new Date()), 17, MUTED, false);
        root.addView(date);

        View gap = new View(this);
        root.addView(gap, new LinearLayout.LayoutParams(1, 0, 1f));

        TextView title = text(in.getStringExtra("title"), 28, Color.WHITE, true);
        root.addView(title);
        TextView body = text(in.getStringExtra("text"), 17, MUTED, false);
        body.setPadding(0, dp(12), 0, 0);
        root.addView(body);

        View gap2 = new View(this);
        root.addView(gap2, new LinearLayout.LayoutParams(1, 0, 1f));

        if (act != null && !act.isEmpty()) root.addView(button(Reminders.actLabel(this, act), true, v -> doAct(act)), lp(64));
        if (act2 != null && !act2.isEmpty()) root.addView(button(Reminders.actLabel(this, act2), false, v -> doAct(act2)), lp(56));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(52), 1f);
        half.setMarginEnd(dp(6));
        row.addView(button(GeoFence.t(this, "Open app", "افتح التطبيق"), false, v -> {
            dismiss();
            try { startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)); } catch (Exception ignored) { }
            finish();
        }), half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(52), 1f);
        half2.setMarginStart(dp(6));
        row.addView(button(GeoFence.t(this, "Dismiss", "إغلاق"), false, v -> { dismiss(); finish(); }), half2);
        root.addView(row, lp(52));

        setContentView(root);
    }

    private LinearLayout.LayoutParams lp(int h) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(h));
        p.topMargin = dp(12);
        return p;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s == null ? "" : s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView button(String label, boolean primary, View.OnClickListener on) {
        TextView b = text(label, primary ? 20 : 16, primary ? INK : Color.WHITE, true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(32));
        if (primary) bg.setColor(ACCENT);
        else { bg.setColor(0x1AFFFFFF); bg.setStroke(dp(1), 0x33FFFFFF); }
        b.setBackground(bg);
        b.setClickable(true);
        b.setOnClickListener(on);
        return b;
    }

    private void doAct(String k) {
        try { Reminders.actionIntent(this, k, nid).send(); } catch (Exception ignored) { }
        finish();
    }

    private void dismiss() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(nid);
    }

    @Override
    public void onBackPressed() { dismiss(); super.onBackPressed(); }

}
