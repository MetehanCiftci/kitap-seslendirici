"""
Uçtan uca test: Android emülatöründe uygulamayı açar, WebView'i Chrome DevTools protokolüyle yönetir,
bir PDF yükler, "Sesli kitaba dönüştür"e basar, bitene kadar bekler, oluşan MP3'leri ve ekran görüntülerini toplar.
"""
import base64, json, os, subprocess, sys, time, urllib.request
import websocket

PAKET = "com.metehan.kitapseslendirici"
OUT = "e2e-cikti"
os.makedirs(OUT, exist_ok=True)
rapor = []


def log(*a):
    m = " ".join(str(x) for x in a)
    print(m, flush=True)
    rapor.append(m)


def adb(*a, check=False):
    r = subprocess.run(["adb", *a], capture_output=True, text=True)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {a}: {r.stderr}")
    return r.stdout


def ekran(ad):
    with open(f"{OUT}/{ad}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


class CDP:
    def __init__(self, url):
        self.ws = websocket.create_connection(url, timeout=120, suppress_origin=True)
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


def bekle_kosul(cdp, ifade, sure, aralik=1.0):
    bitis = time.time() + sure
    while time.time() < bitis:
        try:
            if cdp.js(ifade):
                return True
        except Exception as e:
            log("  (bekleme hatası)", e)
        time.sleep(aralik)
    return False


def main():
    adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk", check=True)
    adb("shell", "pm", "grant", PAKET, "android.permission.POST_NOTIFICATIONS")
    adb("logcat", "-c")
    adb("shell", "am", "start", "-W", "-n", f"{PAKET}/.MainActivity")
    time.sleep(6)
    ekran("1_acilis")

    # WebView DevTools soketini bul
    soket = None
    for _ in range(20):
        unix = adb("shell", "cat", "/proc/net/unix")
        adlar = [l.split()[-1].lstrip("@") for l in unix.splitlines() if "webview_devtools_remote" in l]
        if adlar:
            soket = adlar[0]
            break
        time.sleep(2)
    if not soket:
        raise RuntimeError("WebView DevTools soketi bulunamadı")
    adb("forward", "tcp:9222", f"localabstract:{soket}", check=True)
    sayfalar = json.load(urllib.request.urlopen("http://127.0.0.1:9222/json"))
    sayfa = next(p for p in sayfalar if "appassets" in p.get("url", ""))
    log("Sayfa:", sayfa["url"])
    cdp = CDP(sayfa["webSocketDebuggerUrl"])
    log("Sürüm:", cdp.js("document.getElementById('surum').textContent"))
    log("Kenar boşlukları (üst):", cdp.js("document.getElementById('surum') && window.innerHeight"))

    # PDF'i dosya seçiciye koy
    b64 = base64.b64encode(open(".github/e2e/deneme.pdf", "rb").read()).decode()
    cdp.js("(async()=>{const b=Uint8Array.from(atob('" + b64 + "'),c=>c.charCodeAt(0));"
           "const dt=new DataTransfer();dt.items.add(new File([b],'deneme.pdf',{type:'application/pdf'}));"
           "const i=document.getElementById('dosya');i.files=dt.files;i.dispatchEvent(new Event('change'));return 1})()")
    if not bekle_kosul(cdp, "!document.getElementById('bolumKart').classList.contains('gizli')", 60):
        ekran("hata_analiz")
        raise RuntimeError("Bölümler 60 sn içinde çıkmadı: " + str(cdp.js("document.getElementById('uyariBant').textContent")))
    log("Bölümler:", cdp.js("[...document.querySelectorAll('#bolumListe .ad span')].map(s=>s.textContent).join(' | ')"))
    log("Özet:", cdp.js("document.getElementById('ozet').textContent"))
    time.sleep(2)
    ekran("2_bolumler")

    # Sesi dene
    cdp.js("document.getElementById('dene').click()", bekle=False)
    ok = bekle_kosul(cdp, "/Çalıyor|ulaşılamadı|Çalınamadı/.test(document.getElementById('ornekMesaj').textContent)", 45)
    log("Sesi dene:", cdp.js("document.getElementById('ornekMesaj').textContent"), "(tamam)" if ok else "(zaman aşımı)")

    # Dönüştür
    cdp.js("document.getElementById('donustur').click()", bekle=False)
    time.sleep(4)
    ekran("3_ilerleme")
    son = None
    bitis = time.time() + 420
    goruntu_alindi = False
    while time.time() < bitis:
        d = json.loads(cdp.js("Android.durum()"))
        if d != son:
            log("Durum:", json.dumps(d, ensure_ascii=False))
            son = d
        if d.get("oran", 0) > 0.3 and not goruntu_alindi:
            adb("shell", "cmd", "statusbar", "expand-notifications")
            time.sleep(2)
            ekran("4_bildirim")
            adb("shell", "cmd", "statusbar", "collapse")
            goruntu_alindi = True
        if not d.get("calisiyor"):
            break
        time.sleep(3)
    time.sleep(2)
    ekran("5_sonuc")
    log("Sonuç başlığı:", cdp.js("document.getElementById('ilerlemeBaslik').textContent"))
    log("Sonuç mesajı:", cdp.js("document.getElementById('ilerlemeMesaj').textContent"))

    liste = adb("shell", "ls", "-lR", "/sdcard/Music/Sesli Kitaplar")
    log("Dosyalar:\n" + liste)
    adb("pull", "/sdcard/Music/Sesli Kitaplar", f"{OUT}/")
    basarili = bool(son and son.get("bitti")) and ".mp3" in liste
    log("SONUÇ:", "BAŞARILI" if basarili else "BAŞARISIZ")
    return basarili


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
