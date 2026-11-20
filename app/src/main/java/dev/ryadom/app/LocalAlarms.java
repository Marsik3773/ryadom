package dev.ryadom.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONException;
import org.json.JSONObject;

final class LocalAlarms {
    private static final String INSTALLED = "installed_schedules";
    private static final String DEFINITIONS = "schedule_definitions";
    private static final String SNOOZED = "snoozed_schedules";
    private static final long RING_GRACE = 120_000;
    private static final Executor sharedUpdates = Executors.newSingleThreadExecutor();
    private static final AtomicLong sharedRevision = new AtomicLong();

    record Entry(Schedule schedule, long time) {
        JSONObject json() throws JSONException { return schedule.json().put("time", time); }
    }

    static synchronized Map<String, Entry> installed(Context context) {
        return read(context, INSTALLED);
    }

    static synchronized Entry nextShared(Context context, long now) {
        return read(context, DEFINITIONS).values().stream().map(Entry::schedule)
                .filter(schedule -> !schedule.reminder() && !isDismissed(context,schedule)).map(schedule -> new Entry(schedule, schedule.next(now)))
                .filter(entry -> entry.time > 0).min(Comparator.comparingLong(Entry::time)).orElse(null);
    }

    static synchronized Map<String, Entry> replace(Context context, Collection<Schedule> schedules) {
        sharedRevision.incrementAndGet();
        return replaceAll(context, schedules);
    }

    private static Map<String, Entry> replaceAll(Context context, Collection<Schedule> schedules) {
        Map<String, Entry> definitions = new LinkedHashMap<>();
        for (Schedule schedule : schedules) definitions.put(schedule.id(), new Entry(schedule, 0));
        store(context, DEFINITIONS, definitions);
        cancelOldVersion(context);
        return refresh(context, definitions, false);
    }

    static long sharedRevision() {
        return sharedRevision.get();
    }

    static synchronized Map<String, Entry> replaceIfCurrent(Context context, String room, long revision,
            Collection<Schedule> schedules) {
        if (revision != sharedRevision.get() || !room.equals(AlarmReceiver.preferences(context).getString("room", ""))) {
            return null;
        }
        return replaceAll(context, schedules);
    }

    static void updateShared(Context context, String room, Collection<Schedule> schedules) {
        long revision = sharedRevision.incrementAndGet();
        Context app = context.getApplicationContext();
        sharedUpdates.execute(() -> applyShared(app, room, revision, schedules));
    }

    private static synchronized void applyShared(Context context, String room, long revision,
            Collection<Schedule> schedules) {
        if (revision != sharedRevision.get() || !room.equals(AlarmReceiver.preferences(context).getString("room", ""))) return;
        Map<String, Entry> previous = read(context, DEFINITIONS);
        Map<String, Entry> definitions = new HashMap<>(previous);
        definitions.values().removeIf(entry -> !entry.schedule().reminder());
        for (Schedule schedule : schedules) definitions.put(schedule.id(), new Entry(schedule, 0));
        if (definitions.equals(previous)) return;
        store(context, DEFINITIONS, definitions);
        cancelOldVersion(context);
        refresh(context, definitions, false);
    }

    static synchronized void restore(Context context) {
        Map<String, Entry> definitions = read(context, DEFINITIONS);
        if (definitions.isEmpty()) {
            Entry old = legacy(context);
            if (old != null) {
                definitions.put(old.schedule.id(), old);
                store(context, DEFINITIONS, definitions);
                cancelOldVersion(context);
            }
        }
        refresh(context, definitions, true);
    }

    static synchronized void settingsChanged(Context context) {
        Map<String, Entry> definitions = read(context, DEFINITIONS);
        if (definitions.isEmpty()) {
            Entry old = legacy(context);
            if (old != null) {
                definitions.put(old.schedule.id(), old);
                store(context, DEFINITIONS, definitions);
                cancelOldVersion(context);
            }
        }
        refresh(context, definitions, false);
        TodayWidget.updateAll(context);
        RoomSync.enqueue(context);
    }

    private static Map<String, Entry> refresh(Context context, Map<String, Entry> definitions, boolean force) {
        Map<String, Entry> old = read(context, INSTALLED);
        Map<String, Entry> next = new LinkedHashMap<>();
        Map<String, Entry> snoozes = read(context, SNOOZED);
        long now = System.currentTimeMillis();
        SharedPreferences preferences = AlarmReceiver.preferences(context);
        boolean alarms = preferences.getBoolean("allowAlarms", false);
        boolean reminders = preferences.getBoolean("allowReminders", true);
        boolean permission = AlarmReceiver.canSchedule(context);
        for (Entry definition : definitions.values()) {
            Schedule schedule = definition.schedule;
            boolean allowed = schedule.reminder() ? reminders : alarms && permission;
            if (!allowed || !schedule.enabled() || isDismissed(context,schedule)) continue;
            Entry prior = old.get(schedule.id());
            boolean unchanged = prior != null && prior.schedule.version().equals(schedule.version());
            long time = schedule.next(now);
            if (!force && unchanged && prior.time <= now && now - prior.time < RING_GRACE) time = prior.time;
            if (time == 0) continue;
            Entry entry = new Entry(schedule, time);
            if ((unchanged && prior.time == time && !force) || arm(context, entry, AlarmReceiver.RING)) {
                next.put(schedule.id(), entry);
            }
        }
        for (String id : old.keySet()) if (!next.containsKey(id)) cancel(context, AlarmReceiver.RING, id);
        snoozes.entrySet().removeIf(item -> {
            String id = item.getKey();
            Entry snooze = item.getValue();
            Entry definition = definitions.get(id);
            boolean valid = alarms && permission && definition != null && definition.schedule.enabled()
                    && definition.schedule.version().equals(snooze.schedule.version()) && !isDismissed(context,snooze.schedule)
                    && (snooze.time > now || (!force && now - snooze.time < RING_GRACE));
            if (valid && force) valid = arm(context, snooze, AlarmReceiver.SNOOZE_RING);
            if (!valid) cancel(context, AlarmReceiver.SNOOZE_RING, id);
            return !valid;
        });
        store(context, INSTALLED, next);
        store(context, SNOOZED, snoozes);
        return next;
    }

    private static String dismissedKey(String room,String id){
        return "dismissed_alarm_"+room+"_"+id;
    }

    static boolean isDismissed(Context context,Schedule alarm){
        SharedPreferences prefs=AlarmReceiver.preferences(context);
        String room=prefs.getString("room","");
        return alarm.version().equals(prefs.getString(dismissedKey(room,alarm.id()),null));
    }

    static synchronized void dismiss(Context context,Map<String,String> ringing){
        if(ringing.isEmpty())return;
        SharedPreferences prefs=AlarmReceiver.preferences(context);
        String room=prefs.getString("room","");
        if(room.isEmpty())return;
        SharedPreferences.Editor update=prefs.edit();
        for(var alarm:ringing.entrySet())update.putString(dismissedKey(room,alarm.getKey()),alarm.getValue());
        update.commit();
        refresh(context,read(context,DEFINITIONS),false);
        for(var alarm:ringing.entrySet())AlarmDismissWorker.enqueue(context,room,alarm.getKey(),alarm.getValue());
        TodayWidget.updateAll(context);
    }

    static synchronized void snooze(Context context, String id, String version) {
        if (id == null || !AlarmReceiver.canSchedule(context)
                || !AlarmReceiver.preferences(context).getBoolean("allowAlarms", false)) return;
        Entry definition = read(context, DEFINITIONS).get(id);
        if (definition == null) definition = Schedule.LEGACY.equals(id) ? legacy(context) : null;
        if (definition == null || isDismissed(context,definition.schedule) || !definition.schedule.enabled() || !definition.schedule.version().equals(version)) return;
        int minutes = AlarmReceiver.preferences(context).getInt("snoozeMinutes", 5);
        Entry snooze = new Entry(definition.schedule, System.currentTimeMillis() + minutes * 60_000L);
        if (arm(context, snooze, AlarmReceiver.SNOOZE_RING)) {
            Map<String, Entry> all = read(context, SNOOZED);
            all.put(id, snooze);
            store(context, SNOOZED, all);
        }
    }

    static synchronized void fire(Context context, Intent intent) {
        String id = intent.getStringExtra("id");
        String version = intent.getStringExtra("version");
        boolean snoozed = AlarmReceiver.SNOOZE_RING.equals(intent.getAction());
        String store = snoozed ? SNOOZED : INSTALLED;
        Map<String, Entry> entries = read(context, store);
        Entry entry = id == null ? legacy(context) : entries.get(id);
        if (entry == null || !entry.schedule.version().equals(version) || isDismissed(context,entry.schedule)) return;
        if (id != null && entry.time != intent.getLongExtra("at", 0)) return;
        SharedPreferences preferences = AlarmReceiver.preferences(context);
        Schedule schedule = entry.schedule;
        if (!preferences.getBoolean(schedule.reminder() ? "allowReminders" : "allowAlarms", schedule.reminder())) return;
        entries.remove(schedule.id());
        if (id == null) preferences.edit().putLong("alarmAt", 0).commit();
        if (!snoozed && id != null) {
            long next = schedule.next(Math.max(System.currentTimeMillis(), entry.time));
            if (next > 0) {
                Entry following = new Entry(schedule, next);
                if (arm(context, following, AlarmReceiver.RING)) entries.put(schedule.id(), following);
            }
        }
        store(context, store, entries);
        if (schedule.reminder()) {
            Alerts.reminder(context, schedule);
        } else {
            Intent sound = new Intent(context, AlarmSound.class).putExtra("id", schedule.id())
                    .putExtra("title", schedule.title()).putExtra("version", schedule.version());
            try { context.startForegroundService(sound); }
            catch (IllegalStateException error) { Alerts.reminder(context, schedule); }
        }
        TodayWidget.updateAll(context);
        RoomSync.enqueue(context);
    }

    private static boolean arm(Context context, Entry entry, String action) {
        Schedule schedule = entry.schedule;
        AlarmManager manager = context.getSystemService(AlarmManager.class);
        PendingIntent operation = AlarmReceiver.operation(context, action, schedule.id(), entry.time,
                schedule.version(), PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            if (schedule.reminder()) {
                if (AlarmReceiver.canSchedule(context)) {
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, entry.time, operation);
                } else {
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, entry.time, operation);
                }
            } else {
                manager.setAlarmClock(new AlarmManager.AlarmClockInfo(entry.time, AlarmReceiver.open(context)), operation);
            }
            return true;
        } catch (SecurityException error) {
            Log.w("Ryadom", "Could not schedule alarm", error);
            return false;
        }
    }

    private static void cancel(Context context, String action, String id) {
        PendingIntent operation = AlarmReceiver.operation(context, action, id, 0, "", PendingIntent.FLAG_NO_CREATE);
        if (operation != null) {
            context.getSystemService(AlarmManager.class).cancel(operation);
            operation.cancel();
        }
    }

    private static Entry legacy(Context context) {
        SharedPreferences preferences = AlarmReceiver.preferences(context);
        long time = preferences.getLong("alarmAt", 0);
        String version = preferences.getString("alarmVersion", "");
        if (time == 0 || version.isEmpty()) return null;
        Schedule schedule = new Schedule(Schedule.LEGACY, Schedule.DEFAULT_TITLE, time,
                0, "", 0, true, version, "", false, "both");
        return new Entry(schedule, time);
    }

    private static void cancelOldVersion(Context context) {
        if (legacy(context) == null) return;
        PendingIntent operation = PendingIntent.getBroadcast(context, 1,
                new Intent(context, AlarmReceiver.class).setAction(AlarmReceiver.RING),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (operation != null) {
            context.getSystemService(AlarmManager.class).cancel(operation);
            operation.cancel();
        }
        AlarmReceiver.preferences(context).edit().remove("alarmVersion").remove("alarmAt").commit();
    }

    private static Map<String, Entry> read(Context context, String key) {
        Map<String, Entry> result = new HashMap<>();
        try {
            JSONObject json = new JSONObject(AlarmReceiver.preferences(context).getString(key, "{}"));
            java.util.Iterator<String> ids = json.keys();
            while (ids.hasNext()) {
                String id = ids.next();
                JSONObject value = json.getJSONObject(id);
                result.put(id, new Entry(Schedule.from(value), value.getLong("time")));
            }
        } catch (JSONException error) {
            Log.w("Ryadom", "Could not read local alarms", error);
        }
        return result;
    }

    private static void store(Context context, String key, Map<String, Entry> entries) {
        JSONObject json = new JSONObject();
        try {
            // Stable ordering avoids triggering preference listeners when the schedules are unchanged.
            for (String id : new java.util.TreeSet<>(entries.keySet())) json.put(id, entries.get(id).json());
            SharedPreferences preferences = AlarmReceiver.preferences(context);
            String value = json.toString();
            if (!value.equals(preferences.getString(key, "{}"))) preferences.edit().putString(key, value).commit();
        } catch (JSONException error) {
            Log.w("Ryadom", "Could not save local alarms", error);
        }
    }
}
