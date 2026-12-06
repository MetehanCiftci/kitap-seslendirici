package com.metehan.kitapseslendirici.tts;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** MP3 dosyalarının başına eklenen ID3v2.3 etiketi: başlık, albüm, sanatçı, parça no, tür, kapak. */
public final class Id3 {
    private Id3() {}

    public static byte[] build(String title, String album, String artist, int track, int total, byte[] jpegCover) {
        return build(title, album, artist, track, total, jpegCover, null);
    }

    /** sozler: bölümün düz metni; USLT (şarkı sözü) etiketi olarak gömülür, bazı oynatıcılar gösterir. */
    public static byte[] build(String title, String album, String artist, int track, int total, byte[] jpegCover, String sozler) {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        textFrame(frames, "TIT2", title);
        textFrame(frames, "TALB", album);
        textFrame(frames, "TPE1", artist);
        textFrame(frames, "TRCK", track + "/" + total);
        textFrame(frames, "TCON", "Audiobook");
        if (jpegCover != null && jpegCover.length > 0) {
            ByteArrayOutputStream p = new ByteArrayOutputStream();
            p.write(0);                                            // ISO-8859-1
            byte[] mime = "image/jpeg".getBytes(StandardCharsets.ISO_8859_1);
            p.write(mime, 0, mime.length);
            p.write(0);
            p.write(3);                                            // ön kapak
            p.write(0);                                            // boş açıklama
            p.write(jpegCover, 0, jpegCover.length);
            frame(frames, "APIC", p.toByteArray());
        }
        if (sozler != null && !sozler.isEmpty()) {
            ByteArrayOutputStream p = new ByteArrayOutputStream();
            p.write(1);                                            // UTF-16
            p.write('t'); p.write('u'); p.write('r');              // dil
            p.write(0xFE); p.write(0xFF); p.write(0); p.write(0);  // boş açıklama (BOM + sonlandırıcı)
            byte[] metin = sozler.getBytes(StandardCharsets.UTF_16);
            p.write(metin, 0, metin.length); p.write(0); p.write(0);
            frame(frames, "USLT", p.toByteArray());
        }
        byte[] body = frames.toByteArray();
        ByteArrayOutputStream tag = new ByteArrayOutputStream(body.length + 10);
        tag.write('I'); tag.write('D'); tag.write('3');
        tag.write(3); tag.write(0); tag.write(0);                 // v2.3, bayrak yok
        int n = body.length;                                       // "synchsafe" boyut
        tag.write((n >> 21) & 0x7f); tag.write((n >> 14) & 0x7f); tag.write((n >> 7) & 0x7f); tag.write(n & 0x7f);
        tag.write(body, 0, body.length);
        return tag.toByteArray();
    }

    private static void textFrame(ByteArrayOutputStream out, String id, String value) {
        if (value == null || value.isEmpty()) return;
        byte[] utf16 = value.getBytes(StandardCharsets.UTF_16);   // BOM'lu UTF-16 (v2.3 uyumlu)
        byte[] p = new byte[utf16.length + 3];
        p[0] = 1;                                                  // UTF-16 kodlama
        System.arraycopy(utf16, 0, p, 1, utf16.length);
        // son iki bayt 0,0 = sonlandırıcı
        frame(out, id, p);
    }

    private static void frame(ByteArrayOutputStream out, String id, byte[] payload) {
        byte[] idb = id.getBytes(StandardCharsets.ISO_8859_1);
        out.write(idb, 0, 4);
        int n = payload.length;
        out.write((n >>> 24) & 0xff); out.write((n >>> 16) & 0xff); out.write((n >>> 8) & 0xff); out.write(n & 0xff);
        out.write(0); out.write(0);
        out.write(payload, 0, payload.length);
    }
}
