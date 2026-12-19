package com.biliaudio.app;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CaptionText {
    private static final int MAX_LENGTH = 36;
    private static final int MIN_LINE_MILLIS = 700;
    private static final int MIN_PAUSE_LINE_MILLIS = 350;
    private static final int PHRASE_PAUSE_MS = 650;
    private static final String SENTENCE_END = "。！？!?；;…";
    private static final String CLAUSE_END = SENTENCE_END + "，、,：:";
    private static final String CLOSING_QUOTES = "”’」』）》】\"'";
    private static final Pattern ANNOUNCEMENT = Pattern.compile(
            "^[\\s第]*[0-9０-９零〇一二两兩三四五六七八九十百千万萬]+[集章回]");

    private CaptionText() {}

    record Pause(int start, int end) {}

    static int closestCue(List<AudioLibrary.Cue> cues, int position) {
        int lower = 0;
        int upper = cues.size() - 1;
        while (lower <= upper) {
            int middle = (lower + upper) >>> 1;
            if (cues.get(middle).start() > position) {
                upper = middle - 1;
            } else {
                lower = middle + 1;
            }
        }
        return Math.max(0, upper);
    }

    // Each subtitle gap votes once per possible offset. Nearby speech starts may
    // be unrelated, so accept only a clear peak shared by most gaps in this episode.
    static int timingOffset(List<AudioLibrary.Cue> cues, List<Pause> pauses) {
        final int range = 3000, step = 20, tolerance = 160;
        int[] votes = new int[2 * range / step + 1];
        List<Integer> gaps = new ArrayList<>();
        for (int i = 1; i < cues.size(); i++) {
            int at = cues.get(i).start();
            if (at - cues.get(i - 1).end() < 300) continue;
            gaps.add(at);
            int next = 0;
            for (int p = firstPauseAfter(pauses, at - range - 1); p < pauses.size(); p++) {
                int delta = pauses.get(p).end() - at;
                if (delta > range) break;
                int center = (delta + range + step / 2) / step;
                int end = Math.min(votes.length, center + tolerance / step + 1);
                for (int bin = Math.max(next, center - tolerance / step); bin < end; bin++) {
                    votes[bin]++;
                }
                next = end;
            }
        }
        int best = 0;
        for (int count : votes) best = Math.max(best, count);
        if (best < 5 || best * 5 < gaps.size() * 3) return 0;
        int first = 0;
        while (votes[first] < best) first++;
        int last = votes.length - 1;
        while (votes[last] < best) last--;
        int peak = (first + last) / 2;
        if ((last - first) * step > 2 * tolerance) return 0;
        for (int i = 0; i < votes.length; i++) {
            if (Math.abs(i - peak) * step > 3 * tolerance && votes[i] * 4 >= best * 3) return 0;
        }
        int center = peak * step - range;
        List<Integer> matches = new ArrayList<>();
        for (int at : gaps) {
            int target = at + center;
            int nearest = 2 * tolerance + 1;
            for (int p = firstPauseAfter(pauses, target - nearest); p < pauses.size(); p++) {
                int delta = pauses.get(p).end() - target;
                if (delta > 2 * tolerance) break;
                if (Math.abs(delta) < Math.abs(nearest)) nearest = delta;
            }
            if (Math.abs(nearest) <= 2 * tolerance) matches.add(center + nearest);
        }
        if (matches.size() < 5) return 0;
        Collections.sort(matches);
        int offset = matches.get(matches.size() / 2);
        return Math.abs(offset) < 100 || Math.abs(offset) > range ? 0 : offset;
    }

    static List<AudioLibrary.Cue> align(List<AudioLibrary.Cue> cues, List<Pause> pauses) {
        int offset = timingOffset(cues, pauses);
        if (offset == 0) return cues;
        List<AudioLibrary.Cue> adjusted = new ArrayList<>(cues.size());
        for (AudioLibrary.Cue cue : cues) {
            int start = Math.max(0, cue.start() + offset);
            int end = Math.max(start + 1, cue.end() + offset);
            adjusted.add(new AudioLibrary.Cue(start, end, cue.text()));
        }
        return adjusted;
    }

    static List<AudioLibrary.Cue> format(List<AudioLibrary.Cue> source) {
        return format(source, Collections.emptyList());
    }

    static List<AudioLibrary.Cue> format(List<AudioLibrary.Cue> source, List<Pause> pauses) {
        return format(source, pauses, false);
    }

    static List<AudioLibrary.Cue> forPlayback(List<AudioLibrary.Cue> source, List<Pause> pauses) {
        return format(source, pauses, true);
    }

    private static List<AudioLibrary.Cue> format(List<AudioLibrary.Cue> source, List<Pause> pauses,
                                                 boolean playback) {
        List<AudioLibrary.Cue> pieces = new ArrayList<>(source.size());
        for (int i = 0; i < source.size(); i++) {
            AudioLibrary.Cue cue = source.get(i);
            String text = cue.text().replaceAll("\\s+", " ").trim();
            if (!text.isEmpty()) {
                AudioLibrary.Cue next = playback && i + 1 < source.size() ? source.get(i + 1) : null;
                boolean continues = next != null && next.start() >= cue.end() - 180
                        && next.start() <= cue.end() + 400 && !pauseBetween(pauses, cue.end(), next.start())
                        && !endsWith(text, CLAUSE_END) && !ANNOUNCEMENT.matcher(next.text()).find();
                splitAtPauses(pieces, cue, text, pauses, playback, continues);
            }
        }
        List<AudioLibrary.Cue> result = new ArrayList<>(source.size());
        for (AudioLibrary.Cue cue : pieces) {
            String text = cue.text();
            if (!result.isEmpty()) {
                AudioLibrary.Cue previous = result.get(result.size() - 1);
                int gap = cue.start() - previous.end();
                if (gap >= -180 && gap <= 400 && cue.start() >= previous.start()
                        && !pauseBetween(pauses, previous.end(), cue.start())
                        && !endsWith(previous.text(), SENTENCE_END)
                        && (previous.text().length() <= 15 || !endsWith(previous.text(), CLAUSE_END))
                        && previous.text().length() + text.length() < MAX_LENGTH
                        && cue.end() - previous.start() <= 6500
                        && !ANNOUNCEMENT.matcher(previous.text()).find() && !ANNOUNCEMENT.matcher(text).find()) {
                    char left = previous.text().charAt(previous.text().length() - 1);
                    char right = text.charAt(0);
                    String space = asciiWord(left) && asciiWord(right) ? " " : "";
                    result.set(result.size() - 1, new AudioLibrary.Cue(previous.start(),
                            Math.max(previous.end(), cue.end()), previous.text() + space + text));
                    continue;
                }
            }
            splitLong(result, cue.start(), cue.end(), text);
        }
        return result;
    }

    private static void splitAtPauses(List<AudioLibrary.Cue> result, AudioLibrary.Cue cue,
                                      String text, List<Pause> pauses, boolean playback, boolean continues) {
        int first = firstPauseAfter(pauses, cue.start());
        int last = first;
        int speech = cue.end() - cue.start();
        while (last < pauses.size() && pauses.get(last).start() < cue.end()) {
            Pause pause = pauses.get(last++);
            speech -= Math.min(cue.end(), pause.end()) - Math.max(cue.start(), pause.start());
        }
        int start = 0;
        int time = cue.start();
        int minChars = text.length() < 8 ? 2 : 4;
        int minTail = continues ? 2 : minChars;
        if (speech > 0 && last > first && text.length() >= minChars + minTail) {
            BreakIterator words = BreakIterator.getWordInstance(Locale.SIMPLIFIED_CHINESE);
            words.setText(text);
            Matcher announcement = ANNOUNCEMENT.matcher(text);
            int announcementEnd = announcement.find() ? announcement.end() : 0;
            int quiet = 0;
            for (int index = first; index < last; index++) {
                Pause pause = pauses.get(index);
                int onset = Math.max(cue.start(), pause.start());
                int spoken = onset - cue.start() - quiet;
                quiet += Math.min(cue.end(), pause.end()) - onset;
                if (onset - time < MIN_PAUSE_LINE_MILLIS || cue.end() - pause.end() < MIN_PAUSE_LINE_MILLIS) {
                    continue;
                }
                // shortcut: cue text has no word timestamps, so map speech time to nearby word
                // boundaries. Use token alignment if the source starts supplying word timestamps.
                int target = (int) Math.round((double) spoken * text.length() / speech);
                int end = announcementEnd > start && text.length() - announcementEnd >= 2
                        && Math.abs(target - announcementEnd) <= 2 ? announcementEnd
                        : nearbyBoundary(words, text, Math.max(start + minChars, announcementEnd), target, minTail);
                if (continues && pause.end() - onset >= PHRASE_PAUSE_MS
                        && announcementEnd == 0 && !endsAt(text, end, CLAUSE_END)) {
                    end = recurringTail(result, text, start + minChars, target, end);
                }
                while (end > start && end < text.length() && (CLAUSE_END.indexOf(text.charAt(end)) >= 0
                        || CLOSING_QUOTES.indexOf(text.charAt(end)) >= 0)) {
                    end++;
                }
                // A brief breath inside a sentence should not move the highlight.
                if (playback && end > start && end != announcementEnd
                        && pause.end() - onset < PHRASE_PAUSE_MS
                        && text.length() - start <= MAX_LENGTH
                        && !endsAt(text, end, CLAUSE_END)) {
                    continue;
                }
                if (end > start && end < text.length()) {
                    result.add(new AudioLibrary.Cue(time, onset, text.substring(start, end).trim()));
                    time = pause.end();
                    start = end;
                }
            }
        }
        result.add(new AudioLibrary.Cue(time, cue.end(), text.substring(start).trim()));
    }

    // A subtitle may end with the subject of the next sentence. Prefer a short
    // phrase heard nearby when it also fits the timing of a long pause.
    private static int recurringTail(List<AudioLibrary.Cue> previous, String text, int minimum,
                                     int target, int fallback) {
        for (int at = Math.max(minimum, text.length() - 4); at <= text.length() - 2; at++) {
            if (Math.abs(at - target) > 2) continue;
            String tail = text.substring(at);
            for (int i = previous.size() - 1; i >= Math.max(0, previous.size() - 12); i--) {
                if (previous.get(i).text().contains(tail)) return at;
            }
        }
        return fallback;
    }

    private static int nearbyBoundary(BreakIterator words, String text, int minimum, int target, int minChars) {
        int selected = -1;
        int best = Integer.MAX_VALUE;
        int limit = Math.min(text.length() - minChars, target + 4);
        for (int end = words.following(Math.max(minimum - 1, target - 5));
                end != BreakIterator.DONE && end <= limit; end = words.next()) {
            char next = text.charAt(end);
            if (CLAUSE_END.indexOf(next) >= 0 || CLOSING_QUOTES.indexOf(next) >= 0) {
                continue;
            }
            int score = Math.abs(end - target) - (endsAt(text, end, CLAUSE_END) ? 3 : 0);
            if (score < best) {
                selected = end;
                best = score;
            }
        }
        return selected;
    }

    private static boolean pauseBetween(List<Pause> pauses, int end, int start) {
        int index = firstPauseAfter(pauses, Math.min(end, start) - 80);
        return index < pauses.size() && pauses.get(index).start() <= Math.max(end, start) + 80;
    }

    private static int firstPauseAfter(List<Pause> pauses, int time) {
        int low = 0;
        int high = pauses.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (pauses.get(middle).end() <= time) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static void splitLong(List<AudioLibrary.Cue> result, int cueStart, int cueEnd, String text) {
        int start = 0;
        int time = cueStart;
        int duration = cueEnd - time;
        while (text.length() - start > MAX_LENGTH) {
            int end = splitPoint(text, start);
            int next = cueStart + (int) ((long) duration * end / text.length());
            if (end == text.length() || next - time < MIN_LINE_MILLIS || cueEnd - next < MIN_LINE_MILLIS) {
                break;
            }
            result.add(new AudioLibrary.Cue(time, next, text.substring(start, end).trim()));
            time = next;
            start = end;
        }
        result.add(new AudioLibrary.Cue(time, cueEnd, text.substring(start).trim()));
    }

    private static int splitPoint(String text, int start) {
        int clause = -1;
        int limit = Math.min(start + MAX_LENGTH, text.length() - 8);
        for (int index = start + 12; index < limit; index++) {
            char mark = text.charAt(index);
            if (CLAUSE_END.indexOf(mark) >= 0) {
                int end = index + 1;
                while (end < text.length() && CLOSING_QUOTES.indexOf(text.charAt(end)) >= 0) {
                    end++;
                }
                if (SENTENCE_END.indexOf(mark) >= 0) {
                    return end;
                }
                clause = end;
            }
        }
        return clause < 0 ? text.length() : clause;
    }

    private static boolean endsWith(String text, String punctuation) {
        return endsAt(text, text.length(), punctuation);
    }

    private static boolean endsAt(String text, int end, String punctuation) {
        int index = end - 1;
        while (index >= 0 && Character.isWhitespace(text.charAt(index))) {
            index--;
        }
        while (index >= 0 && CLOSING_QUOTES.indexOf(text.charAt(index)) >= 0) {
            index--;
        }
        return index >= 0 && punctuation.indexOf(text.charAt(index)) >= 0;
    }

    private static boolean asciiWord(char character) {
        return character < 128 && Character.isLetterOrDigit(character);
    }
}
