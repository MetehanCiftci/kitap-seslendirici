package com.metehan.kitapseslendirici;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.util.Base64;

import com.metehan.kitapseslendirici.tts.EdgeTts;
import com.metehan.kitapseslendirici.tts.Hizalama;
import com.metehan.kitapseslendirici.tts.Id3;
import com.metehan.kitapseslendirici.tts.MiniJson;
import com.metehan.kitapseslendirici.tts.Mp3Util;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ekran kapalıyken de çalışan ön plan servisi.
 * Bütün kitabın parçalarını aynı anda birkaç kanaldan seslendirir; bölümler sırayla hazır oldukça:
 *   • Müzik/Sesli Kitaplar/<Kitap>/NN - Başlık.mp3   (kapak + etiket + gömülü metin)
 *   • İndirilenler/Sesli Kitaplar/<Kitap>/NN - Başlık.lrc (zaman damgalı transkript) ve kitabın .txt metni
 *   • uygulama içi kitaplık kaydı (oynatıcı ve eşlikli transkript için cümle zamanları)
 * Seslendirilen parçalar önbellekte tutulur; yarıda kalırsa kaldığı yerden devam eder.
 */
public class DonusturmeServisi extends Service {

    public static final String EYLEM_BASLA = "basla";
    public static final String EYLEM_DURDUR = "durdur";
    private static final String KANAL = "donusturme";
    private static final int BILDIRIM_ID = 7;
    static final int ESZAMANLI = 8;

    private volatile boolean iptal = false;
    private Thread isci;
    private PowerManager.WakeLock kilit;
    private long sonBildirim = 0;

    public static File isDosyasi(Context c) { return new File(c.getFilesDir(), "is.json"); }
    public static File parcaKlasoru(Context c) { return new File(c.getFilesDir(), "parcalar"); }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(KANAL, "Seslendirme", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Sesli kitap dönüştürme ilerlemesi");
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String eylem = intent != null ? intent.getAction() : null;
        if (EYLEM_DURDUR.equals(eylem)) {
            iptal = true;
            Durum.mesaj = "Durduruluyor…";
            return START_NOT_STICKY;
        }
        Notification n = bildirim("Hazırlanıyor…", 0, true);
        if (Build.VERSION.SDK_INT >= 29) startForeground(BILDIRIM_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(BILDIRIM_ID, n);
        if (isci != null && isci.isAlive()) return START_NOT_STICKY;
        iptal = false;
        Durum.sifirla();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        kilit = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KitapSeslendirici:donusturme");
        kilit.acquire(6 * 60 * 60 * 1000L);
        isci = new Thread(this::calis, "donusturme");
        isci.start();
        return START_NOT_STICKY;
    }

    // ───────────────────────── parça modeli ─────────────────────────
    private static final class Parca {
        final List<String> sozlu = new ArrayList<>();   // seslendirilecek cümleler
        String metin;                                    // Edge'e gönderilen metin
        File ses, zaman;
        Future<?> is;
    }

    private static final class BolumIs {
        String baslik;
        int[] paragraf;                                   // cümle → paragraf no
        String[] cumle;                                   // cümle → görünen metin
        final List<Parca> parcalar = new ArrayList<>();
        final List<int[]> araliklar = new ArrayList<>();  // parça → [baş, son) cümle aralığı
    }

    private static final String CUMLE_SONU = ".!?…:;\"”»')";

    private static boolean sonlu(String s) {
        String t = s.trim();
        return !t.isEmpty() && CUMLE_SONU.indexOf(t.charAt(t.length() - 1)) >= 0;
    }

    // ───────────────────────── asıl iş ─────────────────────────
    private void calis() {
        File kitapDosyasi = null;
        JSONObject kitap = null;
        try {
            String isMetni = new String(Files.readAllBytes(isDosyasi(this).toPath()), StandardCharsets.UTF_8);
            JSONObject is = new JSONObject(isMetni);
            String isOzeti = ozet(isMetni);
            String kitapId = Kitaplik.guvenliId(is.getString("kitapId"));
            String kitapAdi = is.optString("kitapAdi", "Kitap");
            String yazar = is.optString("yazar", "");
            String klasorAdi = is.optString("klasor", "Kitap");
            String ses = is.getString("ses");
            int hiz = is.optInt("hiz", 0);
            String hizYazi = String.format(Locale.ROOT, "%+d%%", hiz);
            JSONArray bolumlerJ = is.getJSONArray("bolumler");
            int n = bolumlerJ.length();
            Durum.kitapId = kitapId;
            String muzikYolu = Environment.DIRECTORY_MUSIC + "/Sesli Kitaplar/" + klasorAdi + "/";
            String metinYolu = Environment.DIRECTORY_DOWNLOADS + "/Sesli Kitaplar/" + klasorAdi + "/";
            Durum.klasor = muzikYolu;

            // ── kitaplık kaydı (yeni iş ya da yarım kalanın devamı)
            File kitapKlasoru = Kitaplik.klasor(this, kitapId);
            kitapDosyasi = new File(kitapKlasoru, "kitap.json");
            kitap = Kitaplik.oku(kitapDosyasi);
            if (kitap == null || !isOzeti.equals(kitap.optString("isOzeti"))) {
                kitap = new JSONObject();
                kitap.put("id", kitapId);
                kitap.put("isOzeti", isOzeti);
                kitap.put("kitapAdi", kitapAdi);
                kitap.put("yazar", yazar);
                kitap.put("ses", ses);
                kitap.put("hiz", hiz);
                kitap.put("klasor", klasorAdi);
                kitap.put("olusturma", System.currentTimeMillis());
                JSONArray b = new JSONArray();
                for (int i = 0; i < n; i++) {
                    JSONObject x = new JSONObject();
                    x.put("baslik", bolumlerJ.getJSONObject(i).optString("baslik", "Bölüm " + (i + 1)));
                    x.put("hazir", false);
                    b.put(x);
                }
                kitap.put("bolumler", b);
            }
            kitap.put("durum", "donusuyor");
            kitap.put("hata", "");
            Kitaplik.yaz(kitapDosyasi, kitap.toString());
            byte[] kapak = null;
            String kapakB64 = is.optString("kapak", "");
            if (!kapakB64.isEmpty()) {
                try {
                    kapak = Base64.decode(kapakB64, Base64.DEFAULT);
                    Files.write(new File(kitapKlasoru, "kapak.jpg").toPath(), kapak);
                } catch (IllegalArgumentException ignored) { kapak = null; }
            }
            JSONArray kayitB = kitap.getJSONArray("bolumler");

            // ── parçaları hazırla
            File onbellek = parcaKlasoru(this);
            if (!onbellek.exists() && !onbellek.mkdirs()) throw new IOException("Önbellek klasörü oluşturulamadı");
            List<BolumIs> isler = new ArrayList<>();
            int toplamParca = 0, hazirParca = 0;
            for (int bi = 0; bi < n; bi++) {
                JSONObject bj = bolumlerJ.getJSONObject(bi);
                BolumIs b = new BolumIs();
                b.baslik = bj.optString("baslik", "Bölüm " + (bi + 1));
                JSONArray cj = bj.getJSONArray("cumleler");
                b.paragraf = new int[cj.length()];
                b.cumle = new String[cj.length()];
                for (int k = 0; k < cj.length(); k++) {
                    JSONArray c = cj.getJSONArray(k);
                    b.paragraf[k] = c.getInt(0);
                    b.cumle[k] = c.getString(1);
                }
                JSONArray pj = bj.getJSONArray("parcalar");
                for (int k = 0; k < pj.length(); k++) {
                    int a = pj.getJSONArray(k).getInt(0), z = pj.getJSONArray(k).getInt(1);
                    Parca p = new Parca();
                    StringBuilder sb = new StringBuilder();
                    for (int c = a; c < z; c++) {
                        String s = b.cumle[c];
                        boolean paragrafSonu = c + 1 >= b.cumle.length || b.paragraf[c + 1] != b.paragraf[c];
                        if (paragrafSonu && !sonlu(s)) s = s.trim() + ".";      // başlıktan sonra duraksın
                        p.sozlu.add(s);
                        if (sb.length() > 0) sb.append(b.paragraf[c] != b.paragraf[c - 1] ? "\n" : " ");
                        sb.append(s);
                    }
                    p.metin = sb.toString();
                    String h = ozet(ses + "|" + hizYazi + "|" + p.metin);
                    p.ses = new File(onbellek, h + ".mp3");
                    p.zaman = new File(onbellek, h + ".json");
                    b.parcalar.add(p);
                    b.araliklar.add(new int[]{a, z});
                }
                isler.add(b);
                boolean hazirBolum = kayitB.getJSONObject(bi).optBoolean("hazir");
                toplamParca += b.parcalar.size();
                if (hazirBolum) hazirParca += b.parcalar.size();
            }
            final int toplam = Math.max(1, toplamParca);
            AtomicInteger biten = new AtomicInteger(hazirParca);
            AtomicInteger hazirBolumSayisi = new AtomicInteger(0);
            for (int bi = 0; bi < n; bi++) if (kayitB.getJSONObject(bi).optBoolean("hazir")) hazirBolumSayisi.incrementAndGet();
            Durum.hazirBolum = hazirBolumSayisi.get();
            Durum.toplamBolum = n;

            // ── bütün kitabın parçalarını sıraya koy (aynı anda ESZAMANLI kanal)
            ExecutorService havuz = Executors.newFixedThreadPool(ESZAMANLI);
            EdgeTts tts = new EdgeTts();
            try {
                for (int bi = 0; bi < n; bi++) {
                    if (kayitB.getJSONObject(bi).optBoolean("hazir")) continue;
                    for (Parca p : isler.get(bi).parcalar) {
                        p.is = havuz.submit(() -> {
                            if (iptal) return null;
                            if (!(p.ses.exists() && p.ses.length() > 0 && p.zaman.exists())) {
                                EdgeTts.Sonuc r = tts.synthesizeDetayli(p.metin, ses, hizYazi);
                                StringBuilder j = new StringBuilder("[");
                                for (int k = 0; k < r.sinirlar.size(); k++) {
                                    EdgeTts.Sinir s = r.sinirlar.get(k);
                                    if (k > 0) j.append(',');
                                    j.append('[').append(String.format(Locale.ROOT, "%.3f,%.3f,", s.bas, s.sure))
                                            .append(MiniJson.quote(s.metin)).append(']');
                                }
                                j.append(']');
                                Files.write(p.zaman.toPath(), j.toString().getBytes(StandardCharsets.UTF_8));
                                File gecici = new File(p.ses.getPath() + ".part");
                                try (FileOutputStream o = new FileOutputStream(gecici)) { o.write(r.ses); }
                                if (!gecici.renameTo(p.ses)) throw new IOException("Önbellek yazılamadı");
                            }
                            int k = biten.incrementAndGet();
                            ilerlet(0.98 * k / toplam, "Seslendiriliyor… " + k + " / " + toplam + " parça • "
                                    + hazirBolumSayisi.get() + " / " + n + " bölüm hazır");
                            return null;
                        });
                    }
                }

                // ── bölümleri sırayla birleştir (ilk bölüm biter bitmez dinlenebilir)
                int basamak = Math.max(2, String.valueOf(n).length());
                for (int bi = 0; bi < n && !iptal; bi++) {
                    if (kayitB.getJSONObject(bi).optBoolean("hazir")) continue;
                    BolumIs b = isler.get(bi);
                    for (Parca p : b.parcalar) {
                        try {
                            p.is.get();
                        } catch (java.util.concurrent.ExecutionException e) {
                            Throwable c = e.getCause() != null ? e.getCause() : e;
                            throw new IOException(c.getMessage(), c);
                        }
                    }
                    if (iptal) break;
                    bolumuBirlestir(bi, n, basamak, b, kitapAdi, yazar, kapak, muzikYolu, metinYolu,
                            kitapKlasoru, kayitB.getJSONObject(bi));
                    Kitaplik.yaz(kitapDosyasi, kitap.toString());
                    Durum.hazirBolum = hazirBolumSayisi.incrementAndGet();
                    final String kid = kitapId;
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                        OynaticiServisi o = OynaticiServisi.ornek;   // dinleniyorsa yeni bölümü sıraya ekle
                        if (o != null) o.listeyiGuncelle(kid);
                    });
                    if (Durum.ilkDosya.isEmpty()) Durum.ilkDosya = kayitB.getJSONObject(bi).optString("uri");
                    for (Parca p : b.parcalar) {
                        //noinspection ResultOfMethodCallIgnored
                        p.ses.delete();
                        //noinspection ResultOfMethodCallIgnored
                        p.zaman.delete();
                    }
                }
            } finally {
                havuz.shutdownNow();
            }

            if (iptal) {
                kitap.put("durum", "durduruldu");
                Kitaplik.yaz(kitapDosyasi, kitap.toString());
                Durum.mesaj = "Durduruldu. Tekrar başlatınca kaldığı yerden devam eder.";
                bitir("Durduruldu", false);
                return;
            }

            // ── kitabın tüm metni (.txt)
            try {
                StringBuilder txt = new StringBuilder(kitapAdi).append(yazar.isEmpty() ? "" : "\n" + yazar).append("\n\n");
                for (int bi = 0; bi < n; bi++) {
                    BolumIs b = isler.get(bi);
                    txt.append("\n").append(b.baslik).append("\n\n").append(duzMetin(b)).append("\n");
                }
                byte[] tb = txt.toString().getBytes(StandardCharsets.UTF_8);
                Uri u = Kitaplik.medyaYaz(this, MediaStore.Downloads.EXTERNAL_CONTENT_URI, metinYolu,
                        DonusturmeServisi.dosyaAdi(kitapAdi, 60) + ".txt", "text/plain", null, o -> o.write(tb));
                kitap.put("txt", u.toString());
            } catch (Exception ignored) { /* metin dosyası olmasa da kitap hazır */ }

            //noinspection ResultOfMethodCallIgnored
            isDosyasi(this).delete();
            kitap.put("durum", "hazir");
            Kitaplik.yaz(kitapDosyasi, kitap.toString());
            Durum.oran = 1;
            Durum.bitti = true;
            Durum.mesaj = "Bitti! " + n + " bölüm hazır.";
            bitir("Sesli kitap hazır: " + kitapAdi, true);
        } catch (Throwable e) {
            String m = e.getMessage() != null ? e.getMessage() : e.toString();
            Durum.hata = m;
            Durum.mesaj = "Hata: " + m;
            try {
                if (kitap != null && kitapDosyasi != null) {
                    kitap.put("durum", "hata");
                    kitap.put("hata", m);
                    Kitaplik.yaz(kitapDosyasi, kitap.toString());
                }
            } catch (Exception ignored) { }
            bitir("Hata: " + m, true);
        }
    }

    private static String duzMetin(BolumIs b) {
        StringBuilder s = new StringBuilder();
        for (int c = 0; c < b.cumle.length; c++) {
            if (c > 0) s.append(b.paragraf[c] != b.paragraf[c - 1] ? "\n\n" : " ");
            s.append(b.cumle[c]);
        }
        return s.toString();
    }

    /** Bir bölümün parçalarını tek MP3'te birleştirir, cümle zamanlarını hesaplar, transkriptleri yazar. */
    private void bolumuBirlestir(int bi, int n, int basamak, BolumIs b, String kitapAdi, String yazar, byte[] kapak,
                                 String muzikYolu, String metinYolu, File kitapKlasoru, JSONObject kayit) throws Exception {
        double[] zaman = new double[b.cumle.length];
        List<byte[]> sesler = new ArrayList<>();
        List<int[]> araliklar = new ArrayList<>();
        double kayma = 0;
        for (int k = 0; k < b.parcalar.size(); k++) {
            Parca p = b.parcalar.get(k);
            byte[] d = Files.readAllBytes(p.ses.toPath());
            int[] r = Mp3Util.cleanRange(d);
            double sure = Mp3Util.sureSaniye(d, r[0], r[1]);
            List<EdgeTts.Sinir> sinirlar = new ArrayList<>();
            try {
                List<Object> l = MiniJson.arr(MiniJson.parse(new String(Files.readAllBytes(p.zaman.toPath()), StandardCharsets.UTF_8)));
                if (l != null) for (Object o : l) {
                    List<Object> x = MiniJson.arr(o);
                    sinirlar.add(new EdgeTts.Sinir(((Number) x.get(0)).doubleValue(), ((Number) x.get(1)).doubleValue(), (String) x.get(2)));
                }
            } catch (Exception ignored) { }
            double[] t = Hizalama.baslangiclar(p.sozlu, sinirlar, sure);
            int a = b.araliklar.get(k)[0];
            for (int i = 0; i < t.length; i++) zaman[a + i] = kayma + t[i];
            kayma += sure;
            sesler.add(d);
            araliklar.add(r);
        }
        final double bolumSure = kayma;
        String ad = String.format(Locale.ROOT, "%0" + basamak + "d", bi + 1) + " - " + dosyaAdi(b.baslik, 50);

        ContentValues v = new ContentValues();
        v.put(MediaStore.Audio.Media.TITLE, b.baslik);
        v.put(MediaStore.Audio.Media.ALBUM, kitapAdi);
        if (!yazar.isEmpty()) v.put(MediaStore.Audio.Media.ARTIST, yazar);
        v.put(MediaStore.Audio.Media.IS_AUDIOBOOK, 1);
        v.put(MediaStore.Audio.Media.IS_MUSIC, 0);
        final String duz = duzMetin(b);
        Uri mp3 = Kitaplik.medyaYaz(this, MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                muzikYolu, ad + ".mp3", "audio/mpeg", v, out -> {
                    out.write(Id3.build(b.baslik, kitapAdi, yazar.isEmpty() ? kitapAdi : yazar, bi + 1, n, kapak, duz));
                    for (int k = 0; k < sesler.size(); k++) {
                        int[] r = araliklar.get(k);
                        out.write(sesler.get(k), r[0], r[1] - r[0]);
                    }
                });

        // Zaman damgalı transkript (.lrc) — birçok oynatıcı "şarkı sözü" olarak eşlikli gösterir
        StringBuilder lrc = new StringBuilder();
        lrc.append("[ti:").append(b.baslik).append("]\n[al:").append(kitapAdi).append("]\n");
        if (!yazar.isEmpty()) lrc.append("[ar:").append(yazar).append("]\n");
        for (int c = 0; c < b.cumle.length; c++) {
            int ms = (int) Math.round(zaman[c] * 1000);
            lrc.append(String.format(Locale.ROOT, "[%02d:%02d.%02d]", ms / 60000, (ms / 1000) % 60, (ms % 1000) / 10))
                    .append(b.cumle[c].replace('\n', ' ')).append('\n');
        }
        String lrcUri = "";
        try {
            byte[] lb = lrc.toString().getBytes(StandardCharsets.UTF_8);
            lrcUri = Kitaplik.medyaYaz(this, MediaStore.Downloads.EXTERNAL_CONTENT_URI, metinYolu, ad + ".lrc",
                    "application/octet-stream", null, o -> o.write(lb)).toString();
        } catch (Exception ignored) { }

        // Uygulama içi eşlikli transkript
        StringBuilder j = new StringBuilder("{\"baslik\":").append(MiniJson.quote(b.baslik))
                .append(",\"sure\":").append(String.format(Locale.ROOT, "%.3f", bolumSure)).append(",\"paragraflar\":[");
        for (int c = 0; c < b.cumle.length; c++) {
            boolean yeniParagraf = c == 0 || b.paragraf[c] != b.paragraf[c - 1];
            if (yeniParagraf) j.append(c == 0 ? "[" : "],[");
            else j.append(',');
            j.append('[').append(String.format(Locale.ROOT, "%.2f", zaman[c])).append(',').append(MiniJson.quote(b.cumle[c])).append(']');
        }
        j.append(b.cumle.length > 0 ? "]]}" : "]}");
        Kitaplik.yaz(new File(kitapKlasoru, "bolum_" + bi + ".json"), j.toString());

        kayit.put("hazir", true);
        kayit.put("uri", mp3.toString());
        kayit.put("lrc", lrcUri);
        kayit.put("sure", Math.round(bolumSure * 10) / 10.0);
        kayit.put("dosya", ad + ".mp3");
    }

    // ───────────────────────── yardımcılar ─────────────────────────
    private void ilerlet(double oran, String mesaj) {
        Durum.oran = oran;
        Durum.mesaj = mesaj;
        long simdi = System.currentTimeMillis();
        if (simdi - sonBildirim > 1000) {
            sonBildirim = simdi;
            getSystemService(NotificationManager.class).notify(BILDIRIM_ID, bildirim(mesaj, (int) (oran * 1000), true));
        }
    }

    private void bitir(String bildirimMetni, boolean kalici) {
        Durum.calisiyor = false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (kalici) getSystemService(NotificationManager.class).notify(BILDIRIM_ID + 1, bildirim(bildirimMetni, -1, false));
        if (kilit != null && kilit.isHeld()) kilit.release();
        stopSelf();
    }

    private Notification bildirim(String metin, int ilerleme1000, boolean surekli) {
        Intent ac = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pAc = PendingIntent.getActivity(this, 0, ac, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, KANAL)
                .setSmallIcon(R.drawable.ic_bildirim)
                .setContentTitle("Kitap Seslendirici")
                .setContentText(metin)
                .setStyle(new Notification.BigTextStyle().bigText(metin))
                .setContentIntent(pAc)
                .setOnlyAlertOnce(true)
                .setOngoing(surekli)
                .setAutoCancel(!surekli);
        if (surekli) {
            b.setProgress(1000, Math.max(0, ilerleme1000), ilerleme1000 < 0);
            Intent dur = new Intent(this, DonusturmeServisi.class).setAction(EYLEM_DURDUR);
            PendingIntent pDur = PendingIntent.getService(this, 1, dur, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, "Durdur", pDur).build());
        }
        return b.build();
    }

    static String ozet(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 10; i++) sb.append(String.format(Locale.ROOT, "%02x", h[i] & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    static String dosyaAdi(String s, int n) {
        s = s.replaceAll("['’`´]", "").replaceAll("[^\\p{L}\\p{N}\\s._-]", " ").replaceAll("\\s+", " ").trim();
        s = s.replaceAll("^[ .]+|[ .]+$", "");
        if (s.length() > n) s = s.substring(0, n).trim();
        return s.isEmpty() ? "Bolum" : s;
    }
}
