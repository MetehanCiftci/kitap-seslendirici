package com.metehan.kitapseslendirici.tts;

/**
 * MP3 parçalarını uç uca eklemeden önce temizler: baştaki ID3 etiketini ve
 * "Xing/Info" bilgi çerçevesini atar (yoksa oynatıcılar süreyi yanlış gösterebilir).
 */
public final class Mp3Util {
    private Mp3Util() {}

    private static final int[][] BITRATES = {   // [MPEG1?0:1][index] kbps, Layer III
        {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, -1},
        {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, -1}};
    private static final int[][] RATES = {{44100, 48000, 32000}, {22050, 24000, 16000}, {11025, 12000, 8000}};

    public static int[] cleanRange(byte[] d) {
        int start = 0;
        if (d.length >= 10 && d[0] == 'I' && d[1] == 'D' && d[2] == '3') {
            int size = ((d[6] & 0x7f) << 21) | ((d[7] & 0x7f) << 14) | ((d[8] & 0x7f) << 7) | (d[9] & 0x7f);
            start = Math.min(d.length, 10 + size + ((d[5] & 0x10) != 0 ? 10 : 0));
        }
        while (start + 4 <= d.length && !((d[start] & 0xff) == 0xff && (d[start + 1] & 0xe0) == 0xe0)) start++;
        if (start + 4 > d.length) return new int[]{0, d.length};
        int len = frameLength(d, start);
        if (len > 0 && start + len <= d.length && containsXing(d, start, Math.min(start + len, start + 64))) {
            start += len;
        }
        return new int[]{start, d.length};
    }

    private static boolean containsXing(byte[] d, int from, int to) {
        for (int i = from; i + 4 <= to; i++) {
            if ((d[i] == 'X' && d[i + 1] == 'i' && d[i + 2] == 'n' && d[i + 3] == 'g')
                    || (d[i] == 'I' && d[i + 1] == 'n' && d[i + 2] == 'f' && d[i + 3] == 'o')) return true;
        }
        return false;
    }

    /** MP3 verisinin süresi (saniye): kareleri tek tek sayar (Edge sabit bit hızlıdır ama bu her durumda doğru). */
    public static double sureSaniye(byte[] d) { return sureSaniye(d, 0, d.length); }

    public static double sureSaniye(byte[] d, int bas, int son) {
        double sure = 0;
        int p = bas;
        while (p + 4 <= son) {
            if ((d[p] & 0xff) == 0xff && (d[p + 1] & 0xe0) == 0xe0) {
                int len = frameLength(d, p);
                if (len > 4 && p + len <= son) {
                    int b1 = d[p + 1] & 0xff, b2 = d[p + 2] & 0xff;
                    int ver = (b1 >> 3) & 3, srIdx = (b2 >> 2) & 3;
                    int vi = ver == 3 ? 0 : (ver == 2 ? 1 : 2);
                    int ornek = ver == 3 ? 1152 : 576;          // kare başına örnek (Layer III)
                    sure += (double) ornek / RATES[vi][srIdx];
                    p += len;
                    continue;
                }
            }
            if (p == bas && d.length >= 10 && d[p] == 'I' && d[p + 1] == 'D' && d[p + 2] == '3') {
                int size = ((d[p + 6] & 0x7f) << 21) | ((d[p + 7] & 0x7f) << 14) | ((d[p + 8] & 0x7f) << 7) | (d[p + 9] & 0x7f);
                p += 10 + size;
                continue;
            }
            p++;
        }
        return sure;
    }

    static int frameLength(byte[] d, int p) {
        int b1 = d[p + 1] & 0xff, b2 = d[p + 2] & 0xff;
        int ver = (b1 >> 3) & 3;          // 3=MPEG1, 2=MPEG2, 0=MPEG2.5
        int layer = (b1 >> 1) & 3;        // 1=Layer III
        if (layer != 1 || ver == 1) return -1;
        int brIdx = (b2 >> 4) & 0xf, srIdx = (b2 >> 2) & 3, pad = (b2 >> 1) & 1;
        if (srIdx == 3) return -1;
        int vi = ver == 3 ? 0 : (ver == 2 ? 1 : 2);
        int kbps = BITRATES[ver == 3 ? 0 : 1][brIdx];
        if (kbps <= 0) return -1;
        int sr = RATES[vi][srIdx];
        int coef = ver == 3 ? 144 : 72;
        return coef * kbps * 1000 / sr + pad;
    }
}
