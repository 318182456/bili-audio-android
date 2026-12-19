package com.biliaudio.app;

import java.util.List;

// Run on Android 10+ with the platform ICU data.
public final class CaptionNamesTest {
    public static void main(String[] args) {
        var titles = List.of("方诚，你睡着了吗", "方诚被拒绝的心意", "神崎，欢迎回来", "神崎凛在哪", "神崎凛带来的麻烦");
        var cues = List.of(new AudioLibrary.Cue(10, 200, "方程问神奇岭"),
                new AudioLibrary.Cue(200, 400, "方程看着神奇凛"),
                new AudioLibrary.Cue(400, 690, "方程瞥了神奇林一眼"),
                new AudioLibrary.Cue(700, 800, "方成微微蹙眉"),
                new AudioLibrary.Cue(900, 990, "方成语气无奈"));
        var names = CaptionNames.infer(titles, cues);
        var result = names.apply(cues);
        if (!result.get(0).equals(new AudioLibrary.Cue(10, 200, "方诚问神崎凛"))
                || !cues.get(0).text().equals("方程问神奇岭")) throw new AssertionError(result);
        check(names, "神奇同学", "神崎同学");
        check(names, "方成语气无奈", "方诚语气无奈");
        check(names, "也想靠近神奇洞穴啊", "也想靠近神奇洞穴啊");
        var dialogue = new java.util.ArrayList<>(cues);
        dialogue.add(new AudioLibrary.Cue(1000, 1200, "不准你再靠近神奇同学一步"));
        check(CaptionNames.infer(titles, dialogue), "靠近神奇洞穴啊", "靠近神奇洞穴啊");
        dialogue.add(new AudioLibrary.Cue(1200, 1500, "远离神奇同学"));
        var contextual = CaptionNames.infer(titles, dialogue);
        check(contextual, "你这种垃圾也想靠近神奇洞穴啊", "你这种垃圾也想靠近神崎同学啊");
        check(contextual, "这里有个神奇洞穴啊", "这里有个神奇洞穴啊");
        check(contextual, "靠近神奇洞穴入口", "靠近神奇洞穴入口");
        for (String text : List.of("解方程", "一元二次方程", "方程式赛车", "神奇的力量", "对方成功逃走", "朝香明慧")) {
            check(names, text, text);
        }
        check(CaptionNames.infer(List.of(), cues), "方程问", "方程问");
        check(CaptionNames.infer(List.of("方诚说", "方诚看", "方城说", "方城看"), cues), "方程问", "方程问");
        check(CaptionNames.infer(List.of("方诚说", "方诚说"), cues), "方程问", "方程问");

        check(names, "森夏大河", "森夏大河");
        var speech = new java.util.ArrayList<>(cues);
        for (String name : List.of("森下大河", "林小雨")) {
            for (String line : List.of(name + "说", name + "问", name + "看", "听见" + name, "跟着" + name, "看见" + name)) {
                speech.add(new AudioLibrary.Cue(1000, 1100, line));
            }
        }
        for (String line : List.of("森夏大河伸手", "森下大和走到", "林晓雨点头")) {
            speech.add(new AudioLibrary.Cue(1100, 1300, line));
        }
        names = CaptionNames.infer(titles, speech);
        check(names, "林晓雨点头", "林小雨点头");
        check(CaptionNames.infer(List.of(), speech), "林晓雨点头", "林小雨点头");
        check(CaptionNames.infer(List.of("林晓雨回来了"), speech), "林晓雨点头", "林晓雨点头");
        check(names, "森夏大河伸手掐着方程的肩膀", "森下大河伸手掐着方诚的肩膀");
        var mixed = List.of(new AudioLibrary.Cue(0, 100, "森夏大河说话"));
        check(CaptionNames.infer(List.of(), mixed, java.util.Map.of("森下大河", 28, "森夏大河", 6)),
                "森夏大河说话", "森下大河说话");
        check(CaptionNames.infer(List.of(), mixed, java.util.Map.of("森下大河", 8, "森夏大河", 6)),
                "森夏大河说话", "森夏大河说话");
        names.addBookNames("BV1XyCTzqE6r");
        check(names, "森下大和走到三峡大河身边", "森下大和走到森下大和身边");
        check(names, "沿着三峡大河走", "沿着三峡大河走");
        names.applyEdits(java.util.Map.of("方诚", "方诚 方城 方晓诚", "林小雨", "林小雨"));
        check(names, "方程和方城遇到方晓诚后转身", "方程和方诚遇到方诚后转身");
        check(names, "林晓雨点头", "林晓雨点头");
        var manual = new CaptionNames();
        manual.applyEdits(java.util.Map.of("张明", "张小明 张明"));
        check(manual, "张明笑了", "张小明笑了");
        System.out.println("CaptionNamesTest passed");
    }

    private static void check(CaptionNames names, String text, String expected) {
        if (!names.correct(text).equals(expected)) throw new AssertionError(text + " -> " + names.correct(text));
    }
}
