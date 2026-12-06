package com.metehan.kitapseslendirici;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.util.Base64;

import com.metehan.kitapseslendirici.tts.EdgeTts;
import com.metehan.kitapseslendirici.tts.Id3;
import com.metehan.kitapseslendirici.tts.Mp3Util;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Arka planda (ekran kapalıyken de) çalışan ön plan servisi.
 * İş dosyasını (is.json) okur, parçaları Edge TTS ile seslendirir, her bölümü
 * ID3 etiketli tek bir MP3 olarak Music/Sesli Kitaplar/<Kitap>/ klasörüne yazar.
 * Seslendirilen parçalar önbellekte tutulur: yarıda kalırsa kaldığı yerden devam eder.
 */
public class DonusturmeServisi extends Service {

    public static final String EYLEM_BASLA = "basla";
    public static final String EYLEM_DURDUR = "durdur";
    private static final String KANAL = "donusturme";
    private static final int BILDIRIM_ID = 7;
    private static final int ESZAMANLI = 3;

    private volatile boolean iptal = false;
    private Thread isci;
    private PowerManager.WakeLock kilit;
    private long sonBildirim = 0;

    public static File isDosyasi(Context c) { return new File(c.getFilesDir(), "is.json"); }
    public static File ilerlemeDosyasi(Context c) { return new File(c.getFilesDir(), "biten_bolumler.json"); }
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
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(BILDIRIM_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(BILDIRIM_ID, n);
        }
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

    // ───────────────────────── asıl iş ─────────────────────────
    private void calis() {
        try {
            String isMetni = new String(Files.readAllBytes(isDosyasi(this).toPath()), StandardCharsets.UTF_8);
            JSONObject is = new JSONObject(isMetni);
            String isOzeti = ozet(isMetni);
            String kitapAdi = is.optString("kitapAdi", "Kitap");
            String yazar = is.optString("yazar", "");
            String klasorAdi = is.optString("klasor", "Kitap");
            String ses = is.getString("ses");
            int hiz = is.optInt("hiz", 0);
            String hizYazi = String.format(Locale.ROOT, "%+d%%", hiz);
            byte[] kapak = null;
            String kapakB64 = is.optString("kapak", "");
            if (!kapakB64.isEmpty()) {
                try { kapak = Base64.decode(kapakB64, Base64.DEFAULT); } catch (IllegalArgumentException ignored) { }
            }
            JSONArray bolumler = is.getJSONArray("bolumler");
            int n = bolumler.length();
            String goreliYol = Environment.DIRECTORY_MUSIC + "/Sesli Kitaplar/" + klasorAdi + "/";
            Durum.klasor = goreliYol;

            // Daha önce aynı iş için bitmiş bölümler (yarıda kalmış işe devam)
            Set<Integer> biten = new HashSet<>();
            File ilerleme = ilerlemeDosyasi(this);
            if (ilerleme.exists()) {
                JSONObject o = new JSONObject(new String(Files.readAllBytes(ilerleme.toPath()), StandardCharsets.UTF_8));
                if (isOzeti.equals(o.optString("is"))) {
                    JSONArray a = o.optJSONArray("biten");
                    if (a != null) for (int i = 0; i < a.length(); i++) biten.add(a.getInt(i));
                    Durum.ilkDosya = o.optString("ilkDosya", "");
                }
            }

            // Toplam parça sayısı (ilerleme yüzdesi için)
            int toplamParca = 0;
            for (int i = 0; i < n; i++) toplamParca += bolumler.getJSONObject(i).getJSONArray("parcalar").length();
            AtomicInteger bitenParca = new AtomicInteger(0);
            for (int i : biten) if (i < n) bitenParca.addAndGet(bolumler.getJSONObject(i).getJSONArray("parcalar").length());
            final int toplam = Math.max(1, toplamParca);

            File onbellek = parcaKlasoru(this);
            if (!onbellek.exists() && !onbellek.mkdirs()) throw new IOException("Önbellek klasörü oluşturulamadı");
            ExecutorService havuz = Executors.newFixedThreadPool(ESZAMANLI);
            EdgeTts tts = new EdgeTts();
            int basamak = Math.max(2, String.valueOf(n).length());
            try {
                for (int bi = 0; bi < n && !iptal; bi++) {
                    if (biten.contains(bi)) continue;
                    JSONObject b = bolumler.getJSONObject(bi);
                    String baslik = b.optString("baslik", "Bölüm " + (bi + 1));
                    JSONArray parcalar = b.getJSONArray("parcalar");
                    List<File> dosyalar = new ArrayList<>();
                    List<Future<?>> isler = new ArrayList<>();
                    for (int pi = 0; pi < parcalar.length(); pi++) {
                        final String metin = parcalar.getString(pi);
                        final File f = new File(onbellek, ozet(ses + "|" + hizYazi + "|" + metin) + ".mp3");
                        dosyalar.add(f);
                        final int bolumNo = bi + 1;
                        isler.add(havuz.submit(() -> {
                            if (iptal) return null;
                            if (!(f.exists() && f.length() > 0)) {
                                byte[] mp3 = tts.synthesize(metin, ses, hizYazi);
                                File gecici = new File(f.getPath() + ".part");
                                try (FileOutputStream o = new FileOutputStream(gecici)) { o.write(mp3); }
                                if (!gecici.renameTo(f)) throw new IOException("Önbellek yazılamadı");
                            }
                            int k = bitenParca.incrementAndGet();
                            ilerlet(0.97 * k / toplam, "Seslendiriliyor… " + k + " / " + toplam
                                    + " parça (bölüm " + bolumNo + " / " + n + ")");
                            return null;
                        }));
                    }
                    for (Future<?> f : isler) {
                        try {
                            f.get();
                        } catch (java.util.concurrent.ExecutionException e) {
                            Throwable c = e.getCause() != null ? e.getCause() : e;
                            throw new IOException(c.getMessage(), c);
                        }
                    }
                    if (iptal) break;

                    String ad = String.format(Locale.ROOT, "%0" + basamak + "d", bi + 1) + " - " + dosyaAdi(baslik, 50) + ".mp3";
                    Uri uri = bolumYaz(goreliYol, ad, baslik, kitapAdi, yazar, bi + 1, n, kapak, dosyalar);
                    if (bi == 0 || Durum.ilkDosya.isEmpty()) Durum.ilkDosya = uri.toString();
                    biten.add(bi);
                    JSONObject o = new JSONObject();
                    o.put("is", isOzeti);
                    o.put("biten", new JSONArray(biten));
                    o.put("ilkDosya", Durum.ilkDosya);
                    Files.write(ilerleme.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
                    for (File f : dosyalar) //noinspection ResultOfMethodCallIgnored
                        f.delete();
                }
            } finally {
                havuz.shutdownNow();
            }

            if (iptal) {
                Durum.mesaj = "Durduruldu. Tekrar başlatınca kaldığı yerden devam eder.";
                bitir("Durduruldu", false);
                return;
            }
            // Tamamlandı: iş dosyalarını temizle
            //noinspection ResultOfMethodCallIgnored
            isDosyasi(this).delete();
            //noinspection ResultOfMethodCallIgnored
            ilerleme.delete();
            Durum.oran = 1;
            Durum.bitti = true;
            Durum.mesaj = "Bitti! " + n + " bölüm hazır: Müzik › Sesli Kitaplar › " + klasorAdi;
            bitir("Sesli kitap hazır: " + kitapAdi, true);
        } catch (Throwable e) {
            String m = e.getMessage() != null ? e.getMessage() : e.toString();
            Durum.hata = m;
            Durum.mesaj = "Hata: " + m;
            bitir("Hata: " + m, true);
        }
    }

    private Uri bolumYaz(String goreliYol, String ad, String baslik, String album, String yazar,
                         int no, int toplam, byte[] kapak, List<File> parcalar) throws IOException {
        ContentResolver cr = getContentResolver();
        Uri koleksiyon = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        // Aynı adlı eski dosya varsa (yarıda kalmış iş) sil
        try (Cursor c = cr.query(koleksiyon, new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{goreliYol, ad}, null)) {
            if (c != null) while (c.moveToNext()) {
                try { cr.delete(Uri.withAppendedPath(koleksiyon, String.valueOf(c.getLong(0))), null, null); }
                catch (SecurityException ignored) { }
            }
        } catch (Exception ignored) { }

        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, ad);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, goreliYol);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        v.put(MediaStore.Audio.Media.TITLE, baslik);
        v.put(MediaStore.Audio.Media.ALBUM, album);
        if (!yazar.isEmpty()) v.put(MediaStore.Audio.Media.ARTIST, yazar);
        v.put(MediaStore.Audio.Media.IS_AUDIOBOOK, 1);
        v.put(MediaStore.Audio.Media.IS_MUSIC, 0);
        Uri uri = cr.insert(koleksiyon, v);
        if (uri == null) throw new IOException("Dosya oluşturulamadı: " + ad);
        try (OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) throw new IOException("Dosyaya yazılamadı: " + ad);
            out.write(Id3.build(baslik, album, yazar.isEmpty() ? album : yazar, no, toplam, kapak));
            for (File f : parcalar) {
                byte[] d = Files.readAllBytes(f.toPath());
                int[] r = Mp3Util.cleanRange(d);
                out.write(d, r[0], r[1] - r[0]);
            }
        } catch (IOException e) {
            cr.delete(uri, null, null);
            throw e;
        }
        ContentValues bitti = new ContentValues();
        bitti.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, bitti, null, null);
        return uri;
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
