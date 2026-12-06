package com.metehan.kitapseslendirici.tts;

import java.util.List;
import java.util.Locale;

/**
 * Bir parçadaki cümlelerin ses içinde nerede başladığını bulur.
 * Edge'in kendi cümle sınırlarını (metin + zaman) bizim cümlelerimizle harf dizisi üzerinden eşler;
 * Edge farklı yerden bölse bile, sınırın içinde harf oranına göre ara değer bulunur.
 * Zamanlama hiç gelmezse süre, harf sayısına orantılı dağıtılır.
 */
public final class Hizalama {
    private Hizalama() {}

    private static final Locale TR = Locale.forLanguageTag("tr-TR");

    static String sade(String s) {
        StringBuilder b = new StringBuilder(s.length());
        String k = s.toLowerCase(TR);
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (Character.isLetterOrDigit(c)) b.append(c);
        }
        return b.toString();
    }

    /**
     * @param cumleler   parçadaki cümleler (sırayla)
     * @param sinirlar   Edge'in bildirdiği cümle sınırları (parçanın başına göre saniye)
     * @param parcaSure  parçanın ses süresi (saniye)
     * @return her cümlenin başlangıç saniyesi (parçanın başına göre), artan sırada
     */
    public static double[] baslangiclar(List<String> cumleler, List<EdgeTts.Sinir> sinirlar, double parcaSure) {
        int n = cumleler.size();
        double[] t = new double[n];
        StringBuilder tum = new StringBuilder();
        int[] pos = new int[n];
        for (int i = 0; i < n; i++) {
            pos[i] = tum.length();
            tum.append(sade(cumleler.get(i)));
        }
        String N = tum.toString();
        int L = Math.max(1, N.length());

        // Edge sınırlarını harf dizisinde konumla
        int m = sinirlar == null ? 0 : sinirlar.size();
        int[] bPos = new int[m];
        int[] bLen = new int[m];
        int imlec = 0, bulunan = 0;
        for (int j = 0; j < m; j++) {
            String s = sade(sinirlar.get(j).metin);
            bPos[j] = -1;
            if (s.isEmpty()) continue;
            int q = N.indexOf(s, imlec);
            if (q < 0 && s.length() > 12) q = N.indexOf(s.substring(0, 12), imlec);   // kısmen farklıysa başından ara
            if (q >= 0 && q - imlec < 400) {
                bPos[j] = q;
                bLen[j] = Math.max(1, s.length());
                imlec = q + s.length();
                bulunan++;
            }
        }

        for (int i = 0; i < n; i++) {
            double deger;
            int p = pos[i];
            int j = -1;
            for (int k = 0; k < m; k++) if (bPos[k] >= 0 && bPos[k] <= p) j = k;
            if (bulunan > 0 && j >= 0) {
                EdgeTts.Sinir b = sinirlar.get(j);
                double oran = Math.min(1.0, (double) (p - bPos[j]) / bLen[j]);
                deger = b.bas + b.sure * oran;
            } else if (bulunan > 0) {
                deger = 0;                                   // ilk sınırdan önce
            } else {
                deger = parcaSure * p / L;                   // zamanlama yok: orantılı
            }
            t[i] = Math.max(0, Math.min(deger, parcaSure));
        }
        for (int i = 1; i < n; i++) if (t[i] < t[i - 1]) t[i] = t[i - 1];
        return t;
    }
}
