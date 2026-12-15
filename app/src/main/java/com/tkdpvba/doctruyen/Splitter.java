package com.tkdpvba.doctruyen;

import java.util.ArrayList;
import java.util.List;

/** Cắt bài thành từng câu, giữ vị trí trong bài để tô sáng. Mỗi phần: {đầu, cuối, hết đoạn}. */
final class Splitter {
    private static final int MAX = 180;

    static List<int[]> split(String s) {
        List<int[]> out = new ArrayList<>();
        int n = s.length(), lineStart = 0;
        while (lineStart < n) {
            int lineEnd = s.indexOf('\n', lineStart);
            if (lineEnd < 0) lineEnd = n;
            int first = out.size(), from = lineStart;
            while (from < lineEnd) {
                int end = sentenceEnd(s, from, lineEnd);
                while (end - from > MAX) {
                    int cut = lastOf(s, from + 40, from + MAX, ",;:");
                    if (cut < 0) cut = lastOf(s, from + 40, from + MAX, " ");
                    if (cut < 0) cut = from + MAX - 1;
                    add(out, s, from, cut + 1, first);
                    from = cut + 1;
                }
                add(out, s, from, end, first);
                from = end;
            }
            if (out.size() > first) out.get(out.size() - 1)[2] = 1;
            lineStart = lineEnd + 1;
        }
        return out;
    }

    private static int sentenceEnd(String s, int from, int limit) {
        for (int i = from; i < limit; i++) {
            if (".!?…".indexOf(s.charAt(i)) >= 0) {
                int j = i + 1;
                while (j < limit && ".!?…\"”’)*".indexOf(s.charAt(j)) >= 0) j++;
                if (j >= limit || Character.isWhitespace(s.charAt(j))) return j;
            }
        }
        return limit;
    }

    private static int lastOf(String s, int lo, int hi, String chars) {
        for (int i = Math.min(hi, s.length()) - 1; i >= lo; i--) {
            if (chars.indexOf(s.charAt(i)) >= 0) return i;
        }
        return -1;
    }

    /** Câu quá ngắn thì gộp vào câu trước cùng dòng cho giọng liền mạch. */
    private static void add(List<int[]> out, String s, int a, int b, int first) {
        if (clean(s.substring(a, b)).isEmpty()) return;
        if (out.size() > first) {
            int[] last = out.get(out.size() - 1);
            if (b - last[0] <= MAX && (b - a < 25 || last[1] - last[0] < 25)) {
                last[1] = b;
                return;
            }
        }
        out.add(new int[]{a, b, 0});
    }

    /** Bỏ ký hiệu trình bày (**, #, gạch đầu dòng...) để giọng không đọc chúng. */
    static String clean(String t) {
        String r = t.replaceAll("https?://\\S+", " ")
                .replaceAll("[*_#`>|~=^\\[\\]{}<]+", " ")
                .replaceAll("^\\s*[-•+]\\s+", "")
                .replaceAll("\\s[—–-]\\s", ", ")
                .replaceAll("\\s+", " ")
                .trim();
        for (int i = 0; i < r.length(); i++) {
            if (Character.isLetterOrDigit(r.charAt(i))) return r;
        }
        return "";
    }

    private static final int PIECE = 70;

    /** Chia câu dài thành đoạn ngắn để không phải chờ lâu: ưu tiên cắt ở dấu phẩy, không có thì cắt ở khoảng trắng. */
    static java.util.List<String> pieces(String line) {
        java.util.List<String> out = new java.util.ArrayList<>();
        while (line.length() > PIECE) {
            // Chừa lại ít nhất 15 ký tự để đoạn cuối không cụt lủn.
            int max = Math.min(PIECE, line.length() - 15);
            int cut = -1;
            for (int i = max - 1; i >= 20; i--) {
                if (",;:–—".indexOf(line.charAt(i)) >= 0 && line.charAt(i + 1) == ' ') {
                    cut = i + 1;
                    break;
                }
            }
            if (cut < 0) cut = line.lastIndexOf(' ', max);
            if (cut <= 0) break;
            out.add(line.substring(0, cut).trim());
            line = line.substring(cut).trim();
        }
        out.add(line);
        return out;
    }
}
