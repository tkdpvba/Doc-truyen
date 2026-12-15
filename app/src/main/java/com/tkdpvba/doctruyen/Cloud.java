package com.tkdpvba.doctruyen;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Giọng trên mạng của VieNeu. Tài liệu: docs.vieneu.io, mục Cloud API. */
final class Cloud {
    private static final String BASE = "https://api.vieneu.io/api/v1";

    static List<String> voices(String key) throws IOException {
        try {
            JSONArray a = new JSONObject(new String(call("/audio/voices", key, null), StandardCharsets.UTF_8)).getJSONArray("voices");
            List<String> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                String name = o == null ? a.getString(i) : o.optString("id", o.optString("name"));
                if (!name.isEmpty()) out.add(name);
            }
            return out;
        } catch (JSONException e) {
            throw new IOException("Máy chủ trả dữ liệu lạ");
        }
    }

    static Clip speak(String key, String voice, String text, float speed) throws IOException {
        try {
            JSONObject body = new JSONObject()
                    .put("model", "vieneu")
                    .put("voice", voice)
                    .put("input", text)
                    .put("response_format", "wav")
                    .put("sample_rate", 24000)
                    .put("speed", Math.round(speed * 10) / 10.0);
            return Wav.parse(call("/audio/speech", key, body.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (JSONException | IllegalArgumentException e) {
            throw new IOException(e.getMessage());
        }
    }

    private static byte[] call(String path, String key, byte[] body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + path).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(40_000);
        c.setRequestProperty("Authorization", "Bearer " + key);
        try {
            if (body != null) {
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body);
                }
            }
            int code = c.getResponseCode();
            if (code == 401) throw new IOException("Khóa API không đúng");
            if (code == 403) throw new IOException("Hết lượt hoặc hết token");
            if (code == 429) throw new IOException("Vượt giới hạn lượt gọi");
            if (code != 200) throw new IOException("Máy chủ báo lỗi " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }
}
