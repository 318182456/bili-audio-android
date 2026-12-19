package com.biliaudio.app;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;

/** Keep the endpoint and credential in a single snapshot for each request. */
final class ReaderAccount {
    static final String LEGACY_BASE = "https://legado.wangxy.host:8443/reader3/";
    final String base;
    final String token;

    ReaderAccount(String address, String token) {
        this.base = normalize(address);
        this.token = token.trim();
    }

    static String normalize(String address) {
        URI uri = URI.create(address.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getPort() == 0 || uri.getPort() > 65535) throw new IllegalArgumentException();
        String path = uri.getRawPath().replaceFirst("/+$", "");
        if (path.isEmpty()) path = "/reader3";
        if (!path.matches("(/[a-zA-Z0-9_-]+)+")) throw new IllegalArgumentException();
        int port = uri.getPort();
        return "https://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (port == -1 || port == 443 ? "" : ":" + port) + path + "/";
    }

    private static File file(Context context) {
        return new File(context.getNoBackupFilesDir(), "reader3-account.json");
    }

    static ReaderAccount load(Context context) {
        try {
            JSONObject data = AudioLibrary.read(file(context));
            return new ReaderAccount(data.optString("base", LEGACY_BASE), data.getString("token"));
        } catch (IOException | JSONException | IllegalArgumentException ignored) {
            return new ReaderAccount(LEGACY_BASE, "");
        }
    }

    void save(Context context) throws IOException, JSONException {
        synchronized (ReaderNovel.class) {
            AudioLibrary.write(file(context), new JSONObject().put("base", base).put("token", token));
            changed(context);
        }
    }

    static void clear(Context context) {
        synchronized (ReaderNovel.class) {
            new AtomicFile(file(context)).delete();
            changed(context);
        }
    }

    private static void changed(Context context) {
        context.getSharedPreferences("novels", 0).edit()
                .putLong("accountVersion", System.currentTimeMillis()).apply();
        AudioLibrary.catalogChanged();
    }
}
