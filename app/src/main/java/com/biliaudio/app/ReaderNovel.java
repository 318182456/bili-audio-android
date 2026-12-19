package com.biliaudio.app;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.net.ssl.HttpsURLConnection;

final class ReaderNovel {
    record Book(String name, String author, String url) {}
    private final File link, cache;
    private final Context context;
    private final String id;

    ReaderNovel(Context context, String id) {
        this.context = context.getApplicationContext();
        this.id = id;
        File dir = context.getNoBackupFilesDir();
        link = new File(dir, id + "-novel.json");
        cache = new File(context.getCacheDir(), id + "-novel.json");
    }

    String label() {
        return context.getSharedPreferences("novels", 0).getString(id, "");
    }

    long version() {
        var preferences = context.getSharedPreferences("novels", 0);
        return enabled() ? Math.max(preferences.getLong(id + ".version", 1), preferences.getLong("accountVersion", 0)) : 0;
    }

    boolean enabled() {
        var preferences = context.getSharedPreferences("novels", 0);
        if (!preferences.getBoolean(id + ".enabled", false)) return false;
        return sameServer();
    }

    boolean sameServer() {
        var preferences = context.getSharedPreferences("novels", 0);
        ReaderAccount current = ReaderAccount.load(context);
        return !current.token.isEmpty() && current.base.equals(preferences.getString(id + ".base", ReaderAccount.LEGACY_BASE));
    }

    void enable(boolean enabled) {
        context.getSharedPreferences("novels", 0).edit().putBoolean(id + ".enabled", enabled).apply();
        AudioLibrary.catalogChanged();
    }

    synchronized static void remove(ReaderNovel novel) {
        new AtomicFile(novel.link).delete();
        new AtomicFile(novel.cache).delete();
        novel.context.getSharedPreferences("novels", 0).edit().remove(novel.id).remove(novel.id + ".enabled").remove(novel.id + ".version").remove(novel.id + ".base").apply();
        AudioLibrary.catalogChanged();
    }

    private static Object request(ReaderAccount account, String path, JSONObject data) throws IOException, JSONException {
        if (account.token.isEmpty() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        String url = account.base + path + (path.contains("?") ? "&" : "?") + "accessToken=" + Uri.encode(account.token);
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(10000);
        try {
            if (data != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(data.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            if (connection.getResponseCode() != 200) throw new IOException();
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if (bytes.size() + n > 12_000_000) throw new IOException();
                    bytes.write(buffer, 0, n);
                }
                JSONObject response = new JSONObject(bytes.toString("UTF-8"));
                if (!response.optBoolean("isSuccess")) throw new IOException();
                return response.get("data");
            }
        } finally {
            connection.disconnect();
        }
    }

    static List<Book> shelf(ReaderAccount account) throws IOException, JSONException {
        JSONArray books = (JSONArray) request(account, "getBookshelf?refresh=0", null);
        List<Book> result = new ArrayList<>();
        for (int i = 0; i < books.length(); i++) {
            JSONObject book = books.getJSONObject(i);
            result.add(new Book(book.getString("name"), book.optString("author"), book.getString("bookUrl")));
        }
        return result;
    }

    void connect(ReaderAccount account, Book book) throws IOException, JSONException {
        JSONArray chapters = (JSONArray) request(account, "getChapterList",
                new JSONObject().put("url", book.url()).put("refresh", 0));
        JSONArray catalog = new JSONArray();
        for (int i = 0; i < chapters.length(); i++) {
            JSONObject chapter = chapters.getJSONObject(i);
            if (!chapter.optBoolean("isVolume")) {
                catalog.put(new JSONArray().put(chapter.getInt("index")).put(chapter.getString("title")));
            }
        }
        if (catalog.length() == 0) throw new IOException();
        synchronized (ReaderNovel.class) {
            if (!new AudioLibrary(context).hasTitle(id)) throw new IOException();
            ReaderAccount current = ReaderAccount.load(context);
            if (!current.base.equals(account.base) || !current.token.equals(account.token)) throw new IOException();
            AudioLibrary.write(link, new JSONObject().put("base", account.base).put("url", book.url()).put("chapters", catalog));
            new AtomicFile(cache).delete();
            context.getSharedPreferences("novels", 0).edit().putString(id, book.name()).putString(id + ".base", account.base)
                    .putLong(id + ".version", System.currentTimeMillis()).putBoolean(id + ".enabled", true).apply();
            AudioLibrary.catalogChanged();
        }
    }

    private static String key(String title) {
        return title.replaceFirst("^\\s*第[零〇一二三四五六七八九十百千两0-9]+[章节回]", "")
                .replaceAll("【[^】]*】|[\\p{P}\\p{Z}\\s]", "");
    }

    static int locate(List<String> chapters, Map<Integer, String> titles, int episode, int total) {
        Map<String, Integer> unique = new HashMap<>();
        for (int i = 0; i < chapters.size(); i++) {
            String name = key(chapters.get(i));
            if (name.length() >= 3) unique.merge(name, i, (a, b) -> -1);
        }
        TreeMap<Integer, Integer> anchors = new TreeMap<>();
        titles.forEach((number, title) -> {
            int index = unique.getOrDefault(key(title), -1);
            if (index >= 0) anchors.put(number, index);
        });
        var before = anchors.floorEntry(episode);
        var after = anchors.ceilingEntry(episode);
        if (before != null && before.getKey() == episode) return before.getValue();
        int estimate = Math.round((episode - 1) * (float) chapters.size() / Math.max(1, total));
        if (before != null && after != null && after.getValue() >= before.getValue()) {
            estimate = before.getValue() + Math.round((episode - before.getKey())
                    * (float) (after.getValue() - before.getValue()) / (after.getKey() - before.getKey()));
        } else if (before != null) estimate = before.getValue() + episode - before.getKey();
        else if (after != null) estimate = after.getValue() - (after.getKey() - episode);
        return Math.min(chapters.size() - 1, Math.max(0, estimate));
    }

    String window(Map<Integer, String> titles, int episode, int total) throws IOException, JSONException {
        JSONObject config = AudioLibrary.read(link);
        JSONArray chapters = config.getJSONArray("chapters");
        String url = config.getString("url");
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < chapters.length(); i++) labels.add(chapters.getJSONArray(i).getString(1));
        int center = locate(labels, titles, episode, total);
        JSONObject old = new JSONObject();
        try {
            JSONObject saved = AudioLibrary.read(cache);
            if (url.equals(saved.optString("url"))) old = saved.getJSONObject("pages");
        } catch (IOException | JSONException ignored) {}
        ReaderAccount account = ReaderAccount.load(context);
        if (account.token.isEmpty() || !account.base.equals(config.optString("base", ReaderAccount.LEGACY_BASE))) {
            throw new IOException();
        }
        JSONObject pages = new JSONObject();
        StringBuilder body = new StringBuilder();
        boolean offline = false;
        for (int i = Math.max(0, center - 1); i <= Math.min(center + 2, chapters.length() - 1); i++) {
            int index = chapters.getJSONArray(i).getInt(0);
            String page = old.optString(String.valueOf(index), "");
            if (page.isEmpty() && !offline) {
                try {
                    Object result = request(account, "getBookContent",
                            new JSONObject().put("url", url).put("index", index).put("cache", 1));
                    if (result instanceof String text) page = text;
                } catch (IOException | JSONException e) {
                    offline = true;
                }
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (page.isEmpty()) continue;
            pages.put(String.valueOf(index), page);
            body.append(page).append('\n');
        }
        if (body.length() == 0) throw new IOException();
        synchronized (ReaderNovel.class) {
            if (!offline && enabled() && !Thread.currentThread().isInterrupted()
                    && url.equals(AudioLibrary.read(link).optString("url"))) {
                AudioLibrary.write(cache, new JSONObject().put("url", url).put("pages", pages));
            }
        }
        return body.toString();
    }
}
