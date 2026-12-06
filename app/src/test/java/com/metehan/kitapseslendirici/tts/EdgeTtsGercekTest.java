package com.metehan.kitapseslendirici.tts;

import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;

import org.junit.Test;

/** GitHub derleme sunucusunda GERÇEK Edge TTS servisine bağlanıp Türkçe ses üretir. */
public class EdgeTtsGercekTest {

    private static void kaydet(String ad, byte[] mp3) throws Exception {
        File d = new File("build/edge-test");
        d.mkdirs();
        Files.write(new File(d, ad).toPath(), mp3);
    }

    @Test
    public void kisaTurkceMetin() throws Exception {
        byte[] mp3 = new EdgeTts().synthesize(
                "Merhaba! Bu, Kitap Seslendirici uygulamasının ses testidir. Ağaç, ışık, gölge, şemsiye, öğrenci.",
                "tr-TR-AhmetNeural", "+0%");
        kaydet("ahmet.mp3", mp3);
        assertTrue("çok kısa: " + mp3.length, mp3.length > 5000);
        assertTrue("MP3 değil", (mp3[0] & 0xff) == 0xff && (mp3[1] & 0xe0) == 0xe0);
    }

    @Test
    public void uzunMetinVeHizliOkuma() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) sb.append("Şehrin üzerine çöken sis, ırmaktan gelen rüzgârla dağılıyordu & köprü göründü. ");
        byte[] mp3 = new EdgeTts().synthesize(sb.toString(), "tr-TR-EmelNeural", "+25%");   // 4096 baytı aşar → 2 istek
        kaydet("emel_uzun.mp3", mp3);
        assertTrue("çok kısa: " + mp3.length, mp3.length > 50000);
    }
}
