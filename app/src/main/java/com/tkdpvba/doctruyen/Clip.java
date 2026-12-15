package com.tkdpvba.doctruyen;

/** Một đoạn tiếng đã tạo xong. */
final class Clip {
    final float[] samples;
    final int hz;

    Clip(float[] samples, int hz) {
        this.samples = samples;
        this.hz = hz;
    }
}
