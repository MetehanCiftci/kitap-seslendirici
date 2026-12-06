package com.metehan.kitapseslendirici;

import android.app.PendingIntent;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Uygulama içi sesli kitap oynatıcısı (Media3 / ExoPlayer).
 * Arka planda ve ekran kilitliyken çalar; bildirimden, kilit ekranından ve kulaklık tuşlarından yönetilir.
 * Her kitapta kaldığın yeri (bölüm + saniye) kitaplik/<id>/konum.json'a kaydeder.
 */
public class OynaticiServisi extends MediaSessionService {

    static volatile OynaticiServisi ornek;
    /** Arayüzün okuduğu anlık durum (ana iş parçacığı 250 ms'de bir günceller). */
    static volatile String durumJson = "{\"kitapId\":\"\"}";

    private ExoPlayer oynatici;
    private MediaSession oturum;
    private final Handler h = new Handler(Looper.getMainLooper());
    private String kitapId = "";
    private long uykuBitis = 0;
    private boolean uykuBolumSonu = false;
    private long sonKayit = 0;

    private final Runnable tik = new Runnable() {
        @Override public void run() {
            if (uykuBitis > 0 && System.currentTimeMillis() >= uykuBitis) {
                uykuBitis = 0;
                oynatici.pause();
            }
            if (oynatici.isPlaying() && System.currentTimeMillis() - sonKayit > 5000) konumKaydet();
            durumGuncelle();
            h.postDelayed(this, 250);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        oynatici = new ExoPlayer.Builder(this)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setSeekBackIncrementMs(15_000)
                .setSeekForwardIncrementMs(30_000)
                .build();
        Intent ac = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 2, ac, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        oturum = new MediaSession.Builder(this, oynatici).setSessionActivity(pi).build();
        addSession(oturum);
        oynatici.addListener(new Player.Listener() {
            @Override public void onIsPlayingChanged(boolean isPlaying) {
                if (!isPlaying) konumKaydet();
                durumGuncelle();
            }
            @Override public void onMediaItemTransition(MediaItem item, int reason) {
                if (uykuBolumSonu && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    uykuBolumSonu = false;
                    oynatici.pause();
                }
                konumKaydet();
            }
        });
        ornek = this;
        h.post(tik);
    }

    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) { return oturum; }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!oynatici.getPlayWhenReady() || oynatici.getMediaItemCount() == 0) stopSelf();
    }

    @Override
    public void onDestroy() {
        konumKaydet();
        h.removeCallbacks(tik);
        ornek = null;
        durumJson = "{\"kitapId\":\"\"}";
        oturum.release();
        oynatici.release();
        super.onDestroy();
    }

    // ───────────────────────── arayüzden gelen komutlar (ana iş parçacığında) ─────────────────────────

    /** Kitabı yükler; bolum < 0 ise kayıtlı konumdan başlar. */
    void kitapAc(String id, int bolum, long ms, boolean oynat) {
        JSONObject kitap = Kitaplik.oku(new File(Kitaplik.klasor(this, id), "kitap.json"));
        if (kitap == null) return;
        if (bolum < 0) {
            JSONObject k = Kitaplik.oku(new File(Kitaplik.klasor(this, id), "konum.json"));
            bolum = k != null ? k.optInt("bolum", 0) : 0;
            ms = k != null ? k.optLong("ms", 0) : 0;
        }
        konumKaydet();
        List<MediaItem> liste = ogeler(id, kitap, 0);
        if (liste.isEmpty()) return;
        kitapId = id;
        bolum = Math.max(0, Math.min(bolum, liste.size() - 1));
        oynatici.setMediaItems(liste, bolum, Math.max(0, ms));
        oynatici.prepare();
        if (oynat) oynatici.play();
        durumGuncelle();
    }

    /** Dönüştürme sürerken yeni hazır olan bölümleri sıraya ekler. */
    void listeyiGuncelle(String id) {
        if (!id.equals(kitapId)) return;
        JSONObject kitap = Kitaplik.oku(new File(Kitaplik.klasor(this, id), "kitap.json"));
        if (kitap == null) return;
        int mevcut = oynatici.getMediaItemCount();
        List<MediaItem> yeni = ogeler(id, kitap, mevcut);
        if (yeni.isEmpty()) return;
        boolean bekliyordu = oynatici.getPlaybackState() == Player.STATE_ENDED && oynatici.getPlayWhenReady();
        oynatici.addMediaItems(yeni);
        if (bekliyordu) {                      // hazır bölümler bitmiş, yenisi gelince kaldığı yerden sürdür
            oynatici.seekTo(mevcut, 0);
            oynatici.prepare();
            oynatici.play();
        }
        durumGuncelle();
    }

    void komut(String ad, double a, double b) {
        if (oynatici.getMediaItemCount() == 0) return;
        switch (ad) {
            case "oynat": oynatici.play(); break;
            case "duraklat": oynatici.pause(); break;
            case "ileri": oynatici.seekTo(Math.min(oynatici.getCurrentPosition() + (long) (a * 1000),
                    Math.max(0, oynatici.getDuration() - 500))); break;
            case "geri": oynatici.seekTo(Math.max(0, oynatici.getCurrentPosition() - (long) (a * 1000))); break;
            case "sar": {
                int i = (int) a;
                if (i >= 0 && i < oynatici.getMediaItemCount()) oynatici.seekTo(i, Math.max(0, (long) b));
                break;
            }
            case "hiz": oynatici.setPlaybackSpeed((float) Math.max(0.5, Math.min(3.0, a))); break;
            case "uyku":
                uykuBolumSonu = a < 0;
                uykuBitis = a > 0 ? System.currentTimeMillis() + (long) (a * 60_000) : 0;
                break;
            default: break;
        }
        konumKaydet();
        durumGuncelle();
    }

    // ───────────────────────── yardımcılar ─────────────────────────
    private List<MediaItem> ogeler(String id, JSONObject kitap, int baslangic) {
        List<MediaItem> l = new ArrayList<>();
        JSONArray b = kitap.optJSONArray("bolumler");
        if (b == null) return l;
        byte[] kapak = null;
        try {
            File k = new File(Kitaplik.klasor(this, id), "kapak.jpg");
            if (k.exists()) kapak = Files.readAllBytes(k.toPath());
        } catch (Exception ignored) { }
        for (int i = baslangic; i < b.length(); i++) {
            JSONObject x = b.optJSONObject(i);
            if (x == null || !x.optBoolean("hazir") || x.optString("uri").isEmpty()) break;   // hazır bölümler sırayla
            MediaMetadata.Builder m = new MediaMetadata.Builder()
                    .setTitle(x.optString("baslik"))
                    .setAlbumTitle(kitap.optString("kitapAdi"))
                    .setArtist(kitap.optString("yazar").isEmpty() ? kitap.optString("kitapAdi") : kitap.optString("yazar"))
                    .setTrackNumber(i + 1)
                    .setTotalTrackCount(b.length());
            if (kapak != null) m.setArtworkData(kapak, MediaMetadata.PICTURE_TYPE_FRONT_COVER);
            l.add(new MediaItem.Builder()
                    .setMediaId(id + "/" + i)
                    .setUri(Uri.parse(x.optString("uri")))
                    .setMediaMetadata(m.build())
                    .build());
        }
        return l;
    }

    private void konumKaydet() {
        if (kitapId.isEmpty() || oynatici == null || oynatici.getMediaItemCount() == 0) return;
        sonKayit = System.currentTimeMillis();
        try {
            JSONObject o = new JSONObject();
            o.put("bolum", oynatici.getCurrentMediaItemIndex());
            o.put("ms", oynatici.getCurrentPosition());
            o.put("zaman", System.currentTimeMillis());
            Kitaplik.yaz(new File(Kitaplik.klasor(this, kitapId), "konum.json"), o.toString());
        } catch (Exception ignored) { }
    }

    private void durumGuncelle() {
        long sure = oynatici.getDuration();
        long kalan = uykuBitis > 0 ? Math.max(0, uykuBitis - System.currentTimeMillis()) : 0;
        durumJson = String.format(Locale.ROOT,
                "{\"kitapId\":%s,\"bolum\":%d,\"bolumSayisi\":%d,\"konumMs\":%d,\"sureMs\":%d,\"caliyor\":%b,"
                        + "\"yukleniyor\":%b,\"hiz\":%.2f,\"uykuKalanMs\":%d,\"uykuBolumSonu\":%b}",
                Kitaplik.jsonMetin(kitapId), oynatici.getCurrentMediaItemIndex(), oynatici.getMediaItemCount(),
                oynatici.getCurrentPosition(), sure == C.TIME_UNSET ? 0 : sure, oynatici.isPlaying(),
                oynatici.getPlaybackState() == Player.STATE_BUFFERING, oynatici.getPlaybackParameters().speed,
                kalan, uykuBolumSonu);
    }
}
