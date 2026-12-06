package com.metehan.kitapseslendirici.tts;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * Edge TTS'in istediği "Sec-MS-GEC" güvenlik jetonunu üretir.
 * edge-tts (Python, v7.4.2) içindeki drm.py'nin birebir Java karşılığıdır:
 *   jeton = CS64(veri) + "-" + SHA256(gizli_önek + veri)
 *   veri  = (5 dakikaya yuvarlanmış Windows zamanı, 100ns biriminde) + TRUSTED_CLIENT_TOKEN
 * Gizli önek, önceden hesaplanmış SHA-256 ara durumu olarak gömülüdür (_SHA256_STATE vb.).
 */
public final class EdgeDrm {
    private EdgeDrm() {}

    public static final String TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
    public static final String CHROMIUM_FULL_VERSION = "143.0.3650.75";
    public static final String CHROMIUM_MAJOR_VERSION = "143";
    public static final String SEC_MS_GEC_VERSION = "2-" + CHROMIUM_FULL_VERSION;
    private static final long WIN_EPOCH = 11644473600L;

    /** Sunucu saatiyle telefon saati arasındaki fark (saniye). 403 alınca düzeltilir. */
    private static volatile double clockSkewSeconds = 0.0;

    public static void adjustClockSkew(double seconds) { clockSkewSeconds += seconds; }

    public static double unixNow() { return System.currentTimeMillis() / 1000.0 + clockSkewSeconds; }

    public static String generateSecMsGec() { return generateSecMsGecV2(unixNow()); }

    public static String generateSecMsGecV2(double unixTimestamp) {
        long secs = (long) Math.floor(unixTimestamp) + WIN_EPOCH;
        secs -= secs % 300;
        long ticks = secs * 10_000_000L;
        byte[] data = (ticks + TRUSTED_CLIENT_TOKEN).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] digest = sha256Digest(data);
        int[] cs = cs64Digest(data, digest);
        ByteBuffer bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(cs[0]).putInt(cs[1]);
        return hex(bb.array()) + "-" + hex(digest);
    }

    public static String generateMuid() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return hex(b);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02X", x & 0xff));
        return sb.toString();
    }

    // ───────────────────────── SHA-256 (gizli önekli) ─────────────────────────
    private static final int[] SHA256_INITIAL = {
        0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A, 0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19};
    private static final int[] SHA256_STATE = {
        0xFD9FBEA2, 0x91243CE7, 0xBE499094, 0xCD2E1E0A, 0x6C006F49, 0x04BD35AB, 0xFEB0A7E4, 0x03EFFBD2};
    private static final int[] SHA256_SCHEDULE = {
        0xEB24BF9E, 0x1558691F, 0xA0C09EE2, 0x0CFA32BA, 0xA622EE8C, 0xD1DD9491, 0xC0DD25A0,
        0xF9E70AB6, 0xF0C31573, 0x7058CE4E, 0x7188E606, 0x00E5AB33, 0xD258B060, 0x72766564};
    private static final int[] K = {
        0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5, 0x3956C25B, 0x59F111F1, 0x923F82A4, 0xAB1C5ED5,
        0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3, 0x72BE5D74, 0x80DEB1FE, 0x9BDC06A7, 0xC19BF174,
        0xE49B69C1, 0xEFBE4786, 0x0FC19DC6, 0x240CA1CC, 0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
        0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7, 0xC6E00BF3, 0xD5A79147, 0x06CA6351, 0x14292967,
        0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13, 0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85,
        0xA2BFE8A1, 0xA81A664B, 0xC24B8B70, 0xC76C51A3, 0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070,
        0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5, 0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
        0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208, 0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2};
    private static final int SHA256_ADJUSTMENT = 0xC9DC06A7;
    private static final int[] K_BLOCK;
    static {
        K_BLOCK = K.clone();
        K_BLOCK[14] = SHA256_ADJUSTMENT;
    }
    private static final int SIGMA0_ADJ = 0x059C0B80;
    private static final int SIGMA1_ADJ = 0x000B92C0;

    private static int sigma0(int y) { return Integer.rotateRight(y, 7) ^ Integer.rotateRight(y, 18) ^ (y >>> 3); }
    private static int sigma1(int x) { return Integer.rotateRight(x, 17) ^ Integer.rotateRight(x, 19) ^ (x >>> 10); }

    private static int[] rounds(int[] state, int[] w, int firstRound) {
        int[] k = firstRound == 14 ? K_BLOCK : K;
        int a = state[0], b = state[1], c = state[2], d = state[3];
        int e = state[4], f = state[5], g = state[6], h = state[7];
        for (int i = firstRound; i < 64; i++) {
            int s1 = Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25);
            int ch = g ^ (e & (f ^ g));
            int t1 = h + s1 + ch + k[i] + w[i];
            int s0 = Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22);
            int maj = (a & b) | (c & (a | b));
            int t2 = s0 + maj;
            h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
        }
        return new int[]{a, b, c, d, e, f, g, h};
    }

    private static void expand(int[] w, int first) {
        for (int i = first; i < 64; i++) {
            w[i] = sigma1(w[i - 2]) + w[i - 7] + sigma0(w[i - 15]) + w[i - 16];
        }
    }

    private static int be(byte[] d, int off, int len) {
        int v = 0;
        for (int i = 0; i < len; i++) v = (v << 8) | (d[off + i] & 0xff);
        return v;
    }

    private static int[] sha256Init(byte[] d7) {
        int[] w = new int[64];
        w[14] = be(d7, 0, 3);
        w[15] = be(d7, 3, 4);
        for (int i = 16; i < 30; i++) {
            int v = SHA256_SCHEDULE[i - 16];
            if (i - 2 >= 14) v += (i == 16) ? (sigma1(w[i - 2]) ^ SIGMA1_ADJ) : sigma1(w[i - 2]);
            if (i - 7 >= 14) v += w[i - 7];
            if (i - 15 >= 14) v += (i == 29) ? (sigma0(w[i - 15]) ^ SIGMA0_ADJ) : sigma0(w[i - 15]);
            w[i] = v;
        }
        w[30] = sigma1(w[28]) + w[23] + sigma0(w[15]) + w[14] + SHA256_ADJUSTMENT - K[14];
        expand(w, 31);
        int[] working = rounds(SHA256_STATE, w, 14);
        int[] out = new int[8];
        for (int i = 0; i < 8; i++) out[i] = SHA256_INITIAL[i] + working[i];
        return out;
    }

    static byte[] sha256Digest(byte[] data) {
        if (data.length < 7) throw new IllegalArgumentException("en az 7 bayt gerekli");
        long length = 57L + data.length;
        int rest = data.length - 7;
        int zeros = (int) Math.floorMod(55 - length, 64L);
        ByteBuffer p = ByteBuffer.allocate(rest + 1 + zeros + 8).order(ByteOrder.BIG_ENDIAN);
        p.put(data, 7, rest).put((byte) 0x80);
        for (int i = 0; i < zeros; i++) p.put((byte) 0);
        p.putLong(length * 8);
        byte[] padded = p.array();
        byte[] d7 = new byte[7];
        System.arraycopy(data, 0, d7, 0, 7);
        int[] state = sha256Init(d7);
        for (int off = 0; off < padded.length; off += 64) {
            int[] w = new int[64];
            for (int i = 0; i < 16; i++) w[i] = be(padded, off + i * 4, 4);
            expand(w, 16);
            int[] working = rounds(state, w, 0);
            for (int i = 0; i < 8; i++) state[i] += working[i];
        }
        ByteBuffer out = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN);
        for (int s : state) out.putInt(s);
        return out.array();
    }

    // ───────────────────────── CS64 ─────────────────────────
    private static final long MASK = 0xFFFFFFFFL;
    private static final long[][] CS64_COEF = {
        {0xE82E91B1L, 0xB32700D0L}, {0x44DE24C6L, 0x88DFF51DL}, {0x3BEB65BCL, 0x29514038L},
        {0xC89C5933L, 0xB328CBDFL}, {0x8D1EC211L, 0xD405B4D5L}, {0x314EF5D5L, 0x26E55F3CL},
        {0xE92491B1L, 0x607801C6L}, {0xF0A5B9D5L, 0x82B2C1FBL}, {0x06064CF3L, 0xFA51A3DAL},
        {0xDA79FA60L, 0x207CC464L}, {0xBED20560L, 0x3C3C74F3L}, {0x89F9C9F8L, 0xD2D14B61L},
        {0x35FA38C6L, 0xBB04A2C1L}, {0xCB49E3C6L, 0xC5626167L}};
    private static final long CS64_FACTOR = 0x82893933L;
    private static final long CS64_ADJ0 = 0xF2F90B1AL;
    private static final long CS64_ADJ1 = 0x0B1A0000L;

    private static long rol16(long v) {
        v &= MASK;
        return ((v << 16) | (v >>> 16)) & MASK;
    }

    private static long[] wordsLe4Even(byte[] data) {
        int padded = data.length + Math.floorMod(-data.length, 4);
        int n = padded / 4;
        if (n == 0) return new long[0];
        int m = (n % 2 == 1) ? n + 1 : n;
        long[] words = new long[m];
        for (int i = 0; i < n; i++) {
            long v = 0;
            for (int j = 3; j >= 0; j--) {
                int idx = i * 4 + j;
                v = (v << 8) | (idx < data.length ? (data[idx] & 0xff) : 0);
            }
            words[i] = v;
        }
        return words;
    }

    static int[] cs64Digest(byte[] data, byte[] digest) {
        ByteBuffer bb = ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN);
        long keyA = (bb.getInt(0) & MASK) | 1;
        long keyB = (bb.getInt(4) & MASK) | 1;
        long[] factors = {(keyA * CS64_FACTOR) & MASK, (keyB * CS64_FACTOR) & MASK};

        byte[] withZero = new byte[data.length + 1];
        System.arraycopy(data, 0, withZero, 1, data.length);
        long[] words = wordsLe4Even(withZero);

        int total = CS64_COEF.length + words.length;
        long[] terms = new long[total];
        long[] offsets = new long[total];
        for (int i = 0; i < CS64_COEF.length; i++) {
            terms[i] = (CS64_COEF[i][0] * factors[i % 2]) & MASK;
            offsets[i] = CS64_COEF[i][1];
        }
        for (int i = 0; i < words.length; i++) {
            long word = words[i];
            long term = word * (i % 2 == 0 ? keyA : keyB);
            long offset = rol16(word) * (i % 2 == 0 ? 0xEF0569FBL : 0xC31713DBL);
            if (i == 0) {
                term += CS64_ADJ0 * factors[0];
                offset += CS64_ADJ1;
            }
            terms[CS64_COEF.length + i] = term & MASK;
            offsets[CS64_COEF.length + i] = offset & MASK;
        }
        long swapAcc = 0, swapLast = 0, state = 0, acc = 0;
        for (int i = 0; i < total; i += 2) {
            long x = terms[i], y = terms[i + 1];
            long t = rol16((offsets[i] + x) & MASK);
            long q = (t * 0x76F50F34L) & MASK;
            swapAcc += (rol16(q) * 0xC3EFEA97L + q) & MASK;
            t = rol16((offsets[i + 1] + y) & MASK);
            q = (t * 0x1881CE3CL) & MASK;
            swapLast = (rol16(q) * 0x35BD1EC9L + q) & MASK;
            swapAcc = (swapAcc + swapLast) & MASK;

            state = (state * keyA + x) & MASK;
            state = (rol16(state) * 0xCF98B111L) & MASK;
            state = (rol16(state) * 0x87085B9FL) & MASK;
            state = (rol16(state) * 0x12CEB96DL) & MASK;
            state = (rol16(state) * 0x257E1D83L) & MASK;
            acc += state;
            t = (state * keyB + y) & MASK;
            t = (rol16(t) * 0xA27416F5L) & MASK;
            t = (rol16(t) * 0xD38396FFL) & MASK;
            state = (rol16((rol16(t) * 0x7C932B89L) & MASK) * 0xBFA49F69L) & MASK;
            acc = (acc + state) & MASK;
        }
        return new int[]{(int) (swapLast ^ state), (int) (swapAcc ^ acc)};
    }
}
