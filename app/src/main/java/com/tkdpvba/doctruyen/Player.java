package com.tkdpvba.doctruyen;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/** Tạo giọng và phát. Mọi trạng thái chỉ đổi trên luồng giao diện. */
final class Player {
    private static Player instance;

    static synchronized Player get(Context c) {
        if (instance == null) instance = new Player(c.getApplicationContext());
        return instance;
    }

    private static final class Item {
        final int index;
        final Clip clip;
        final String note;
        Item(int index, Clip clip, String note) { this.index = index; this.clip = clip; this.note = note; }
    }

    private static final class Session {
        volatile boolean stop;
        final BlockingQueue<Item> queue = new ArrayBlockingQueue<>(3);
        AudioTrack track;
        Thread maker, speaker;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final Object engineLock = new Object();
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private OfflineTts tts;
    private Session session;

    String text;
    List<int[]> parts;
    int index;
    float speed;
    boolean playing;
    String status = "";
    /** Tên giọng VieNeu trên mạng; để trống là dùng giọng trong máy. */
    String voice, apiKey;
    // Nhớ các đoạn đã tải để nghe lại không bị tính phí lần nữa.
    private final Map<String, Clip> cache = new LinkedHashMap<String, Clip>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Clip> e) {
            return size() > 40;
        }
    };
    Runnable ui, service;

    private Player(Context c) {
        app = c;
        prefs = c.getSharedPreferences("doc", Context.MODE_PRIVATE);
        text = prefs.getString("text", "");
        parts = Splitter.split(text);
        index = Math.min(prefs.getInt("index", 0), Math.max(0, parts.size() - 1));
        speed = prefs.getFloat("speed", 1f);
        voice = prefs.getString("voice", "");
        apiKey = prefs.getString("apiKey", "");
        audio = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(change -> {
                    // Có cuộc gọi hoặc app khác phát tiếng thì tạm dừng.
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
                }, main)
                .build();
    }

    private static AudioAttributes attributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
    }

    private void changed() {
        if (ui != null) ui.run();
        if (service != null) service.run();
    }

    void setText(String value) {
        cancel();
        playing = false;
        text = value;
        parts = Splitter.split(value);
        index = 0;
        status = "";
        prefs.edit().putString("text", value).putInt("index", 0).apply();
        changed();
    }

    void play(int from) {
        if (parts.isEmpty()) {
            status = "Chưa có chữ để đọc.";
            changed();
            return;
        }
        cancel();
        index = Math.max(0, Math.min(from, parts.size() - 1));
        playing = true;
        status = tts == null ? "Đang nạp giọng đọc, chờ vài giây..." : "Đang đọc...";
        audio.requestAudioFocus(focus);
        app.startForegroundService(new Intent(app, PlayService.class));

        final Session s = new Session();
        final String body = text;
        final List<int[]> list = parts;
        final float rate = speed;
        final int start = index;
        final String name = voice, key = apiKey;
        session = s;
        s.maker = new Thread(() -> make(s, body, list, start, rate, name, key), "tao-giong");
        s.speaker = new Thread(() -> speak(s), "phat-giong");
        s.maker.start();
        s.speaker.start();
        changed();
    }

    void pause() {
        if (!playing) return;
        cancel();
        playing = false;
        status = "Đang tạm dừng.";
        audio.abandonAudioFocusRequest(focus);
        changed();
    }

    void toggle() {
        if (playing) pause(); else play(index);
    }

    void skip(int step) {
        if (parts.isEmpty()) return;
        int to = Math.max(0, Math.min(index + step, parts.size() - 1));
        if (playing) {
            play(to);
        } else {
            index = to;
            prefs.edit().putInt("index", to).apply();
            changed();
        }
    }

    void setSpeed(float value) {
        speed = value;
        prefs.edit().putFloat("speed", value).apply();
        if (playing) play(index);
    }

    void setKey(String value) {
        apiKey = value;
        prefs.edit().putString("apiKey", value).apply();
    }

    void setVoice(String value) {
        voice = value;
        prefs.edit().putString("voice", value).apply();
        if (playing) play(index);
        else changed();
    }

    private void cancel() {
        Session s = session;
        session = null;
        if (s == null) return;
        s.stop = true;
        s.maker.interrupt();
        s.speaker.interrupt();
        synchronized (s) {
            if (s.track != null) {
                s.track.pause();
                s.track.flush();
            }
        }
    }

    private void make(Session s, String body, List<int[]> list, int start, float rate, String name, String key) {
        try {
            boolean online = !name.isEmpty() && !key.isEmpty();
            String note = null;
            for (int i = start; i < list.size() && !s.stop; i++) {
                int[] p = list.get(i);
                String line = Splitter.clean(body.substring(p[0], p[1]));
                Clip clip = null;
                if (online) {
                    try {
                        clip = fromCloud(key, name, line, rate);
                    } catch (IOException e) {
                        // Mất mạng hay hết lượt thì đọc tiếp bằng giọng trong máy, không đứng giữa chừng.
                        online = false;
                        note = "Giọng mạng lỗi (" + e.getMessage() + "), đang dùng giọng trong máy.";
                    }
                }
                if (clip == null) {
                    synchronized (engineLock) {
                        if (s.stop) return;
                        load();
                        clip = new Clip(tts.generate(line, 0, rate).getSamples(), tts.getSampleRate());
                    }
                }
                if (p[2] == 1) clip = new Clip(Arrays.copyOf(clip.samples, clip.samples.length + clip.hz / 4), clip.hz);
                s.queue.put(new Item(i, clip, note));
            }
            s.queue.put(new Item(-1, null, null));
        } catch (InterruptedException ignored) {
        } catch (Throwable e) {
            fail(s, e);
        }
    }

    private Clip fromCloud(String key, String name, String line, float rate) throws IOException {
        String id = name + "|" + rate + "|" + line;
        synchronized (cache) {
            Clip old = cache.get(id);
            if (old != null) return old;
        }
        Clip clip = Cloud.speak(key, name, line, rate);
        synchronized (cache) {
            cache.put(id, clip);
        }
        return clip;
    }

    private void speak(Session s) {
        AudioTrack track = null;
        try {
            long written = 0;
            while (!s.stop) {
                Item item = s.queue.take();
                if (item.clip == null) break;
                if (track != null && track.getSampleRate() != item.clip.hz) {
                    drain(s, track, written);
                    synchronized (s) {
                        s.track = null;
                        track.release();
                    }
                    track = null;
                    written = 0;
                }
                if (track == null) {
                    int hz = item.clip.hz;
                    int min = AudioTrack.getMinBufferSize(hz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT);
                    track = new AudioTrack.Builder()
                            .setAudioAttributes(attributes())
                            .setAudioFormat(new AudioFormat.Builder()
                                    .setSampleRate(hz)
                                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                    .build())
                            .setBufferSizeInBytes(Math.max(min, 8192))
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                    synchronized (s) {
                        if (s.stop) break;
                        s.track = track;
                        track.play();
                    }
                }
                final int i = item.index;
                final String note = item.note;
                main.post(() -> {
                    if (session != s) return;
                    index = i;
                    status = "Đang đọc câu " + (i + 1) + " / " + parts.size() + (note == null ? "" : "\n" + note);
                    prefs.edit().putInt("index", i).apply();
                    changed();
                });
                float[] samples = item.clip.samples;
                int off = 0;
                while (off < samples.length && !s.stop) {
                    int n = track.write(samples, off, Math.min(2048, samples.length - off), AudioTrack.WRITE_BLOCKING);
                    if (n <= 0) break;
                    off += n;
                    written += n;
                }
            }
            if (track != null) drain(s, track, written);
            main.post(() -> {
                if (session != s) return;
                session = null;
                playing = false;
                index = 0;
                status = "Đã đọc hết.";
                prefs.edit().putInt("index", 0).apply();
                audio.abandonAudioFocusRequest(focus);
                changed();
            });
        } catch (InterruptedException ignored) {
        } catch (Throwable e) {
            fail(s, e);
        } finally {
            synchronized (s) {
                s.track = null;
                if (track != null) track.release();
            }
        }
    }

    private static void drain(Session s, AudioTrack track, long written) throws InterruptedException {
        if (s.stop) return;
        track.stop();
        for (int k = 0; k < 100 && !s.stop && track.getPlaybackHeadPosition() < written; k++) Thread.sleep(50);
    }

    private void fail(Session s, Throwable e) {
        main.post(() -> {
            if (session != s) return;
            cancel();
            playing = false;
            status = "Lỗi: " + e;
            changed();
        });
    }

    /** Lần đầu chép bộ giọng từ trong app ra bộ nhớ riêng rồi nạp. */
    private void load() throws IOException {
        if (tts != null) return;
        File dir = new File(app.getFilesDir(), "voice");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Không tạo được thư mục giọng");
        String[] names = app.getAssets().list("voice");
        if (names == null || names.length == 0) throw new IOException("Thiếu bộ giọng trong app");
        for (String name : names) {
            File out = new File(dir, name);
            if (out.isFile()) continue;
            File tmp = new File(dir, name + ".tmp");
            try (InputStream in = app.getAssets().open("voice/" + name); OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) os.write(buf, 0, n);
            }
            if (!tmp.renameTo(out)) throw new IOException("Không chép được " + name);
        }
        String d = dir.getAbsolutePath() + "/";
        OfflineTtsVitsModelConfig vits = OfflineTtsVitsModelConfig.builder()
                .setModel(d + "voice.onnx")
                .setTokens(d + "tokens.txt")
                .setLexicon(d + "lexicon-vi.txt")
                .build();
        OfflineTtsModelConfig model = OfflineTtsModelConfig.builder().setVits(vits).setNumThreads(4).build();
        tts = new OfflineTts(OfflineTtsConfig.builder().setModel(model).setRuleFsts(d + "vietnamese_tn.fst").build());
    }
}
