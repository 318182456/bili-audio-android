package com.biliaudio.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

final class CaptionNameStore {
    private final SharedPreferences prefs;
    private final String prefix;

    CaptionNameStore(Context context, String book) {
        prefs = context.getSharedPreferences("caption_groups", Context.MODE_PRIVATE);
        prefix = book + "/";
    }

    record Group(String key, String name, Set<String> aliases, boolean edited, boolean automatic) {}

    void remember(long cid, Map<String, String> replacements) {
        String key = prefix + "auto/" + cid;
        Set<String> entries = new TreeSet<>();
        replacements.forEach((alias, name) -> entries.add(name + " " + alias));
        if (!entries.equals(prefs.getStringSet(key, java.util.Collections.emptySet()))) {
            prefs.edit().putStringSet(key, entries).apply();
        }
    }

    Map<String, Group> groups() {
        Map<String, Set<String>> automatic = new TreeMap<>();
        Map<String, String> edits = new HashMap<>();
        prefs.getAll().forEach((key, value) -> {
            if (key.startsWith(prefix + "auto/") && value instanceof Set<?> pairs) {
                for (Object pair : pairs) {
                    String[] parts = pair.toString().split(" ", 2);
                    if (parts.length == 2) automatic.computeIfAbsent(parts[0], k -> new TreeSet<>()).add(parts[1]);
                }
            } else if (key.startsWith(prefix + "edit/") && value instanceof String rule) {
                edits.put(key.substring((prefix + "edit/").length()), rule);
            }
        });
        Map<String, Group> groups = new TreeMap<>();
        automatic.forEach((key, aliases) -> groups.put(key, new Group(key, key, aliases, false, true)));
        edits.forEach((key, value) -> {
            String[] parts = value.split(" ");
            Set<String> aliases = new TreeSet<>(Arrays.asList(parts));
            aliases.remove(parts[0]);
            groups.put(key, new Group(key, parts[0], aliases, true, automatic.containsKey(key)));
        });
        return groups;
    }

    void save(String key, String name, Collection<String> aliases) {
        prefs.edit().putString(prefix + "edit/" + key, name + " " + String.join(" ", aliases)).apply();
        AudioLibrary.catalogChanged();
    }

    void reset(String key) {
        prefs.edit().remove(prefix + "edit/" + key).apply();
        AudioLibrary.catalogChanged();
    }

    Map<String, String> edits() {
        Map<String, String> result = new HashMap<>();
        prefs.getAll().forEach((key, value) -> {
            if (key.startsWith(prefix + "edit/")) result.put(key.substring((prefix + "edit/").length()), (String) value);
        });
        return result;
    }
}
