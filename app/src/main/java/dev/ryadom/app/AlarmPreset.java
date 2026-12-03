package dev.ryadom.app;

import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

record AlarmPreset(String id, String name, String target, List<String> alarmIds) {
    static final int LIMIT = 50;

    static AlarmPreset from(DocumentSnapshot snapshot) {
        List<String> ids = new ArrayList<>();
        if (snapshot.get("alarmIds") instanceof List<?> entries) {
            for (Object entry : entries) if (entry instanceof String id) ids.add(id);
        }
        return new AlarmPreset(snapshot.getId(), Schedule.text(snapshot, "name"), Schedule.text(snapshot, "target"), ids);
    }

    static String targetOf(Schedule alarm, List<?> members) {
        if (!"other".equals(alarm.target())) return alarm.target();
        for (Object member : members) {
            if (member instanceof String id && !alarm.author().equals(id)) return id;
        }
        return "";
    }

    Map<String, Object> fields() {
        Map<String, Object> fields = new HashMap<>();
        fields.put("name", name);
        fields.put("target", target);
        fields.put("alarmIds", alarmIds);
        fields.put("updated", FieldValue.serverTimestamp());
        return fields;
    }

    static Task<Integer> apply(DocumentReference room, String presetId, String author, boolean enabled) {
        var presetRef = room.collection("alarmPresets").document(presetId);
        return room.getFirestore().runTransaction(transaction -> {
            var presetDoc = transaction.get(presetRef);
            if (!presetDoc.exists()) throw new IllegalStateException("Alarm preset was deleted");
            var preset = from(presetDoc);
            var roomDoc = transaction.get(room);
            List<?> members = roomDoc.get("members") instanceof List<?> entries ? entries : java.util.Collections.emptyList();
            List<Schedule> linked = new ArrayList<>();
            for (String id : preset.alarmIds()) {
                var document = transaction.get(room.collection("schedules").document(id));
                if (!document.exists()) continue;
                Schedule alarm = Schedule.from(document);
                if (preset.target().equals(targetOf(alarm, members))) linked.add(alarm);
            }
            long now = System.currentTimeMillis();
            for (Schedule alarm : linked) {
                if (enabled ? alarm.activeAt(now) : !alarm.enabled()) continue;
                Schedule updated = alarm.withEnabled(enabled, author, preset.target(), now);
                transaction.set(room.collection("schedules").document(alarm.id()), updated.cloudFields());
            }
            return linked.size();
        });
    }
}
