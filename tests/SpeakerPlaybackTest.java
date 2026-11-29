package com.biliaudio.app;

import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.net.SocketFactory;

/** Run on the host JDK with the debug Java classes on the classpath. */
public final class SpeakerPlaybackTest {
    private static final byte[] AUDIO = {0, 1, 2, 3, 4, 5};
    private static final String RENDERING = "urn:schemas-upnp-org:service:RenderingControl:1";
    private static final String ROOT = "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
            + "<deviceType>" + DlnaSpeaker.RENDERER + "</deviceType><friendlyName>测试音箱</friendlyName>"
            + "<UDN>uuid:speaker-test</UDN><serviceList><service><serviceType>" + DlnaSpeaker.TRANSPORT + "1</serviceType>"
            + "<controlURL>/control</controlURL></service><service><serviceType>" + RENDERING
            + "</serviceType><controlURL>/volume</controlURL></service></serviceList></device></root>";
    private final List<String> actions = new CopyOnWriteArrayList<>();
    private volatile String state = "STOPPED";
    private volatile String track = "";
    private volatile String position = "00:00:00";
    private int volume = 35;

    public static void main(String[] args) throws IOException {
        new SpeakerPlaybackTest().run();
    }

    private void run() throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        HttpServer mock = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        mock.createContext("/device", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(ROOT.getBytes(StandardCharsets.UTF_8));
            }
        });
        mock.createContext("/control", exchange -> {
            try (exchange) {
                String header = exchange.getRequestHeaders().getFirst("SOAPAction");
                String action = header.substring(header.indexOf('#') + 1, header.length() - 1);
                actions.add(action);
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String reply = "";
                switch (action) {
                    case "SetAVTransportURI" -> {
                        track = field(request, "CurrentURI");
                        position = "00:00:00";
                        require(request.contains("第 2 集 &amp;amp; &amp;lt;听书&amp;gt;"), "escaped title");
                        verifyRelay(track);
                    }
                    case "Play" -> state = "PLAYING";
                    case "Pause" -> state = "PAUSED_PLAYBACK";
                    case "Stop" -> state = "STOPPED";
                    case "Seek" -> position = field(request, "Target");
                    case "GetPositionInfo" -> reply = "<RelTime>" + position + "</RelTime>"
                            + "<TrackDuration>00:00:42.250</TrackDuration><TrackURI>" + track + "</TrackURI>";
                    case "GetTransportInfo" -> reply = "<CurrentTransportState>" + state + "</CurrentTransportState>";
                    default -> throw new AssertionError(action);
                }
                byte[] body = ("<u:" + action + "Response xmlns:u=\"" + DlnaSpeaker.TRANSPORT + "1\">" + reply
                        + "</u:" + action + "Response>").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        mock.createContext("/volume", exchange -> {
            try (exchange) {
                String action = exchange.getRequestHeaders().getFirst("SOAPAction");
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                require("Master".equals(field(request, "Channel")), "master volume channel");
                if (('"' + RENDERING + "#SetVolume" + '"').equals(action)) {
                    volume = Integer.parseInt(field(request, "DesiredVolume"));
                    exchange.sendResponseHeaders(200, -1);
                } else {
                    require(('"' + RENDERING + "#GetVolume" + '"').equals(action), "read rendering control");
                    byte[] response = ("<GetVolumeResponse><CurrentVolume>" + volume
                            + "</CurrentVolume></GetVolumeResponse>").getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            }
        });
        mock.start();
        File audio = Files.createTempFile("speaker-test-", ".m4a").toFile();
        try {
            Files.write(audio.toPath(), AUDIO);
            DlnaSpeaker device = DlnaSpeaker.describe(URI.create("http://127.0.0.1:"
                    + mock.getAddress().getPort() + "/device"), loopback, loopback, SocketFactory.getDefault());
            require("测试音箱".equals(device.name()) && "uuid:speaker-test".equals(device.id()), "device description");
            require(device.hasVolume() && device.volume() == 35, "read speaker volume");
            device.setVolume(42);
            require(device.volume() == 42, "set speaker volume");
            SpeakerPlayback playback = new SpeakerPlayback(device);
            try {
                require(playback.load(audio, audio.getParentFile(), true, new AudioLibrary.Segment(2, 0, 42_250),
                        0, "第 2 集 & <听书>") == 0, "whole-file startup");
                require(!actions.contains("Seek"), "startup has no seek command");
                require(playback.status().equals(new SpeakerPlayback.Status("PLAYING", 0, 42_250)),
                        "playback position and duration");
                require("PAUSED_PLAYBACK".equals(playback.pause()), "pause control");
                require(playback.seek(20_100, "PAUSED_PLAYBACK").position() == 20_000, "seek requested position");
                playback.play(20_000, false);
                require(playback.status().position() == 20_000, "resume after seek");
                long transportChecks = actions.stream().filter("GetTransportInfo"::equals).count();
                position = "00:00:21";
                require(playback.status().position() == 21_000, "read stable playback position");
                require(actions.stream().filter("GetTransportInfo"::equals).count() == transportChecks,
                        "steady playback should only poll position");
                state = "PAUSED_PLAYBACK";
                require("PAUSED_PLAYBACK".equals(playback.status().state()), "stalled position detects external pause");
                state = "PLAYING";
                position = "00:00:41";
                require("PLAYING".equals(playback.status().state()), "approaching the end");
                position = "00:00:00";
                require("REPEATED".equals(playback.status().state()), "detect a loop without STOPPED");
                position = "00:00:41";
                playback.status();
                playback.seek(0, "PLAYING");
                require("PLAYING".equals(playback.status().state()), "explicit seek is not a completed chapter");
            } finally {
                playback.stop();
            }
            require(actions.stream().filter("Stop"::equals).count() == 1, "stop sent on disconnect");
            requireClosed(track);
            playback.load(audio, audio.getParentFile(), true, new AudioLibrary.Segment(2, 0, 42_250),
                    0, "第 2 集 & <听书>");
            String previous = track;
            try {
                track = "http://127.0.0.1/external.m4a";
                require("REPLACED".equals(playback.status().state()), "detect other content on the speaker");
            } finally {
                playback.stop();
            }
            require(actions.stream().filter("Stop"::equals).count() == 1, "keep other content playing");
            requireClosed(previous);
        } finally {
            audio.delete();
            mock.stop(0);
        }
    }

    private static void verifyRelay(String uri) throws IOException {
        HttpURLConnection head = request(uri, "HEAD", null);
        require(head.getResponseCode() == 200 && head.getContentLengthLong() == AUDIO.length, "HEAD");
        head.disconnect();
        HttpURLConnection full = request(uri, "GET", null);
        try (var data = full.getInputStream()) {
            require(Arrays.equals(data.readAllBytes(), AUDIO), "full audio read");
        }
        HttpURLConnection range = request(uri, "GET", "bytes=1-3");
        try (var data = range.getInputStream()) {
            require(range.getResponseCode() == 206 && "bytes 1-3/6".equals(range.getHeaderField("Content-Range"))
                    && Arrays.equals(data.readAllBytes(), new byte[]{1, 2, 3}), "byte range");
        }
        HttpURLConnection invalid = request(uri, "GET", "bytes=6-");
        require(invalid.getResponseCode() == 416, "invalid range");
        invalid.disconnect();
        HttpURLConnection wrongPath = request(URI.create(uri).resolve("/different.m4a").toString(), "GET", null);
        require(wrongPath.getResponseCode() == 404, "unselected file URL");
        wrongPath.disconnect();
    }

    private static void requireClosed(String uri) throws IOException {
        try {
            request(uri, "GET", null).getResponseCode();
            throw new AssertionError("relay still open after stop");
        } catch (java.net.ConnectException expected) {
            // Closing the caster removes the current audio URL.
        }
    }

    private static HttpURLConnection request(String uri, String method, String range) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(uri).toURL().openConnection();
        connection.setConnectTimeout(1000);
        connection.setReadTimeout(1000);
        connection.setRequestMethod(method);
        if (range != null) {
            connection.setRequestProperty("Range", range);
        }
        return connection;
    }

    private static String field(String xml, String name) {
        String open = "<" + name + ">";
        return xml.substring(xml.indexOf(open) + open.length(), xml.indexOf("</" + name + ">"));
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
