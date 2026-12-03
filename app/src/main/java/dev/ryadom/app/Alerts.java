package dev.ryadom.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.text.DateFormat;
import java.util.Date;

final class Alerts {
    static void reminder(Context context, Schedule schedule) {
        send(context, "reminders", "Напоминания", schedule.id(),
                schedule.reminder() ? "Напоминание" : Schedule.DEFAULT_TITLE, schedule.title(),
                schedule.reminder() ? "notes" : "alarms");
    }

    static void changed(Context context, Schedule schedule) {
        long time = schedule.next(System.currentTimeMillis());
        String description = time == 0 ? "Отменён"
                : "Ближайший звонок · " + DateFormat.getDateTimeInstance().format(new Date(time));
        send(context, "alarm_changes", "Изменения будильников", schedule.id(), schedule.title(), description, "alarms");
    }

    static void wake(Context context, String nonce) {
        send(context, "wake_requests", "Пробуждения от участников", nonce, WakeRequest.TITLE,
                "Участник группы отправил сигнал.", "alarms");
    }

    private static void send(Context context, String channel, String channelTitle, String id, String title, String message, String screen) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(channel, channelTitle, channel.equals("wake_requests")
                ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_DEFAULT));
        Notification notification = new Notification.Builder(context, channel)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle(title)
                .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
                .setContentIntent(AlarmReceiver.open(context, screen)).setAutoCancel(true).build();
        manager.notify(channel + "/" + id, 1, notification);
    }
}
