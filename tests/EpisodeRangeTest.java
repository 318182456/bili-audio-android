package com.biliaudio.app;

import android.content.ContextWrapper;
import android.content.SharedPreferences;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import org.json.JSONObject;

/** Run with Android app_process and the app APK on CLASSPATH, in a writable scratch directory. */
public final class EpisodeRangeTest {
    private static final String BOOK = "BV0000000000";

    private static AudioLibrary.Part parse(String name) throws Exception {
        return AudioLibrary.Part.fromJson(BOOK, new JSONObject().put("part", name)
                .put("page", 2).put("duration", 90).put("cid", 123));
    }

    private static void checkIntros(int introCount, int delay, boolean expected) {
        AudioLibrary.Part part = new AudioLibrary.Part(BOOK, 123, 1, "xl-1-5", 500000, 1, 5);
        ArrayList<AudioLibrary.Cue> cues = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            int at = i * 100000;
            if (i < introCount) {
                cues.add(new AudioLibrary.Cue(at, at + 1500, "欢迎收听"));
                cues.add(new AudioLibrary.Cue(at + 13000, at + 15000, "欢迎订阅"));
            }
            if (i != 2) {
                int title = at + 22000 + (i == 4 ? delay : 0);
                cues.add(new AudioLibrary.Cue(title, title + 1800, "第" + (i + 1) + "集"));
            }
        }
        AudioLibrary.Analysis result = EpisodeCuts.analyze(part, "", cues,
                Collections.emptyList(), AudioLibrary.Analysis.empty());
        if (result.confirmed() != expected || result.starts().size() != (expected ? 4 : 3)
                || (expected && result.starts().get(1) != 221250)) {
            throw new AssertionError("Unexpected inferred boundary " + result.starts());
        }
    }

    public static void main(String[] args) throws Exception {
        checkIntros(5, 0, true);
        checkIntros(4, 0, false);
        checkIntros(5, 2500, false);
        AudioLibrary.Part part = parse("xl-7-9");
        if (part.first() != 7 || part.last() != 9 || parse("xl-1081-1081").first() != 1081
                || parse("yzts-01_1_15").count() != 15 || parse("2025-01-02").count() != 1
                || parse("xl-9-7").first() != 2) {
            throw new AssertionError("Unexpected episode range");
        }
        File root = Files.createTempDirectory(new File(".").toPath(), "episode-test").toFile();
        AudioLibrary library = new AudioLibrary(new ContextWrapper(null) {
            @Override public File getFilesDir() { return root; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return null; }
        });
        File directory = new File(root, "library/" + BOOK);
        File title = new File(directory, "source.json");
        File analysis = new File(directory, "123.json");
        try {
            directory.mkdirs();
            AudioLibrary.write(title, new JSONObject());
            AudioLibrary.write(analysis, new JSONObject("{\"confirmed\":true,\"starts\":[],"
                    + "\"cues\":[[30000,31000,\"第八集\"],[60000,61000,\"第九集\"]]}"));
            AudioLibrary.Analysis result = library.resolveCuts(part);
            if (!result.confirmed() || !result.starts().equals(Arrays.asList(29750, 59750))
                    || !library.analysis(part).equals(result)) {
                throw new AssertionError("Stale single-episode confirmation");
            }
            AudioLibrary.Analysis manual = new AudioLibrary.Analysis("", result.cues(),
                    Arrays.asList(28000, 59000), true);
            library.updateAnalysis(part, old -> manual);
            if (!library.resolveCuts(part).equals(manual)) {
                throw new AssertionError("Manual cuts changed");
            }
            System.out.println("EpisodeRangeTest passed");
        } finally {
            analysis.delete();
            title.delete();
            directory.delete();
            directory.getParentFile().delete();
            root.delete();
        }
    }
}
