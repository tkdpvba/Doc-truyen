package com.tkdpvba.doctruyen;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Đọc file WAV mono nhận từ mạng. */
final class Wav {
    static Clip parse(byte[] data) {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (data.length < 44 || data[0] != 'R' || data[1] != 'I' || data[2] != 'F' || data[3] != 'F') {
            throw new IllegalArgumentException("Dữ liệu âm thanh không đúng");
        }
        int format = 1, channels = 1, hz = 0, bits = 16, at = 12;
        while (at + 8 <= data.length) {
            String id = new String(data, at, 4);
            int size = b.getInt(at + 4);
            int body = at + 8;
            if (id.equals("fmt ")) {
                format = b.getShort(body);
                channels = b.getShort(body + 2);
                hz = b.getInt(body + 4);
                bits = b.getShort(body + 14);
            } else if (id.equals("data")) {
                // Máy chủ phát luồng có thể ghi sai độ dài, nên chỉ lấy phần thật có.
                if (size < 0 || size > data.length - body) size = data.length - body;
                boolean floats = format == 3 && bits == 32;
                if (hz <= 0 || channels < 1 || (!floats && bits != 16)) break;
                int step = channels * bits / 8;
                float[] out = new float[size / step];
                for (int i = 0; i < out.length; i++) {
                    int p = body + i * step;
                    out[i] = floats ? b.getFloat(p) : b.getShort(p) / 32768f;
                }
                return new Clip(out, hz);
            }
            if (size < 0) break;
            at = body + size + (size & 1);
        }
        throw new IllegalArgumentException("Dữ liệu âm thanh không đúng");
    }
}
