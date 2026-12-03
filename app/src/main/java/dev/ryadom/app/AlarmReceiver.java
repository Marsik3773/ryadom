package dev.ryadom.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

public final class AlarmReceiver extends BroadcastReceiver {
    static final String RING = "dev.ryadom.app.RING";
    static final String WAKE = "dev.ryadom.app.WAKE";
    static final String STOP = "dev.ryadom.app.STOP";
    static final String SNOOZE = "dev.ryadom.app.SNOOZE";
    static final String SNOOZE_RING = "dev.ryadom.app.SNOOZE_RING";

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("ryadom", Context.MODE_PRIVATE);
    }

    static boolean canSchedule(Context context) {
        AlarmManager manager = context.getSystemService(AlarmManager.class);
        return Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms();
    }

    static PendingIntent open(Context context) { return open(context, "today"); }

    static PendingIntent open(Context context, String screen) {
        Intent intent = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(Uri.parse("ryadom://screen/" + screen)).putExtra("screen", screen);
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent operation(Context context, String action, String id, long at, String version, int flags) {
        Intent intent = new Intent(context, AlarmReceiver.class).setAction(action)
                .setData(Uri.parse("ryadom://alarm/").buildUpon().appendPath(id).build())
                .putExtra("id", id).putExtra("at", at).putExtra("version", version);
        return PendingIntent.getBroadcast(context, 0, intent, flags | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (STOP.equals(action) || SNOOZE.equals(action)) {
            PendingResult pending = goAsync();
            AlarmSound.finishRinging(context, SNOOZE.equals(action), pending::finish);
        } else if (WAKE.equals(action)) {
            WakeRequest.fire(context, intent);
        } else if (RING.equals(action) || SNOOZE_RING.equals(action)) {
            inBackground(() -> LocalAlarms.fire(context, intent));
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)) {
            inBackground(() -> {
                LocalAlarms.restore(context);
                if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                    BackgroundSync.start(context);
                }
                RoomSync.enqueue(context);
            });
        }
    }

    private void inBackground(Runnable action) {
        PendingResult pending = goAsync();
        LocalAlarms.runCallback(() -> {
            try { action.run(); }
            finally { pending.finish(); }
        });
    }
}
