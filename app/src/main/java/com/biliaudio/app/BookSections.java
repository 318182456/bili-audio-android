package com.biliaudio.app;

import java.util.List;

final class BookSections {
    private BookSections() {}

    record Entry(AudioLibrary.Part part, int segment, String name, String detail,
                 boolean stored, boolean audioReady, int start, int end, boolean hasSubtitles,
                 List<Entry> children) {
        static final int FILE = -2; // -1 denotes an episode awaiting segmentation.
        Entry(AudioLibrary.Part part, String detail, boolean stored, boolean audioReady, List<Entry> children) {
            this(part, FILE, part.label(), detail, stored, audioReady, 0, part.duration(), false, children);
        }

        boolean contains(long cid, int position) {
            int at = Math.min(position, part.duration() - 1);
            return part.cid() == cid && at >= start && at < end;
        }
    }

    record EpisodeGroup(int first, int last, int pending, List<Entry> entries) {
        String range() { return first == last ? String.valueOf(first) : first + "–" + last; }
        String name() { return "第 " + range() + " 集"; }
        String detail() {
            int playable = entries.size() - pending;
            return pending > 0 ? playable + " 集 · " + pending + " 待分" : playable + " 集可播放";
        }

    }

    record Section(AudioLibrary.Title book, String displayName, String summary,
                   List<Entry> entries, PlaybackService.LastPlayed bookmark) {
        Entry lastFile() {
            if (bookmark != null) {
                for (Entry entry : entries) {
                    if (entry.audioReady() && entry.part().cid() == bookmark.cid()) return entry;
                }
            }
            return null;
        }
    }
}
