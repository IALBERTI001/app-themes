package com.drakkar.readaloud;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reads the open book out loud with Android's own text-to-speech.
 * Runs as a media service, so reading keeps going with the screen off.
 */
public class SpeechService extends Service implements TextToSpeech.OnInitListener {

    public static final String ACT_FG = "fg", ACT_TOGGLE = "toggle", ACT_BACK = "back", ACT_FWD = "fwd", ACT_CLOSE = "close";
    static final String CHANNEL = "reading";
    static final int NOTE_ID = 42;
    static final int CHUNK = 260;

    public class Local extends Binder { public SpeechService get() { return SpeechService.this; } }
    final Local binder = new Local();

    final Handler h = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;
    TextToSpeech tts;
    AudioManager audio;
    AudioFocusRequest focusReq;
    MediaSession session;
    PowerManager.WakeLock wake;

    // ---- state the screen reads ----
    public volatile int engine = 0;        // 0 starting, 1 ready, -1 no voice engine
    public Library.Text book;
    public int cur = 0, curChunk = 0;
    public boolean playing = false;
    public String message = null;           // short status, e.g. "THE END"
    public int messageLevel = 0;            // 0 ok, 1 watch (amber), 2 bad (red)
    public float rate = 1.0f, pitch = 1.0f;
    public int sleepMode = 0;               // 0 off, minutes, or -1 = end of chapter
    public long sleepAt = 0;
    public int changes = 0;                 // goes up whenever something the screen shows changes

    int gen = 0, queuedTo = -1, stopAfter = -1, sleepCh = -1, errs = 0;
    long lastActivity = 0;
    boolean fg = false;

    // =====================================================================
    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("reader", MODE_PRIVATE);
        rate = prefs.getFloat("rate", 1.0f);
        pitch = prefs.getFloat("pitch", 1.0f);
        sleepMode = prefs.getInt("sleep", 0);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        tts = new TextToSpeech(getApplicationContext(), this);
        setupSession();
        String last = prefs.getString("last", null);
        if (last != null) open(last);
        h.postDelayed(watchdog, 1000);
    }

    @Override public IBinder onBind(Intent i) { return binder; }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        String a = i == null ? null : i.getAction();
        // Started with startForegroundService: Android wants startForeground right away.
        goForeground();
        if (ACT_TOGGLE.equals(a)) { if (playing) pause(null); else play(); }
        else if (ACT_BACK.equals(a)) back();
        else if (ACT_FWD.equals(a)) forward();
        else if (ACT_CLOSE.equals(a)) { pause(null); stopForeground(STOP_FOREGROUND_REMOVE); fg = false; stopSelf(); return START_NOT_STICKY; }
        if (!playing) leaveForeground();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        savePos();
        if (tts != null) { tts.stop(); tts.shutdown(); }
        if (session != null) session.release();
        releaseWake();
        super.onDestroy();
    }

    // =====================================================================
    // voice engine
    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS) { engine = -1; changes++; return; }
        tts.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { h.post(() -> started(id)); }
            @Override public void onDone(String id) { h.post(() -> done(id)); }
            @Override public void onError(String id) { h.post(() -> failed(id)); }
            @Override public void onError(String id, int code) { h.post(() -> failed(id)); }
            @Override public void onRangeStart(String id, int s, int e, int f) { lastActivity = System.currentTimeMillis(); }
        });
        Voice v = chosenVoice();
        if (v != null) { try { tts.setVoice(v); } catch (Exception ignored) { } }
        engine = 1;
        changes++;
    }

    /** Voices that are installed on the tablet. English first, offline first. */
    public List<Voice> voices() {
        List<Voice> out = new ArrayList<>();
        if (engine != 1) return out;
        Set<Voice> all;
        try { all = tts.getVoices(); } catch (Exception e) { return out; }
        if (all == null) return out;
        for (Voice v : all) {
            Set<String> f = v.getFeatures();
            if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
            out.add(v);
        }
        Collections.sort(out, (a, b) -> {
            int ea = a.getLocale().getLanguage().equals("en") ? 0 : 1, eb = b.getLocale().getLanguage().equals("en") ? 0 : 1;
            if (ea != eb) return ea - eb;
            int ua = a.getLocale().getCountry().equals("US") ? 0 : 1, ub = b.getLocale().getCountry().equals("US") ? 0 : 1;
            if (ua != ub) return ua - ub;
            int na = a.isNetworkConnectionRequired() ? 1 : 0, nb = b.isNetworkConnectionRequired() ? 1 : 0;
            if (na != nb) return na - nb;
            return a.getName().compareTo(b.getName());
        });
        return out;
    }

    public Voice chosenVoice() {
        if (tts == null) return null;
        String want = prefs.getString("voice", null);
        try {
            Set<Voice> all = tts.getVoices();
            if (all != null && want != null) for (Voice v : all) if (v.getName().equals(want)) return v;
            return tts.getVoice() != null ? tts.getVoice() : tts.getDefaultVoice();
        } catch (Exception e) { return null; }
    }

    public void setVoice(Voice v) {
        prefs.edit().putString("voice", v.getName()).apply();
        try { tts.setVoice(v); } catch (Exception ignored) { }
        if (playing) speakFrom(cur, curChunk);
        changes++;
    }

    public void testVoice() {
        if (engine != 1 || playing) return;
        applyVoice();
        tts.speak("Hello Drakkar. This is how I sound at " + String.format(Locale.US, "%.1f", rate) + " speed.",
                TextToSpeech.QUEUE_FLUSH, null, "test");
    }

    void applyVoice() {
        tts.setSpeechRate(rate);
        tts.setPitch(pitch);
        Voice v = chosenVoice();
        if (v != null) { try { if (!v.equals(tts.getVoice())) tts.setVoice(v); } catch (Exception ignored) { } }
    }

    // =====================================================================
    // book
    public boolean open(String id) {
        Library.Text t = Library.load(this, id);
        if (t == null) return false;
        if (playing) pause(null);
        savePos();
        book = t;
        cur = Math.max(0, Math.min(prefs.getInt("pos_" + id, 0), t.paras.length - 1));
        curChunk = prefs.getInt("chunk_" + id, 0);
        prefs.edit().putString("last", id).apply();
        message = null;
        updateSession();
        changes++;
        return true;
    }

    public void close(String id) {
        if (book != null && book.id.equals(id)) {
            pause(null);
            book = null;
            prefs.edit().remove("last").apply();
            changes++;
        }
    }

    void savePos() {
        if (book == null) return;
        prefs.edit().putInt("pos_" + book.id, cur).putInt("chunk_" + book.id, curChunk)
                .putLong("at_" + book.id, System.currentTimeMillis()).apply();
    }

    // =====================================================================
    // controls
    public void play() {
        if (book == null) { say("OPEN A BOOK FIRST", 1); return; }
        if (engine != 1) { say(engine < 0 ? "NO VOICE ENGINE" : "VOICE ENGINE STARTING...", engine < 0 ? 2 : 1); return; }
        if (cur >= book.paras.length - 1 && curChunk > 0) { cur = 0; curChunk = 0; }
        playing = true;
        errs = 0;
        message = null;
        requestFocus();
        holdWake();
        startService(); // become a foreground "now playing" service
        if (sleepMode > 0) sleepAt = System.currentTimeMillis() + sleepMode * 60000L; else sleepAt = 0;
        sleepCh = sleepMode == -1 ? book.chapterOf(cur) : -1;
        speakFrom(cur, curChunk);
        updateSession();
        changes++;
    }

    public void pause(String why) {
        boolean was = playing;
        playing = false;
        gen++;
        if (tts != null) tts.stop();
        savePos();
        releaseWake();
        abandonFocus();
        if (why != null) say(why, 1);
        if (was) { leaveForeground(); updateSession(); }
        changes++;
    }

    public void toggle() { if (playing) pause(null); else play(); }

    public void jump(int i) {
        if (book == null) return;
        cur = Math.max(0, Math.min(i, book.paras.length - 1));
        curChunk = 0;
        if (playing) {
            sleepCh = sleepMode == -1 ? book.chapterOf(cur) : -1;
            speakFrom(cur, 0);
        }
        savePos();
        changes++;
    }

    public void back() {
        if (book == null) return;
        // mid-paragraph: restart it; at its start: go to the one before
        jump(curChunk > 0 ? cur : cur - 1);
    }

    public void forward() { if (book != null) jump(cur + 1); }

    public void setRate(float r) {
        rate = Math.round(Math.max(0.5f, Math.min(2.5f, r)) * 10f) / 10f;
        prefs.edit().putFloat("rate", rate).apply();
        if (playing) speakFrom(cur, curChunk);
        changes++;
    }

    public void setPitch(float p) {
        pitch = Math.round(Math.max(0.5f, Math.min(2.0f, p)) * 10f) / 10f;
        prefs.edit().putFloat("pitch", pitch).apply();
        if (playing) speakFrom(cur, curChunk);
        changes++;
    }

    public void setSleep(int m) {
        sleepMode = m;
        prefs.edit().putInt("sleep", m).apply();
        sleepAt = m > 0 && playing ? System.currentTimeMillis() + m * 60000L : 0;
        sleepCh = m == -1 && book != null ? book.chapterOf(cur) : -1;
        changes++;
    }

    void say(String m, int level) { message = m; messageLevel = level; changes++; }

    // =====================================================================
    // speaking: the current paragraph plus the next one are queued, so there is no gap.
    void speakFrom(int p, int chunk) {
        gen++;
        tts.stop();
        applyVoice();
        queuedTo = p;
        stopAfter = -1;
        lastActivity = System.currentTimeMillis();
        enqueue(p, chunk, true);
    }

    void enqueue(int p, int fromChunk, boolean flush) {
        String say = DocParser.spoken(book.paras[p]);
        if (say.isEmpty()) {
            // Only a prompt sign on this line: a short pause, then the next paragraph.
            tts.playSilentUtterance(250, flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, gen + ":" + p + ":0:1");
            return;
        }
        List<String> cs = DocParser.chunks(say, CHUNK);
        if (cs.isEmpty()) cs.add(say);
        if (fromChunk >= cs.size()) fromChunk = 0;
        for (int c = fromChunk; c < cs.size(); c++) {
            String id = gen + ":" + p + ":" + c + ":" + (c == cs.size() - 1 ? 1 : 0);
            Bundle params = new Bundle();
            tts.speak(cs.get(c), flush && c == fromChunk ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, params, id);
        }
    }

    static int[] parse(String id) {
        try {
            String[] s = id.split(":");
            return new int[]{Integer.parseInt(s[0]), Integer.parseInt(s[1]), Integer.parseInt(s[2]), Integer.parseInt(s[3])};
        } catch (Exception e) { return null; }
    }

    void started(String id) {
        int[] u = parse(id);
        if (u == null || u[0] != gen || !playing || book == null) return;
        lastActivity = System.currentTimeMillis();
        errs = 0;
        boolean newPara = u[1] != cur;
        cur = u[1];
        curChunk = u[2];
        if (newPara) { savePos(); updateSession(); }
        // queue the next paragraph as soon as the last queued one starts
        if (u[1] == queuedTo && queuedTo + 1 < book.paras.length && stopAfter < 0) {
            int next = queuedTo + 1;
            if (sleepMode == -1 && sleepCh >= 0 && book.chapterOf(next) != sleepCh) stopAfter = queuedTo;
            else { queuedTo = next; enqueue(next, 0, false); }
        }
        changes++;
    }

    void done(String id) {
        int[] u = parse(id);
        if (u == null || u[0] != gen || !playing || book == null) return;
        lastActivity = System.currentTimeMillis();
        if (u[3] != 1) return; // not the end of a paragraph
        if (u[1] >= book.paras.length - 1) {
            cur = book.paras.length - 1; curChunk = 0;
            pause(null);
            say("THE END", 0);
        } else if (u[1] == stopAfter) {
            cur = u[1] + 1; curChunk = 0;
            pause("STOPPED: END OF CHAPTER");
        }
    }

    void failed(String id) {
        int[] u = parse(id);
        if (u == null || u[0] != gen || !playing) return;
        errs++;
        if (errs >= 3) { pause(null); say("VOICE ERROR - TAP PLAY", 2); return; }
        final int g = gen;
        h.postDelayed(() -> { if (g == gen && playing) speakFrom(cur, curChunk); }, 500);
    }

    /** Every second: sleep timer, and restart the voice if it went quiet by itself. */
    final Runnable watchdog = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            if (playing) {
                if (sleepAt > 0 && now > sleepAt) pause("STOPPED: SLEEP TIMER");
                else if (engine == 1 && !tts.isSpeaking() && now - lastActivity > 8000) speakFrom(cur, curChunk);
            }
            h.postDelayed(this, 1000);
        }
    };

    // =====================================================================
    // audio focus: pause for calls and other sound
    final AudioManager.OnAudioFocusChangeListener focus = change -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (playing) pause("PAUSED: OTHER SOUND");
        }
    };

    void requestFocus() {
        focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(focus, h)
                .setWillPauseWhenDucked(false)
                .build();
        audio.requestAudioFocus(focusReq);
    }

    void abandonFocus() { if (focusReq != null) { audio.abandonAudioFocusRequest(focusReq); focusReq = null; } }

    void holdWake() {
        if (wake == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "readaloud:reading");
            wake.setReferenceCounted(false);
        }
        wake.acquire(6 * 60 * 60 * 1000L);
    }

    void releaseWake() { if (wake != null && wake.isHeld()) wake.release(); }

    // =====================================================================
    // media session (headphone buttons, lock screen) + notification
    void setupSession() {
        session = new MediaSession(this, "ReadAloud");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(null); }
            @Override public void onStop() { pause(null); }
            @Override public void onSkipToNext() { forward(); }
            @Override public void onSkipToPrevious() { back(); }
        });
        updateSession();
    }

    void updateSession() {
        if (session == null) return;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, cur, rate)
                .build());
        session.setActive(playing);
        if (fg) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.notify(NOTE_ID, note());
        }
    }

    void startService() {
        Intent i = new Intent(this, SpeechService.class).setAction(ACT_FG);
        try { startForegroundService(i); } catch (Exception e) { goForeground(); }
    }

    void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Reading aloud", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(NOTE_ID, note());
            fg = true;
        } catch (Exception e) {
            fg = false;
        }
    }

    void leaveForeground() {
        if (!fg) return;
        stopForeground(STOP_FOREGROUND_DETACH); // keep the card with its PLAY button
        fg = false;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NOTE_ID, note());
    }

    PendingIntent act(String a, int code) {
        Intent i = new Intent(this, SpeechService.class).setAction(a);
        return PendingIntent.getForegroundService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    Notification.Action action(int icon, String label, PendingIntent pi) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build();
    }

    Notification note() {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String title = book == null ? "Read Aloud" : book.name;
        String text = book == null ? "" : (playing ? "Reading " : "Paused ") + (cur + 1) + " / " + book.paras.length
                + (book.chapterOf(cur) >= 0 ? "  ·  Ch " + (book.chapterOf(cur) + 1) : "");
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openPi)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(0xFF33FF66)
                .addAction(action(android.R.drawable.ic_media_previous, "Back", act(ACT_BACK, 1)))
                .addAction(action(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Pause" : "Play", act(ACT_TOGGLE, 2)))
                .addAction(action(android.R.drawable.ic_media_next, "Forward", act(ACT_FWD, 3)))
                .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Close", act(ACT_CLOSE, 4)));
        if (session != null) b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }
}
