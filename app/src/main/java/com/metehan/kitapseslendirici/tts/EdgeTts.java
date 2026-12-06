package com.metehan.kitapseslendirici.tts;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Microsoft Edge "sesli oku" servisine metin gönderip MP3 (24 kHz, 48 kbps, mono) alır.
 * edge-tts (Python) communicate.py'nin Java karşılığı.
 */
public final class EdgeTts {

    public static final String HOST = "speech.platform.bing.com";
    public static final String PATH = "/consumer/speech/synthesize/readaloud/edge/v1";

    /** Test için sunucu değiştirilebilir. */
    public String host = HOST;
    public int port = 443;
    public boolean tls = true;
    public int timeoutMs = 30_000;
    public int maxRetries = 3;

    public static final class TtsException extends IOException {
        public TtsException(String m) { super(m); }
        public TtsException(String m, Throwable c) { super(m, c); }
    }

    private static final int MAX_BYTES = 4096;

    /** Bir cümlenin ses içindeki yeri (saniye). */
    public static final class Sinir {
        public final double bas, sure;
        public final String metin;
        public Sinir(double bas, double sure, String metin) { this.bas = bas; this.sure = sure; this.metin = metin; }
    }

    /** Seslendirme sonucu: MP3 baytları + Edge'in bildirdiği cümle sınırları. */
    public static final class Sonuc {
        public final byte[] ses;
        public final List<Sinir> sinirlar;
        Sonuc(byte[] ses, List<Sinir> sinirlar) { this.ses = ses; this.sinirlar = sinirlar; }
    }

    /** Metni seslendirir, MP3 baytlarını döndürür. */
    public byte[] synthesize(String text, String voice, String rate) throws IOException, InterruptedException {
        return synthesizeDetayli(text, voice, rate).ses;
    }

    /** Metni seslendirir; ses + cümle zamanlamaları. Uzun metin birden çok isteğe bölünürse zamanlar kaydırılır. */
    public Sonuc synthesizeDetayli(String text, String voice, String rate) throws IOException, InterruptedException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        List<Sinir> tum = new ArrayList<>();
        for (String part : splitByBytes(escape(removeIncompatible(text)), MAX_BYTES)) {
            double kayma = Mp3Util.sureSaniye(all.toByteArray());
            Sonuc r = synthesizePart(part, voice, rate);
            for (Sinir b : r.sinirlar) tum.add(new Sinir(b.bas + kayma, b.sure, b.metin));
            all.write(r.ses);
        }
        return new Sonuc(all.toByteArray(), tum);
    }

    private Sonuc synthesizePart(String escapedText, String voice, String rate) throws IOException, InterruptedException {
        boolean drmRetried = false;
        IOException last = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                return streamOnce(escapedText, voice, rate);
            } catch (MiniWebSocket.HandshakeException e) {
                last = e;
                if (e.status == 403 && !drmRetried) {        // saat farkı olabilir → sunucu saatine göre düzelt
                    String date = e.headers.get("date");
                    Double server = parseHttpDate(date);
                    if (server != null) EdgeDrm.adjustClockSkew(server - EdgeDrm.unixNow());
                    drmRetried = true;
                    attempt--;                               // bu deneme sayılmasın
                    continue;
                }
                if (e.status == 403 || e.status == 401) throw new TtsException(
                        "Ses servisi isteği reddetti (" + e.status + "). Uygulamanın güncellenmesi gerekebilir.", e);
            } catch (IOException e) {
                last = e;
            }
            if (attempt < maxRetries) Thread.sleep(1500L * (1L << attempt));
        }
        throw new TtsException("Seslendirme başarısız: " + (last != null ? last.getMessage() : "bilinmeyen hata"), last);
    }

    private Sonuc streamOnce(String escapedText, String voice, String rate) throws IOException {
        String query = "?TrustedClientToken=" + EdgeDrm.TRUSTED_CLIENT_TOKEN
                + "&ConnectionId=" + connectId()
                + "&Sec-MS-GEC=" + EdgeDrm.generateSecMsGec()
                + "&Sec-MS-GEC-Version=" + EdgeDrm.SEC_MS_GEC_VERSION;
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Pragma", "no-cache");
        h.put("Cache-Control", "no-cache");
        h.put("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold");
        h.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
                + EdgeDrm.CHROMIUM_MAJOR_VERSION + ".0.0.0 Safari/537.36 Edg/" + EdgeDrm.CHROMIUM_MAJOR_VERSION + ".0.0.0");
        h.put("Accept-Encoding", "gzip, deflate, br, zstd");
        h.put("Accept-Language", "en-US,en;q=0.9");
        h.put("Cookie", "muid=" + EdgeDrm.generateMuid() + ";");

        try (MiniWebSocket ws = MiniWebSocket.connect(host, port, tls, PATH + query, h, timeoutMs, true)) {
            ws.sendText("X-Timestamp:" + dateToString() + "\r\n"
                    + "Content-Type:application/json; charset=utf-8\r\n"
                    + "Path:speech.config\r\n\r\n"
                    + "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{"
                    + "\"sentenceBoundaryEnabled\":\"true\",\"wordBoundaryEnabled\":\"false\"},"
                    + "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n");
            String ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>"
                    + "<voice name='" + voice + "'>"
                    + "<prosody pitch='+0Hz' rate='" + rate + "' volume='+0%'>"
                    + escapedText + "</prosody></voice></speak>";
            ws.sendText("X-RequestId:" + connectId() + "\r\n"
                    + "Content-Type:application/ssml+xml\r\n"
                    + "X-Timestamp:" + dateToString() + "Z\r\n"
                    + "Path:ssml\r\n\r\n" + ssml);

            ByteArrayOutputStream audio = new ByteArrayOutputStream();
            List<Sinir> sinirlar = new ArrayList<>();
            boolean turnEnded = false;
            while (true) {
                MiniWebSocket.Message m = ws.receive();
                if (m == null) break;
                if (!m.binary) {
                    String t = m.text();
                    int sep = t.indexOf("\r\n\r\n");
                    String path = headerValue(sep >= 0 ? t.substring(0, sep) : t, "Path");
                    if ("turn.end".equals(path)) { turnEnded = true; break; }
                    if ("audio.metadata".equals(path) && sep >= 0) zamanlamaOku(t.substring(sep + 4), sinirlar);
                } else {
                    byte[] d = m.data;
                    if (d.length < 2) continue;
                    int hl = ((d[0] & 0xff) << 8) | (d[1] & 0xff);
                    if (hl + 2 > d.length) continue;
                    String headers = new String(d, 2, hl, StandardCharsets.UTF_8);
                    if (!"audio".equals(headerValue(headers, "Path"))) continue;
                    if (headerValue(headers, "Content-Type") == null) continue;
                    audio.write(d, 2 + hl, d.length - 2 - hl);
                }
            }
            if (!turnEnded) throw new IOException(audio.size() > 0
                    ? "Bağlantı ses bitmeden kapandı" : "Sunucu ses göndermeden bağlantıyı kapattı");
            if (audio.size() == 0) throw new IOException("Sunucu ses göndermedi");
            return new Sonuc(audio.toByteArray(), sinirlar);
        }
    }

    /** {"Metadata":[{"Type":"SentenceBoundary","Data":{"Offset":..,"Duration":..,"text":{"Text":".."}}}]} */
    static void zamanlamaOku(String json, List<Sinir> hedef) {
        try {
            List<Object> liste = MiniJson.arr(MiniJson.obj(MiniJson.parse(json)).get("Metadata"));
            if (liste == null) return;
            for (Object o : liste) {
                java.util.Map<String, Object> m = MiniJson.obj(o);
                if (m == null) continue;
                Object tip = m.get("Type");
                if (!"SentenceBoundary".equals(tip) && !"WordBoundary".equals(tip)) continue;
                java.util.Map<String, Object> d = MiniJson.obj(m.get("Data"));
                if (d == null) continue;
                java.util.Map<String, Object> tx = MiniJson.obj(d.get("text"));
                String metin = tx != null && tx.get("Text") instanceof String ? unescapeXml((String) tx.get("Text")) : "";
                hedef.add(new Sinir(MiniJson.num(d.get("Offset"), 0) / 1e7, MiniJson.num(d.get("Duration"), 0) / 1e7, metin));
            }
        } catch (RuntimeException ignored) {
            // zamanlama bozuksa ses yine de kullanılır; eşleme orantılı yapılır
        }
    }

    static String unescapeXml(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }

    private static String headerValue(String headers, String name) {
        for (String line : headers.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).equals(name)) return line.substring(c + 1);
        }
        return null;
    }

    static String connectId() { return UUID.randomUUID().toString().replace("-", ""); }

    static String dateToString() {
        SimpleDateFormat f = new SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date((long) (EdgeDrm.unixNow() * 1000))) + " GMT+0000 (Coordinated Universal Time)";
    }

    static Double parseHttpDate(String s) {
        if (s == null) return null;
        try {
            SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("GMT"));
            return f.parse(s).getTime() / 1000.0;
        } catch (Exception e) {
            return null;
        }
    }

    static String removeIncompatible(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append((c <= 8 || c == 11 || c == 12 || (c >= 14 && c <= 31)) ? ' ' : c);
        }
        return b.toString();
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** UTF-8 bayt uzunluğu sınırını aşmayacak şekilde, mümkünse boşluktan böler; &...; varlıklarını bölmez. */
    static List<String> splitByBytes(String text, int maxBytes) {
        List<String> parts = new ArrayList<>();
        String rest = text.trim();
        while (!rest.isEmpty()) {
            if (rest.getBytes(StandardCharsets.UTF_8).length <= maxBytes) { parts.add(rest); break; }
            int bytes = 0, cut = 0;
            while (cut < rest.length()) {
                int cp = rest.codePointAt(cut);
                int n = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
                if (bytes + n > maxBytes) break;
                bytes += n;
                cut += Character.charCount(cp);
            }
            int space = rest.lastIndexOf(' ', cut);
            if (space > cut / 2) cut = space;
            int amp = rest.lastIndexOf('&', cut);
            if (amp >= 0 && rest.indexOf(';', amp) >= cut) cut = amp;   // varlığı bölme
            if (cut <= 0) cut = Math.max(1, Math.min(rest.length(), maxBytes / 4));
            String p = rest.substring(0, cut).trim();
            if (!p.isEmpty()) parts.add(p);
            rest = rest.substring(cut).trim();
        }
        return parts;
    }
}
