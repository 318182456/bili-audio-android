package com.biliaudio.app;

import java.util.List;
import java.util.regex.Pattern;

/** Offsets affect playback only. All timestamps remain in the original audio timeline. */
record EpisodeSkip(boolean automatic, int introSeconds, int outroSeconds) {
    static final EpisodeSkip OFF = new EpisodeSkip(false, 0, 0);
    private static final Pattern OUTRO = Pattern.compile("^点赞[，、 ]?评论[，、 ]?转发(?:[，、。！! ]|$)");
    private static final Pattern TITLE = Pattern.compile("^第[\\s0-9０-９一二三四五六七八九十百千万零〇两]+[集章回]");

    record Bounds(int start, int end) {}

    Bounds bounds(AudioLibrary.Segment clip, List<AudioLibrary.Cue> cues) {
        int start = clip.start();
        int end = clip.end();
        if (!automatic) {
            start += introSeconds * 1000;
            end -= outroSeconds * 1000;
        } else {
            int welcome = -1;
            boolean subscribed = false;
            for (AudioLibrary.Cue cue : cues) {
                int at = cue.start();
                if (at < clip.start()) continue;
                if (at >= clip.end()) break;
                String text = cue.text().trim();
                if (text.startsWith("欢迎收听")) {
                    welcome = at;
                    subscribed = false;
                }
                if (welcome >= 0 && at - welcome <= 30_000 && text.contains("欢迎订阅")) {
                    subscribed = true;
                    if (welcome <= clip.start() + 5000 && text.endsWith("欢迎订阅")) {
                        // If the numbered announcement is missing, leave the gap before it intact.
                        start = cue.end();
                    }
                    // The next intro may precede the next numbered cut.
                    if (welcome >= clip.end() - 35_000 && welcome > clip.start() + 5000) {
                        end = Math.min(end, welcome);
                    }
                }
                if (subscribed && welcome <= clip.start() + 5000 && at - welcome <= 45_000
                        && TITLE.matcher(text).find()) {
                    start = Math.max(clip.start(), at - 500);
                    subscribed = false;
                }
                if (at >= clip.end() - 45_000 && OUTRO.matcher(text).find()) {
                    end = Math.min(end, at);
                }
            }
        }
        if (start < clip.start() || end > clip.end() || end - start < 5000) {
            return new Bounds(clip.start(), clip.end());
        }
        return new Bounds(start, end);
    }
}
