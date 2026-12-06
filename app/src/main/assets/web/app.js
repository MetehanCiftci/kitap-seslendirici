/* Kitap Seslendirici — arayüz mantığı. Ağır işler Java'da (window.Android köprüsü). */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var A = window.Android;                 // Java köprüsü (yalnızca uygulama içinde var)
  pdfjsLib.GlobalWorkerOptions.workerSrc = 'pdf.worker.min.js';

  var durum = { veri: null, dosyaAdi: '', analiz: null, secili: [], izleme: null };

  // ───────────── yardımcılar ─────────────
  function goster(id, acik) { $(id).classList.toggle('gizli', !acik); }
  function sureYazi(dk) {
    var s = Math.floor(dk / 60), d = Math.round(dk % 60);
    return s > 0 ? s + ' sa ' + d + ' dk' : Math.max(1, d) + ' dk';
  }
  function hiz() { return parseInt($('hiz').value, 10) || 0; }
  function ayarKaydet() {
    try { localStorage.setItem('ayar', JSON.stringify({ ses: $('ses').value, hiz: hiz() })); } catch (e) { /* yok */ }
  }
  function ayarYukle() {
    try {
      var a = JSON.parse(localStorage.getItem('ayar') || '{}');
      if (a.ses) $('ses').value = a.ses;
      if (typeof a.hiz === 'number') $('hiz').value = a.hiz;
    } catch (e) { /* yok */ }
    $('hizYazi').textContent = (hiz() >= 0 ? '+' : '') + hiz() + '%';
  }
  function uyari(metin) { $('uyariBant').textContent = metin || ''; goster('uyariBant', !!metin); }

  // ───────────── PDF yükleme ve çözümleme ─────────────
  async function pdfYukle(veri, ad) {
    durum.veri = veri; durum.dosyaAdi = ad || 'kitap.pdf';
    $('kitapAdi').value = ''; $('yazar').value = ''; $('bas').value = 1; $('son').value = '';
    await cozumle(true);
  }

  async function cozumle(ilk) {
    if (!durum.veri) return;
    uyari('');
    goster('secAlani', false); goster('dosyaBilgi', true); goster('okunuyor', true);
    goster('ayarKart', false); goster('bolumKart', false);
    $('dosyaAd').textContent = durum.dosyaAdi;
    $('dosyaDetay').textContent = '';
    try {
      var a = await KitapCore.pdfAnaliz(pdfjsLib, durum.veri.slice(0), {
        bas: parseInt($('bas').value, 10) || 1,
        son: parseInt($('son').value, 10) || 0,
        mod: $('mod').value,
        ilerleme: function (oran, mesaj) {
          $('okunuyorBar').style.width = Math.round(oran * 100) + '%';
          $('okunuyorMesaj').textContent = mesaj;
        }
      });
      durum.analiz = a;
      if (ilk) {
        $('kitapAdi').value = a.kitapAdi || durum.dosyaAdi.replace(/\.pdf$/i, '');
        $('yazar').value = a.yazar || '';
        $('son').value = a.sayfaSayisi;
        kapakCiz(a.pdf);
      }
      $('dosyaDetay').textContent = a.sayfaSayisi + ' sayfa';
      goster('okunuyor', false);
      if (a.uyari) { uyari(a.uyari); goster('ayarKart', true); return; }
      durum.secili = a.bolumler.map(function () { return true; });
      bolumleriCiz();
      goster('ayarKart', true); goster('bolumKart', true);
    } catch (e) {
      goster('okunuyor', false);
      uyari('PDF okunamadı: ' + (e && e.message ? e.message : e));
      goster('secAlani', true); goster('dosyaBilgi', false);
    }
  }

  async function kapakCiz(pdf) {
    try {
      var sayfa = await pdf.getPage(1);
      var vp1 = sayfa.getViewport({ scale: 1 });
      var olcek = Math.min(2, 480 / vp1.width);
      var vp = sayfa.getViewport({ scale: olcek });
      var c = $('kapak');
      c.width = Math.round(vp.width); c.height = Math.round(vp.height);
      var ctx = c.getContext('2d');
      ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, c.width, c.height);
      await sayfa.render({ canvasContext: ctx, viewport: vp }).promise;
    } catch (e) { /* kapak olmasa da olur */ }
  }

  function kapakBase64() {
    try {
      var c = $('kapak');
      if (!c.width) return '';
      return c.toDataURL('image/jpeg', 0.85).split(',')[1] || '';
    } catch (e) { return ''; }
  }

  // ───────────── bölüm listesi ─────────────
  function bolumleriCiz() {
    var a = durum.analiz, ul = $('bolumListe');
    ul.innerHTML = '';
    $('yontem').textContent = a.bolumler.length + ' bölüm bulundu (' + a.yontem + ').';
    a.bolumler.forEach(function (b, i) {
      var li = document.createElement('li');
      var satir = document.createElement('div'); satir.className = 'bolum';
      var cb = document.createElement('input'); cb.type = 'checkbox'; cb.checked = durum.secili[i];
      cb.setAttribute('aria-label', b.baslik);
      cb.addEventListener('change', function () { durum.secili[i] = cb.checked; ozetGuncelle(); });
      var ad = document.createElement('div'); ad.className = 'ad';
      var s1 = document.createElement('span'); s1.textContent = (i + 1) + '. ' + b.baslik;
      var s2 = document.createElement('small'); s2.dataset.kar = b.karakter;
      ad.appendChild(s1); ad.appendChild(s2);
      ad.addEventListener('click', function () { cb.checked = !cb.checked; cb.dispatchEvent(new Event('change')); });
      var bak = document.createElement('button'); bak.className = 'duz'; bak.textContent = 'Göz at';
      var on = document.createElement('div'); on.className = 'onizleme gizli';
      bak.addEventListener('click', function () {
        if (!on.textContent) {
          var t = b.paragraflar.join('\n\n');
          on.textContent = t.slice(0, 2500) + (t.length > 2500 ? '\n\n[…]' : '');
        }
        on.classList.toggle('gizli');
        bak.textContent = on.classList.contains('gizli') ? 'Göz at' : 'Kapat';
      });
      satir.appendChild(cb); satir.appendChild(ad); satir.appendChild(bak);
      li.appendChild(satir); li.appendChild(on);
      ul.appendChild(li);
    });
    ozetGuncelle();
  }

  function ozetGuncelle() {
    var a = durum.analiz; if (!a) return;
    var kar = 0, adet = 0;
    document.querySelectorAll('#bolumListe small').forEach(function (s) {
      s.textContent = '~' + sureYazi(KitapCore.tahminiDakika(+s.dataset.kar, hiz()));
    });
    a.bolumler.forEach(function (b, i) { if (durum.secili[i]) { kar += b.karakter; adet++; } });
    $('ozet').textContent = adet + ' bölüm seçili • yaklaşık ' + sureYazi(KitapCore.tahminiDakika(kar, hiz())) + ' ses';
    $('donustur').disabled = adet === 0;
    $('hepsi').textContent = adet === a.bolumler.length ? 'Hiçbirini seçme' : 'Tümünü seç';
  }

  // ───────────── dönüştürme ─────────────
  function isHazirla() {
    var a = durum.analiz;
    var kitapAdi = $('kitapAdi').value.trim() || durum.dosyaAdi.replace(/\.pdf$/i, '');
    var bolumler = [];
    a.bolumler.forEach(function (b, i) {
      if (!durum.secili[i]) return;
      var parcalar = KitapCore.parcala(b.paragraflar.join('\n\n'), 1500);
      if (parcalar.length) bolumler.push({ baslik: b.baslik, parcalar: parcalar });
    });
    return {
      kitapAdi: kitapAdi, yazar: $('yazar').value.trim(), klasor: KitapCore.dosyaAdi(kitapAdi),
      ses: $('ses').value, hiz: hiz(), kapak: kapakBase64(), bolumler: bolumler
    };
  }

  function donustur() {
    if (!A) { alert('Bu sayfa yalnızca Android uygulaması içinde dönüştürme yapabilir.'); return; }
    var is = isHazirla();
    if (!is.bolumler.length) return;
    A.bildirimIzniIste();
    var hata = A.baslat(JSON.stringify(is));
    if (hata) { uyari(hata); return; }
    ilerlemeGoster();
  }

  function ilerlemeGoster() {
    ['secKart', 'ayarKart', 'bolumKart', 'yarimBant'].forEach(function (id) { goster(id, false); });
    uyari('');
    goster('ilerlemeKart', true);
    ['devam2', 'dinle', 'yeniKitap', 'bittiNot', 'hataBant'].forEach(function (id) { goster(id, false); });
    goster('durdur', true); $('durdur').disabled = false;
    $('ilerlemeBaslik').textContent = 'Dönüştürülüyor';
    clearInterval(durum.izleme);
    durum.izleme = setInterval(izle, 800);
    izle();
  }

  function izle() {
    var d;
    try { d = JSON.parse(A.durum()); } catch (e) { return; }
    $('ilerlemeBar').style.width = Math.round((d.oran || 0) * 100) + '%';
    $('ilerlemeMesaj').textContent = d.mesaj || '';
    if (d.calisiyor) return;
    clearInterval(durum.izleme);
    goster('durdur', false);
    if (d.bitti) {
      $('ilerlemeBaslik').textContent = 'Sesli kitap hazır 🎧';
      $('ilerlemeBar').style.width = '100%';
      goster('dinle', !!d.ilkDosya); $('dinle').dataset.uri = d.ilkDosya;
      goster('yeniKitap', true); goster('bittiNot', true);
    } else {
      $('ilerlemeBaslik').textContent = d.hata ? 'Bir sorun çıktı' : 'Durduruldu';
      if (d.hata) {
        $('hataBant').textContent = d.hata + ' — İnternet bağlantını kontrol edip devam edebilirsin; hazır olan kısımlar korunur.';
        goster('hataBant', true);
      }
      goster('devam2', d.yarimIs); goster('yeniKitap', true);
    }
  }

  function devamEt() {
    var hata = A.devamEt();
    if (hata) { uyari(hata); return; }
    ilerlemeGoster();
  }

  function yeniKitap() {
    goster('ilerlemeKart', false);
    goster('secKart', true); goster('secAlani', true); goster('dosyaBilgi', false);
    durum.veri = null; durum.analiz = null;
    $('dosya').value = '';
    yarimKontrol();
  }

  function yarimKontrol() {
    if (!A) return;
    try {
      var d = JSON.parse(A.durum());
      if (d.calisiyor) { ilerlemeGoster(); return; }
      var ad = d.yarimIs ? A.yarimIsBilgisi() : '';
      $('yarimAd').textContent = ad;
      goster('yarimBant', !!ad);
    } catch (e) { /* yok */ }
  }

  // Java tarafı örnek ses durumunu buradan bildirir
  window.ornekDurum = function (m) {
    $('ornekMesaj').textContent = m || '';
    $('dene').disabled = /hazırlanıyor/i.test(m || '');
  };

  // "Birlikte aç" ile gelen PDF
  window.gelenPdfYukle = async function () {
    if (!A) return;
    var ad = A.gelenPdf();
    if (!ad) return;
    try {
      var r = await fetch('/gelen/kitap.pdf');
      if (!r.ok) throw new Error('dosya açılamadı');
      await pdfYukle(new Uint8Array(await r.arrayBuffer()), ad);
    } catch (e) { uyari('Gelen PDF açılamadı: ' + e.message); }
  };

  // ───────────── olaylar ─────────────
  $('dosya').addEventListener('change', async function (e) {
    var f = e.target.files && e.target.files[0];
    if (!f) return;
    await pdfYukle(new Uint8Array(await f.arrayBuffer()), f.name);
  });
  $('baskaPdf').addEventListener('click', function () { $('dosya').click(); });
  $('hiz').addEventListener('input', function () {
    $('hizYazi').textContent = (hiz() >= 0 ? '+' : '') + hiz() + '%';
    ozetGuncelle(); ayarKaydet();
  });
  $('ses').addEventListener('change', ayarKaydet);
  $('dene').addEventListener('click', function () {
    if (!A) { window.ornekDurum('Örnek ses yalnızca uygulama içinde çalışır.'); return; }
    var ses = $('ses').value;
    var metin = ses.indexOf('tr-') === 0
      ? 'Merhaba! Kitabın bu sesle ve bu hızda okunacak. Beğenmezsen sesi ya da hızı değiştirebilirsin.'
      : 'Hello! Your book will be read with this voice at this speed.';
    A.sesiDene(ses, hiz(), metin);
  });
  $('yeniden').addEventListener('click', function () { cozumle(false); });
  $('hepsi').addEventListener('click', function () {
    var hepsi = durum.secili.every(Boolean);
    durum.secili = durum.secili.map(function () { return !hepsi; });
    bolumleriCiz();
  });
  $('donustur').addEventListener('click', donustur);
  $('durdur').addEventListener('click', function () { A.durdur(); $('durdur').disabled = true; });
  $('devam2').addEventListener('click', devamEt);
  $('devamDugme').addEventListener('click', devamEt);
  $('yarimSil').addEventListener('click', function () { A.isiSil(); goster('yarimBant', false); });
  $('dinle').addEventListener('click', function () { A.dinle($('dinle').dataset.uri); });
  $('yeniKitap').addEventListener('click', yeniKitap);

  ayarYukle();
  if (A) {
    try { $('surum').textContent = 'Sürüm ' + A.surum(); } catch (e) { /* yok */ }
    yarimKontrol();
    window.gelenPdfYukle();
  }
})();
