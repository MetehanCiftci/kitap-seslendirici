"""
Uçtan uca test (2.0): Android emülatöründe uygulamayı açar, WebView'i Chrome DevTools protokolüyle yönetir.
PDF yükler → dönüştürür → ilk bölüm hazır olunca oynatıcıyı açar → çalar, eşlik/işaretleme, sarma,
arka plan + kilit ekranında çalma, medya tuşu, kaldığı yeri hatırlama ve transkript dosyalarını sınar.
"""
import base64, json, os, re, subprocess, sys, time, urllib.request
import websocket

PAKET = "com.metehan.kitapseslendirici"
OUT = "e2e-cikti"
os.makedirs(OUT, exist_ok=True)
rapor, basarisiz = [], []


def log(*a):
    m = " ".join(str(x) for x in a)
    print(m, flush=True)
    rapor.append(m)


def kontrol(ad, kosul, detay=""):
    log(("  ✓ " if kosul else "  ✗ ") + ad + (f" — {detay}" if detay else ""))
    if not kosul:
        basarisiz.append(ad)


def adb(*a, check=False):
    r = subprocess.run(["adb", *a], capture_output=True, text=True)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {a}: {r.stderr}")
    return r.stdout


def ekran(ad):
    with open(f"{OUT}/{ad}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


class CDP:
    def __init__(self):
        sayfa = None
        for _ in range(40):
            pid = adb("shell", "pidof", PAKET).strip().split(" ")[0]
            unix = adb("shell", "cat", "/proc/net/unix") if pid else ""
            if pid and f"webview_devtools_remote_{pid}" in unix:
                adb("forward", "--remove-all")
                adb("forward", "tcp:9222", f"localabstract:webview_devtools_remote_{pid}", check=True)
                try:
                    sayfalar = json.load(urllib.request.urlopen("http://127.0.0.1:9222/json"))
                    sayfa = next((p for p in sayfalar if "appassets" in p.get("url", "")), None)
                    if sayfa:
                        break
                except Exception:
                    pass
            time.sleep(1.5)
        if not sayfa:
            raise RuntimeError("WebView sayfası bulunamadı")
        self.ws = websocket.create_connection(sayfa["webSocketDebuggerUrl"], timeout=120, suppress_origin=True)
        self.n = 0

    def js(self, ifade, bekle=True):
        self.n += 1
        self.ws.send(json.dumps({"id": self.n, "method": "Runtime.evaluate",
                                 "params": {"expression": ifade, "awaitPromise": bekle, "returnByValue": True}}))
        while True:
            m = json.loads(self.ws.recv())
            if m.get("id") == self.n:
                r = m.get("result", {})
                if "exceptionDetails" in r:
                    raise RuntimeError("JS hatası: " + json.dumps(r["exceptionDetails"])[:800])
                return r.get("result", {}).get("value")

    def durum(self):
        return json.loads(self.js("Android.durum()"))

    def oynatici(self):
        return json.loads(self.js("Android.oynaticiDurum()"))


def bekle(f, sure, aralik=1.0):
    bitis = time.time() + sure
    while time.time() < bitis:
        try:
            v = f()
            if v:
                return v
        except Exception as e:
            log("  (bekleme hatası)", e)
        time.sleep(aralik)
    return None


def uygulamayi_ac():
    adb("shell", "am", "start", "-W", "-n", f"{PAKET}/.MainActivity")
    time.sleep(5)
    return CDP()


def main():
    adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk", check=True)
    adb("shell", "pm", "grant", PAKET, "android.permission.POST_NOTIFICATIONS")
    adb("logcat", "-c")
    cdp = uygulamayi_ac()
    ekran("01_kitaplik_bos")
    log("Sürüm:", cdp.js("document.getElementById('surum').textContent"))

    # ── 1) Yeni kitap: PDF yükle, bölümleme seçenekleri
    cdp.js("location.hash='#yeni'")
    b64 = base64.b64encode(open(".github/e2e/deneme.pdf", "rb").read()).decode()
    cdp.js("(async()=>{const b=Uint8Array.from(atob('" + b64 + "'),c=>c.charCodeAt(0));"
           "const dt=new DataTransfer();dt.items.add(new File([b],'deneme.pdf',{type:'application/pdf'}));"
           "const i=document.getElementById('dosya');i.files=dt.files;i.dispatchEvent(new Event('change'));return 1})()")
    ok = bekle(lambda: cdp.js("!document.getElementById('bolumKart').classList.contains('gizli')"), 90)
    kontrol("PDF çözümlendi", bool(ok), str(cdp.js("document.getElementById('uyariBant').textContent")))
    log("Yöntemler:", cdp.js("[...document.querySelectorAll('#yontem option')].map(o=>(o.selected?'*':'')+o.textContent).join(' | ')"))
    log("Bölümler:", cdp.js("[...document.querySelectorAll('#bolumListe .ad span')].map(s=>s.textContent).join(' | ')"))
    ekran("02_bolumler")

    # ── 2) Dönüştür → kitaplık; ilk bölüm hazır olunca dinle
    t0 = time.time()
    cdp.js("document.getElementById('donustur').click()", bekle=False)
    time.sleep(3)
    ilk = bekle(lambda: (lambda d: d if d.get("hazirBolum", 0) >= 1 else None)(cdp.durum()), 240, 2)
    kontrol("İlk bölüm hazır (dönüştürme sürerken)", bool(ilk), f"{time.time() - t0:.0f} sn")
    log("Durum:", json.dumps(cdp.durum(), ensure_ascii=False))
    time.sleep(1.5)
    ekran("03_kitaplik_donusuyor")

    cdp.js("document.getElementById('aktifDinle').click()", bekle=False)
    ok = bekle(lambda: cdp.js("document.querySelectorAll('.metin span').length"), 30)
    kontrol("Oynatıcıda transkript yüklendi", bool(ok), f"{ok} cümle")
    cdp.js("document.getElementById('oynat').click()", bekle=False)
    time.sleep(7)
    d = cdp.oynatici()
    log("Oynatıcı:", json.dumps(d, ensure_ascii=False))
    kontrol("Çalıyor ve konum ilerliyor", d.get("caliyor") and d.get("konumMs", 0) > 2000, f"konum {d.get('konumMs')} ms")
    isaret = cdp.js("(document.querySelector('.metin span.su')||{}).textContent||''")
    kontrol("Okunan cümle işaretli", bool(isaret), isaret[:60])
    ekran("04_oynatici_caliyor")

    # cümleye dokununca sarma
    hedef = cdp.js("(()=>{const s=document.querySelectorAll('.metin span');const e=s[Math.min(s.length-1,25)];e.click();return e.textContent})()")
    time.sleep(2.5)
    d2 = cdp.oynatici()
    isaret2 = cdp.js("(document.querySelector('.metin span.su')||{}).textContent||''")
    kontrol("Cümleye dokununca oraya atladı",
            isaret2.strip()[:30] == hedef.strip()[:30] or d2.get("konumMs", 0) > d.get("konumMs", 0) + 5000,
            f"{d.get('konumMs')} → {d2.get('konumMs')} ms; işaret: {isaret2[:40]}")

    # arka plan + kilit ekranı
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(6)
    ekran("05_arka_plan")
    media = adb("shell", "dumpsys", "media_session")
    durumlar = [l.strip() for l in media.splitlines() if "state=PlaybackState" in l or "state=" in l][:4]
    kontrol("Arka planda çalmaya devam ediyor", any("state=3" in x or "PLAYING" in x for x in durumlar), " | ".join(durumlar)[:220])
    adb("shell", "cmd", "statusbar", "expand-notifications")
    time.sleep(2)
    ekran("06_bildirim_oynatici")
    adb("shell", "cmd", "statusbar", "collapse")
    adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(8)
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(2)
    ekran("07_kilit_ekrani")
    adb("shell", "wm", "dismiss-keyguard")
    time.sleep(1)
    adb("shell", "input", "keyevent", "KEYCODE_MEDIA_PAUSE")
    time.sleep(2)
    adb("shell", "am", "start", "-n", f"{PAKET}/.MainActivity")
    time.sleep(3)
    try:
        d3 = cdp.oynatici()
    except Exception:
        cdp = CDP()
        d3 = cdp.oynatici()
    ekran("07b_uygulamaya_donus")
    kontrol("Ekran kilitliyken de çaldı (konum ilerledi)", d3.get("konumMs", 0) > d2.get("konumMs", 0) + 8000,
            f"{d2.get('konumMs')} → {d3.get('konumMs')} ms")
    kontrol("Medya tuşuyla duraklatıldı", not d3.get("caliyor"), json.dumps(d3)[:120])
    kontrol("Hazır olan tüm bölümler oynatıcı sırasında (dönüşürken eklenenler dahil)",
            d3.get("bolumSayisi", 0) >= d.get("bolumSayisi", 0) and d3.get("bolumSayisi", 0) == 6, f"{d.get('bolumSayisi')} → {d3.get('bolumSayisi')} bölüm")

    # ── 3) kaldığı yeri hatırlama: uygulamayı tamamen kapat-aç
    kayit = d3.get("konumMs", 0)
    kayit_bolum = d3.get("bolum", 0)
    adb("shell", "am", "force-stop", PAKET)
    time.sleep(2)
    cdp = uygulamayi_ac()
    log("Kitaplık:", cdp.js("[...document.querySelectorAll('#kitapListesi .kart')].map(k=>k.innerText.replace(/\\n/g,' / ')).join(' || ')"))
    ekran("08_kitaplik_yeniden")
    # force-stop dönüştürmeyi de durdurur: yarım işi sürdür
    log("Yarım iş:", json.dumps(cdp.durum(), ensure_ascii=False))
    if cdp.durum().get("yarimIs"):
        log("Devam et:", cdp.js("Android.devamEt()"))
    cdp.js("document.querySelector('#kitapListesi .kart').click()", bekle=False)
    d4 = bekle(lambda: (lambda x: x if x.get("kitapId") else None)(cdp.oynatici()), 20)
    kontrol("Kaldığı yeri hatırladı", bool(d4) and d4.get("bolum") == kayit_bolum and abs(d4.get("konumMs", 0) - kayit) < 6000,
            f"kayıt bölüm {kayit_bolum} {kayit} ms → açılış {d4 and d4.get('bolum')} {d4 and d4.get('konumMs')} ms")

    # ── 4) dönüştürmenin bitmesini bekle, dosyaları topla
    # (zorla kapatma bellekteki durumu sıfırlar; bitişi kitaplık kaydından oku)
    hazir = bekle(lambda: next((k for k in json.loads(cdp.js("Android.kitaplik()")) if k.get("durum") == "hazir"), None), 420, 3)
    log("Kitap kaydı:", json.dumps(hazir, ensure_ascii=False))
    kontrol("Dönüştürme bitti", bool(hazir) and hazir.get("hazirBolum") == hazir.get("toplamBolum"),
            f"{hazir and hazir.get('hazirBolum')}/{hazir and hazir.get('toplamBolum')} bölüm, {hazir and round(hazir.get('toplamSure', 0) / 60)} dk ses")
    time.sleep(2)
    cdp.js("location.hash='#kitaplik'")
    time.sleep(1.5)
    ekran("09_kitaplik_hazir")
    muzik = adb("shell", "ls -lR '/sdcard/Music/Sesli Kitaplar'")
    indir = adb("shell", "ls -lR '/sdcard/Download/Sesli Kitaplar'")
    log("Müzik:\n" + muzik)
    log("İndirilenler:\n" + indir)
    kontrol("MP3 dosyaları var", muzik.count(".mp3") >= 3, f"{muzik.count('.mp3')} mp3")
    kontrol("LRC ve TXT transkriptler var", indir.count(".lrc") >= 3 and ".txt" in indir, f"{indir.count('.lrc')} lrc")
    adb("pull", "/sdcard/Music/Sesli Kitaplar", f"{OUT}/muzik")
    adb("pull", "/sdcard/Download/Sesli Kitaplar", f"{OUT}/indirilenler")
    # ── 5) OCR: taranmış + bozuk yazı tipli sayfalar telefonda görüntüden okunur
    import difflib
    cdp.js("location.hash='#yeni'")
    time.sleep(1)
    b64 = base64.b64encode(open(".github/e2e/taranmis.pdf", "rb").read()).decode()
    t1 = time.time()
    cdp.js("(async()=>{window.__sonAnaliz=null;const b=Uint8Array.from(atob('" + b64 + "'),c=>c.charCodeAt(0));"
           "const dt=new DataTransfer();dt.items.add(new File([b],'taranmis.pdf',{type:'application/pdf'}));"
           "const i=document.getElementById('dosya');i.files=dt.files;i.dispatchEvent(new Event('change'));return 1})()")
    an = bekle(lambda: cdp.js("window.__sonAnaliz"), 180, 1)
    sure = time.time() - t1
    ekran("10_ocr_sonuc")
    if an:
        dogru = open(".github/e2e/taranmis_dogru.txt", encoding="utf-8").read().split()
        cikan = re.sub(r"\s+", " ", an.get("metin", "")).split()
        oran = difflib.SequenceMatcher(None, dogru, cikan, autojunk=False).ratio()
        log("OCR:", json.dumps({k: an[k] for k in ("ocrSayfa", "ocrNedenler", "kodlama")}, ensure_ascii=False), f"{sure:.1f} sn")
        log("OCR metin başı:", " ".join(cikan[:40]))
        kontrol("Taranmış ve bozuk sayfalar OCR ile okundu", an.get("ocrSayfa") == 2, f"{an.get('ocrSayfa')} sayfa, {sure:.1f} sn")
        kontrol("Çöp karakterlere kodlama onarımı uygulanmadı", not an.get("kodlama"), str(an.get("kodlama")))
        farklar = []
        for op, a1, a2, b1, b2 in difflib.SequenceMatcher(None, dogru, cikan, autojunk=False).get_opcodes():
            if op != "equal":
                farklar.append(" ".join(dogru[a1:a2]) + " → " + " ".join(cikan[b1:b2]))
        log("OCR farkları:", " | ".join(farklar))
        kontrol("OCR metni doğru (kelime eşleşmesi ≥ %90)", oran >= 0.90, f"%{oran * 100:.1f} ({len(cikan)}/{len(dogru)} kelime)")
    else:
        kontrol("Taranmış ve bozuk sayfalar OCR ile okundu", False, "analiz bitmedi")
    log("Ekran bilgisi:", cdp.js("document.getElementById('dosyaDetay').textContent"))

    log("SONUÇ:", "BAŞARILI" if not basarisiz else "BAŞARISIZ: " + ", ".join(basarisiz))
    return not basarisiz


if __name__ == "__main__":
    tamam = False
    try:
        tamam = main()
    except Exception as e:
        log("HATA:", repr(e))
        ekran("hata")
    finally:
        with open(f"{OUT}/logcat.txt", "w") as f:
            f.write(adb("logcat", "-d", "-v", "time"))
        with open(f"{OUT}/rapor.txt", "w") as f:
            f.write("\n".join(rapor))
    sys.exit(0 if tamam else 1)
