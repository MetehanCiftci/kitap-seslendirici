package com.metehan.kitapseslendirici.tts;

import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.Test;

/** Gerçek Edge sunucusunda: cümle zamanlamaları geliyor mu, aynı anda kaç kanal ne kadar hızlı? */
public class EdgeHizTest {

    private static String metin(int tohum) {
        String[] c = {"Şehrin üzerine çöken sis, ırmaktan gelen rüzgârla yavaşça dağılıyordu.",
                "Genç adam çantasını omzuna attı ve uzun yola koyuldu.",
                "Herkes onun neden gittiğini merak ediyordu, ama kimse sormaya cesaret edemiyordu.",
                "Öğleden sonra güneş açtığında köyün çocukları meydanda toplandı.",
                "Ağaçların arasından süzülen ışık, toprağa altın rengi lekeler bırakıyordu."};
        StringBuilder sb = new StringBuilder();
        int i = tohum;
        while (sb.length() < 2200) sb.append(c[(i++) % c.length]).append(' ');
        return sb.toString().trim();
    }

    @Test
    public void zamanlamaGeliyor() throws Exception {
        EdgeTts.Sonuc r = new EdgeTts().synthesizeDetayli(
                "Birinci cümle burada. İkinci cümle biraz daha uzun olsun! Üçüncü cümle de soru mu?", "tr-TR-AhmetNeural", "+0%");
        System.out.println("SINIRLAR: " + r.sinirlar.size());
        for (EdgeTts.Sinir s : r.sinirlar) System.out.printf("  %.2f +%.2f %s%n", s.bas, s.sure, s.metin);
        System.out.printf("SES SURESI: %.2f sn%n", Mp3Util.sureSaniye(r.ses));
        assertTrue("cümle zamanlaması gelmedi", r.sinirlar.size() >= 2);
    }

    private static double[] calistir(int kanal, int adet) throws Exception {
        ExecutorService h = Executors.newFixedThreadPool(kanal);
        List<Future<Double>> f = new ArrayList<>();
        long t0 = System.nanoTime();
        for (int i = 0; i < adet; i++) {
            final int k = i;
            f.add(h.submit(() -> Mp3Util.sureSaniye(new EdgeTts().synthesize(metin(k), "tr-TR-AhmetNeural", "+0%"))));
        }
        double ses = 0;
        for (Future<Double> x : f) ses += x.get();
        double gecen = (System.nanoTime() - t0) / 1e9;
        h.shutdown();
        return new double[]{ses, gecen};
    }

    @Test
    public void hizOlcumu() throws Exception {
        double[] tek = calistir(1, 2);
        System.out.printf("HIZ 1 kanal: %.0f sn ses / %.1f sn = %.1fx%n", tek[0], tek[1], tek[0] / tek[1]);
        double[] alti = calistir(6, 12);
        System.out.printf("HIZ 6 kanal: %.0f sn ses / %.1f sn = %.1fx%n", alti[0], alti[1], alti[0] / alti[1]);
        double[] on = calistir(10, 20);
        System.out.printf("HIZ 10 kanal: %.0f sn ses / %.1f sn = %.1fx%n", on[0], on[1], on[0] / on[1]);
        assertTrue(alti[0] > 0);
    }
}
