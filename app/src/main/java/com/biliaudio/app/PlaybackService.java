package com.biliaudio.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.LruCache;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public final class PlaybackService extends Service {
    static final String PLAY = "play_local";
    static final String TOGGLE = "toggle_local";
    static final String NEXT = "next_local";
    static final String PREVIOUS = "previous_local";
    static final String EXTRA_PAGE = "cid";
    static final String EXTRA_INDEX = "episode_index";
    static final String EXTRA_PREVIEW = "preview_position";
    private static final String CHANNEL = "local_playback";
    private static final int NOTIFICATION = 702;
    private static final int SEEK_NONE = -1;
    private static final int LISTENING_GAP_MS = 600;
    private static final int SPEAKER_POLL_MS = 1000;
    private static final int SPEAKER_END_MARGIN_MS = 2500;
    private static PlaybackService active;
    private static volatile List<EpisodePlan.Target> wanted = Collections.emptyList();
    private final java.util.Set<EpisodePlan.Target> requested = new java.util.HashSet<>();
    private long lastRequest;
    private boolean subtitlesVisible = true;

    static boolean wantsEpisode(AudioLibrary.Part part, int number) {
        return wanted.contains(new EpisodePlan.Target(part, number));
    }

    void setSubtitlesVisible(boolean visible) {
        if (subtitlesVisible == visible) return;
        subtitlesVisible = visible;
        resetEpisodePlan();
    }

    private void resetEpisodePlan() {
        requested.clear();
        wanted = preview || part == null || !subtitlesVisible ? Collections.emptyList()
                : EpisodePlan.from(title.parts(), part, episodeNumber());
        lastRequest = 0;
    }

    private void prepareSubtitles(long now) {
        if (wanted.isEmpty() || now - lastRequest < 1000 || !prepared) return;
        lastRequest = now;
        reloadCaptions();
        for (EpisodePlan.Target target : wanted) {
            AudioLibrary.Part source = target.part();
            TransferService.Status state = TransferService.status(source);
            if (state != null && state.running()) return;
            if (requested.contains(target)) continue;
            if (source.equals(part)) {
                AudioLibrary.Segment clip = segments.get(target.number() - part.first());
                if (clip.hasCaptions(analysis.cues())) {
                    requested.add(target);
                    continue;
                }
            }
            if (!library.audio(source).isFile() || !LocalTranscription.hasModel(this)) return;
            requested.add(target);
            requestEpisode(source, target.number());
            return;
        }
    }

    boolean requestEpisode(AudioLibrary.Part source, int episode) {
        try {
            startForegroundService(new Intent(this, TransferService.class).setAction(TransferService.EPISODE)
                    .putExtra(TransferService.EXTRA_BVID, source.bvid())
                    .putExtra(TransferService.EXTRA_PARTS, new long[]{source.cid()})
                    .putExtra(TransferService.EPISODE, episode));
            return true;
        } catch (IllegalStateException | SecurityException ignored) {
            return false;
        }
    }

    final class LocalBinder extends Binder {
        PlaybackService service() {
            return PlaybackService.this;
        }
    }

    record LastPlayed(String bvid, long cid, int position) {}

    private final IBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService captionWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService speakerWorker = Executors.newSingleThreadExecutor();
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final BroadcastReceiver playbackEvents = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_SCREEN_OFF.equals(action)) {
                setScreenInteractive(Intent.ACTION_SCREEN_ON.equals(action));
            } else if (speaker == null) {
                pause(true);
            }
        }
    };

    private AudioLibrary library;
    private ListeningHistory history;
    private SharedPreferences preferences;
    private MediaSession session;
    private MediaMetadata metadata;
    private NotificationManager notifications;
    private AudioManager audioManager;
    private AudioFocusRequest focus;
    private MediaPlayer player;
    private SpeakerPlayback speaker;
    private SpeakerPlayback.Status speakerStatus;
    private PowerManager.WakeLock speakerWakeLock;
    private Future<?> speakerLoad;
    private long speakerRevision;
    private long speakerSample;
    private long speakerStarting;
    private long renewSpeakerWakeAt;
    private int speakerErrors;
    private int speakerPollDelay = SPEAKER_POLL_MS;
    private boolean speakerChanging;
    private AudioLibrary.Title title;
    private Bitmap cover;
    private AudioLibrary.Part part;
    private AudioLibrary.Analysis analysis;
    private long analysisVersion;
    private long captionCatalogVersion = -1;
    private CaptionTrack captionTrack;
    private EpisodeNames.Catalog captionTitles = EpisodeNames.Catalog.EMPTY;
    // Only accessed by captionWorker. Reuse pronunciation matches across the same part.
    private AudioLibrary.Analysis indexedAnalysis;
    private EpisodeNames.Catalog indexedTitles;
    private CaptionNames captionNames;
    private Map<String, String> captionEdits = Collections.emptyMap();
    private Map<String, String> indexedEdits;
    private final LruCache<CaptionKey, CaptionTrack> alignedCaptions = new LruCache<>(8);
    private final ExecutorService novelWorker = Executors.newSingleThreadExecutor();
    private Future<?> novelWork;
    private long novelVersion;
    private String novelStatus = "";
    String novelStatus() { return novelStatus; }

    private Future<?> captionWork;
    private long captionGeneration;
    private List<AudioLibrary.Segment> segments;
    private int index;
    private int pendingSeek = SEEK_NONE;
    private long lastProgressSave;
    private long lastCaptionRefresh;
    private boolean playerVisible;
    private boolean screenInteractive;
    private int heardThrough;
    private int lastObservation = SEEK_NONE;
    private boolean prepared;
    private boolean wantsPlay;
    private boolean hasFocus;
    private boolean resumeOnFocus;
    private boolean mix;
    private boolean preview;
    private EpisodeSkip skipSettings = EpisodeSkip.OFF;
    private EpisodeSkip.Bounds bounds;
    private boolean replayOutro;
    private float volume;
    private float speed;
    private String error = "";

    @Override
    public void onCreate() {
        super.onCreate();
        library = new AudioLibrary(this);
        history = new ListeningHistory(this);
        active = this;
        preferences = getSharedPreferences("playback", MODE_PRIVATE);
        mix = preferences.getBoolean("mix", false);
        volume = preferences.getFloat("volume", 1f);
        speed = preferences.getFloat("speed", 1f);
        audioManager = getSystemService(AudioManager.class);
        PowerManager power = getSystemService(PowerManager.class);
        screenInteractive = power.isInteractive();
        speakerWakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "biliaudio:speaker");
        speakerWakeLock.setReferenceCounted(false);
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "本地播放", NotificationManager.IMPORTANCE_LOW));
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(this::focusChanged, main).build();
        session = new MediaSession(this, "BiliAudioPlayback");
        session.setSessionActivity(openApp());
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(true); }
            @Override public void onStop() { pause(true); }
            @Override public void onSkipToNext() { skip(1); }
            @Override public void onSkipToPrevious() { skip(-1); }
            @Override public void onSeekTo(long position) { seek((int) Math.min(Integer.MAX_VALUE, position)); }
        });
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(playbackEvents, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(playbackEvents, filter);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (PLAY.equals(action)) {
            startForeground(NOTIFICATION, notification());
            try {
                AudioLibrary.Title requested = library.title(intent.getStringExtra(TransferService.EXTRA_BVID));
                long cid = intent.getLongExtra(EXTRA_PAGE, 0);
                for (AudioLibrary.Part target : requested.parts()) {
                    if (target.cid() == cid) {
                        int previewPosition = intent.getIntExtra(EXTRA_PREVIEW, SEEK_NONE);
                        open(requested, target, intent.getIntExtra(EXTRA_INDEX, -1), previewPosition);
                        return START_NOT_STICKY;
                    }
                }
                throw new IOException("没有找到这个分 P。");
            } catch (IOException | JSONException | RuntimeException exception) {
                fail("无法打开音频。");
            }
        } else if (TOGGLE.equals(action)) {
            toggle();
        } else if (NEXT.equals(action)) {
            skip(1);
        } else if (PREVIOUS.equals(action)) {
            skip(-1);
        }
        return START_NOT_STICKY;
    }

    private void open(AudioLibrary.Title requested, AudioLibrary.Part target, int requestedIndex,
                      int previewPosition) throws IOException, JSONException {
        if (TransferService.isDeleting(target)) {
            throw new IOException("正在删除这个分 P。");
        }
        boolean previewing = previewPosition >= 0;
        AudioLibrary.Analysis loaded = previewing ? library.analysis(target) : library.resolveCuts(target);
        List<AudioLibrary.Segment> local = AudioLibrary.segments(target, loaded);
        int position = previewing ? previewPosition
                : preferences.getInt(positionKey(target.bvid(), target.cid()), 0);
        if (previewing) {
            local = java.util.Collections.singletonList(new AudioLibrary.Segment(
                    0, previewPosition, Math.min(target.duration(), previewPosition + 10000)));
            requestedIndex = 0;
        }
        int selected = requestedIndex < 0 ? indexAt(local, position) : requestedIndex;
        if (selected >= local.size()) {
            selected = local.size() - 1;
        }
        AudioLibrary.Part previous = part;
        saveProgress();
        releasePlayer();
        if (!Objects.equals(artwork(), requested.cover())) {
            cover = null;
        }
        title = requested;
        part = target;
        analysis = loaded;
        analysisVersion = library.analysisVersion(target);
        segments = local;
        index = selected;
        AudioLibrary.catalogChanged();
        preview = previewing;
        resetEpisodePlan();
        String prefix = part.bvid() + ".skip.";
        skipSettings = new EpisodeSkip(preferences.getBoolean(prefix + "auto", false),
                preferences.getInt(prefix + "intro", 0), preferences.getInt(prefix + "outro", 0));
        updateBounds();
        heardThrough = history.heardThrough(part, segment());
        lastObservation = SEEK_NONE;
        if (previous != null && !previous.equals(target)) {
            cleanFinishedMedia(this, previous);
        }
        if (requestedIndex >= 0 || position < segment().start() || position >= segment().end()) {
            position = segment().start();
        }
        position = Math.max(position, bounds.start());
        error = "";
        pendingSeek = position;
        wantsPlay = true;
        if (speaker == null) {
            prepareLocal();
        } else {
            loadSpeaker(position);
        }
        session.setActive(true);
        refresh(true);
        if (cover == null) {
            String address = artwork();
            CoverImages.load(this, address, image -> {
                if (active == this && hasOutput() && address.equals(artwork()) && cover != image) {
                    cover = image;
                    refresh(true);
                }
            });
        }
        if (!preview && screenInteractive) {
            captionTrack();
        }
    }

    private void prepareLocal() throws IOException {
        player = new MediaPlayer();
        player.setAudioAttributes(attributes);
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        player.setVolume(volume, volume);
        player.setDataSource(library.audio(part).getPath());
        player.setOnPreparedListener(this::onPrepared);
        player.setOnSeekCompleteListener(this::onSeekComplete);
        player.setOnCompletionListener(value -> {
            if (player == value && prepared) {
                advance();
            }
        });
        player.setOnErrorListener((value, what, extra) -> {
            if (player == value) {
                fail("播放音轨时发生错误。");
            }
            return true;
        });
        player.prepareAsync();
    }

    private void onPrepared(MediaPlayer ready) {
        if (player != ready) {
            return;
        }
        prepared = true;
        if (pendingSeek > 0) {
            ready.seekTo(pendingSeek, MediaPlayer.SEEK_CLOSEST);
        } else {
            pendingSeek = SEEK_NONE;
            saveProgress();
            if (wantsPlay) {
                resume();
            } else {
                refresh(false);
            }
        }
    }

    private void onSeekComplete(MediaPlayer ready) {
        if (player == ready) {
            pendingSeek = SEEK_NONE;
            saveProgress();
            if (wantsPlay && !playing()) {
                resume();
            } else if (wantsPlay) {
                main.removeCallbacks(tick);
                main.post(tick);
            } else {
                refresh(false);
            }
        }
    }

    DlnaSpeaker speakerDevice() { return speaker == null ? null : speaker.device(); }

    String speakerName() { return speaker == null ? null : speakerLabel(speaker.device()); }

    void setPlayerVisible(boolean visible) {
        if (playerVisible == visible) {
            return;
        }
        playerVisible = visible;
        rescheduleTick();
    }

    private void setScreenInteractive(boolean interactive) {
        if (screenInteractive == interactive) {
            return;
        }
        screenInteractive = interactive;
        setSpeakerAwake(speaker != null && wantsPlay);
        if (!interactive && captionWork != null && !captionWork.isDone()) {
            ++captionGeneration;
            captionWork.cancel(true);
            captionWork = null;
            captionTrack = null;
        }
        if (interactive && part != null) {
            refresh(true);
        }
        rescheduleTick();
    }

    private void rescheduleTick() {
        if (playing()) {
            main.removeCallbacks(tick);
            main.post(tick);
        }
    }

    String speakerLabel(DlnaSpeaker device) {
        return preferences.getString("speaker." + device.id(), device.name());
    }

    void renameSpeaker(DlnaSpeaker device, String name) {
        SharedPreferences.Editor editor = preferences.edit();
        String key = "speaker." + device.id();
        if (device.name().equals(name)) {
            editor.remove(key);
        } else {
            editor.putString(key, name);
        }
        editor.apply();
        if (speaker != null && speaker.device().id().equals(device.id())) {
            refresh(true);
        }
    }

    void speakerVolume(DlnaSpeaker device, int value, IntConsumer result) {
        if (speakerDevice() != device || !device.hasVolume()) {
            return;
        }
        speakerWorker.execute(() -> {
            int applied = value;
            try {
                if (value < 0) {
                    applied = device.volume();
                } else {
                    device.setVolume(value);
                }
            } catch (IOException | RuntimeException error) {
                applied = -1;
            }
            int response = applied;
            main.post(() -> {
                if (speakerDevice() == device) {
                    result.accept(response);
                }
            });
        });
    }

    void useSpeaker(DlnaSpeaker device) {
        if (part == null || speaker != null) {
            return;
        }
        int position = segment().start() + Math.min(position(), Math.max(0, duration() - 1));
        saveProgress();
        releasePlayer();
        dropFocus();
        resumeOnFocus = false;
        lastObservation = SEEK_NONE;
        error = "";
        wantsPlay = true;
        speaker = new SpeakerPlayback(device);
        pendingSeek = position;
        session.setActive(true);
        startForeground(NOTIFICATION, notification());
        loadSpeaker(position);
        refresh(true);
    }

    void usePhone() {
        returnToPhone(wantsPlay, "");
    }

    private void returnToPhone(boolean resume, String message) {
        if (speaker == null) {
            return;
        }
        int position = Math.min(absolutePosition(), Math.max(segment().start(), segment().end() - 1));
        saveProgress();
        detachSpeaker();
        releasePlayer();
        pendingSeek = position;
        wantsPlay = false;
        error = message;
        try {
            prepareLocal();
            MediaPlayer returning = player;
            if (resume) {
                speakerWorker.execute(() -> main.post(() -> {
                    if (player == returning) {
                        resume();
                    }
                }));
            } else {
                stopForeground(STOP_FOREGROUND_DETACH);
            }
            refresh(true);
        } catch (IOException | RuntimeException ignored) {
            fail("无法恢复手机播放。");
        }
    }

    private void loadSpeaker(int position) {
        if (speakerLoad != null) {
            speakerLoad.cancel(true);
        }
        speakerStatus = null;
        speakerStarting = 0;
        speakerErrors = 0;
        setSpeakerAwake(true);
        File source = library.audio(part);
        File cache = getCacheDir();
        AudioLibrary.Segment clip = segment();
        boolean wholeFile = clip.start() == 0 && clip.end() >= part.duration();
        String label = notificationTitle();
        speakerLoad = speakerCommand(route -> new SpeakerPlayback.Status("TRANSITIONING",
                route.load(source, cache, wholeFile, clip, position, label), -1),
                "投送失败。请确认音箱已开启 DLNA 并支持这段音频。", false);
    }

    private interface SpeakerCommand {
        SpeakerPlayback.Status run(SpeakerPlayback route) throws IOException;
    }

    private final Runnable pollSpeaker = () -> speakerCommand(SpeakerPlayback::status, null, false);

    private Future<?> speakerCommand(SpeakerCommand command, String failure, boolean keepPlayingOnFailure) {
        SpeakerPlayback route = speaker;
        long revision = ++speakerRevision;
        main.removeCallbacks(pollSpeaker);
        speakerChanging = failure != null;
        return speakerWorker.submit(() -> {
            try {
                SpeakerPlayback.Status result = command.run(route);
                main.post(() -> {
                    if (speakerRevision == revision) {
                        speakerChanging = false;
                        speakerErrors = 0;
                        updateSpeaker(result);
                    }
                });
            } catch (IOException | RuntimeException ignored) {
                main.post(() -> {
                    if (speakerRevision != revision) {
                        return;
                    }
                    speakerChanging = false;
                    if (keepPlayingOnFailure) {
                        pendingSeek = SEEK_NONE;
                        error = failure;
                        refresh(true);
                    } else if (failure != null || ++speakerErrors >= 3) {
                        returnToPhone(false, failure == null ? "与音箱的连接已中断。" : failure);
                        return;
                    }
                    scheduleSpeakerPoll();
                });
            }
        });
    }

    private void updateSpeaker(SpeakerPlayback.Status result) {
        main.removeCallbacks(pollSpeaker);
        String state = result.state();
        if ("REPLACED".equals(state)) {
            returnToPhone(false, "音箱已切换到其他内容。");
            return;
        }
        boolean repeated = "REPEATED".equals(state);
        if (repeated) {
            state = "PLAYING";
        }
        long now = SystemClock.elapsedRealtime();
        int previous = speakerPosition();
        boolean wasPlaying = playing();
        if ("TRANSITIONING".equals(state) && wantsPlay && speakerStarting == 0) {
            speakerStarting = now;
        }
        if (speakerStarting != 0 && now - speakerStarting > 12_000 && !"PLAYING".equals(state)) {
            returnToPhone(false, "音箱未能开始播放。");
            return;
        }
        if (speakerStarting != 0 && ("STOPPED".equals(state) || "NO_MEDIA_PRESENT".equals(state))) {
            scheduleSpeakerPoll();
            return;
        }
        int end = segment().end();
        int reportedEnd = result.duration() > 0 ? result.duration()
                : speakerStatus == null ? -1 : speakerStatus.duration();
        if (reportedEnd > segment().start()) {
            end = Math.min(end, reportedEnd);
        }
        boolean stopped = "STOPPED".equals(state) || "NO_MEDIA_PRESENT".equals(state);
        boolean finished = wantsPlay && (repeated || (stopped && wasPlaying
                && Math.max(previous, result.position()) >= end - SPEAKER_END_MARGIN_MS));
        int position = finished ? end : result.position();
        if (position < 0 || (stopped && position < previous && pendingSeek < 0)) {
            position = previous;
        }
        if ("PLAYING".equals(state) && wasPlaying && pendingSeek < 0) {
            // Some renderers report whole seconds even while the phone interpolates between samples.
            position = Math.max(position, previous);
        }
        String transport = stopped ? "STOPPED" : state;
        boolean changed = speakerStatus == null || !transport.equals(speakerStatus.state())
                || reportedEnd != speakerStatus.duration();
        speakerStatus = new SpeakerPlayback.Status(transport, position, reportedEnd);
        speakerSample = now;
        boolean placed = pendingSeek >= 0;
        if (placed) {
            lastObservation = position;
        }
        pendingSeek = SEEK_NONE;
        prepared = true;
        if (finished) {
            advance();
            if (speaker != null && prepared) {
                main.removeCallbacks(pollSpeaker);
                scheduleSpeakerPoll();
            }
            return;
        }
        if ("PLAYING".equals(state)) {
            wantsPlay = true;
            speakerStarting = 0;
            if (!wasPlaying) {
                main.removeCallbacks(tick);
                main.post(tick);
            }
        } else if (!"TRANSITIONING".equals(state)) {
            speakerStarting = 0;
            wantsPlay = false;
            main.removeCallbacks(tick);
        }
        if (placed || (changed && !wantsPlay)) {
            saveProgress();
        }
        setSpeakerAwake(wantsPlay);
        if (changed || (playerVisible && screenInteractive)) {
            refresh(false);
        }
        scheduleSpeakerPoll();
    }

    private void scheduleSpeakerPoll() {
        speakerPollDelay = SPEAKER_POLL_MS;
        if ((!playerVisible || !screenInteractive) && prepared && !speakerChanging && speakerStarting == 0
                && speakerErrors == 0) {
            if (!wantsPlay) {
                speakerPollDelay = 5000;
            } else if (duration() - position() > 12_000) {
                speakerPollDelay = 4000;
            }
        }
        main.postDelayed(pollSpeaker, speakerPollDelay);
    }

    private int speakerPosition() {
        if (speakerStatus == null) {
            return segment().start();
        }
        long elapsed = "PLAYING".equals(speakerStatus.state())
                ? Math.min(Math.min(speakerPollDelay, 2000), SystemClock.elapsedRealtime() - speakerSample) : 0;
        int end = segment().start() + duration();
        return (int) Math.max(segment().start(), Math.min(end, (long) speakerStatus.position() + elapsed));
    }

    private void detachSpeaker() {
        if (speaker == null) {
            return;
        }
        ++speakerRevision;
        main.removeCallbacks(pollSpeaker);
        if (speakerLoad != null) {
            speakerLoad.cancel(true);
            speakerLoad = null;
        }
        SpeakerPlayback route = speaker;
        speaker = null;
        speakerStatus = null;
        speakerChanging = false;
        setSpeakerAwake(false);
        speakerWorker.execute(route::stop);
    }

    private void setSpeakerAwake(boolean awake) {
        if (awake && !screenInteractive) {
            long now = SystemClock.elapsedRealtime();
            if (now >= renewSpeakerWakeAt || !speakerWakeLock.isHeld()) {
                speakerWakeLock.acquire(120_000L);
                renewSpeakerWakeAt = now + 60_000L;
            }
        } else if (speakerWakeLock.isHeld()) {
            speakerWakeLock.release();
        }
    }

    void resume() {
        if (speaker != null) {
            if (prepared && !wantsPlay && !speakerChanging) {
                wantsPlay = true;
                error = "";
                setSpeakerAwake(true);
                int at = absolutePosition();
                boolean stopped = "STOPPED".equals(speakerStatus.state());
                speakerStarting = SystemClock.elapsedRealtime();
                speakerCommand(route -> new SpeakerPlayback.Status("TRANSITIONING",
                        route.play(at, stopped), -1), "无法在音箱上继续播放。", false);
            }
            return;
        }
        if (player == null) {
            return;
        }
        wantsPlay = true;
        if (!prepared || pendingSeek >= 0) {
            return;
        }
        startForeground(NOTIFICATION, notification());
        if (!mix && !hasFocus) {
            hasFocus = audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (!hasFocus) {
                error = "其他应用正在使用音频焦点。";
                pause(true);
                return;
            }
        }
        error = "";
        lastObservation = player.getCurrentPosition();
        player.start();
        applySpeed();
        main.removeCallbacks(tick);
        main.post(tick);
        refresh(true);
    }

    void toggle() {
        if (wantsPlay) {
            pause(true);
        } else {
            resume();
        }
    }

    void closeIfPlaying(AudioLibrary.Part item) {
        if (item.equals(part)) {
            if (speaker != null) {
                saveProgress();
                detachSpeaker();
                wantsPlay = false;
            } else {
                pause(true);
            }
            releasePlayer();
            part = null;
            resetEpisodePlan();
            AudioLibrary.catalogChanged();
            title = null;
            cover = null;
            analysis = null;
            segments = null;
            session.setActive(false);
            notifications.cancel(NOTIFICATION);
            stopSelf();
        }
    }

    static void closeForDeletion(String bvid, long cid) {
        if (active != null && active.part != null && active.part.bvid().equals(bvid)
                && active.part.cid() == cid) {
            active.closeIfPlaying(active.part);
        }
    }

    static void closeForBookDeletion(String bvid) {
        if (active != null && active.part != null && active.part.bvid().equals(bvid)) {
            active.closeIfPlaying(active.part);
        }
    }

    private void pause(boolean abandonFocus) {
        if (speaker != null) {
            if (prepared && wantsPlay && !speakerChanging) {
                wantsPlay = false;
                speakerStarting = 0;
                int at = absolutePosition();
                if (!"STOPPED".equals(speakerStatus.state())) {
                    speakerCommand(route -> new SpeakerPlayback.Status(route.pause(), at, -1),
                            "无法暂停音箱播放。", false);
                } else {
                    setSpeakerAwake(false);
                    main.removeCallbacks(tick);
                }
                saveProgress();
            }
            return;
        }
        wantsPlay = false;
        if (playing()) {
            player.pause();
        }
        main.removeCallbacks(tick);
        if (abandonFocus) {
            resumeOnFocus = false;
            dropFocus();
            stopForeground(STOP_FOREGROUND_DETACH);
        }
        saveProgress();
        refresh(part != null);
    }

    private void dropFocus() {
        if (hasFocus) {
            hasFocus = false;
            audioManager.abandonAudioFocusRequest(focus);
        }
    }

    private void focusChanged(int change) {
        if (mix || !hasFocus) {
            return;
        }
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (resumeOnFocus) {
                resumeOnFocus = false;
                resume();
            }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            pause(true);
        } else {
            resumeOnFocus = wantsPlay || resumeOnFocus;
            pause(false);
        }
    }

    EpisodeSkip skipSettings() { return skipSettings; }

    private void updateBounds() {
        bounds = (preview ? EpisodeSkip.OFF : skipSettings).bounds(segment(), analysis.cues());
        replayOutro = false;
    }

    void setSkipSettings(EpisodeSkip value) {
        if (part == null) return;
        String prefix = part.bvid() + ".skip.";
        preferences.edit().putBoolean(prefix + "auto", value.automatic())
                .putInt(prefix + "intro", value.introSeconds())
                .putInt(prefix + "outro", value.outroSeconds()).apply();
        skipSettings = value;
        updateBounds();
        if (absolutePosition() < bounds.start()) {
            seek(bounds.start() - segment().start());
        }
        rescheduleTick();
    }

    private int playbackEnd() {
        return replayOutro ? segment().end() : bounds.end();
    }

    void seek(int relativeMillis) {
        if (!prepared || speakerChanging) {
            return;
        }
        int target = segment().start() + Math.max(0, Math.min(duration() - 1, relativeMillis));
        // A deliberate seek into the outro lets the listener hear it this time.
        replayOutro = target >= bounds.end();
        lastObservation = SEEK_NONE;
        pendingSeek = target;
        if (speaker != null) {
            error = "";
            if ("STOPPED".equals(speakerStatus.state()) && !wantsPlay) {
                ++speakerRevision;
                updateSpeaker(new SpeakerPlayback.Status("STOPPED", target, -1));
            } else {
                String state = speakerStatus.state();
                speakerCommand(route -> route.seek(target, state),
                        "这台音箱未能跳转播放进度。", true);
            }
        } else {
            player.seekTo(target, MediaPlayer.SEEK_CLOSEST);
        }
        refresh(false);
    }

    void skip(int direction) {
        if (part == null) {
            return;
        }
        int wanted = index + direction;
        try {
            if (wanted >= 0 && wanted < segments.size()) {
                open(title, part, wanted, SEEK_NONE);
                return;
            }
            if (preview) {
                return;
            }
            int current = title.parts().indexOf(part);
            int adjacent = current + direction;
            if (adjacent >= 0 && adjacent < title.parts().size()) {
                AudioLibrary.Part next = title.parts().get(adjacent);
                if (library.audio(next).isFile() && !TransferService.isDeleting(next)) {
                    int episode = direction > 0 ? 0 : next.count() - 1;
                    open(title, next, episode, SEEK_NONE);
                    return;
                }
            }
            error = direction > 0 ? "没有已下载的下一集。" : "没有已下载的上一集。";
        } catch (IOException | JSONException | RuntimeException exception) {
            fail("无法打开这一集。");
        }
    }

    private void advance() {
        if (!wantsPlay) {
            return;
        }
        if (preview) {
            pause(true);
            seek(0);
            return;
        }
        observeListening();
        int end = Math.min(playbackEnd(), segment().start() + duration());
        boolean finished = end - heardThrough <= LISTENING_GAP_MS;
        history.save(part, segment(), heardThrough, finished);
        if (finished && history.autoCleanup() && history.allFinished(part, segments)) {
            history.queueCleanup(part);
        }
        int previousIndex = index;
        AudioLibrary.Part previousPart = part;
        skip(1);
        if (part == previousPart && index == previousIndex && hasOutput()) {
            pause(true);
            if (history.autoCleanup() && history.cleanupPending(previousPart)) {
                closeIfPlaying(previousPart);
                cleanFinishedMedia(this, previousPart);
            } else {
                seek(bounds.start() - segment().start());
                saveProgress();
            }
        }
    }

    static void cleanFinishedMedia(Context context, AudioLibrary.Part part) {
        ListeningHistory history = new ListeningHistory(context);
        if (!history.cleanupPending(part)) {
            return;
        }
        if (!history.autoCleanup()) {
            history.clearCleanup(part);
            return;
        }
        if (active != null && part.equals(active.part) && active.hasOutput()) {
            return;
        }
        TransferService.Status transfer = TransferService.status(part);
        if (transfer != null && transfer.running()) {
            return;
        }
        AudioLibrary library = new AudioLibrary(context);
        try {
            if (history.allFinished(part, AudioLibrary.segments(part, library.analysis(part)))) {
                library.deleteMedia(part);
                TransferService.clearInactiveStatus(part);
            }
            history.clearCleanup(part);
        } catch (IOException | JSONException ignored) {
            // Keep the pending cleanup for another attempt.
        }
    }

    void setMix(boolean value) {
        mix = value;
        preferences.edit().putBoolean("mix", value).apply();
        if (mix) {
            resumeOnFocus = false;
            dropFocus();
        } else if (speaker == null && playing()) {
            resume();
        }
    }

    void setVolume(float value) {
        volume = value;
        preferences.edit().putFloat("volume", value).apply();
        if (player != null) {
            player.setVolume(value, value);
        }
    }

    void setSpeed(float value) {
        speed = value;
        preferences.edit().putFloat("speed", value).apply();
        if (speaker == null && playing()) {
            applySpeed();
        }
        refresh(false);
    }

    private void applySpeed() {
        try {
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(speed));
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            error = "当前设备无法使用这个倍速。";
        }
    }

    boolean mix() { return mix; }
    float volume() { return volume; }
    float speed() { return speed; }
    String error() { return error; }
    AudioLibrary.Part part() { return part; }
    String title() { return title == null ? "" : library.displayName(title); }
    String artwork() { return title == null ? "" : title.cover(); }

    void bookRenamed(String bvid) {
        if (part != null && part.bvid().equals(bvid)) {
            refresh(true);
        }
    }
    int episodeNumber() { return part == null ? 0 : segment().number(); }
    boolean playing() {
        return prepared && (speaker != null ? "PLAYING".equals(speakerStatus.state())
                : player != null && player.isPlaying());
    }
    boolean loading() {
        return (hasOutput() && !prepared) || (speaker != null && (speakerChanging || speakerStarting != 0));
    }
    private boolean hasOutput() { return player != null || speaker != null; }
    int position() { return part == null ? 0 : Math.max(0, absolutePosition() - segment().start()); }
    int sourcePosition() { return absolutePosition(); }

    record CaptionTrack(AudioLibrary.Part part, int start, int end, long version,
                        List<AudioLibrary.Cue> cues, boolean aligning) {}

    private record CaptionKey(AudioLibrary.Part part, AudioLibrary.Segment clip, long version,
                              long audioModified, long audioSize) {}

    private Map<String, Integer> bookNameCounts(AudioLibrary.Part source, List<AudioLibrary.Cue> cues) {
        SharedPreferences saved = getSharedPreferences("caption_names", MODE_PRIVATE);
        String book = source.bvid() + "/";
        String partKey = book + source.cid() + "/";
        Map<String, Integer> current = CaptionNames.learn(cues);
        Map<String, Integer> previous = new HashMap<>();
        Map<String, Integer> totals = new HashMap<>(current);
        saved.getAll().forEach((key, value) -> {
            if (!key.startsWith(book) || !(value instanceof Integer count)) return;
            String name = key.substring(key.lastIndexOf('/') + 1);
            if (key.startsWith(partKey)) previous.put(name, count);
            else totals.merge(name, count, Integer::sum);
        });
        if (!current.equals(previous) && library.hasTitle(source.bvid())) {
            SharedPreferences.Editor update = saved.edit();
            previous.keySet().forEach(name -> update.remove(partKey + name));
            current.forEach((name, count) -> update.putInt(partKey + name, count));
            update.apply();
            main.post(alignedCaptions::evictAll);
        }
        return totals;
    }

    private CaptionNames namesFor(AudioLibrary.Part source, AudioLibrary.Analysis data, EpisodeNames.Catalog titles, Map<String, String> edits) {
        if (indexedAnalysis != data || indexedTitles != titles || !edits.equals(indexedEdits)) {
            captionNames = new CaptionNames();
            if ("本机转写".equals(data.source()) || "B 站 AI".equals(data.source())) {
                if (Build.VERSION.SDK_INT >= 29) {
                    try {
                        Map<String, Integer> totals = bookNameCounts(source, data.cues());
                        captionNames = CaptionNames.infer(titles.names().values(), data.cues(), totals);
                    } catch (RuntimeException unavailable) {
                        // Playback can continue if the platform lacks a transliterator.
                    }
                }
                captionNames.addBookNames(source.bvid());
                if (library.hasTitle(source.bvid())) {
                    new CaptionNameStore(this, source.bvid()).remember(source.cid(), captionNames.automatic());
                }
                captionNames.applyEdits(edits);
            }
            indexedEdits = edits;
            indexedAnalysis = data;
            indexedTitles = titles;
        }
        return captionNames;
    }

    CaptionTrack captionTrack() {
        if (part == null) {
            return null;
        }
        if (captionTrack == null || captionCatalogVersion != AudioLibrary.catalogVersion()
                || !captionTrack.part().equals(part)) {
            EpisodeNames.Catalog titles = library.episodeNames(part.bvid());
            Map<String, String> edits = new CaptionNameStore(this, part.bvid()).edits();
            long version = new ReaderNovel(this, part.bvid()).version();
            if (version != novelVersion || titles != captionTitles || !edits.equals(captionEdits)) {
                novelVersion = version;
                captionEdits = edits;
                captionTitles = titles;
                alignedCaptions.evictAll();
                captionTrack = null;
            }
        }
        reloadCaptions();
        AudioLibrary.Segment clip = segment();
        if (captionTrack == null || !captionTrack.part().equals(part)
                || captionTrack.start() != clip.start() || captionTrack.end() != clip.end()
                || captionTrack.version() != analysisVersion) {
            if (captionWork != null) {
                captionWork.cancel(true);
                captionWork = null;
            }
            long generation = ++captionGeneration;
            if (novelWork != null) novelWork.cancel(true);
            boolean useNovel = novelVersion != 0 && !preview && clip.number() > 0;
            novelStatus = novelVersion == 0 ? "" : useNovel ? "正在匹配原著" : "原著字幕需先分集";
            File audio = library.audio(part);
            CaptionKey key = new CaptionKey(part, clip, analysisVersion, audio.lastModified(), audio.length());
            CaptionTrack cached = alignedCaptions.get(key);
            if (cached != null && !useNovel) {
                captionTrack = cached;
                return cached;
            }
            List<AudioLibrary.Cue> captions = new ArrayList<>();
            if (analysis != null) {
                for (AudioLibrary.Cue cue : analysis.cues()) {
                    if (cue.end() > clip.start() && cue.start() < clip.end()) {
                        captions.add(cue);
                    }
                }
            }
            if (useNovel && captions.isEmpty()) novelStatus = "等待本集时间轴";
            boolean aligning = !captions.isEmpty() && hasOutput();
            List<AudioLibrary.Cue> initialCues = aligning ? Collections.emptyList() : CaptionText.format(captions);
            CaptionTrack initial = new CaptionTrack(part, clip.start(), clip.end(), analysisVersion,
                    initialCues, aligning);
            captionTrack = initial;
            if (aligning) {
                int total = title.parts().stream().mapToInt(AudioLibrary.Part::last).max().orElse(1);
                boolean syncAi = "B 站 AI".equals(analysis.source());
                AudioLibrary.Analysis data = analysis;
                EpisodeNames.Catalog titles = captionTitles;
                Map<String, String> edits = captionEdits;
                captionWork = captionWorker.submit(() -> {
                    CaptionNames names = namesFor(initial.part(), data, titles, edits);
                    Consumer<List<AudioLibrary.Cue>> publish = formatted -> {
                        List<AudioLibrary.Cue> corrected = names.apply(formatted);
                        main.post(() -> {
                            if (captionGeneration == generation && captionTrack != null) {
                                captionTrack = new CaptionTrack(initial.part(), initial.start(), initial.end(),
                                        initial.version(), corrected, false);
                            }
                        });
                    };
                    try {
                        List<AudioLibrary.Cue> result = AudioFiles.formatCaptions(audio, captions, syncAi, publish);
                        CaptionTrack complete = new CaptionTrack(initial.part(), initial.start(), initial.end(),
                                initial.version(), names.apply(result), false);
                        main.post(() -> {
                            if (captionGeneration == generation && captionTrack != null) {
                                captionTrack = complete;
                                if (useNovel) {
                                    loadNovel(generation, complete, result, titles, clip.number(), total);
                                } else {
                                    alignedCaptions.put(key, complete);
                                }
                            }
                        });
                    } catch (IOException ignored) {
                        // A cancelled scan belongs to an episode that is no longer being opened.
                    }
                });
            }
        }
        return captionTrack;
    }

    private void loadNovel(long generation, CaptionTrack fallback, List<AudioLibrary.Cue> spoken,
                           EpisodeNames.Catalog titles, int episode, int total) {
        ReaderNovel novel = new ReaderNovel(this, fallback.part().bvid());
        novelWork = novelWorker.submit(() -> {
            try {
                String body = novel.window(titles.names(), episode, total);
                NovelAlignment.Result result = NovelAlignment.align(spoken, fallback.cues(), body);
                main.post(() -> {
                    if (generation != captionGeneration || captionTrack != fallback || novel.version() != novelVersion) return;
                    if (result.matched() == 0) {
                        novelStatus = "原著未匹配，显示普通字幕";
                    } else {
                        captionTrack = new CaptionTrack(fallback.part(), fallback.start(), fallback.end(),
                                fallback.version(), result.cues(), false);
                        novelStatus = "原著字幕 · " + result.matched() + "/" + spoken.size() + " 条";
                    }
                });
            } catch (IOException | JSONException | RuntimeException unavailable) {
                main.post(() -> {
                    if (generation == captionGeneration && captionTrack == fallback) {
                        novelStatus = "原著暂不可用，显示普通字幕";
                    }
                });
            }
        });
    }

    int duration() {
        if (part == null) {
            return 0;
        }
        int end = segment().end();
        if (prepared && player != null) {
            end = Math.min(end, player.getDuration());
        } else if (speakerStatus != null && speakerStatus.duration() > segment().start()) {
            end = Math.min(end, speakerStatus.duration());
        }
        return Math.max(0, end - segment().start());
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!playing()) {
                return;
            }
            observeListening();
            if (pendingSeek < 0 && !speakerChanging && absolutePosition() >= playbackEnd()) {
                advance();
                return;
            }
            long now = SystemClock.elapsedRealtime();
            prepareSubtitles(now);
            if (now - lastProgressSave >= 15_000) {
                saveProgress();
            }
            if (screenInteractive && now - lastCaptionRefresh >= 700) {
                lastCaptionRefresh = now;
                captionTrack();
                if (metadata != null
                        && !notificationCaption().equals(metadata.getString(MediaMetadata.METADATA_KEY_ARTIST))) {
                    refresh(false);
                }
            }
            int remaining = playbackEnd() - absolutePosition();
            float rate = speaker == null ? Math.max(.5f, speed) : 1f;
            int maxDelay = screenInteractive ? (playerVisible ? 100 : 650) : 1000;
            int delay = Math.max(100, Math.min(maxDelay, (int) (remaining / rate)));
            main.postDelayed(this, delay);
        }
    };

    private void observeListening() {
        if (preview || !prepared || pendingSeek >= 0) {
            return;
        }
        int position = Math.min(segment().end(), absolutePosition());
        if (lastObservation >= 0 && lastObservation <= Math.max(heardThrough, bounds.start()) + LISTENING_GAP_MS
                && position >= lastObservation) {
            heardThrough = Math.max(heardThrough, position);
        }
        lastObservation = position;
    }

    private void reloadCaptions() {
        long catalogVersion = AudioLibrary.catalogVersion();
        if (captionCatalogVersion == catalogVersion) {
            return;
        }
        long version = library.analysisVersion(part);
        if (version != analysisVersion) {
            try {
                analysis = library.analysis(part);
                analysisVersion = version;
                if (skipSettings.automatic() && !preview) {
                    bounds = skipSettings.bounds(segment(), analysis.cues());
                }
            } catch (IOException | JSONException ignored) {
                // Playback continues with the last readable subtitles.
                return;
            }
        }
        captionCatalogVersion = catalogVersion;
    }

    private AudioLibrary.Segment segment() { return segments.get(index); }
    private int absolutePosition() {
        return pendingSeek >= 0 ? pendingSeek : speaker != null ? speakerPosition()
                : prepared ? player.getCurrentPosition() : 0;
    }

    private void saveProgress() {
        if (part != null && prepared && !preview) {
            lastProgressSave = SystemClock.elapsedRealtime();
            savePosition(preferences, new LastPlayed(part.bvid(), part.cid(), absolutePosition()));
            history.save(part, segment(), heardThrough, false);
        }
    }

    static void savePosition(SharedPreferences prefs, LastPlayed position) {
        String book = position.bvid();
        SharedPreferences.Editor edit = prefs.edit();
        String previous = prefs.getString("last_bvid", null);
        if (previous != null && !previous.equals(book)) {
            // Preserve the global bookmark from installations without per-book bookmarks.
            edit.putLong(previous + ".last_cid", prefs.getLong("last_cid", 0));
        }
        edit.putString("last_bvid", book).putLong("last_cid", position.cid())
                .putLong(book + ".last_cid", position.cid())
                .putInt(positionKey(book, position.cid()), position.position()).apply();
    }

    static LastPlayed lastForBook(SharedPreferences prefs, AudioLibrary.Title book, AudioLibrary library) {
        String id = book.bvid();
        long cid = prefs.getLong(id + ".last_cid", 0);
        if (cid == 0 && id.equals(prefs.getString("last_bvid", null))) {
            cid = prefs.getLong("last_cid", 0);
        }
        // Older versions stored offsets without timestamps. Prefer the furthest available part.
        if (cid == 0) {
            for (int i = book.parts().size() - 1; i >= 0; i--) {
                AudioLibrary.Part item = book.parts().get(i);
                if (prefs.contains(positionKey(id, item.cid())) && library.audio(item).isFile()) {
                    cid = item.cid();
                    break;
                }
            }
        }
        return cid == 0 ? null : new LastPlayed(id, cid, prefs.getInt(positionKey(id, cid), 0));
    }

    static LastPlayed last(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("playback", MODE_PRIVATE);
        String bvid = prefs.getString("last_bvid", null);
        long cid = prefs.getLong("last_cid", 0);
        return bvid == null ? null : new LastPlayed(bvid, cid, prefs.getInt(positionKey(bvid, cid), 0));
    }

    private static String positionKey(String bvid, long cid) {
        return bvid + "." + cid;
    }

    private static int indexAt(List<AudioLibrary.Segment> segments, int position) {
        for (int at = 0; at < segments.size(); at++) {
            if (position < segments.get(at).end()) {
                return at;
            }
        }
        return 0;
    }

    private String notificationTitle() {
        if (part == null) {
            return getString(R.string.app_name);
        }
        String book = title();
        int number = episodeNumber();
        EpisodeNames.Catalog names = library.episodeNames(part.bvid());
        String episode = number == 0 ? part.label() : names.label(number);
        if (names.names().containsKey(number)) {
            return book.isEmpty() ? episode : episode + " · " + book;
        }
        return book.isEmpty() ? episode : book + " · " + episode;
    }

    private String notificationCaption() {
        if (!screenInteractive || !prepared || preview || captionTrack == null || captionTrack.cues().isEmpty()) {
            return "";
        }
        int time = absolutePosition();
        List<AudioLibrary.Cue> cues = captionTrack.cues();
        AudioLibrary.Cue cue = cues.get(CaptionText.closestCue(cues, time));
        return time >= cue.start() && time < (long) cue.end() + 350 ? cue.text() : "";
    }

    private void refresh(boolean notify) {
        if (screenInteractive && prepared && !preview && captionTrack == null) {
            captionTrack();
        }
        String label = notificationTitle();
        String caption = notificationCaption();
        boolean titleChanged = metadata == null || !label.equals(metadata.getString(MediaMetadata.METADATA_KEY_TITLE));
        boolean captionChanged = metadata == null
                || !caption.equals(metadata.getString(MediaMetadata.METADATA_KEY_ARTIST));
        int length = duration();
        if (titleChanged || captionChanged
                || length != metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
                || cover != metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)) {
            metadata = new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, label)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, caption)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, label)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, caption)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, length)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover).build();
            session.setMetadata(metadata);
        }
        session.setPlaybackState(new PlaybackState.Builder().setActions(
                PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(loading() ? PlaybackState.STATE_BUFFERING
                                : playing() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        position(), playing() ? (speaker == null ? speed : 1f) : 0).build());
        if (screenInteractive && (notify || (prepared && (captionChanged || titleChanged)))) {
            notifications.notify(NOTIFICATION, notification());
        }
    }

    private Notification notification() {
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(notificationTitle())
                .setContentText(notificationCaption()).setSubText(speakerName())
                .setLargeIcon(cover).setContentIntent(openApp())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_previous),
                        "上一集", command(PREVIOUS, 1)).build())
                .addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,
                        wantsPlay ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                        wantsPlay ? "暂停" : "播放", command(TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(
                        this, android.R.drawable.ic_media_next), "下一集", command(NEXT, 3)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2)).build();
    }

    private PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent command(String action, int request) {
        return PendingIntent.getService(this, request, new Intent(this, PlaybackService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void fail(String message) {
        error = message;
        wantsPlay = false;
        dropFocus();
        detachSpeaker();
        releasePlayer();
        stopForeground(STOP_FOREGROUND_REMOVE);
        refresh(false);
    }

    private void releasePlayer() {
        main.removeCallbacks(tick);
        if (novelWork != null) novelWork.cancel(true);
        if (captionWork != null) {
            captionWork.cancel(true);
            captionWork = null;
        }
        captionTrack = null;
        prepared = false;
        pendingSeek = SEEK_NONE;
        if (player != null) {
            player.release();
            player = null;
        }
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override
    public void onDestroy() {
        AudioLibrary.Part previous = part;
        saveProgress();
        dropFocus();
        detachSpeaker();
        releasePlayer();
        captionWorker.shutdownNow();
        novelWorker.shutdownNow();
        speakerWorker.shutdown();
        unregisterReceiver(playbackEvents);
        session.release();
        if (active == this) {
            wanted = Collections.emptyList();
            active = null;
        }
        if (previous != null) {
            cleanFinishedMedia(this, previous);
        }
        super.onDestroy();
    }
}
