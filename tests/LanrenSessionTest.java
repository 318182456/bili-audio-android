package com.biliaudio.app;

public final class LanrenSessionTest {
    public static void main(String[] args) {
        if (LanrenSession.state(0) != LanrenSession.State.ACTIVE
                || LanrenSession.state(9999) != LanrenSession.State.SIGNED_OUT
                || LanrenSession.state(483) != LanrenSession.State.VERIFY
                || LanrenSession.state(-1) != LanrenSession.State.UNKNOWN)
            throw new AssertionError("session state");
        if (!EpisodeNames.matchesTitle("重生八一渔猎西北|多人有声剧", "重生渔猎西北")
                || !EpisodeNames.matchesTitle("重生八一渔猎西北", "渔猎西北")
                || EpisodeNames.matchesTitle("重生1981：发家致富在东北", "重生渔猎西北")
                || EpisodeNames.matchesTitle("渔猎长白山", "渔猎西北"))
            throw new AssertionError("title filtering");
        var rows = new java.util.ArrayList<String>();
        var sections = new java.util.ArrayList<Integer>();
        for (int i = 1; i <= 50; i++) {
            rows.add("第" + (i >= 21 && i <= 29 ? i - 10 : i) + "集 标题" + i);
            sections.add(i);
        }
        rows.set(4, "未标号标题");
        rows.set(5, "第6基本 被贼盯上了");
        rows.set(6, "第7  你倒是洒脱");
        var inconsistent = new java.util.ArrayList<>(rows);
        inconsistent.set(29, "第20集 重复报幕");
        EpisodeNames.normalizeSections(inconsistent, sections, 1);
        if (!inconsistent.get(29).equals("第20集 重复报幕")) throw new AssertionError("ambiguous order");
        EpisodeNames.normalizeSections(rows, sections, 1);
        var names = EpisodeNames.mergePage("test", java.util.Collections.emptyMap(), rows).names();
        if (names.size() != 50 || !"标题25".equals(names.get(25))
                || !"被贼盯上了".equals(names.get(6)) || !"你倒是洒脱".equals(names.get(7))
                || !"未标号标题".equals(names.get(5))) throw new AssertionError("section IDs");
        rows.set(0, "预告");
        sections.set(0, 0);
        EpisodeNames.normalizeSections(rows, sections, 1);
        if (!rows.get(0).equals("预告")) throw new AssertionError("trailer");
        System.out.println("LanrenSessionTest passed");
    }
}
