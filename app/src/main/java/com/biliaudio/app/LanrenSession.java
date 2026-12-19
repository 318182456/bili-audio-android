package com.biliaudio.app;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.WebSettings;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Only the provider can issue or extend a session. Keep its cookies in WebView. */
final class LanrenSession {
    private static final String HOME = "https://m.lrts.me/";
    private static final String USER = HOME + "ajax/getUserInfo";
    static final int JOB = 618;
    private static long checked;

    enum State { ACTIVE, SIGNED_OUT, VERIFY, UNKNOWN }

    static State state(int status) {
        return switch (status) {
            case 0 -> State.ACTIVE;
            case 9999 -> State.SIGNED_OUT;
            case 483 -> State.VERIFY;
            default -> State.UNKNOWN;
        };
    }

    static synchronized void clear(Context context) {
        checked = 0;
        context.getSystemService(JobScheduler.class).cancel(JOB);
        AccountCookies.clear("lrts.me", HOME, USER, HOME + "login", "https://lrts.me/", "https://www.lrts.me/",
                HOME + "ajax/getBookMenu", HOME + "ajax/searchBook");
    }

    static synchronized State check(Context context, boolean force) {
        try {
            String cookies = CookieManager.getInstance().getCookie(USER);
            if (cookies == null || cookies.isEmpty()) return remember(context, State.SIGNED_OUT);
            if (!force && checked > 0 && SystemClock.elapsedRealtime() - checked < 600000) return State.ACTIVE;
            String agent = WebSettings.getDefaultUserAgent(context);
            State result = state(new JSONObject(get(USER, HOME, agent)).optInt("status", -1));
            if (result == State.SIGNED_OUT) {
                // Let the normal web session restore itself, then verify once.
                get(HOME, HOME, agent);
                result = state(new JSONObject(get(USER, HOME, agent)).optInt("status", -1));
            }
            return remember(context, result);
        } catch (IOException | JSONException | RuntimeException unavailable) {
            checked = 0;
            return State.UNKNOWN;
        }
    }

    private static State remember(Context context, State result) {
        checked = result == State.ACTIVE ? SystemClock.elapsedRealtime() : 0;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (result == State.ACTIVE || result == State.SIGNED_OUT) {
            context.getSharedPreferences("catalog_accounts", 0).edit()
                    .putBoolean("lanren_confirmed", result == State.ACTIVE).apply();
            if (result == State.SIGNED_OUT) scheduler.cancel(JOB);
            else if (scheduler.getPendingJob(JOB) == null) {
                scheduler.schedule(new JobInfo.Builder(JOB, new ComponentName(context, EpisodeNameSync.class))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
                        .setPeriodic(TimeUnit.HOURS.toMillis(12)).build());
            }
        }
        return result;
    }

    static synchronized String request(Context context, String address, String referer, String agent)
            throws IOException, JSONException {
        State current = check(context, false);
        String body = get(address, referer, agent);
        State result = state(new JSONObject(body).optInt("status", -1));
        if (result == State.SIGNED_OUT && current == State.ACTIVE && check(context, true) == State.ACTIVE) {
            body = get(address, referer, agent);
            result = state(new JSONObject(body).optInt("status", -1));
        }
        if (result == State.VERIFY) throw new IOException("懒人听书需要网页验证，请在账号页打开官网。");
        if (result == State.SIGNED_OUT) throw new IOException("请在账号页重新登录懒人听书。");
        return body;
    }

    private static String get(String address, String referer, String agent) throws IOException {
        if (!address.startsWith(HOME)) throw new IOException("无效的懒人听书地址");
        return EpisodeNames.read(address, referer, CookieManager.getInstance().getCookie(address), agent);
    }

    static void acceptCookies(String address, String sent, Map<String, List<String>> headers) {
        if (!address.startsWith(HOME)) return;
        CookieManager jar = CookieManager.getInstance();
        if (!Objects.equals(sent, jar.getCookie(address))) return;
        for (var entry : headers.entrySet()) {
            if (!"Set-Cookie".equalsIgnoreCase(entry.getKey())) continue;
            for (String value : entry.getValue()) jar.setCookie(address, value);
            jar.flush();
        }
    }
}
