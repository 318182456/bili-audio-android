package com.biliaudio.app;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** Decode ahead while SenseVoice consumes the previous window in timestamp order. */
final class AsrPipeline {
    private record Window(float[] samples, int start, int length) {}
    private static final Window END = new Window(null, 0, 0);

    static void decode(File audio, int nextWindow, AudioFiles.WindowCallback consume) throws IOException {
        run(callback -> AudioFiles.decodeFromWindow(audio, nextWindow, (samples, start, length) -> {
            if (start >= nextWindow) callback.accept(samples, start, length);
        }), consume);
    }

    static void decodeEpisode(File audio, AudioLibrary.Segment clip, AudioFiles.WindowCallback consume) throws IOException {
        run(callback -> AudioFiles.decodeEpisode(audio, clip, callback), consume);
    }

    private interface Source {
        void decode(AudioFiles.WindowCallback callback) throws IOException;
    }

    private static void run(Source source, AudioFiles.WindowCallback consume) throws IOException {
        ArrayBlockingQueue<Window> queue = new ArrayBlockingQueue<>(2);
        FutureTask<Void> task = new FutureTask<>(() -> {
            try {
                source.decode((samples, start, length) -> {
                    try {
                        queue.put(new Window(samples, start, length));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("任务已暂停。", e);
                    }
                });
            } finally {
                if (!Thread.currentThread().isInterrupted()) queue.put(END);
            }
            return null;
        });
        Thread decoder = new Thread(task, "bilibili-asr-decode");
        decoder.start();
        try {
            while (true) {
                Window window = queue.take();
                if (window == END) break;
                consume.accept(window.samples(), window.start(), window.length());
            }
            task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("任务已暂停。", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException failure) throw failure;
            throw new IOException("音频解码失败。", e.getCause());
        } finally {
            task.cancel(true);
            boolean interrupted = Thread.interrupted();
            while (decoder.isAlive()) {
                try {
                    decoder.join();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
