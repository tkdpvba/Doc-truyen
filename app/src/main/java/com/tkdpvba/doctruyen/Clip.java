package com.tkdpvba.doctruyen;

import java.util.Arrays;

/** Một đoạn tiếng đã tạo xong. */
final class Clip {
    final float[] samples;
    final int hz;

    Clip(float[] samples, int hz) {
        this.samples = samples;
        this.hz = hz;
    }

    /** Cắt khoảng lặng thừa hai đầu, rồi thêm quãng nghỉ dài đúng bằng pause giây. */
    Clip trim(float pause) {
        int from = 0, to = samples.length;
        while (from < to && Math.abs(samples[from]) < 0.008f) from++;
        while (to > from && Math.abs(samples[to - 1]) < 0.008f) to--;
        from = Math.max(0, from - hz / 20);
        to = Math.min(samples.length, to + hz / 12);
        float[] out = Arrays.copyOfRange(samples, from, to);
        return new Clip(Arrays.copyOf(out, out.length + Math.round(hz * pause)), hz);
    }
}
