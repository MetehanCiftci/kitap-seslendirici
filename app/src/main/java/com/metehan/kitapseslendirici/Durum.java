package com.metehan.kitapseslendirici;

import org.json.JSONException;
import org.json.JSONObject;

/** Dönüştürme işinin anlık durumu. Servis yazar, arayüz (JS köprüsü) okur. */
public final class Durum {
    private Durum() {}

    public static volatile boolean calisiyor = false;
    public static volatile double oran = 0;
    public static volatile String mesaj = "";
    public static volatile String hata = "";
    public static volatile boolean bitti = false;
    public static volatile String klasor = "";      // ör. "Music/Sesli Kitaplar/Kitap Adı"
    public static volatile String ilkDosya = "";    // ilk bölümün content:// adresi
    public static volatile String kitapId = "";     // dönüştürülen kitabın kitaplıktaki kimliği
    public static volatile int hazirBolum = 0;
    public static volatile int toplamBolum = 0;

    public static synchronized void sifirla() {
        calisiyor = true; oran = 0; mesaj = "Başlatılıyor…"; hata = ""; bitti = false; ilkDosya = "";
        hazirBolum = 0; toplamBolum = 0;
    }

    public static synchronized String json(boolean yarimIsVar) {
        try {
            JSONObject o = new JSONObject();
            o.put("calisiyor", calisiyor);
            o.put("oran", oran);
            o.put("mesaj", mesaj);
            o.put("hata", hata);
            o.put("bitti", bitti);
            o.put("klasor", klasor);
            o.put("ilkDosya", ilkDosya);
            o.put("yarimIs", yarimIsVar);
            o.put("kitapId", kitapId);
            o.put("hazirBolum", hazirBolum);
            o.put("toplamBolum", toplamBolum);
            return o.toString();
        } catch (JSONException e) {
            return "{}";
        }
    }
}
