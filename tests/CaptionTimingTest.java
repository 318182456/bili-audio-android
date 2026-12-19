package com.biliaudio.app;

import java.util.ArrayList;
import java.util.List;

/** Host JDK regression tests for estimating caption timing from speech onsets. */
public final class CaptionTimingTest {
    private static void check(int expected, int... offsets) {
        List<AudioLibrary.Cue> cues = new ArrayList<>();
        List<CaptionText.Pause> pauses = new ArrayList<>();
        cues.add(new AudioLibrary.Cue(0, 1400, "开始"));
        for (int i = 0; i < offsets.length; i++) {
            int at = (i + 1) * 5000;
            cues.add(new AudioLibrary.Cue(at, at + 1400, "第" + i + "句"));
            int onset = at + offsets[i];
            pauses.add(new CaptionText.Pause(onset - 500, onset));
        }
        List<AudioLibrary.Cue> adjusted = CaptionText.align(cues, pauses);
        if (adjusted.size() != cues.size() || adjusted.get(0).start() < 0
                || adjusted.get(1).start() != 5000 + expected || cues.get(1).start() != 5000
                || adjusted.get(1).end() != 6400 + expected || !adjusted.get(1).text().equals("第0句")) {
            throw new AssertionError(adjusted);
        }
    }

    public static void main(String[] args) {
        check(-480, -500, -440, -490, -480, -470, 230);
        check(-1510, -1530, -1510, -1500, -1540, -1490);
        check(300, 270, 290, 300, 330, 380);
        check(0, -490, -480, -470, -500);
        check(0, -500, 220, -330, 380, 780, -40);
        check(0, -20, -30, -40, 20, 10);
        System.out.println("CaptionTimingTest passed");
    }
}
