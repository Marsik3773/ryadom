package dev.ryadom.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;

import java.util.ArrayList;
import java.util.List;

public final class BackgroundSync extends Service {
    private final List<ListenerRegistration> listeners = new ArrayList<>();
    private String activeRoom = "";
    private String activeUser = "";

    static void start(Context context) {
        var settings = AlarmReceiver.preferences(context);
        var service = new Intent(context, BackgroundSync.class);
        if (!settings.getBoolean("allowAlarms", false) || settings.getString("room", "").isEmpty()) {
            context.stopService(service);
            return;
        }
        try {
            context.startForegroundService(service);
        } catch (IllegalStateException | SecurityException exception) {
            RoomSync.enqueue(context);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String room = AlarmReceiver.preferences(this).getString("room", "");
        if (room.isEmpty() || !AlarmReceiver.preferences(this).getBoolean("allowAlarms", false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String channel = "alarm_sync";
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(channel, "Синхронизация будильников", NotificationManager.IMPORTANCE_LOW));
        startForeground(87, new Notification.Builder(this, channel)
                .setContentTitle("Рядом · Синхронизация будильников")
                .setContentText("Принимает изменения из группы")
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentIntent(AlarmReceiver.open(this))
                .setOngoing(true).build());
        var user = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        String uid = user == null ? "" : user.getUid();
        if (!room.equals(activeRoom) || !uid.equals(activeUser)) {
            clearListeners();
            activeRoom = room;
            activeUser = uid;
            var reference = FirebaseFirestore.getInstance().collection("rooms").document(room);
            listeners.add(reference.addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
                if(error!=null && error.getCode()==com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED
                        && room.equals(AlarmReceiver.preferences(this).getString("room",""))){
                    LocalAlarms.clear(this);
                    stopService(new Intent(this,AlarmSound.class));
                    stopSelf();return;
                }
                if (snapshot != null && snapshot.exists() && !snapshot.getMetadata().isFromCache()
                        && !snapshot.getMetadata().hasPendingWrites()) RoomSync.enqueue(this);
            }));
            if (!uid.isEmpty()) listeners.add(WakeRequest.listen(this, reference, uid));
            listeners.add(reference.collection("schedules").addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
                if (snapshot != null && !snapshot.getMetadata().isFromCache()
                        && !snapshot.getMetadata().hasPendingWrites()) RoomSync.enqueue(this);
            }));
        }
        return START_STICKY;
    }

    private void clearListeners() {
        for (ListenerRegistration listener : listeners) listener.remove();
        listeners.clear();
    }

    @Override public void onDestroy() {
        clearListeners();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
