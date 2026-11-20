package dev.ryadom.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.QuerySnapshot;
import com.google.firebase.firestore.Source;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

public final class RoomSync extends Worker {
    private static final Object SYNC = new Object();
    private static final Constraints CONNECTED = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED).build();

    public RoomSync(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    static void periodic(Context context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("room-periodic", ExistingPeriodicWorkPolicy.KEEP,
                new PeriodicWorkRequest.Builder(RoomSync.class, 15, TimeUnit.MINUTES).setConstraints(CONNECTED).build());
    }

    static void enqueue(Context context) {
        if (AlarmReceiver.preferences(context).getString("room", "").isEmpty()) return;
        WorkManager.getInstance(context).enqueueUniqueWork("room-immediate", ExistingWorkPolicy.APPEND_OR_REPLACE,
                new OneTimeWorkRequest.Builder(RoomSync.class).setConstraints(CONNECTED).build());
    }

    @NonNull @Override public Result doWork() {
        synchronized (SYNC) {
            if (isStopped()) return Result.success();
            try {
                sync(getApplicationContext());
                return Result.success();
            } catch (Exception error) {
                Log.w("Ryadom", "Could not refresh the shared room", error);
                return getRunAttemptCount() < 2 ? Result.retry() : Result.success();
            }
        }
    }

    private static void sync(Context context) throws Exception {
        SharedPreferences preferences = AlarmReceiver.preferences(context);
        String roomId = preferences.getString("room", "");
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (roomId.isEmpty() || user == null) return;
        String uid = user.getUid();
        DocumentReference reference = FirebaseFirestore.getInstance().collection("rooms").document(roomId);
        long sharedRevision = LocalAlarms.sharedRevision();
        long now = System.currentTimeMillis();
        Task<DocumentSnapshot> roomTask = reference.get(Source.SERVER);
        Task<QuerySnapshot> schedulesTask = reference.collection("schedules").get(Source.SERVER);
        Task<QuerySnapshot> dueTask = reference.collection("notes").whereGreaterThan("dueAt", now - 120_000).get(Source.SERVER);
        Task<QuerySnapshot> pinnedTask = reference.collection("notes").whereEqualTo("pinned", true).get(Source.SERVER);
        await(Tasks.whenAll(roomTask, schedulesTask, dueTask, pinnedTask));
        DocumentSnapshot room = roomTask.getResult();
        if (!room.exists() || !roomId.equals(preferences.getString("room", ""))) return;
        if (room.getMetadata().hasPendingWrites() || schedulesTask.getResult().getMetadata().hasPendingWrites()
                || dueTask.getResult().getMetadata().hasPendingWrites()) return;

        List<Schedule> schedules = new ArrayList<>();
        List<Schedule> groupSchedules = new ArrayList<>();
        Schedule legacy = Schedule.legacy(room);
        if (legacy != null) { schedules.add(legacy);groupSchedules.add(legacy); }
        for (DocumentSnapshot item : schedulesTask.getResult()) {
            Schedule alarm = Schedule.from(item);
            groupSchedules.add(alarm);
            if (ringsFor(room, alarm, uid)) schedules.add(alarm);
        }
        for (DocumentSnapshot item : dueTask.getResult()) {
            Schedule reminder = Schedule.reminder(item, uid);
            if (reminder != null && (!"other".equals(Schedule.text(item,"reminder")) || uid.equals(firstOther(room,Schedule.text(item,"reminderOwner"))))) schedules.add(reminder);
        }
        Map<String, LocalAlarms.Entry> installed = LocalAlarms.replaceIfCurrent(context, roomId, sharedRevision, schedules);
        if (installed == null) return;
        storeWidget(context, dueTask.getResult(), pinnedTask.getResult(), uid, now);
        notifyChanges(context, schedules, uid, roomId);
        confirm(reference, uid, installed, legacy);
        try{WidgetData.refresh(context,reference,room,groupSchedules);}
        catch(Exception error){Log.w("Ryadom","Could not refresh widgets",error);}
        TodayWidget.updateAll(context);
    }

    static boolean ringsFor(DocumentSnapshot room, Schedule alarm, String uid) {
        return "other".equals(alarm.target()) ? uid.equals(firstOther(room, alarm.author())) : alarm.ringsFor(uid);
    }

    private static String firstOther(DocumentSnapshot room,String owner){
        if(room.get("members") instanceof List<?> list) for(Object id:list)if(!owner.equals(id))return id.toString();
        return "";
    }

    private static void confirm(DocumentReference room, String uid, Map<String, LocalAlarms.Entry> installed, Schedule legacy)
            throws Exception {
        Map<String, Object> confirmations = new HashMap<>();
        for (LocalAlarms.Entry entry : installed.values()) {
            Schedule schedule = entry.schedule();
            if (!schedule.reminder() && !Schedule.LEGACY.equals(schedule.id()) && confirmations.size() < 250) {
                Map<String, Object> value = new HashMap<>();
                value.put("version", schedule.version());
                value.put("time", entry.time());
                confirmations.put(schedule.id(), value);
            }
        }
        DocumentReference state = room.collection("scheduleStates").document(uid);
        DocumentSnapshot current = await(state.get(Source.SERVER));
        if (!confirmations.equals(current.get("installed"))) {
            await(state.set(Collections.singletonMap("installed", confirmations)));
        }
        DocumentReference oldState = room.collection("alarms").document(uid);
        LocalAlarms.Entry old = installed.get(Schedule.LEGACY);
        if (legacy != null) {
            DocumentSnapshot currentLegacy = await(oldState.get(Source.SERVER));
            if (old != null && !old.schedule().version().equals(currentLegacy.getString("version"))) {
                await(oldState.set(Collections.singletonMap("version", old.schedule().version())));
            } else if (old == null && currentLegacy.exists()) {
                await(oldState.delete());
            }
        }
    }

    private static void storeWidget(Context context, QuerySnapshot due, QuerySnapshot pinned, String uid, long now) {
        String important = "";
        for (DocumentSnapshot note : pinned) {
            if (!Boolean.TRUE.equals(note.getBoolean("archived")) && !Boolean.TRUE.equals(note.getBoolean("done"))) {
                important = Schedule.text(note, "text");
                break;
            }
        }
        if (important.isEmpty()) {
            for (DocumentSnapshot note : due) {
                String who = Schedule.text(note, "assignee");
                if ((!who.isEmpty() && !uid.equals(who)) || Boolean.TRUE.equals(note.getBoolean("archived"))
                        || Boolean.TRUE.equals(note.getBoolean("done")) || Schedule.number(note, "dueAt") < now) continue;
                important = Schedule.text(note, "text");
                break;
            }
        }
        AlarmReceiver.preferences(context).edit().putString("widget_note", important).apply();
    }

    private static void notifyChanges(Context context, List<Schedule> schedules, String uid, String room) throws Exception {
        SharedPreferences preferences = AlarmReceiver.preferences(context);
        String key = "seen_schedules_" + room;
        String stored = preferences.getString(key, "");
        JSONObject previous = new JSONObject(stored.isEmpty() ? "{}" : stored);
        JSONObject revisions = new JSONObject();
        boolean enabled = preferences.getBoolean("changeAlerts", true);
        for (Schedule schedule : schedules) {
            if (schedule.reminder() || Schedule.LEGACY.equals(schedule.id())) continue;
            revisions.put(schedule.id(), schedule.version());
            boolean changed = !schedule.version().equals(previous.optString(schedule.id()));
            if (enabled && !stored.isEmpty() && changed && !uid.equals(schedule.author())) Alerts.changed(context, schedule);
        }
        preferences.edit().putString(key, revisions.toString()).apply();
    }

    private static <T> T await(Task<T> task) throws Exception { return Tasks.await(task, 12, TimeUnit.SECONDS); }
}
