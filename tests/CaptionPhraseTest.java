package com.biliaudio.app;

import java.util.List;

public final class CaptionPhraseTest {
    public static void main(String[] args) {
        List<AudioLibrary.Cue> original = List.of(
                new AudioLibrary.Cue(0, 800, "她"),
                new AudioLibrary.Cue(800, 4561, "也不知道自己现在的心情是失落还是松一口气"));
        List<CaptionText.Pause> breath = List.of(new CaptionText.Pause(2777, 3137));
        var played = CaptionText.forPlayback(original, breath);
        if (!played.equals(List.of(new AudioLibrary.Cue(0, 4561, "她也不知道自己现在的心情是失落还是松一口气")))) {
            throw new AssertionError(played);
        }
        String face = "精致完美的容颜以及凹凸有致的身材";
        var line = List.of(new AudioLibrary.Cue(2999088, 3004148, face));
        var pauses = List.of(new CaptionText.Pause(2998698, 2999118),
                new CaptionText.Pause(3000538, 3000938), new CaptionText.Pause(3003358, 3004398));
        if (!CaptionText.forPlayback(line, pauses).equals(line)) throw new AssertionError(face);
        checkSplit("她转过头来。大家都笑了", 360);
        checkSplit("她转过头来 大家都笑了", 950);
        checkSplit("第九集大家都笑了", 360);
        checkContinuation("让沈麒麟颇感意外", "忍不住过来看一眼", "沈麒麟", "这句话让方程感到有点熟悉",
                2980, 1060, 2320);
        checkContinuation("方程也准备离开", "怪不得能让无数男生跪舔", "方程", "看到他却像是看到苍蝇一般恶心",
                3490, 1730, 2850);
        System.out.println("CaptionPhraseTest passed");
    }

    private static void checkContinuation(String context, String first, String subject, String next,
                                          int duration, int pauseStart, int pauseEnd) {
        var cues = List.of(new AudioLibrary.Cue(0, 1000, context),
                new AudioLibrary.Cue(2000, 2000 + duration, first + subject),
                new AudioLibrary.Cue(2000 + duration, 4500 + duration, next));
        var result = CaptionText.forPlayback(cues,
                List.of(new CaptionText.Pause(2000 + pauseStart, 2000 + pauseEnd)));
        if (result.size() != 3 || !result.get(1).text().equals(first)
                || !result.get(2).text().equals(subject + next) || result.get(2).start() != 2000 + pauseEnd) {
            throw new AssertionError(result);
        }
    }

    private static void checkSplit(String text, int gap) {
        var cues = List.of(new AudioLibrary.Cue(0, 3000 + gap, text));
        var pauses = List.of(new CaptionText.Pause(1500, 1500 + gap));
        var result = CaptionText.forPlayback(cues, pauses);
        if (result.size() != 2 || result.get(1).start() != 1500 + gap
                || !(result.get(0).text() + result.get(1).text()).equals(text.replace(" ", ""))) {
            throw new AssertionError(result);
        }
    }
}
