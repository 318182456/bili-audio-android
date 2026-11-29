package com.biliaudio.app;

import java.io.File;
import java.io.IOException;

// Accessed on the playback service's serial speaker worker, except for the immutable device.
final class SpeakerPlayback {
    record Status(String state, int position, int duration) {}
    private record Track(File source, File cache, boolean wholeFile, AudioLibrary.Segment segment, String title) {}

    private final DlnaSpeaker speaker;
    private Track track;
    private SpeakerAudio audio;
    private File clip;
    private int clipStart;
    private int origin;
    private int lastTrackPosition = -1;
    private long lastTransportCheck;
    private String lastTransportState = "";
    private boolean ownsTrack;

    SpeakerPlayback(DlnaSpeaker speaker) {
        this.speaker = speaker;
    }

    DlnaSpeaker device() { return speaker; }

    int load(File source, File cache, boolean wholeFile, AudioLibrary.Segment segment,
             int start, String title) throws IOException {
        track = new Track(source, cache, wholeFile, segment, title);
        return startTrack(start, true);
    }

    private int startTrack(int start, boolean play) throws IOException {
        AudioLibrary.Segment segment = track.segment();
        int at = Math.max(segment.start(), Math.min(start, segment.end() - 100));
        int firstSample = 0;
        File nextClip = null;
        try {
            // Some speakers acknowledge a startup Seek and still play the beginning of the file.
            if (!track.wholeFile() || at > 0) {
                nextClip = File.createTempFile("speaker-", ".m4a", track.cache());
                firstSample = (int) ((AudioFiles.export(track.source(), nextClip,
                        new AudioLibrary.Segment(segment.number(), at, segment.end())) + 500) / 1000);
            }
            BilibiliClient.checkInterrupted();
            stop();
            clip = nextClip;
            nextClip = null;
            clipStart = at;
            origin = firstSample;
            lastTrackPosition = -1;
            File media = clip == null ? track.source() : clip;
            BilibiliClient.checkInterrupted();
            if (!media.isFile() || media.length() == 0) {
                throw new IOException("音频文件不可用。");
            }
            audio = new SpeakerAudio(media, speaker.localAddress(), speaker.address());
            speaker.setTrack(audio.url(), track.title(), segment.end() - origin);
            ownsTrack = true;
            if (play) {
                BilibiliClient.checkInterrupted();
                speaker.play();
            }
            return origin;
        } finally {
            if (nextClip != null) {
                nextClip.delete();
            }
        }
    }

    Status status() throws IOException {
        DlnaSpeaker.Position info = speaker.position();
        if (audio == null) {
            throw new IOException("没有正在投送的音频。");
        }
        boolean ownUri = audio.url().equals(info.track());
        if (!info.track().isEmpty() && !"NOT_IMPLEMENTED".equals(info.track()) && !ownUri) {
            ownsTrack = false;
            return new Status("REPLACED", -1, -1);
        }
        int relative = info.millis();
        int length = track.segment().end() - origin;
        if (info.duration() > 0) {
            length = Math.min(length, info.duration());
        }
        long now = System.nanoTime();
        boolean progressing = ownUri && lastTrackPosition >= 0 && relative > lastTrackPosition
                && length - relative > 12_000 && "PLAYING".equals(lastTransportState);
        if (!progressing || now - lastTransportCheck >= 12_000_000_000L) {
            lastTransportState = speaker.transportState();
            lastTransportCheck = now;
        }
        String state = lastTransportState;
        if ("PLAYING".equals(state) && relative >= 0) {
            // XiaoAi can wrap the same URI and keep reporting PLAYING at the end.
            if (lastTrackPosition >= length - 2500 && lastTrackPosition - relative >= 1000
                    && relative <= Math.min(1500, length / 2)) {
                state = "REPEATED";
            }
            lastTrackPosition = relative;
        } else {
            lastTrackPosition = -1;
        }
        return new Status(state, relative < 0 ? -1 : origin + relative,
                info.duration() <= 0 ? -1 : origin + info.duration());
    }

    Status seek(int position, String state) throws IOException {
        lastTrackPosition = -1;
        if (position < clipStart) {
            boolean play = "PLAYING".equals(state) || "TRANSITIONING".equals(state);
            return new Status(play ? "TRANSITIONING" : "STOPPED", startTrack(position, play), -1);
        }
        int relative = Math.max(0, position - origin) / 1000 * 1000;
        speaker.seek(relative);
        return new Status(state, origin + relative, -1);
    }

    int play(int position, boolean stopped) throws IOException {
        lastTrackPosition = -1;
        if (stopped) {
            return startTrack(position, true);
        }
        speaker.play();
        return position;
    }

    String pause() throws IOException {
        lastTrackPosition = -1;
        try {
            speaker.pause();
            return "PAUSED_PLAYBACK";
        } catch (IOException unsupported) {
            speaker.stop();
            return "STOPPED";
        }
    }

    void stop() {
        if (audio != null) {
            audio.close();
            audio = null;
        }
        if (ownsTrack) {
            ownsTrack = false;
            try {
                speaker.stop();
            } catch (IOException ignored) {
                // A disconnected renderer can no longer fetch the audio.
            }
        }
        if (clip != null) {
            clip.delete();
            clip = null;
        }
    }
}
