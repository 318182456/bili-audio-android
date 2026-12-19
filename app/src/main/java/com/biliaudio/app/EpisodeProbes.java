package com.biliaudio.app;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Build;

import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineStream;
import java.util.function.IntConsumer;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class EpisodeProbes {
    static List<Integer> identify(File audio, AudioLibrary.Part part, List<Integer> gaps,
                                  OfflineRecognizer recognizer, IntConsumer progress) throws IOException {
        List<Integer> cuts = new ArrayList<>();
        if (gaps.size() != part.count()) return cuts;
        for (int i = 0; i < gaps.size(); i++) {
            int ms = gaps.get(i);
            int expected = part.first() + i;
            boolean[] heard = {false};
            for (int length : new int[]{4200, 7000}) {
                AudioFiles.decode(audio, Math.max(0, ms - 500), ms + length, (pcm, at, duration) -> {
                    OfflineStream stream = recognizer.createStream();
                    try {
                        stream.acceptWaveform(pcm, AudioFiles.ASR_RATE);
                        recognizer.decode(stream);
                        heard[0] |= EpisodeCuts.announces(recognizer.getResult(stream).getText(), expected);
                    } finally {
                        stream.release();
                    }
                });
                if (heard[0]) break;
            }
            if (!heard[0]) return Collections.emptyList();
            if (i > 0) cuts.add(ms - 250);
            progress.accept((i + 1) * 100 / gaps.size());
        }
        return EpisodeCuts.valid(part, cuts) ? cuts : Collections.emptyList();
    }

    // Small AAC frames are only a hint. Recognize the speech after each gap before accepting cuts.
    static List<Integer> scan(File audio, AudioLibrary.Part part) throws IOException {
        if (Build.VERSION.SDK_INT < 28 || part.count() < 2 || part.duration() / part.count() < 60000) {
            return Collections.emptyList();
        }
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(audio.getPath());
            if (extractor.getTrackCount() != 1 || !MediaFormat.MIMETYPE_AUDIO_AAC.equals(
                    extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME))) return Collections.emptyList();
            extractor.selectTrack(0);
            List<Integer> starts = new ArrayList<>();
            long quiet = -1;
            do {
                BilibiliClient.checkInterrupted();
                long size = extractor.getSampleSize();
                long time = extractor.getSampleTime();
                if (size < 0 || time < 0) break;
                if (size < 40) {
                    if (quiet < 0) quiet = time;
                } else {
                    if (quiet >= 0 && time - quiet >= 900000) {
                        int ms = (int) (time / 1000);
                        if (starts.isEmpty() || ms - starts.get(starts.size() - 1) > 6000) starts.add(ms);
                        if (starts.size() > part.count()) return Collections.emptyList();
                    }
                    quiet = -1;
                }
            } while (extractor.advance());
            if (starts.size() != part.count() || starts.get(0) > 5000) return Collections.emptyList();
            int mean = part.duration() / part.count();
            for (int i = 0; i < starts.size(); i++) {
                int span = (i + 1 < starts.size() ? starts.get(i + 1) : part.duration()) - starts.get(i);
                if (span < mean / 2 || span > mean * 2) return Collections.emptyList();
            }
            return starts;
        } finally {
            extractor.release();
        }
    }
}
