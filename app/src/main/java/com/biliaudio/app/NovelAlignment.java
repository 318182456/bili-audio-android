package com.biliaudio.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Align a spoken episode to a window of chapters without changing any cue times. */
final class NovelAlignment {
    private static final int WIDTH = 5;
    record Result(List<AudioLibrary.Cue> cues, int matched) {}

    private static String clean(String text) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) result.append(Character.toLowerCase(c));
        }
        return result.toString();
    }

    // A repeated phrase cannot anchor an episode on its own.
    private static Map<String, Integer> positions(String text) {
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i + WIDTH <= text.length(); i++) {
            positions.merge(text.substring(i, i + WIDTH), i, (a, b) -> -1);
        }
        return positions;
    }

    private static int[] boundaries(String spoken, String novel) {
        Map<String, Integer> source = positions(novel);
        Map<String, Integer> speech = positions(spoken);
        int n = spoken.length();
        int[] ends = new int[n + 1], previous = new int[n], anchors = new int[n];
        int length = 0;
        // Longest increasing sequence of unique matches excludes out-of-order quotations.
        for (int i = 0; i + WIDTH <= n; i++) {
            String key = spoken.substring(i, i + WIDTH);
            int target = source.getOrDefault(key, -1);
            if (target < 0 || speech.get(key) < 0) continue;
            int lo = 0, hi = length;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (anchors[ends[mid]] < target) lo = mid + 1;
                else hi = mid;
            }
            previous[i] = lo == 0 ? -1 : ends[lo - 1];
            anchors[i] = target;
            ends[lo] = i;
            if (lo == length) length++;
        }
        int[] map = new int[n + 1];
        Arrays.fill(map, -1);
        if (length == 0) return map;
        int next = n + 1;
        for (int i = ends[length - 1]; i >= 0; i = previous[i]) {
            int end = i + WIDTH;
            if (next <= n && (end >= next || anchors[i] + WIDTH >= map[next])
                    && anchors[i] + next - i != map[next]) continue;
            for (int j = 0; j <= WIDTH; j++) map[i + j] = anchors[i] + j;
            if (next <= n && end < next) {
                int gap = next - end;
                int span = map[next] - map[end];
                if (gap <= 9 && span > 0 && span <= 9 && Math.abs(span - gap) <= 3) {
                    for (int j = 1; j < gap; j++) map[end + j] = map[end] + Math.round((float) j * span / gap);
                } else {
                    // Adjacent boundaries alone must not authorize a long insertion.
                    map[end] = -1;
                }
            }
            next = i;
        }
        return map;
    }

    static Result align(List<AudioLibrary.Cue> speech, List<AudioLibrary.Cue> fallback, String body) {
        String novel = clean(body);
        int[] offsets = new int[novel.length() + 1];
        int at = 0;
        for (int i = 0; i < body.length(); i++) {
            if (Character.isLetterOrDigit(body.charAt(i))) offsets[at++] = i;
        }
        offsets[at] = body.length();
        int[] edges = new int[speech.size() + 1];
        StringBuilder spoken = new StringBuilder();
        for (int i = 0; i < speech.size(); i++) {
            spoken.append(clean(speech.get(i).text()));
            edges[i + 1] = spoken.length();
        }
        int[] map = boundaries(spoken.toString(), novel);
        List<AudioLibrary.Cue> result = new ArrayList<>(fallback);
        int matched = 0;
        for (int i = 0; i < speech.size(); i++) {
            int start = edges[i], end = edges[i + 1];
            if (start == end || map[start] < 0 || map[end] <= map[start]) continue;
            boolean covered = true;
            for (int j = start; j < end; j++) {
                if (map[j] < 0 || map[j + 1] - map[j] > 4) { covered = false; break; }
            }
            if (!covered || Math.abs(map[end] - map[start] - (end - start)) > Math.max(2, (end - start) / 4)) continue;
            int left = offsets[map[start]], right = offsets[map[end]];
            while (left > 0 && "“‘「『《".indexOf(body.charAt(left - 1)) >= 0) left--;
            while (right > left && "“‘「『《".indexOf(body.charAt(right - 1)) >= 0) right--;
            String text = body.substring(left, right).replaceAll("\\s+", "");
            AudioLibrary.Cue cue = speech.get(i);
            result.set(i, new AudioLibrary.Cue(cue.start(), cue.end(), text));
            matched++;
        }
        return matched < 3 || matched * 5 < speech.size() ? new Result(fallback, 0) : new Result(result, matched);
    }
}
