package dev.ryadom.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import java.util.HashMap;
import java.util.UUID;

final class WakeRequest {
    static final String TITLE = "Вас будят";
    private static final long LIFETIME = 45_000;
    private static final String PREFIX = "wake-";

    static com.google.android.gms.tasks.Task<Void> send(DocumentReference room, String sender, String recipient) {
        var request = room.collection("wakeRequests").document(recipient);
        var nonce = UUID.randomUUID().toString();
        // A transaction fails offline, so an old tap cannot send a wake-up when the phone reconnects.
        return room.getFirestore().runTransaction(transaction -> {
            var fields = new HashMap<String, Object>();
            fields.put("sender", sender);
            fields.put("nonce", nonce);
            fields.put("sentAt", FieldValue.serverTimestamp());
            transaction.set(request, fields);
            return null;
        });
    }

    static ListenerRegistration listen(Context context, DocumentReference room, String recipient) {
        String key = "last_wake_" + room.getId() + "_" + recipient;
        return room.collection("wakeRequests").document(recipient)
                .addSnapshotListener(MetadataChanges.INCLUDE, (document, error) -> {
                    if (document == null || !document.exists() || document.getMetadata().isFromCache()
                            || document.getMetadata().hasPendingWrites()) return;
                    var sentAt = document.getTimestamp("sentAt");
                    String nonce = document.getString("nonce");
                    if (sentAt == null || nonce == null || !allowed(context, room.getId(), recipient)) return;
                    long sent = sentAt.toDate().getTime();
                    long now = System.currentTimeMillis();
                    if (now - sent >= LIFETIME || sent - now > LIFETIME) return;
                    var settings = AlarmReceiver.preferences(context);
                    if (nonce.equals(settings.getString(key, ""))) return;
                    settings.edit().putString(key, nonce).apply();
                    dispatch(context, room.getId(), recipient, nonce, sent + LIFETIME);
                });
    }

    private static boolean allowed(Context context, String room, String recipient) {
        var settings = AlarmReceiver.preferences(context);
        var user = FirebaseAuth.getInstance().getCurrentUser();
        return user != null && user.getUid().equals(recipient)
                && room.equals(settings.getString("room", "")) && settings.getBoolean("allowAlarms", false);
    }

    private static void dispatch(Context context, String room, String recipient, String nonce, long expires) {
        if (AlarmReceiver.canSchedule(context)) {
            Intent intent = new Intent(context, AlarmReceiver.class).setAction(AlarmReceiver.WAKE)
                    .putExtra("room", room).putExtra("recipient", recipient).putExtra("nonce", nonce)
                    .putExtra("expires", expires);
            PendingIntent delivery = PendingIntent.getBroadcast(context, 44, intent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            try {
                context.getSystemService(AlarmManager.class).setAlarmClock(
                        new AlarmManager.AlarmClockInfo(System.currentTimeMillis() + 150, AlarmReceiver.open(context)), delivery);
                return;
            } catch (SecurityException ignored) {
                delivery.cancel();
            }
        }
        Alerts.wake(context, nonce);
    }

    static void fire(Context context, Intent intent) {
        String room = intent.getStringExtra("room");
        String recipient = intent.getStringExtra("recipient");
        String nonce = intent.getStringExtra("nonce");
        if (room == null || nonce == null || !allowed(context, room, recipient)
                || System.currentTimeMillis() >= intent.getLongExtra("expires", 0)) return;
        try {
            context.startForegroundService(new Intent(context, AlarmSound.class)
                    .putExtra("id", PREFIX + nonce).putExtra("version", nonce).putExtra("title", TITLE));
        } catch (IllegalStateException | SecurityException error) {
            Alerts.wake(context, nonce);
        }
    }

    static boolean isWake(String id) { return id != null && id.startsWith(PREFIX); }
}
