package com.metehan.kitapseslendirici;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import com.metehan.kitapseslendirici.tts.EdgeTts;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Tek ekranlı uygulama: arayüz assets/web/index.html içinde (HTML + pdf.js),
 * ağır işler (seslendirme, dosya yazma) Java tarafında.
 */
public class MainActivity extends Activity {

    private static final int DOSYA_SEC = 41;
    private static final String ADRES = "https://appassets.androidplatform.net/assets/web/index.html";

    private WebView web;
    private ValueCallback<Uri[]> dosyaGeriDonus;
    private volatile Uri gelenPdf;          // "Birlikte aç" / "Paylaş" ile gelen PDF
    private volatile String gelenPdfAdi = "";
    private MediaPlayer oynatici;
    private com.google.mlkit.vision.text.TextRecognizer tanima;   // OCR (telefonda, internetsiz)

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);   // yalnızca test (debug) sürümünde
        }
        web = new WebView(this);
        int zemin = getColor(R.color.zemin);
        web.setBackgroundColor(zemin);
        FrameLayout kok = new FrameLayout(this);
        kok.setBackgroundColor(zemin);
        kok.addView(web, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(kok);
        kenarBosluklari(kok);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setTextZoom(100);

        WebViewAssetLoader yukleyici = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/kitaplik/", new WebViewAssetLoader.InternalStoragePathHandler(this, kitaplikKoku()))
                .addPathHandler("/gelen/", yol -> {
                    Uri u = gelenPdf;
                    if (u == null) return null;
                    try {
                        InputStream in = getContentResolver().openInputStream(u);
                        return new WebResourceResponse("application/pdf", null, in);
                    } catch (Exception e) {
                        return null;
                    }
                })
                .build();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return yukleyici.shouldInterceptRequest(request.getUrl());
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("appassets.androidplatform.net".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (dosyaGeriDonus != null) dosyaGeriDonus.onReceiveValue(null);
                dosyaGeriDonus = cb;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/pdf");
                try {
                    startActivityForResult(i, DOSYA_SEC);
                } catch (Exception e) {
                    dosyaGeriDonus = null;
                    return false;
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Kopru(), "Android");
        try { startService(new Intent(this, OynaticiServisi.class)); } catch (Exception ignored) { }
        gelenIntentiAl(getIntent());
        web.loadUrl(ADRES);
    }

    private java.io.File kitaplikKoku() {
        java.io.File k = Kitaplik.kok(this);
        //noinspection ResultOfMethodCallIgnored
        k.mkdirs();
        return k;
    }

    /** Oynatıcı servisi hazır olunca işi yapar (gerekirse başlatıp 3 sn'ye kadar bekler). */
    private void oynaticiyla(java.util.function.Consumer<OynaticiServisi> is) {
        runOnUiThread(new Runnable() {
            int deneme = 0;
            @Override public void run() {
                OynaticiServisi o = OynaticiServisi.ornek;
                if (o != null) { is.accept(o); return; }
                if (deneme == 0) try { startService(new Intent(MainActivity.this, OynaticiServisi.class)); } catch (Exception ignored) { }
                if (++deneme < 30) web.postDelayed(this, 100);
            }
        });
    }

    /** Android 15'te uygulama kenardan kenara çizilir; durum çubuğu ve klavye için boşluk bırak. */
    private void kenarBosluklari(View v) {
        v.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                view.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (gelenIntentiAl(intent)) web.evaluateJavascript("window.gelenPdfYukle && gelenPdfYukle()", null);
    }

    private boolean gelenIntentiAl(Intent intent) {
        if (intent == null) return false;
        Uri u = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) u = intent.getData();
        else if (Intent.ACTION_SEND.equals(intent.getAction())) u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u == null) return false;
        gelenPdf = u;
        gelenPdfAdi = dosyaAdiBul(u);
        return true;
    }

    private String dosyaAdiBul(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        String son = u.getLastPathSegment();
        return son != null ? son : "kitap.pdf";
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == DOSYA_SEC && dosyaGeriDonus != null) {
            Uri[] sonuc = (resultCode == RESULT_OK && data != null && data.getData() != null)
                    ? new Uri[]{data.getData()} : null;
            dosyaGeriDonus.onReceiveValue(sonuc);
            dosyaGeriDonus = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (oynatici != null) { oynatici.release(); oynatici = null; }
        if (tanima != null) { tanima.close(); tanima = null; }
        super.onDestroy();
    }

    private void js(String kod) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(kod, null); });
    }

    // ───────────────────────── JavaScript köprüsü ─────────────────────────
    final class Kopru {

        /** İşi kaydeder ve dönüştürme servisini başlatır. Hata varsa mesajını döndürür. */
        @JavascriptInterface
        public String baslat(String isJson) {
            try {
                new JSONObject(isJson);   // geçerli mi?
                Files.write(DonusturmeServisi.isDosyasi(MainActivity.this).toPath(), isJson.getBytes(StandardCharsets.UTF_8));
                return servisiBaslat();
            } catch (Exception e) {
                return "İş kaydedilemedi: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String devamEt() {
            if (!DonusturmeServisi.isDosyasi(MainActivity.this).exists()) return "Yarım kalan iş bulunamadı.";
            return servisiBaslat();
        }

        private String servisiBaslat() {
            try {
                Durum.sifirla();
                Intent i = new Intent(MainActivity.this, DonusturmeServisi.class).setAction(DonusturmeServisi.EYLEM_BASLA);
                startForegroundService(i);
                return "";
            } catch (Exception e) {
                Durum.calisiyor = false;
                return "Servis başlatılamadı: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public void durdur() {
            startService(new Intent(MainActivity.this, DonusturmeServisi.class).setAction(DonusturmeServisi.EYLEM_DURDUR));
        }

        @JavascriptInterface
        public void isiSil() {
            //noinspection ResultOfMethodCallIgnored
            DonusturmeServisi.isDosyasi(MainActivity.this).delete();
        }

        // ── kitaplık ──
        @JavascriptInterface
        public String kitaplik() { return Kitaplik.liste(MainActivity.this); }

        @JavascriptInterface
        public void kitapSil(String id, boolean dosyalariDaSil) {
            OynaticiServisi o = OynaticiServisi.ornek;
            if (o != null) runOnUiThread(() -> o.komut("duraklat", 0, 0));
            new Thread(() -> Kitaplik.sil(MainActivity.this, id, dosyalariDaSil)).start();
        }

        // ── oynatıcı ──
        @JavascriptInterface
        public void oynaticiAc(String id, int bolum, double ms, boolean oynat) {
            oynaticiyla(o -> o.kitapAc(id, bolum, (long) ms, oynat));
        }

        @JavascriptInterface
        public void oynaticiGuncelle(String id) { oynaticiyla(o -> o.listeyiGuncelle(id)); }

        @JavascriptInterface
        public void oynaticiKomut(String ad, double a, double b) { oynaticiyla(o -> o.komut(ad, a, b)); }

        @JavascriptInterface
        public String oynaticiDurum() { return OynaticiServisi.durumJson; }

        @JavascriptInterface
        public String durum() {
            boolean yarim = !Durum.calisiyor && DonusturmeServisi.isDosyasi(MainActivity.this).exists();
            return Durum.json(yarim);
        }

        @JavascriptInterface
        public String yarimIsBilgisi() {
            try {
                File f = DonusturmeServisi.isDosyasi(MainActivity.this);
                if (!f.exists()) return "";
                JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                return o.optString("kitapAdi", "Kitap");
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public String gelenPdf() { return gelenPdf != null ? gelenPdfAdi : ""; }

        @JavascriptInterface
        public void bildirimIzniIste() {
            if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 5));
            }
        }

        @JavascriptInterface
        public void sesiDene(String ses, int hiz, String metin) {
            new Thread(() -> {
                try {
                    js("ornekDurum('Örnek ses hazırlanıyor…')");
                    byte[] mp3 = new EdgeTts().synthesize(metin, ses, String.format(Locale.ROOT, "%+d%%", hiz));
                    File f = new File(getCacheDir(), "ornek.mp3");
                    try (FileOutputStream o = new FileOutputStream(f)) { o.write(mp3); }
                    runOnUiThread(() -> {
                        try {
                            if (oynatici != null) oynatici.release();
                            oynatici = new MediaPlayer();
                            oynatici.setDataSource(f.getPath());
                            oynatici.setOnCompletionListener(mp -> js("ornekDurum('')"));
                            oynatici.prepare();
                            oynatici.start();
                            js("ornekDurum('Çalıyor…')");
                        } catch (Exception e) {
                            js("ornekDurum(" + JSONObject.quote("Çalınamadı: " + e.getMessage()) + ")");
                        }
                    });
                } catch (Exception e) {
                    js("ornekDurum(" + JSONObject.quote("Ses servisine ulaşılamadı: " + e.getMessage()) + ")");
                }
            }).start();
        }

        /** Hazırlanan ilk bölümü telefondaki müzik/sesli kitap oynatıcısında açar. */
        @JavascriptInterface
        public void dinle(String uri) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "audio/mpeg")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Şununla dinle"));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Oynatıcı bulunamadı", Toast.LENGTH_LONG).show();
                }
            });
        }

        // ── OCR: bozuk/taranmış sayfalar ──
        @JavascriptInterface
        public boolean ocrVar() { return true; }

        /** Sayfa görüntüsünü (JPEG, base64) metne çevirir; sonucu window.ocrSonuc(id, json) ile bildirir. */
        @JavascriptInterface
        public void ocr(String id, String b64) {
            try {
                byte[] b = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length);
                if (bmp == null) { ocrBitti(id, null); return; }
                synchronized (MainActivity.this) {
                    if (tanima == null) tanima = com.google.mlkit.vision.text.TextRecognition.getClient(
                            com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS);
                }
                tanima.process(com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0))
                        .addOnSuccessListener(metin -> {
                            StringBuilder j = new StringBuilder("[");
                            for (com.google.mlkit.vision.text.Text.TextBlock blok : metin.getTextBlocks()) {
                                for (com.google.mlkit.vision.text.Text.Line satir : blok.getLines()) {
                                    android.graphics.Rect r = satir.getBoundingBox();
                                    if (r == null) continue;
                                    if (j.length() > 1) j.append(',');
                                    j.append("{\"t\":").append(JSONObject.quote(satir.getText()))
                                            .append(",\"x\":").append(r.left).append(",\"y\":").append(r.top)
                                            .append(",\"w\":").append(r.width()).append(",\"h\":").append(r.height()).append('}');
                                }
                            }
                            j.append(']');
                            bmp.recycle();
                            ocrBitti(id, j.toString());
                        })
                        .addOnFailureListener(e -> { bmp.recycle(); ocrBitti(id, null); });
            } catch (Throwable e) {
                ocrBitti(id, null);
            }
        }

        private void ocrBitti(String id, String json) {
            js("window.ocrSonuc && window.ocrSonuc(" + JSONObject.quote(id) + "," + (json == null ? "null" : JSONObject.quote(json)) + ")");
        }

        @JavascriptInterface
        public void mesaj(String m) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, m, Toast.LENGTH_LONG).show());
        }

        @JavascriptInterface
        public String surum() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return ""; }
        }
    }
}
