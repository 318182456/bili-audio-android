package com.biliaudio.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class NovelAlignmentTest {
    public static void main(String[] args) {
        var cues = new ArrayList<AudioLibrary.Cue>();
        for (String line : List.of("欢迎收听本期节目", "她走过长长的走廊", "看见林晓雨正站在窗前", "手里拿着一本书", "外面的风已经停了", "欢迎订阅本节目")) {
            int start = cues.size() * 3000;
            cues.add(new AudioLibrary.Cue(start, start + 3000, line));
        }
        String text = "她走过长长的走廊，看见林小雨正站在窗前，手里拿着一本书。\n外面的风已经停了。";
        var aligned = NovelAlignment.align(cues, cues, text);
        if (aligned.matched() != 4 || !aligned.cues().get(2).text().equals("看见林小雨正站在窗前，")
                || !aligned.cues().get(0).equals(cues.get(0)) || !aligned.cues().get(5).equals(cues.get(5))) {
            throw new AssertionError(aligned);
        }
        for (int i = 0; i < cues.size(); i++) {
            if (cues.get(i).start() != aligned.cues().get(i).start()
                    || cues.get(i).end() != aligned.cues().get(i).end()) throw new AssertionError();
        }
        if (NovelAlignment.align(cues, cues, "这里是完全无关的内容").matched() != 0) throw new AssertionError();
        if (ReaderNovel.locate(List.of("第1章 新的开始", "第2章 同学来了", "第3章 一场大雨"),
                Map.of(15, "同学来了"), 15, 99) != 1) throw new AssertionError();
        System.out.println("NovelAlignmentTest passed");
    }
}
