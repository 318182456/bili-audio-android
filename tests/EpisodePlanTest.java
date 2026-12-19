package com.biliaudio.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class EpisodePlanTest {
    public static void main(String[] args) {
        AudioLibrary.Part p = new AudioLibrary.Part("b", 1, 1, "", 90000, 7, 9);
        AudioLibrary.Part next = new AudioLibrary.Part("b", 2, 2, "", 90000, 10, 12);
        List<AudioLibrary.Part> book = Arrays.asList(p, next);
        if (!EpisodePlan.from(book, p, 8).equals(Arrays.asList(new EpisodePlan.Target(p, 8),
                new EpisodePlan.Target(p, 9), new EpisodePlan.Target(next, 10)))
                || !EpisodePlan.from(book, p, 0).isEmpty()
                || EpisodePlan.from(book, next, 12).size() != 1) throw new AssertionError("plan");

        AudioLibrary.Analysis a = new AudioLibrary.Analysis("", Collections.emptyList(),
                Arrays.asList(30000, 60000), true);
        List<AudioLibrary.Segment> clips = AudioLibrary.segments(p, a);
        List<AudioLibrary.Cue> middle = Collections.singletonList(new AudioLibrary.Cue(30000, 60000, "八"));
        AudioLibrary.Analysis b = a.withEpisode(p, clips.get(1), middle);
        if (clips.get(0).hasCaptions(b.cues()) || clips.get(2).hasCaptions(b.cues())
                || b.withEpisode(p, clips.get(1), middle) != b || !b.cues().equals(middle)
                || !b.starts().equals(a.starts())) throw new AssertionError("boundaries");
        AudioLibrary.Analysis c = b.withEpisode(p, clips.get(0),
                Collections.singletonList(new AudioLibrary.Cue(500, 800, "七")));
        if (c.cues().size() != 2 || !c.cues().get(0).text().equals("七")
                || c.withEpisode(p, new AudioLibrary.Segment(9, 61000, 90000), middle) != c)
            throw new AssertionError("merge");
        if (!EpisodeCuts.announces("第一千二百五十一集", 1251) || EpisodeCuts.announces("第1252集", 1251))
            throw new AssertionError("number");
        System.out.println("EpisodePlanTest passed");
    }
}
