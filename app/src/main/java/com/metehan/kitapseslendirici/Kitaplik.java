package com.metehan.kitapseslendirici;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * Dönüştürülmüş kitapların uygulama içindeki kaydı.
 * filesDir/kitaplik/<kitapId>/
 *   kitap.json    — ad, yazar, ses, bölüm listesi (hazır mı, dosya adresi, süre), durum
 *   bolum_N.json  — bölümün transkripti: paragraflar → [başlangıç saniyesi, cümle]
 *   kapak.jpg     — PDF'in ilk sayfası
 *   konum.json    — en son dinlenen yer
 */
public final class Kitaplik {
    private Kitaplik() {}

    public static File kok(Context c) { return new File(c.getFilesDir(), "kitaplik"); }
    public static File klasor(Context c, String id) { return new File(kok(c), guvenliId(id)); }

    static String guvenliId(String id) { return id.replaceAll("[^A-Za-z0-9_-]", ""); }

    public static synchronized JSONObject oku(File f) {
        try {
            if (!f.exists()) return null;
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /** Yarım yazılmış dosya kalmasın diye önce geçici dosyaya yazar, sonra yerine taşır. */
    public static synchronized void yaz(File f, String icerik) throws IOException {
        File d = f.getParentFile();
        if (d != null && !d.exists() && !d.mkdirs()) throw new IOException("Klasör oluşturulamadı: " + d);
        File gecici = new File(f.getPath() + ".tmp");
        Files.write(gecici.toPath(), icerik.getBytes(StandardCharsets.UTF_8));
        Files.move(gecici.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Arayüz için: tüm kitapların özeti, en son dinlenen başta. */
    public static String liste(Context c) {
        JSONArray a = new JSONArray();
        File[] dizinler = kok(c).listFiles();
        if (dizinler != null) {
            java.util.List<JSONObject> l = new java.util.ArrayList<>();
            for (File d : dizinler) {
                JSONObject k = oku(new File(d, "kitap.json"));
                if (k == null) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", k.optString("id"));
                    o.put("kitapAdi", k.optString("kitapAdi"));
                    o.put("yazar", k.optString("yazar"));
                    o.put("durum", k.optString("durum"));
                    o.put("olusturma", k.optLong("olusturma"));
                    JSONArray b = k.optJSONArray("bolumler");
                    int hazir = 0;
                    double toplam = 0;
                    if (b != null) for (int i = 0; i < b.length(); i++) {
                        JSONObject x = b.getJSONObject(i);
                        if (x.optBoolean("hazir")) { hazir++; toplam += x.optDouble("sure", 0); }
                    }
                    o.put("hazirBolum", hazir);
                    o.put("toplamBolum", b != null ? b.length() : 0);
                    o.put("toplamSure", toplam);
                    o.put("kapak", new File(d, "kapak.jpg").exists());
                    JSONObject konum = oku(new File(d, "konum.json"));
                    if (konum != null) o.put("konum", konum);
                    o.put("siralama", konum != null ? konum.optLong("zaman") : k.optLong("olusturma"));
                    l.add(o);
                } catch (Exception ignored) { }
            }
            l.sort((x, y) -> Long.compare(y.optLong("siralama"), x.optLong("siralama")));
            for (JSONObject o : l) a.put(o);
        }
        return a.toString();
    }

    /** Kitabı kitaplıktan siler; istenirse ses ve transkript dosyalarını da. */
    public static void sil(Context c, String id, boolean dosyalariDaSil) {
        File d = klasor(c, id);
        if (dosyalariDaSil) {
            JSONObject k = oku(new File(d, "kitap.json"));
            ContentResolver cr = c.getContentResolver();
            if (k != null) {
                JSONArray b = k.optJSONArray("bolumler");
                if (b != null) for (int i = 0; i < b.length(); i++) {
                    String u = b.optJSONObject(i) != null ? b.optJSONObject(i).optString("uri", "") : "";
                    String l = b.optJSONObject(i) != null ? b.optJSONObject(i).optString("lrc", "") : "";
                    for (String s : new String[]{u, l}) {
                        if (!s.isEmpty()) try { cr.delete(Uri.parse(s), null, null); } catch (Exception ignored) { }
                    }
                }
                String txt = k.optString("txt", "");
                if (!txt.isEmpty()) try { cr.delete(Uri.parse(txt), null, null); } catch (Exception ignored) { }
            }
        }
        sil(d);
    }

    private static void sil(File f) {
        File[] ic = f.listFiles();
        if (ic != null) for (File x : ic) sil(x);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public interface Yazici { void yaz(OutputStream o) throws IOException; }

    /**
     * Ortak depolamaya (Müzik/İndirilenler) dosya yazar. Aynı adlı eski dosyayı (bizimse) siler.
     * @return dosyanın content:// adresi
     */
    public static Uri medyaYaz(Context c, Uri koleksiyon, String goreliYol, String ad, String mime,
                               ContentValues ekDegerler, Yazici yazici) throws IOException {
        ContentResolver cr = c.getContentResolver();
        try (Cursor cur = cr.query(koleksiyon, new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{goreliYol, ad}, null)) {
            if (cur != null) while (cur.moveToNext()) {
                try { cr.delete(Uri.withAppendedPath(koleksiyon, String.valueOf(cur.getLong(0))), null, null); }
                catch (SecurityException ignored) { }
            }
        } catch (Exception ignored) { }

        ContentValues v = ekDegerler != null ? new ContentValues(ekDegerler) : new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, ad);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, goreliYol);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(koleksiyon, v);
        if (uri == null) throw new IOException("Dosya oluşturulamadı: " + ad);
        try (OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) throw new IOException("Dosyaya yazılamadı: " + ad);
            yazici.yaz(out);
        } catch (IOException e) {
            cr.delete(uri, null, null);
            throw e;
        }
        ContentValues bitti = new ContentValues();
        bitti.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, bitti, null, null);
        return uri;
    }

    public static String jsonMetin(String s) { return JSONObject.quote(s); }
}
