package dev.ryadom.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class AlarmSound extends Service {
    private static final Map<String, String> ACTIVE = new LinkedHashMap<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    static String ringingTitle="Будильник";
    private MediaPlayer player;
    private Vibrator vibrator;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String id = intent.getStringExtra("id");
        String version = intent.getStringExtra("version");
        if (id != null && version != null) ACTIVE.put(id, version);
        android.content.SharedPreferences preferences = AlarmReceiver.preferences(this);
        if (!WakeRequest.isWake(id) && android.os.Build.VERSION.SDK_INT >= 28 && preferences.getBoolean("endMobileCall", false)
                && checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try { getSystemService(android.telecom.TelecomManager.class).endCall(); }
            catch (SecurityException | IllegalStateException error) {
                android.util.Log.w("Ryadom", "Mobile call could not be ended", error);
            }
        }
        int snoozeMinutes = preferences.getInt("snoozeMinutes", 5);
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(
                "shared_alarm", "Общий будильник", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
        PendingIntent stop = PendingIntent.getBroadcast(this, 2,
                new Intent(this, AlarmReceiver.class).setAction(AlarmReceiver.STOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent snooze = PendingIntent.getBroadcast(this, 3,
                new Intent(this, AlarmReceiver.class).setAction(AlarmReceiver.SNOOZE),
                PendingIntent.FLAG_IMMUTABLE);
        String title = ACTIVE.size() > 1 ? "Звонят несколько будильников" : intent.getStringExtra("title");
        ringingTitle=title==null?"Будильник":title;
        PendingIntent ringingScreen=PendingIntent.getActivity(this,31,
            new Intent(this,RingingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder notification = new Notification.Builder(this, "shared_alarm")
                .setFullScreenIntent(ringingScreen,true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentTitle(title == null ? "Пора вставать" : title)
                .setContentText("Будильник звонит на этом телефоне")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentIntent(ringingScreen)
                .setCategory(Notification.CATEGORY_ALARM)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Выключить", stop).build());
        if (canSnooze()) notification.addAction(
                new Notification.Action.Builder(null, "Отложить на " + snoozeMinutes + " мин", snooze).build());
        startForeground(20, notification.build());
        if (player == null) {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            String selected = preferences.getString("ringtone", "");
            Uri sound = selected.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(selected);
            if (sound == null) sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (!play(sound) && !selected.isEmpty()) {
                player.reset();
                play(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM));
            }
            vibrator = getSystemService(Vibrator.class);
            if (preferences.getBoolean("vibrate", true) && vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, 450, 850}, 0));
            }
            handler.postDelayed(() -> dismiss(this), 300_000);
        }
        return START_NOT_STICKY;
    }

    private boolean play(Uri sound) {
        try {
            if (sound == null) return false;
            player.setDataSource(this, sound);
            player.setLooping(true);
            player.setOnPreparedListener(MediaPlayer::start);
            player.prepareAsync();
            return true;
        } catch (IOException | RuntimeException error) {
            return false;
        }
    }

    static boolean ringing() { return !ACTIVE.isEmpty(); }
    static boolean canSnooze() { return ACTIVE.keySet().stream().anyMatch(id -> !WakeRequest.isWake(id)); }

    static void stopAlarm(android.content.Context context, String id) {
        if (ACTIVE.remove(id) != null && ACTIVE.isEmpty()) {
            context.stopService(new Intent(context, AlarmSound.class));
        }
    }

    static void dismiss(android.content.Context context) {
        finishRinging(context, false, () -> {});
    }

    static void defer(android.content.Context context) {
        finishRinging(context, true, () -> {});
    }

    static void finishRinging(android.content.Context context, boolean snooze, Runnable complete) {
        var app = context.getApplicationContext();
        String room = AlarmReceiver.preferences(app).getString("room", "");
        Map<String, String> ringing = new LinkedHashMap<>(ACTIVE);
        ringing.keySet().removeIf(WakeRequest::isWake);
        ACTIVE.clear();
        app.stopService(new Intent(app, AlarmSound.class));
        LocalAlarms.runCallback(() -> {
            try {
                if (!room.equals(AlarmReceiver.preferences(app).getString("room", ""))) return;
                if (snooze) {
                    for (var item : ringing.entrySet()) LocalAlarms.snooze(app, item.getKey(), item.getValue());
                } else {
                    LocalAlarms.dismiss(app, ringing);
                }
            } finally {
                complete.run();
            }
        });
    }

    @Override public void onDestroy() {
        ACTIVE.clear();
        handler.removeCallbacksAndMessages(null);
        if (player != null) player.release();
        if (vibrator != null) vibrator.cancel();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
