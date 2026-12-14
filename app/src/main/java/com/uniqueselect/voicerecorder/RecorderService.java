package com.uniqueselect.voicerecorder;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.PlaybackParams;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class RecorderService extends Service {
    private static final String CHANNEL_ID = "unique_select_voice_recorder";
    private static final int NOTIFICATION_ID = 7301;

    private static final String ACTION_REC_TOGGLE = "com.uniqueselect.voicerecorder.REC_TOGGLE";
    private static final String ACTION_REC_STOP = "com.uniqueselect.voicerecorder.REC_STOP";
    private static final String ACTION_PLAY_TOGGLE = "com.uniqueselect.voicerecorder.PLAY_TOGGLE";
    private static final String ACTION_PLAY_STOP = "com.uniqueselect.voicerecorder.PLAY_STOP";

    public interface StateListener {
        void onStateUpdate(String stateJson);
        void onRecordingSaved(String itemJson);
        void onToast(String message);
    }

    public final class LocalBinder extends Binder {
        RecorderService getService() { return RecorderService.this; }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private StateListener listener;

    private PowerManager.WakeLock wakeLock;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;

    // Recording state
    private String recState = "IDLE"; // IDLE, RECORDING, PAUSED
    private String recTitle = "";
    private String recFormat = "m4a";
    private int recSampleRate = 48000;
    private int recBitrate = 128000;
    private int recChannels = 1;
    private String recSource = "mic";
    private long recAccumulatedMs = 0L;
    private long recSegmentStartMs = 0L;
    private int liveLevel = 0;
    private int liveDb = -60;
    private final List<Integer> levelHistory = new ArrayList<>();
    private final List<JSONObject> liveBookmarks = new ArrayList<>();
    private long lastNotifSecond = -1L;

    // MediaRecorder / AudioRecord handles
    private MediaRecorder mediaRecorder;
    private final List<File> m4aParts = new ArrayList<>();
    private File currentRecFile;

    private AudioRecord wavAudioRecord;
    private Thread wavThread;
    private volatile boolean wavCapturing = false;
    private long wavPcmBytes = 0L;
    private volatile int wavPeakSample = 0;

    // Playback state
    private MediaPlayer player;
    private String playState = "IDLE"; // IDLE, PLAYING, PAUSED
    private String playId = "";
    private String playTitle = "";
    private long playDurationMs = 0L;
    private long playPositionMs = 0L;
    private float playSpeed = 1.0f;

    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int focusChange) {
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                if ("PLAYING".equals(playState)) {
                    pausePlayback();
                }
            }
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            boolean needTick = false;
            if ("RECORDING".equals(recState)) {
                needTick = true;
                sampleMeter();
                long elapsedSec = getRecElapsedMs() / 1000L;
                if (elapsedSec != lastNotifSecond) {
                    lastNotifSecond = elapsedSec;
                    updateNotification(true);
                }
            }
            if ("PLAYING".equals(playState) && player != null) {
                needTick = true;
                try {
                    if (player.isPlaying()) {
                        playPositionMs = player.getCurrentPosition();
                    }
                } catch (Exception ignored) {}
            }
            emitState();
            if (needTick) {
                handler.postDelayed(this, 65);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            createNotificationChannel();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_REC_TOGGLE.equals(action)) {
            if ("RECORDING".equals(recState)) pauseRecording();
            else if ("PAUSED".equals(recState)) resumeRecording();
        } else if (ACTION_REC_STOP.equals(action)) {
            stopAndSaveRecording();
        } else if (ACTION_PLAY_TOGGLE.equals(action)) {
            if ("PLAYING".equals(playState)) pausePlayback();
            else if ("PAUSED".equals(playState)) resumePlayback();
        } else if (ACTION_PLAY_STOP.equals(action)) {
            stopPlayback();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(ticker);
        cleanupRecordingSilently();
        stopPlaybackInternal();
        releaseWakeLock();
        super.onDestroy();
    }

    public void setStateListener(StateListener l) {
        this.listener = l;
        emitState();
    }

    public String getStateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("recState", recState);
            o.put("recTitle", recTitle);
            o.put("recFormat", recFormat);
            o.put("recSampleRate", recSampleRate);
            o.put("recBitrate", recBitrate);
            o.put("recChannels", recChannels);
            o.put("recElapsedMs", getRecElapsedMs());
            o.put("liveLevel", liveLevel);
            o.put("liveDb", liveDb);
            o.put("canPause", canPauseCurrentRecording());
            JSONArray bmArr = new JSONArray();
            for (JSONObject b : liveBookmarks) bmArr.put(b);
            o.put("liveBookmarks", bmArr);

            JSONArray waveArr = new JSONArray();
            int start = Math.max(0, levelHistory.size() - 42);
            for (int i = start; i < levelHistory.size(); i++) {
                waveArr.put(levelHistory.get(i));
            }
            o.put("liveWave", waveArr);

            o.put("playState", playState);
            o.put("playId", playId);
            o.put("playTitle", playTitle);
            o.put("playDurationMs", playDurationMs);
            o.put("playPositionMs", getCurrentPlayPositionMs());
            o.put("playSpeed", playSpeed);
            o.put("speedSupported", Build.VERSION.SDK_INT >= 23);
        } catch (Exception ignored) {}
        return o.toString();
    }

    private boolean canPauseCurrentRecording() {
        if ("wav".equals(recFormat) || "m4a".equals(recFormat)) return true;
        return Build.VERSION.SDK_INT >= 24;
    }

    public synchronized boolean startRecording(String customTitle) {
        if (!"IDLE".equals(recState)) return false;
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            emitToast("Microphone permission is required to record.");
            return false;
        }
        stopPlaybackInternal();

        JSONObject cfg = RecorderStore.getSettings(this);
        recFormat = cfg.optString("format", "m4a");
        recSampleRate = cfg.optInt("sampleRate", 48000);
        recBitrate = cfg.optInt("bitrate", 128000);
        recChannels = cfg.optInt("channels", 1);
        recSource = cfg.optString("source", "mic");
        recTitle = customTitle == null ? "" : customTitle.trim();

        recAccumulatedMs = 0L;
        recSegmentStartMs = 0L;
        liveLevel = 0;
        liveDb = -60;
        lastNotifSecond = -1L;
        levelHistory.clear();
        liveBookmarks.clear();
        m4aParts.clear();
        wavPcmBytes = 0L;

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        boolean started;
        if ("wav".equals(recFormat)) {
            currentRecFile = new File(RecorderStore.getRecordingsDir(this), "VR_" + stamp + ".wav");
            started = startWavCapture(false);
        } else if ("3gp".equals(recFormat)) {
            currentRecFile = new File(RecorderStore.getRecordingsDir(this), "VR_" + stamp + ".3gp");
            started = startMediaRecorderSegment(currentRecFile, "3gp");
        } else {
            recFormat = "m4a";
            currentRecFile = new File(RecorderStore.getRecordingsDir(this), "VR_" + stamp + ".m4a");
            File target = (Build.VERSION.SDK_INT >= 24)
                    ? currentRecFile
                    : new File(RecorderStore.getTempDir(this), "part_0_" + stamp + ".m4a");
            started = startMediaRecorderSegment(target, "m4a");
            if (started && Build.VERSION.SDK_INT < 24) {
                m4aParts.add(target);
            }
        }

        if (!started) {
            cleanupRecordingSilently();
            emitToast("Could not access device microphone.");
            return false;
        }

        recState = "RECORDING";
        recSegmentStartMs = SystemClock.elapsedRealtime();
        acquireWakeLock();
        startAsForeground(true);
        handler.removeCallbacks(ticker);
        handler.post(ticker);
        emitState();
        return true;
    }

    public synchronized void pauseRecording() {
        if (!"RECORDING".equals(recState)) return;
        if (!canPauseCurrentRecording()) {
            emitToast("Pause for 3GP requires Android 7+; use M4A or WAV.");
            return;
        }

        recAccumulatedMs += Math.max(0L, SystemClock.elapsedRealtime() - recSegmentStartMs);
        recSegmentStartMs = 0L;

        if ("wav".equals(recFormat)) {
            stopWavCapture();
        } else if (Build.VERSION.SDK_INT >= 24 && mediaRecorder != null) {
            try {
                mediaRecorder.pause();
            } catch (Exception e) {
                emitToast("Could not pause recording.");
                return;
            }
        } else if ("m4a".equals(recFormat)) {
            stopMediaRecorderInstance();
        }

        recState = "PAUSED";
        liveLevel = 0;
        liveDb = -60;
        releaseWakeLock();
        updateNotification(true);
        handler.removeCallbacks(ticker);
        emitState();
    }

    public synchronized void resumeRecording() {
        if (!"PAUSED".equals(recState)) return;

        boolean ok;
        if ("wav".equals(recFormat)) {
            ok = startWavCapture(true);
        } else if (Build.VERSION.SDK_INT >= 24 && mediaRecorder != null) {
            try {
                mediaRecorder.resume();
                ok = true;
            } catch (Exception e) {
                ok = false;
            }
        } else if ("m4a".equals(recFormat)) {
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File part = new File(RecorderStore.getTempDir(this), "part_" + m4aParts.size() + "_" + stamp + ".m4a");
            ok = startMediaRecorderSegment(part, "m4a");
            if (ok) m4aParts.add(part);
        } else {
            ok = false;
        }

        if (!ok) {
            emitToast("Could not resume recording.");
            return;
        }

        recState = "RECORDING";
        recSegmentStartMs = SystemClock.elapsedRealtime();
        acquireWakeLock();
        updateNotification(true);
        handler.removeCallbacks(ticker);
        handler.post(ticker);
        emitState();
    }

    public synchronized void addLiveBookmark(String customLabel) {
        if ("IDLE".equals(recState)) return;
        long ms = getRecElapsedMs();
        try {
            JSONObject m = new JSONObject();
            m.put("id", "bm_" + System.currentTimeMillis() + "_" + liveBookmarks.size());
            m.put("timeMs", ms);
            String label = (customLabel == null || customLabel.trim().isEmpty())
                    ? ("Mark " + (liveBookmarks.size() + 1))
                    : customLabel.trim();
            m.put("label", label);
            liveBookmarks.add(m);
            emitState();
        } catch (Exception ignored) {}
    }

    public synchronized void discardRecording() {
        if ("IDLE".equals(recState)) return;
        handler.removeCallbacks(ticker);
        cleanupRecordingSilently();
        recState = "IDLE";
        recAccumulatedMs = 0L;
        recSegmentStartMs = 0L;
        liveLevel = 0;
        liveDb = -60;
        levelHistory.clear();
        liveBookmarks.clear();
        releaseWakeLock();
        stopForegroundCompat();
        emitState();
        emitToast("Recording discarded.");
    }

    public synchronized JSONObject stopAndSaveRecording() {
        if ("IDLE".equals(recState)) return null;
        handler.removeCallbacks(ticker);

        if ("RECORDING".equals(recState)) {
            recAccumulatedMs += Math.max(0L, SystemClock.elapsedRealtime() - recSegmentStartMs);
        }
        long totalMs = Math.max(300L, recAccumulatedMs);

        if ("wav".equals(recFormat)) {
            stopWavCapture();
            try {
                AudioProcessor.writeWavHeader(currentRecFile, recSampleRate, recChannels, 16, wavPcmBytes);
            } catch (Exception ignored) {}
        } else {
            stopMediaRecorderInstance();
            if ("m4a".equals(recFormat) && Build.VERSION.SDK_INT < 24 && !m4aParts.isEmpty()) {
                AudioProcessor.mergeM4aSegments(m4aParts, currentRecFile);
                for (File p : m4aParts) {
                    if (p.exists()) p.delete();
                }
                m4aParts.clear();
            }
        }

        recState = "IDLE";
        recAccumulatedMs = 0L;
        recSegmentStartMs = 0L;
        liveLevel = 0;
        liveDb = -60;
        releaseWakeLock();
        stopForegroundCompat();

        JSONObject saved = null;
        if (currentRecFile != null && currentRecFile.exists() && currentRecFile.length() > 64) {
            JSONArray bmArr = new JSONArray();
            for (JSONObject b : liveBookmarks) bmArr.put(b);
            JSONArray peaksArr = downsamplePeaks(levelHistory, 48);
            saved = RecorderStore.addRecording(
                    this, currentRecFile, recTitle, recFormat,
                    recSampleRate, recBitrate, recChannels, totalMs, bmArr, peaksArr
            );
            JSONObject cfg = RecorderStore.getSettings(this);
            if (cfg.optBoolean("autoExport", false) && saved != null) {
                RecorderStore.exportToDeviceStorage(this, saved.optString("id"));
            }
        } else if (currentRecFile != null && currentRecFile.exists()) {
            currentRecFile.delete();
        }

        currentRecFile = null;
        levelHistory.clear();
        liveBookmarks.clear();
        emitState();
        if (saved != null && listener != null) {
            listener.onRecordingSaved(saved.toString());
        }
        return saved;
    }

    // ---------------- Playback ----------------

    public synchronized void playRecording(String id, long seekMs) {
        if (!"IDLE".equals(recState)) {
            emitToast("Finish or pause recording first.");
            return;
        }
        File file = RecorderStore.getFileForId(this, id);
        JSONObject meta = RecorderStore.findById(this, id);
        if (file == null || meta == null) {
            emitToast("Audio file not found.");
            return;
        }

        if (id.equals(playId) && player != null && "PAUSED".equals(playState)) {
            if (seekMs >= 0) {
                try { player.seekTo((int) seekMs); } catch (Exception ignored) {}
            }
            resumePlayback();
            return;
        }

        stopPlaybackInternal();
        if (!requestAudioFocus()) {
            emitToast("Audio focus unavailable.");
            return;
        }

        try {
            player = new MediaPlayer();
            if (Build.VERSION.SDK_INT >= 21) {
                player.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
            } else {
                player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            }
            player.setDataSource(file.getAbsolutePath());
            player.prepare();
            if (Build.VERSION.SDK_INT >= 23 && Math.abs(playSpeed - 1.0f) > 0.01f) {
                applySpeedToPlayer(playSpeed);
            }
            if (seekMs > 0 && seekMs < player.getDuration()) {
                player.seekTo((int) seekMs);
            }
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    playState = "IDLE";
                    playPositionMs = 0L;
                    handler.removeCallbacks(ticker);
                    abandonAudioFocus();
                    stopForegroundCompat();
                    emitState();
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    stopPlaybackInternal();
                    emitToast("Could not play this audio file.");
                    emitState();
                    return true;
                }
            });
            player.start();
            playId = id;
            playTitle = meta.optString("title", "Recording");
            playDurationMs = Math.max(1L, player.getDuration());
            playPositionMs = player.getCurrentPosition();
            playState = "PLAYING";
            startAsForeground(false);
            handler.removeCallbacks(ticker);
            handler.post(ticker);
            emitState();
        } catch (Exception e) {
            stopPlaybackInternal();
            emitToast("Playback unsupported for this file.");
            emitState();
        }
    }

    public synchronized void pausePlayback() {
        if (player == null || !"PLAYING".equals(playState)) return;
        try {
            playPositionMs = player.getCurrentPosition();
            player.pause();
            playState = "PAUSED";
            handler.removeCallbacks(ticker);
            updateNotification(false);
            emitState();
        } catch (Exception ignored) {}
    }

    public synchronized void resumePlayback() {
        if (player == null || !"PAUSED".equals(playState)) return;
        if (!requestAudioFocus()) return;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                applySpeedToPlayer(playSpeed);
            }
            player.start();
            playState = "PLAYING";
            startAsForeground(false);
            handler.removeCallbacks(ticker);
            handler.post(ticker);
            emitState();
        } catch (Exception ignored) {}
    }

    public synchronized void seekPlayback(long posMs) {
        if (player == null || "IDLE".equals(playState)) return;
        try {
            long clamped = Math.max(0L, Math.min(posMs, playDurationMs));
            player.seekTo((int) clamped);
            playPositionMs = clamped;
            emitState();
        } catch (Exception ignored) {}
    }

    public synchronized void setPlaybackSpeed(float speed) {
        if (speed < 0.5f || speed > 2.0f) speed = 1.0f;
        playSpeed = speed;
        if (Build.VERSION.SDK_INT >= 23 && player != null && "PLAYING".equals(playState)) {
            applySpeedToPlayer(speed);
        }
        emitState();
    }

    public synchronized void stopPlayback() {
        stopPlaybackInternal();
        emitState();
    }

    private void applySpeedToPlayer(float speed) {
        if (Build.VERSION.SDK_INT >= 23 && player != null) {
            try {
                PlaybackParams params = player.getPlaybackParams();
                params.setSpeed(speed);
                player.setPlaybackParams(params);
            } catch (Exception ignored) {}
        }
    }

    private void stopPlaybackInternal() {
        handler.removeCallbacks(ticker);
        abandonAudioFocus();
        if (player != null) {
            try {
                if (player.isPlaying()) player.stop();
            } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        playState = "IDLE";
        playPositionMs = 0L;
        if ("IDLE".equals(recState)) {
            stopForegroundCompat();
        }
    }

    // ---------------- Audio Capture Internals ----------------

    private int resolveAudioSource() {
        if ("voice".equals(recSource)) return MediaRecorder.AudioSource.VOICE_RECOGNITION;
        if ("camcorder".equals(recSource)) return MediaRecorder.AudioSource.CAMCORDER;
        if ("unprocessed".equals(recSource)) {
            if (Build.VERSION.SDK_INT >= 24) return MediaRecorder.AudioSource.UNPROCESSED;
            return MediaRecorder.AudioSource.VOICE_RECOGNITION;
        }
        return MediaRecorder.AudioSource.MIC;
    }

    private boolean startMediaRecorderSegment(File outFile, String format) {
        int[] sampleTry = "3gp".equals(format) ? new int[]{16000, 8000} : new int[]{recSampleRate, 44100, 16000};
        int[] channelTry = "3gp".equals(format) ? new int[]{1} : (recChannels == 2 ? new int[]{2, 1} : new int[]{1});

        for (int sr : sampleTry) {
            for (int ch : channelTry) {
                MediaRecorder mr = new MediaRecorder();
                try {
                    mr.setAudioSource(resolveAudioSource());
                    if ("3gp".equals(format)) {
                        mr.setOutputFormat(MediaRecorder.OutputFormat.THREE_GPP);
                        mr.setAudioEncoder(sr >= 16000
                                ? MediaRecorder.AudioEncoder.AMR_WB
                                : MediaRecorder.AudioEncoder.AMR_NB);
                        mr.setAudioSamplingRate(sr);
                        mr.setAudioChannels(1);
                    } else {
                        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                        mr.setAudioSamplingRate(sr);
                        mr.setAudioEncodingBitRate(recBitrate);
                        mr.setAudioChannels(ch);
                    }
                    mr.setOutputFile(outFile.getAbsolutePath());
                    mr.prepare();
                    mr.start();
                    mediaRecorder = mr;
                    recSampleRate = sr;
                    recChannels = ch;
                    return true;
                } catch (Exception e) {
                    try { mr.reset(); } catch (Exception ignored) {}
                    try { mr.release(); } catch (Exception ignored) {}
                }
            }
        }
        return false;
    }

    private void stopMediaRecorderInstance() {
        if (mediaRecorder != null) {
            try { mediaRecorder.stop(); } catch (Exception ignored) {}
            try { mediaRecorder.reset(); } catch (Exception ignored) {}
            try { mediaRecorder.release(); } catch (Exception ignored) {}
            mediaRecorder = null;
        }
    }

    private boolean startWavCapture(final boolean append) {
        int channelCfg = recChannels == 2 ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO;
        int minBuf = AudioRecord.getMinBufferSize(recSampleRate, channelCfg, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0 && recChannels == 2) {
            recChannels = 1;
            channelCfg = AudioFormat.CHANNEL_IN_MONO;
            minBuf = AudioRecord.getMinBufferSize(recSampleRate, channelCfg, AudioFormat.ENCODING_PCM_16BIT);
        }
        if (minBuf <= 0) {
            recSampleRate = 44100;
            minBuf = AudioRecord.getMinBufferSize(recSampleRate, channelCfg, AudioFormat.ENCODING_PCM_16BIT);
        }
        if (minBuf <= 0) return false;

        final int bufBytes = Math.max(minBuf * 2, 4096);
        try {
            AudioRecord ar = new AudioRecord(
                    resolveAudioSource(),
                    recSampleRate,
                    channelCfg,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes
            );
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                ar.release();
                return false;
            }
            wavAudioRecord = ar;
            wavCapturing = true;
            ar.startRecording();
            wavThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    OutputStream os = null;
                    try {
                        os = new BufferedOutputStream(new FileOutputStream(currentRecFile, append), 16384);
                        if (!append) {
                            os.write(new byte[44]);
                        }
                        short[] samples = new short[bufBytes / 2];
                        byte[] bytes = new byte[samples.length * 2];
                        while (wavCapturing && wavAudioRecord != null) {
                            int read = wavAudioRecord.read(samples, 0, samples.length);
                            if (read > 0) {
                                int peak = 0;
                                for (int i = 0; i < read; i++) {
                                    short s = samples[i];
                                    int abs = s == Short.MIN_VALUE ? 32767 : Math.abs((int) s);
                                    if (abs > peak) peak = abs;
                                    bytes[i * 2] = (byte) (s & 0xff);
                                    bytes[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
                                }
                                if (peak > wavPeakSample) wavPeakSample = peak;
                                os.write(bytes, 0, read * 2);
                                wavPcmBytes += (long) read * 2L;
                            }
                        }
                        os.flush();
                    } catch (Exception ignored) {
                    } finally {
                        if (os != null) {
                            try { os.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            }, "UniqueSelectWavCapture");
            wavThread.start();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void stopWavCapture() {
        wavCapturing = false;
        if (wavAudioRecord != null) {
            try { wavAudioRecord.stop(); } catch (Exception ignored) {}
            try { wavAudioRecord.release(); } catch (Exception ignored) {}
            wavAudioRecord = null;
        }
        if (wavThread != null) {
            try { wavThread.join(600); } catch (InterruptedException ignored) {}
            wavThread = null;
        }
    }

    private void cleanupRecordingSilently() {
        stopWavCapture();
        stopMediaRecorderInstance();
        for (File p : m4aParts) {
            if (p.exists()) p.delete();
        }
        m4aParts.clear();
        if (currentRecFile != null && currentRecFile.exists()) {
            currentRecFile.delete();
        }
        currentRecFile = null;
    }

    private void sampleMeter() {
        int rawAmp = 0;
        if ("wav".equals(recFormat)) {
            rawAmp = wavPeakSample;
            wavPeakSample = 0;
        } else if (mediaRecorder != null) {
            try {
                rawAmp = mediaRecorder.getMaxAmplitude();
            } catch (Exception ignored) {}
        }
        if (rawAmp <= 0) {
            liveLevel = Math.max(4, (int) (liveLevel * 0.65f));
            liveDb = -58;
        } else {
            double db = 20.0 * Math.log10((double) rawAmp / 32767.0);
            int clampedDb = (int) Math.round(Math.max(-60.0, Math.min(0.0, db)));
            liveDb = clampedDb;
            int norm = (int) Math.round(((clampedDb + 56.0) / 56.0) * 100.0);
            liveLevel = Math.max(6, Math.min(100, norm));
        }
        if (levelHistory.size() > 2400) {
            levelHistory.remove(0);
        }
        levelHistory.add(liveLevel);
    }

    private JSONArray downsamplePeaks(List<Integer> src, int targetCount) {
        JSONArray arr = new JSONArray();
        if (src == null || src.isEmpty()) {
            for (int i = 0; i < targetCount; i++) arr.put(22);
            return arr;
        }
        int n = src.size();
        for (int i = 0; i < targetCount; i++) {
            int start = (i * n) / targetCount;
            int end = Math.max(start + 1, ((i + 1) * n) / targetCount);
            int maxV = 10;
            for (int j = start; j < end && j < n; j++) {
                if (src.get(j) > maxV) maxV = src.get(j);
            }
            arr.put(maxV);
        }
        return arr;
    }

    private long getRecElapsedMs() {
        if ("RECORDING".equals(recState) && recSegmentStartMs > 0L) {
            return recAccumulatedMs + Math.max(0L, SystemClock.elapsedRealtime() - recSegmentStartMs);
        }
        return recAccumulatedMs;
    }

    private long getCurrentPlayPositionMs() {
        if ("PLAYING".equals(playState) && player != null) {
            try { return player.getCurrentPosition(); } catch (Exception ignored) {}
        }
        return playPositionMs;
    }

    // ---------------- Notifications & Focus ----------------

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Voice Recorder",
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setDescription("Active recording and playback controls");
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private void startAsForeground(boolean recording) {
        Notification n = buildNotification(recording);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                int type = recording
                        ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        : ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                startForeground(NOTIFICATION_ID, n, type);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Exception e) {
            try { startForeground(NOTIFICATION_ID, n); } catch (Exception ignored) {}
        }
    }

    private void updateNotification(boolean recording) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try { nm.notify(NOTIFICATION_ID, buildNotification(recording)); } catch (Exception ignored) {}
        }
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {}
    }

    private Notification buildNotification(boolean recording) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) piFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent contentPi = PendingIntent.getActivity(this, 10, open, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        String title;
        String text;
        if (recording) {
            boolean paused = "PAUSED".equals(recState);
            title = paused ? "Recording Paused" : "Recording Audio";
            text = formatDuration(getRecElapsedMs()) + " · " + recFormat.toUpperCase(Locale.US);
            if (Build.VERSION.SDK_INT >= 20) {
                if (canPauseCurrentRecording()) {
                    b.addAction(0, paused ? "Resume" : "Pause", serviceActionPi(ACTION_REC_TOGGLE, 11));
                }
                b.addAction(0, "Save", serviceActionPi(ACTION_REC_STOP, 12));
            }
        } else {
            boolean paused = "PAUSED".equals(playState);
            title = playTitle.isEmpty() ? "Playing Recording" : playTitle;
            text = (paused ? "Paused · " : "Playing · ") + formatDuration(playDurationMs);
            if (Build.VERSION.SDK_INT >= 20) {
                b.addAction(0, paused ? "Play" : "Pause", serviceActionPi(ACTION_PLAY_TOGGLE, 13));
                b.addAction(0, "Stop", serviceActionPi(ACTION_PLAY_STOP, 14));
            }
        }

        b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(contentPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true);

        if (Build.VERSION.SDK_INT >= 21) {
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
        }
        return b.build();
    }

    private PendingIntent serviceActionPi(String action, int reqCode) {
        Intent i = new Intent(this, RecorderService.class);
        i.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, reqCode, i, flags);
    }

    private boolean requestAudioFocus() {
        if (audioManager == null) return true;
        if (Build.VERSION.SDK_INT >= 26) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
            return audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
        return audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
                focusRequest = null;
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Exception ignored) {}
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceRecorder:MicLock");
                wakeLock.acquire(4 * 60 * 60 * 1000L);
            }
        } catch (Exception ignored) {}
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) {}
        }
    }

    private void emitState() {
        if (listener != null) {
            listener.onStateUpdate(getStateJson());
        }
    }

    private void emitToast(String msg) {
        if (listener != null) {
            listener.onToast(msg);
        }
    }

    private static String formatDuration(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }
}
