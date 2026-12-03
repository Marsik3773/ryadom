package dev.ryadom.app;

import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

record Schedule(String id, String title, long at, int days, String zone, long skip,
                boolean enabled, String version, String author, boolean reminder, String target) {
    static final String LEGACY = "legacy";
    static final String NOTE_PREFIX = "note-";
    static final String DEFAULT_TITLE = "Общий будильник";
    static final String[] DAYS = {"Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"};

    long next(long after) {
        if (!enabled || at <= 0) return 0;
        if (days == 0) return at > after && at != skip ? at : 0;
        ZonedDateTime start = Instant.ofEpochMilli(at).atZone(timeZone());
        LocalDate day = Instant.ofEpochMilli(Math.max(at, after)).atZone(timeZone()).toLocalDate();
        for (int offset = 0; offset <= 14; offset++) {
            LocalDate candidate = day.plusDays(offset);
            int bit = 1 << (candidate.getDayOfWeek().getValue() - 1);
            if ((days & bit) == 0) continue;
            long time = candidate.atTime(start.toLocalTime()).atZone(timeZone()).toInstant().toEpochMilli();
            if (time >= at && time > after && time != skip) return time;
        }
        return 0;
    }

    static ZonedDateTime upcomingAt(ZonedDateTime now, java.time.LocalTime time) {
        ZonedDateTime result = now.toLocalDate().atTime(time).atZone(now.getZone());
        if (!result.isAfter(now)) result = now.toLocalDate().plusDays(1).atTime(time).atZone(now.getZone());
        return result;
    }

    Schedule disabledLocally() {
        return new Schedule(id,title,at,days,zone,skip,false,version,author,reminder,target);
    }

    boolean activeAt(long now) {
        return enabled && (days != 0 || at > now && at != skip);
    }

    Schedule withEnabled(boolean active, String actor, String recipient, long now) {
        long time = at;
        String scheduledZone = zone;
        if (active && days == 0 && at <= now) {
            ZoneId timeZone = timeZone();
            var localTime = Instant.ofEpochMilli(at).atZone(timeZone).toLocalTime();
            time = upcomingAt(Instant.ofEpochMilli(now).atZone(timeZone), localTime).toInstant().toEpochMilli();
            scheduledZone = timeZone.getId();
        }
        return new Schedule(id, title, time, days, scheduledZone, 0, active,
                UUID.randomUUID().toString(), actor, reminder, recipient);
    }

    ZoneId timeZone() {
        try { return ZoneId.of(zone); }
        catch (java.time.DateTimeException error) { return ZoneId.systemDefault(); }
    }

    static String utcOffset(long time, String zone) {
        try {
            int seconds = ZoneId.of(zone).getRules().getOffset(Instant.ofEpochMilli(time)).getTotalSeconds();
            int hours = Math.abs(seconds) / 3600;
            int minutes = Math.abs(seconds) / 60 % 60;
            String suffix = minutes == 0 ? "" : String.format(Locale.ROOT, ":%02d", minutes);
            return (seconds < 0 ? "UTC-" : "UTC+") + hours + suffix;
        } catch (java.time.DateTimeException error) {
            return "—";
        }
    }

    boolean ringsFor(String uid) {
        return "both".equals(target) || mineFor(uid);
    }

    boolean mineFor(String uid) {
        return uid.equals(target) || ("other".equals(target) && !uid.equals(author));
    }

    static Schedule legacy(DocumentSnapshot room) {
        long at = number(room, "alarmAt");
        if (at == 0) return null;
        return new Schedule(LEGACY, DEFAULT_TITLE, at, 0, ZoneId.systemDefault().getId(),
                0, true, text(room, "alarmVersion"), "", false, "both");
    }

    static Schedule from(DocumentSnapshot document) {
        return new Schedule(document.getId(), text(document, "title"), number(document, "at"),
                (int) number(document, "days"), text(document, "zone"), number(document, "skip"),
                Boolean.TRUE.equals(document.getBoolean("enabled")), text(document, "version"),
                text(document, "author"), false, text(document, "target").isEmpty() ? "both" : text(document, "target"));
    }

    static Schedule reminder(DocumentSnapshot note, String uid) {
        long due = number(note, "dueAt");
        if (due <= 0 || Boolean.TRUE.equals(note.getBoolean("archived")) || Boolean.TRUE.equals(note.getBoolean("done"))) return null;
        String scope = text(note, "reminder");
        String owner = text(note, "reminderOwner");
        boolean targeted = "both".equals(scope) || ("self".equals(scope) && uid.equals(owner))
                || ("other".equals(scope) && !owner.isEmpty() && !uid.equals(owner));
        if (!targeted) return null;
        return new Schedule(NOTE_PREFIX + note.getId(), text(note, "text"), due, 0,
                ZoneId.systemDefault().getId(), 0, true, due + ":" + scope + ":" + owner, owner, true, "both");
    }

    static long number(DocumentSnapshot document, String key) {
        Long value = document.getLong(key);
        return value == null ? 0 : value;
    }

    static String text(DocumentSnapshot document, String key) {
        String value = document.getString(key);
        return value == null ? "" : value;
    }

    Schedule revision(String newId, String uid, long skipped, boolean active) {
        String resolvedTarget = "other".equals(target) && !uid.equals(author) ? uid : target;
        return new Schedule(newId, title, at, days, zone, skipped, active,
                UUID.randomUUID().toString(), uid, reminder, resolvedTarget);
    }

    Map<String, Object> cloudFields() {
        Map<String, Object> data = new HashMap<>();
        data.put("title", title);
        data.put("at", at);
        data.put("days", days);
        data.put("zone", zone);
        data.put("skip", skip);
        data.put("enabled", enabled);
        data.put("version", version);
        data.put("author", author);
        data.put("target", target);
        data.put("updated", FieldValue.serverTimestamp());
        return data;
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("id", id).put("title", title).put("at", at).put("days", days)
                .put("zone", zone).put("skip", skip).put("enabled", enabled).put("version", version)
                .put("author", author).put("reminder", reminder).put("target", target);
    }

    static Schedule from(JSONObject value) throws JSONException {
        return new Schedule(value.getString("id"), value.getString("title"), value.getLong("at"),
                value.getInt("days"), value.getString("zone"), value.getLong("skip"), value.getBoolean("enabled"),
                value.getString("version"), value.getString("author"), value.getBoolean("reminder"), value.optString("target", "both"));
    }
}
