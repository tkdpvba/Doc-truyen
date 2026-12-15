package com.tkdpvba.doctruyen;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.Spannable;
import android.text.style.BackgroundColorSpan;
import android.util.Xml;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class MainActivity extends Activity {
    private Player player;
    private EditText box;
    private Button playButton, voiceButton;
    private TextView status, speedLabel;
    private final BackgroundColorSpan mark = new BackgroundColorSpan(Color.rgb(246, 221, 176));
    private int marked = -1;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        player = Player.get(this);
        build();
        box.setText(player.text);
        if (saved == null && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) receive(getIntent());
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        receive(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        player.ui = this::refresh;
        refresh();
    }

    @Override
    protected void onStop() {
        player.ui = null;
        super.onStop();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setOnClickListener(click);
        parent.addView(b, new LinearLayout.LayoutParams(0, dp(56), 1));
        return b;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(10), dp(14), dp(10));
        root.setFitsSystemWindows(true);

        box = new EditText(this);
        box.setHint("Dán kịch bản vào đây, hoặc bấm Chia sẻ từ app Claude sang");
        box.setGravity(Gravity.TOP);
        box.setTextSize(18);
        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        box.setSaveEnabled(false);
        root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout tools = row(root);
        button(tools, "Dán và nghe", v -> paste());
        button(tools, "Mở file", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, 2);
        });
        button(tools, "Xóa", v -> {
            box.setText("");
            player.setText("");
        });

        voiceButton = new Button(this);
        voiceButton.setAllCaps(false);
        voiceButton.setOnClickListener(v -> chooseVoice());
        root.addView(voiceButton, new LinearLayout.LayoutParams(-1, dp(52)));

        playButton = new Button(this);
        playButton.setTextSize(22);
        playButton.setOnClickListener(v -> {
            if (player.playing) {
                player.pause();
                return;
            }
            String now = box.getText().toString();
            if (!now.equals(player.text)) player.setText(now);
            player.play(player.index);
        });
        root.addView(playButton, new LinearLayout.LayoutParams(-1, dp(76)));

        LinearLayout nav = row(root);
        button(nav, "◀ Câu trước", v -> player.skip(-1));
        button(nav, "Câu sau ▶", v -> player.skip(1));

        speedLabel = new TextView(this);
        root.addView(speedLabel);
        SeekBar bar = new SeekBar(this);
        bar.setMax(9);
        bar.setProgress(Math.round((player.speed - 0.7f) * 10));
        showSpeed(player.speed);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { showSpeed(0.7f + p / 10f); }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { player.setSpeed(0.7f + s.getProgress() / 10f); }
        });
        root.addView(bar, new LinearLayout.LayoutParams(-1, dp(40)));

        status = new TextView(this);
        status.setTextSize(14);
        root.addView(status);
        setContentView(root);
    }

    private void showSpeed(float v) {
        speedLabel.setText(String.format(Locale.US, "Tốc độ đọc: %.1fx", v));
    }

    private void refresh() {
        playButton.setText(player.playing ? "❚❚  Tạm dừng" : "▶  NGHE");
        status.setText(player.status);
        voiceButton.setText(player.voice.isEmpty() ? "Giọng: trong máy (nữ, miền Bắc)" : "Giọng: " + player.voice + " (cần mạng)");
        if (!box.getText().toString().equals(player.text)) return;
        Spannable s = box.getText();
        s.removeSpan(mark);
        if (player.index >= player.parts.size() || (!player.playing && player.index == 0)) {
            marked = -1;
            return;
        }
        int[] p = player.parts.get(player.index);
        s.setSpan(mark, p[0], p[1], Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (marked != player.index) {
            marked = player.index;
            box.post(() -> {
                if (p[0] <= box.length()) box.bringPointIntoView(p[0]);
            });
        }
    }

    private void chooseVoice() {
        String[] items = {"Giọng trong máy (không cần mạng)", "Chọn giọng VieNeu (cần mạng)", "Nhập khóa API VieNeu"};
        new AlertDialog.Builder(this).setTitle("Giọng đọc").setItems(items, (d, which) -> {
            if (which == 0) player.setVoice("");
            else if (which == 1 && !player.apiKey.isEmpty()) listVoices();
            else askKey();
        }).show();
    }

    private void askKey() {
        EditText input = new EditText(this);
        input.setHint("vn_sk_...");
        input.setSingleLine();
        input.setText(player.apiKey);
        new AlertDialog.Builder(this)
                .setTitle("Khóa API VieNeu")
                .setMessage("Khóa chỉ lưu trên điện thoại này. Dùng giọng mạng có thể bị tính phí theo số ký tự.")
                .setView(input)
                .setPositiveButton("Lưu", (d, w) -> {
                    player.setKey(input.getText().toString().trim());
                    if (!player.apiKey.isEmpty()) listVoices();
                })
                .setNeutralButton("Lấy khóa", (d, w) -> startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://www.vieneu.io/#/developer?create=test"))))
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void listVoices() {
        Toast.makeText(this, "Đang lấy danh sách giọng...", Toast.LENGTH_SHORT).show();
        String key = player.apiKey;
        new Thread(() -> {
            try {
                List<String> names = Cloud.voices(key);
                // Đưa Duyên Hà My lên đầu nếu máy chủ có giọng này.
                names.sort((a, b) -> Boolean.compare(!a.contains("Hà My"), !b.contains("Hà My")));
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    String[] list = names.toArray(new String[0]);
                    new AlertDialog.Builder(this).setTitle(list.length + " giọng VieNeu")
                            .setItems(list, (d, i) -> player.setVoice(list[i])).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "Không lấy được giọng: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void start(String value) {
        if (value == null || value.trim().isEmpty()) {
            Toast.makeText(this, "Không có chữ để đọc", Toast.LENGTH_SHORT).show();
            return;
        }
        box.setText(value);
        player.setText(value);
        player.play(0);
    }

    private void paste() {
        ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
        start(c == null || c.getItemCount() == 0 ? null : String.valueOf(c.getItemAt(0).coerceToText(this)));
    }

    private void receive(Intent i) {
        String action = i.getAction();
        if (Intent.ACTION_PROCESS_TEXT.equals(action)) {
            CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            start(t == null ? null : t.toString());
        } else if (Intent.ACTION_SEND.equals(action)) {
            Uri file = i.getParcelableExtra(Intent.EXTRA_STREAM);
            CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (file != null) open(file);
            else start(t == null ? null : t.toString());
        } else if (Intent.ACTION_VIEW.equals(action) && i.getData() != null) {
            open(i.getData());
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == 2 && result == RESULT_OK && data != null && data.getData() != null) open(data.getData());
    }

    private void open(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            byte[] all = read(in);
            boolean zip = all.length > 2 && all[0] == 'P' && all[1] == 'K';
            start(zip ? docx(all) : new String(all, StandardCharsets.UTF_8));
        } catch (Exception e) {
            Toast.makeText(this, "Không mở được file này", Toast.LENGTH_LONG).show();
        }
    }

    private static byte[] read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > 8_000_000) throw new Exception("quá lớn");
        }
        return out.toByteArray();
    }

    private static String docx(byte[] all) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(all))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (!e.getName().equals("word/document.xml")) continue;
                XmlPullParser x = Xml.newPullParser();
                x.setInput(new ByteArrayInputStream(read(zip)), "UTF-8");
                StringBuilder s = new StringBuilder();
                for (int type = x.next(); type != XmlPullParser.END_DOCUMENT; type = x.next()) {
                    if (type == XmlPullParser.START_TAG && x.getName().equals("w:t")) s.append(x.nextText());
                    else if (type == XmlPullParser.START_TAG && (x.getName().equals("w:tab") || x.getName().equals("w:br"))) s.append(' ');
                    else if (type == XmlPullParser.END_TAG && x.getName().equals("w:p")) s.append('\n');
                }
                return s.toString();
            }
        }
        throw new Exception("không phải file Word");
    }
}
