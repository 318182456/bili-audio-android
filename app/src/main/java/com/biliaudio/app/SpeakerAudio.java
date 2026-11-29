package com.biliaudio.app;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class SpeakerAudio implements AutoCloseable {
    static final String FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0";
    private final File file;
    private final String path = "/" + UUID.randomUUID() + ".m4a";
    private final ServerSocket server;
    private final Set<Socket> connections = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS,
            new SynchronousQueue<>());

    SpeakerAudio(File file, InetAddress local, InetAddress speaker) throws IOException {
        this.file = file;
        server = new ServerSocket(0, 4, local);
        new Thread(() -> accept(speaker), "speaker-audio").start();
    }

    String url() {
        return "http://" + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort() + path;
    }

    private void accept(InetAddress speaker) {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                if (!speaker.equals(client.getInetAddress())) {
                    client.close();
                    continue;
                }
                connections.add(client);
                try {
                    clients.execute(() -> serve(client));
                } catch (RejectedExecutionException ignored) {
                    connections.remove(client);
                    client.close();
                }
            } catch (IOException ignored) {
                // Closing the listener also unblocks accept.
            }
        }
    }

    private void serve(Socket client) {
        try (client) {
            client.setSoTimeout(3000);
            var in = new BufferedInputStream(client.getInputStream());
            String[] request = DlnaSpeaker.line(in).split(" ", 3);
            var headers = DlnaSpeaker.headers(in);
            OutputStream out = client.getOutputStream();
            if (request.length != 3 || !path.equals(request[1])) {
                reply(out, "404 Not Found", 0, "");
                return;
            }
            boolean head = "HEAD".equals(request[0]);
            if (!head && !"GET".equals(request[0])) {
                reply(out, "405 Method Not Allowed", 0, "Allow: GET, HEAD\r\n");
                return;
            }
            try (RandomAccessFile audio = new RandomAccessFile(file, "r")) {
                long length = audio.length();
                String range = headers.get("range");
                long[] bounds = range == null ? new long[]{0, length - 1} : range(range, length);
                if (bounds == null) {
                    reply(out, "416 Range Not Satisfiable", 0, "Content-Range: bytes */" + length + "\r\n");
                    return;
                }
                long start = bounds[0], end = bounds[1];
                long remaining = end - start + 1;
                String extra = "Content-Type: audio/mp4\r\nAccept-Ranges: bytes\r\n"
                        + "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: " + FEATURES + "\r\n";
                if (range != null) {
                    extra += "Content-Range: bytes " + start + "-" + end + "/" + length + "\r\n";
                }
                reply(out, range == null ? "200 OK" : "206 Partial Content", remaining, extra);
                if (head) {
                    return;
                }
                audio.seek(start);
                byte[] buffer = new byte[64 * 1024];
                while (remaining > 0) {
                    int read = audio.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (read < 0) {
                        break;
                    }
                    out.write(buffer, 0, read);
                    remaining -= read;
                }
            }
        } catch (IOException ignored) {
            // The renderer can close a range request while seeking or stopping.
        } finally {
            connections.remove(client);
        }
    }

    static long[] range(String value, long length) {
        if (!value.startsWith("bytes=") || length <= 0) {
            return null;
        }
        String[] fields = value.substring(6).split("-", -1);
        if (fields.length != 2 || !fields[0].matches("[0-9]*") || !fields[1].matches("[0-9]*")) {
            return null;
        }
        try {
            if (fields[0].isEmpty()) {
                long suffix = Long.parseLong(fields[1]);
                return suffix <= 0 ? null : new long[]{Math.max(0, length - suffix), length - 1};
            }
            long start = Long.parseLong(fields[0]);
            long end = fields[1].isEmpty() ? length - 1 : Math.min(length - 1, Long.parseLong(fields[1]));
            return start <= end ? new long[]{start, end} : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static void reply(OutputStream out, String status, long length, String extra) throws IOException {
        DlnaSpeaker.writeAscii(out, "HTTP/1.1 " + status + "\r\nConnection: close\r\n"
                + "Content-Length: " + length + "\r\n" + extra + "\r\n");
    }

    @Override public void close() {
        try {
            server.close();
        } catch (IOException ignored) {}
        clients.shutdownNow();
        for (Socket client : connections) {
            try {
                client.close();
            } catch (IOException ignored) {}
        }
    }
}
