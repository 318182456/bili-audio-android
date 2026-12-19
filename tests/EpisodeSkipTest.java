package com.biliaudio.app;

import java.util.List;

/** Run with the debug Java classes on the host JDK. */
public final class EpisodeSkipTest {
    private static final EpisodeSkip AUTO = new EpisodeSkip(true, 0, 0);

    private static void check(EpisodeSkip skip, AudioLibrary.Segment clip, List<AudioLibrary.Cue> cues,
                              int start, int end) {
        EpisodeSkip.Bounds result = skip.bounds(clip, cues);
        if (result.start() != start || result.end() != end) {
            throw new AssertionError(result + " expected " + start + " to " + end);
        }
    }

    public static void main(String[] args) {
        AudioLibrary.Segment first = new AudioLibrary.Segment(1, 0, 300000);
        AudioLibrary.Segment second = new AudioLibrary.Segment(2, 300000, 600000);
        List<AudioLibrary.Cue> cues = List.of(
                new AudioLibrary.Cue(950, 2000, "欢迎收听"),
                new AudioLibrary.Cue(14800, 16900, "欢迎订阅"),
                new AudioLibrary.Cue(22460, 26000, "第一集 开始"),
                new AudioLibrary.Cue(270000, 272000, "点赞、评论、转发，感谢支持"),
                new AudioLibrary.Cue(278000, 280000, "欢迎收听"),
                new AudioLibrary.Cue(293000, 295000, "欢迎订阅"),
                new AudioLibrary.Cue(300250, 304000, "第二集"),
                new AudioLibrary.Cue(400000, 402000, "点赞评论转发"),
                new AudioLibrary.Cue(595000, 597000, "点赞评论转发"));
        check(AUTO, first, cues, 21960, 270000);
        check(AUTO, first, cues.subList(0, 2), 16900, 300000);
        check(AUTO, first, cues.subList(4, 7), 0, 278000);
        check(AUTO, second, cues, 300000, 595000);
        check(AUTO, second, cues.subList(6, 8), 300000, 600000);
        check(AUTO, second, List.of(), 300000, 600000);
        check(EpisodeSkip.OFF, first, cues, 0, 300000);
        check(new EpisodeSkip(false, 15, 30), second, cues, 315000, 570000);
        check(new EpisodeSkip(false, 150, 148), second, cues, 300000, 600000);
        System.out.println("EpisodeSkipTest passed");
    }
}
