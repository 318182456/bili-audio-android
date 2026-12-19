package com.biliaudio.app;

import java.util.List;

public final class ReaderAccountTest {
    public static void main(String[] args) {
        String base = ReaderAccount.LEGACY_BASE;
        for (String url : List.of(base + "#/", base, base.substring(0, base.length() - 1),
                "https://legado.wangxy.host:8443")) {
            if (!ReaderAccount.normalize(url).equals(base)) throw new AssertionError(url);
        }
        if (!ReaderAccount.normalize("https://Reading.Example:443/custom/#/").equals("https://reading.example/custom/")) {
            throw new AssertionError();
        }
        for (String url : List.of("http://reading.example", "https://user@reading.example/",
                "https://reading.example/?key=1", "https://reading.example/../x", "", "https://reading.example:99999")) {
            try {
                ReaderAccount.normalize(url);
                throw new AssertionError(url);
            } catch (IllegalArgumentException expected) {}
        }
        System.out.println("ReaderAccountTest passed");
    }
}
