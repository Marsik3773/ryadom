package dev.ryadom.app;

import com.google.firebase.firestore.DocumentSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class NoteItems {
    record Item(String id, String text, boolean done, int position) {
        Map<String, Object> fields() {
            Map<String, Object> result = new HashMap<>();
            result.put("text", text);
            result.put("done", done);
            result.put("position", position);
            return result;
        }
    }

    static List<Item> read(DocumentSnapshot note) {
        List<Item> result = new ArrayList<>();
        Object value = note == null ? null : note.get("items");
        if (value instanceof Map<?, ?> entries) {
            entries.forEach((id, fields) -> {
                if (id instanceof String key && fields instanceof Map<?, ?> item
                        && item.get("text") instanceof String text && item.get("position") instanceof Number position) {
                    result.add(new Item(key, text, Boolean.TRUE.equals(item.get("done")), position.intValue()));
                }
            });
        }
        result.sort(Comparator.comparingInt(Item::position).thenComparing(Item::id));
        return result;
    }

    static List<Item> parse(String input, List<Item> originals, boolean reset) {
        List<Item> result = new ArrayList<>();
        List<Item> unused = new ArrayList<>(originals);
        for (String line : input.split("\\R")) {
            String text = line.trim();
            if (text.isEmpty()) continue;
            if (text.length() > 160 || result.size() == 40) {
                throw new IllegalArgumentException("До 40 пунктов, по 160 символов каждый.");
            }
            Item match = null;
            for (Item item : unused) {
                if (item.text().equals(text)) {
                    match = item;
                    break;
                }
            }
            if (match != null) unused.remove(match);
            String id = match == null || reset ? UUID.randomUUID().toString() : match.id();
            result.add(new Item(id, text, !reset && match != null && match.done(), result.size()));
        }
        return result;
    }
}
