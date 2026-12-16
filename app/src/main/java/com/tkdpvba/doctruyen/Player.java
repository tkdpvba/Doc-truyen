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
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig;
import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.GenerationConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.List;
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
        Item(int index, Clip clip) { this.index = index; this.clip = clip; }
    }

    private static final class Session {
        volatile boolean stop;
        final BlockingQueue<Item> queue = new ArrayBlockingQueue<>(8);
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
    static final String[] VOICES = {"Nam 2", "Nam 3", "Nam 4", "Nam truyền cảm", "Nam truyền cảm, trầm hơn", "Nam 5"};
    /** Số thứ tự giọng trong voice.bin; số 10 là giọng pha riêng (xem voicedata/voice.bin). */
    private static final int[] SID = {6, 7, 8, 10, 10, 9};
    /** Hệ số hạ giọng: phát chậm lại đúng mức này thì cao độ thấp xuống, nên khi tạo tiếng phải đọc nhanh bù lại. */
    private static final float[] DEEP = {1f, 1f, 1f, 1f, 0.92f, 1f};
    int voice;
    Runnable ui, service;

    private Player(Context c) {
        app = c;
        prefs = c.getSharedPreferences("doc", Context.MODE_PRIVATE);
        text = prefs.getString("text", "");
        parts = Splitter.split(text);
        index = Math.min(prefs.getInt("index", 0), Math.max(0, parts.size() - 1));
        speed = prefs.getFloat("speed", 1f);
        voice = Math.max(0, Math.min(prefs.getInt("male", 0), VOICES.length - 1));
        prefs.edit().remove("apiKey").remove("voice").remove("sid").apply();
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
        final int sid = voice;
        session = s;
        s.maker = new Thread(() -> make(s, body, list, start, rate, sid), "tao-giong");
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

    void setVoice(int value) {
        voice = value;
        prefs.edit().putInt("male", value).apply();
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

    /** Nạp giọng ngay khi mở app, để lúc bấm NGHE không phải chờ. */
    void warmUp() {
        new Thread(() -> {
            try {
                synchronized (engineLock) {
                    boolean fresh = tts == null;
                    load();
                    // Đọc nháp một chữ để lần đọc thật đầu tiên không bị chậm.
                    if (fresh) tts.generate("Ừ.");
                }
            } catch (Throwable ignored) {
                // Nếu lỗi thì lúc bấm NGHE sẽ nạp lại và báo lỗi trên màn hình.
            }
        }, "nap-giong").start();
    }

    private void make(Session s, String body, List<int[]> list, int start, float rate, int sid) {
        try {
            for (int i = start; i < list.size() && !s.stop; i++) {
                int[] p = list.get(i);
                List<String> pieces = Splitter.pieces(Splitter.clean(body.substring(p[0], p[1])));
                for (int k = 0; k < pieces.size() && !s.stop; k++) {
                    String piece = pieces.get(k);
                    Clip clip = generate(s, piece, rate, sid);
                    if (clip == null) return;
                    s.queue.put(new Item(i, clip.trim(pause(piece, k == pieces.size() - 1, p[2] == 1))));
                }
            }
            s.queue.put(new Item(-1, null));
        } catch (InterruptedException ignored) {
        } catch (Throwable e) {
            fail(s, e);
        }
    }

    /** Quãng nghỉ (giây) sau một đoạn: hết đoạn văn nghỉ lâu nhất, cắt giữa câu gần như không nghỉ. */
    private static float pause(String piece, boolean lastPiece, boolean paragraph) {
        if (lastPiece) return paragraph ? 0.6f : 0.3f;
        return piece.matches(".*[,;:–—]$") ? 0.12f : 0f;
    }

    private Clip generate(Session s, String line, float rate, int sid) throws IOException {
        synchronized (engineLock) {
            if (s.stop) return null;
            load();
            GenerationConfig config = new GenerationConfig();
            config.setSid(SID[sid]);
            config.setNumSteps(6);
            // Giọng này đọc khá chậm, nên mức 1.0x trên màn hình ứng với 1.25 của máy đọc.
            config.setSpeed(rate * 1.25f / DEEP[sid]);
            config.setExtra(Collections.singletonMap("lang", "vi"));
            GeneratedAudio a = tts.generateWithConfig(line, config);
            return new Clip(a.getSamples(), Math.round(a.getSampleRate() * DEEP[sid]));
        }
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
                main.post(() -> {
                    if (session != s) return;
                    index = i;
                    status = "Đang đọc câu " + (i + 1) + " / " + parts.size();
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

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    /** Lần đầu chép bộ giọng từ trong app ra bộ nhớ riêng rồi nạp. */
    private void load() throws IOException {
        if (tts != null) return;
        // Đổi tên thư mục mỗi khi bộ giọng đổi, để bản cũ không bị dùng nhầm; xóa bản cũ cho đỡ tốn chỗ.
        deleteTree(new File(app.getFilesDir(), "voice3"));
        File dir = new File(app.getFilesDir(), "voice4");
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
        OfflineTtsSupertonicModelConfig voices = OfflineTtsSupertonicModelConfig.builder()
                .setDurationPredictor(d + "duration_predictor.int8.onnx")
                .setTextEncoder(d + "text_encoder.int8.onnx")
                .setVectorEstimator(d + "vector_estimator.int8.onnx")
                .setVocoder(d + "vocoder.int8.onnx")
                .setTtsJson(d + "tts.json")
                .setUnicodeIndexer(d + "unicode_indexer.bin")
                .setVoiceStyle(d + "voice.bin")
                .build();
        OfflineTtsModelConfig model = OfflineTtsModelConfig.builder().setSupertonic(voices).setNumThreads(4).build();
        tts = new OfflineTts(OfflineTtsConfig.builder().setModel(model).setRuleFsts(d + "vietnamese_tn.fst").build());
    }
}
