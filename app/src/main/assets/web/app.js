/* Kitap Seslendirici 2.0 — arayüz. Ağır işler Java'da (window.Android köprüsü). */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var A = window.Android;
  var K = window.KitapCore;
  pdfjsLib.GlobalWorkerOptions.workerSrc = 'pdf.worker.min.js';

  function goster(id, acik) { $(id).classList.toggle('gizli', !acik); }
  function json(s, varsayilan) { try { return JSON.parse(s); } catch (e) { return varsayilan; } }
  function saat(sn) {
    sn = Math.max(0, Math.floor(sn || 0));
    var s = Math.floor(sn / 3600), d = Math.floor((sn % 3600) / 60), x = sn % 60;
    return (s ? s + ':' + String(d).padStart(2, '0') : d) + ':' + String(x).padStart(2, '0');
  }
  function sureYazi(dk) {
    var s = Math.floor(dk / 60), d = Math.round(dk % 60);
    return s > 0 ? s + ' sa ' + d + ' dk' : Math.max(1, d) + ' dk';
  }
  /** "3. Başlık" — başlık zaten numarayla başlıyorsa ("3: Dönüş") tekrar numara ekleme */
  function numarali(i, baslik) { return /^\s*[\dIVXLC]+[.:)\s]/.test(baslik) ? baslik : (i + 1) + '. ' + baslik; }

  function el(etiket, sinif, metin) {
    var e = document.createElement(etiket);
    if (sinif) e.className = sinif;
    if (metin != null) e.textContent = metin;
    return e;
  }
  async function jsonGetir(yol) {
    var r = await fetch(yol + (yol.indexOf('?') < 0 ? '?' : '&') + 't=' + Date.now(), { cache: 'no-store' });
    if (!r.ok) throw new Error(yol + ' okunamadı');
    return r.json();
  }

  // Onay penceresi
  function sor(baslik, metin, tamamYazi, secenekYazi) {
    return new Promise(function (coz) {
      $('pencereBaslik').textContent = baslik;
      $('pencereMetin').textContent = metin || '';
      $('pencereTamam').textContent = tamamYazi;
      goster('pencereSecenekKap', !!secenekYazi);
      $('pencereSecenekYazi').textContent = secenekYazi || '';
      $('pencereSecenek').checked = false;
      goster('perde', true);
      function kapat(sonuc) {
        goster('perde', false);
        $('pencereTamam').onclick = $('pencereVazgec').onclick = null;
        coz(sonuc);
      }
      $('pencereTamam').onclick = function () { kapat({ tamam: true, secenek: $('pencereSecenek').checked }); };
      $('pencereVazgec').onclick = function () { kapat({ tamam: false }); };
    });
  }

  // ════════════════════════ EKRANLAR ════════════════════════
  var aktifEkran = '';
  function rota() {
    var h = location.hash || '';
    if (h.indexOf('#oynat/') === 0) ekranAc('Oynatici', decodeURIComponent(h.slice(7)));
    else if (h === '#yeni') ekranAc('Yeni');
    else ekranAc('Kitaplik');
  }
  function git(h) { if (location.hash === h) rota(); else location.hash = h; }
  function ekranAc(ad, arg) {
    ['Kitaplik', 'Yeni', 'Oynatici'].forEach(function (e) { goster('ekran' + e, e === ad); });
    if (aktifEkran === 'Kitaplik' && ad !== 'Kitaplik') kitaplikDurdur();
    if (aktifEkran === 'Oynatici' && ad !== 'Oynatici') oynaticiDurdur();
    aktifEkran = ad;
    window.scrollTo(0, 0);
    if (ad === 'Kitaplik') kitaplikGoster();
    else if (ad === 'Oynatici') oynaticiGoster(arg);
  }
  window.addEventListener('hashchange', rota);

  // ════════════════════════ KİTAPLIĞIM ════════════════════════
  var kz = { zaman: null, tik: 0, calisiyordu: false, kitaplar: [] };

  function kitaplikGoster() {
    kitaplikCiz();
    aktifGuncelle();
    clearInterval(kz.zaman);
    kz.zaman = setInterval(function () {
      aktifGuncelle();
      if (++kz.tik % 4 === 0 && kz.calisiyordu) kitaplikCiz();
    }, 1000);
  }
  function kitaplikDurdur() { clearInterval(kz.zaman); }

  function kitaplikCiz() {
    var kitaplar = A ? json(A.kitaplik(), []) : [];
    kz.kitaplar = kitaplar;
    var kap = $('kitapListesi');
    kap.innerHTML = '';
    kitaplar.forEach(function (k) {
      var kart = el('div', 'kart kitap');
      if (k.kapak) {
        var img = el('img'); img.alt = ''; img.src = '/kitaplik/' + encodeURIComponent(k.id) + '/kapak.jpg';
        img.onerror = function () { img.replaceWith(el('div', 'bos-kapak')); };
        kart.appendChild(img);
      } else kart.appendChild(el('div', 'bos-kapak'));
      var bilgi = el('div', 'bilgi');
      bilgi.appendChild(el('b', '', k.kitapAdi || 'Kitap'));
      if (k.yazar) bilgi.appendChild(el('div', 'kucuk', k.yazar));
      var satir = el('div', 'kucuk');
      if (k.durum === 'donusuyor') satir.appendChild(el('span', 'etiket', 'Dönüştürülüyor ' + k.hazirBolum + '/' + k.toplamBolum));
      else if (k.durum === 'durduruldu' || k.durum === 'hata') satir.appendChild(el('span', 'etiket uyari', 'Yarım kaldı ' + k.hazirBolum + '/' + k.toplamBolum));
      else satir.textContent = k.toplamBolum + ' bölüm • ' + saat(k.toplamSure);
      bilgi.appendChild(satir);
      if (k.konum && k.hazirBolum) bilgi.appendChild(el('div', 'kucuk', '▸ ' + (k.konum.bolum + 1) + '. bölümde, ' + saat(k.konum.ms / 1000) + '’de kaldın'));
      kart.appendChild(bilgi);
      var menu = el('button', 'menu', '⋯'); menu.setAttribute('aria-label', 'Kitap seçenekleri');
      menu.onclick = async function (e) {
        e.stopPropagation();
        var c = await sor('Kitabı sil', '"' + (k.kitapAdi || 'Kitap') + '" kitaplıktan kaldırılacak.', 'Sil', 'Ses ve metin dosyalarını da telefondan sil');
        if (!c.tamam) return;
        A.kitapSil(k.id, c.secenek);
        setTimeout(kitaplikCiz, 400);
      };
      kart.appendChild(menu);
      kart.onclick = function () {
        if (k.hazirBolum > 0) git('#oynat/' + encodeURIComponent(k.id));
        else if (A) A.mesaj('Henüz hazır bölüm yok; ilk bölüm bitince dinleyebilirsin.');
      };
      kap.appendChild(kart);
    });
    goster('bosKitaplik', !kitaplar.length && !kz.calisiyordu);
  }

  function aktifGuncelle() {
    if (!A) return;
    var d = json(A.durum(), {});
    var calisiyor = !!d.calisiyor;
    if (kz.calisiyordu && !calisiyor) kitaplikCiz();
    kz.calisiyordu = calisiyor;
    var kitap = kz.kitaplar.find(function (k) { return k.id === d.kitapId; });
    var hataGoster = !calisiyor && d.hata && d.kitapId;
    goster('aktifKart', calisiyor || hataGoster);
    goster('yarimBant', !calisiyor && !hataGoster && d.yarimIs);
    if (!calisiyor && !hataGoster && d.yarimIs) $('yarimAd').textContent = A.yarimIsBilgisi();
    if (!(calisiyor || hataGoster)) return;
    $('aktifAd').textContent = kitap ? kitap.kitapAdi : A.yarimIsBilgisi();
    $('aktifBar').style.width = Math.round((d.oran || 0) * 100) + '%';
    $('aktifMesaj').textContent = d.mesaj || '';
    $('aktifDinle').disabled = !(d.hazirBolum > 0);
    $('aktifDinle').onclick = function () { git('#oynat/' + encodeURIComponent(d.kitapId)); };
    goster('aktifDurdur', calisiyor);
    goster('aktifDevam', !calisiyor && d.yarimIs);
    goster('aktifHata', !!hataGoster);
    if (hataGoster) $('aktifHata').textContent = d.hata + ' — İnternet bağlantını kontrol edip devam edebilirsin; hazır olan kısımlar korunur.';
  }

  function devamEt() {
    var h = A.devamEt();
    if (h) { A.mesaj(h); return; }
    setTimeout(aktifGuncelle, 300);
  }

  $('yeniKitapDugme').onclick = $('ilkKitap').onclick = function () { git('#yeni'); };
  $('aktifDurdur').onclick = function () { A.durdur(); $('aktifDurdur').disabled = true; setTimeout(function () { $('aktifDurdur').disabled = false; }, 3000); };
  $('aktifDevam').onclick = $('yarimDevam').onclick = devamEt;
  $('yarimSil').onclick = function () { A.isiSil(); goster('yarimBant', false); };

  // ════════════════════════ YENİ KİTAP ════════════════════════
  var y = { veri: null, dosyaAdi: '', analiz: null, bolumler: [], secili: [], acik: -1 };

  function hiz() { return parseInt($('hiz').value, 10) || 0; }
  function uyari(m) { $('uyariBant').textContent = m || ''; goster('uyariBant', !!m); }
  function ayarKaydet() { try { localStorage.setItem('ayar', JSON.stringify({ ses: $('ses').value, hiz: hiz() })); } catch (e) { /* yok */ } }
  function ayarYukle() {
    var a = json((function () { try { return localStorage.getItem('ayar'); } catch (e) { return null; } })() || '{}', {});
    if (a.ses) $('ses').value = a.ses;
    if (typeof a.hiz === 'number') $('hiz').value = a.hiz;
    $('hizYazi').textContent = (hiz() >= 0 ? '+' : '') + hiz() + '%';
  }

  async function pdfYukle(veri, ad) {
    y.veri = veri; y.dosyaAdi = ad || 'kitap.pdf';
    $('kitapAdi').value = ''; $('yazar').value = ''; $('bas').value = 1; $('son').value = '';
    await cozumle(true);
  }

  // ── OCR: metin katmanı bozuk/taranmış sayfalar telefonda görüntüden okunur (ML Kit) ──
  var ocrBekleyen = {}, ocrSayac = 0;
  window.ocrSonuc = function (id, j) {
    var f = ocrBekleyen[id]; delete ocrBekleyen[id];
    if (f) f(j ? json(j, null) : null);
  };
  function ocrIste(b64) {
    return new Promise(function (coz) {
      var id = 'o' + (++ocrSayac);
      ocrBekleyen[id] = coz;
      setTimeout(function () { if (ocrBekleyen[id]) { delete ocrBekleyen[id]; coz(null); } }, 60000);
      A.ocr(id, b64);
    });
  }
  async function ocrSayfa(sayfa) {
    var v1 = sayfa.getViewport({ scale: 1 });
    var olcek = Math.min(5, 2200 / v1.width);      // ~2200 piksel genişlik: ı/i, ş/s ayrımı için yeterli çözünürlük
    var vp = sayfa.getViewport({ scale: olcek });
    var c = document.createElement('canvas');
    c.width = Math.round(vp.width); c.height = Math.round(vp.height);
    var ctx = c.getContext('2d'); ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, c.width, c.height);
    await sayfa.render({ canvasContext: ctx, viewport: vp }).promise;
    var b64 = c.toDataURL('image/jpeg', 0.92).split(',')[1];
    c.width = c.height = 0;
    var sonuc = await ocrIste(b64);
    if (!sonuc) return null;
    return sonuc.map(function (l) {      // ML Kit satırı → kitap-core satırı (ölçek 1 birimi, y = taban çizgisi)
      var y = (l.y + l.h * 0.8) / olcek;
      return { text: l.t, x: l.x / olcek, xEnd: (l.x + l.w) / olcek, y: y, size: (l.h / olcek) * 0.85, rel: y / v1.height };
    });
  }
  var ocrVar = !!(A && A.ocrVar && (function () { try { return A.ocrVar(); } catch (e) { return false; } })());

  async function cozumle(ilk) {
    if (!y.veri) return;
    uyari('');
    goster('secAlani', false); goster('dosyaBilgi', true); goster('okunuyor', true);
    goster('ayarKart', false); goster('bolumKart', false);
    $('dosyaAd').textContent = y.dosyaAdi; $('dosyaDetay').textContent = '';
    try {
      var a = await K.pdfAnaliz(pdfjsLib, y.veri.slice(0), {
        bas: parseInt($('bas').value, 10) || 1, son: parseInt($('son').value, 10) || 0,
        dipnotlar: $('dipnotlar').checked, ocr: ocrVar ? ocrSayfa : null,
        ilerleme: function (oran, mesaj) { $('okunuyorBar').style.width = Math.round(oran * 100) + '%'; $('okunuyorMesaj').textContent = mesaj; }
      });
      y.analiz = a;
      window.__sonAnaliz = { ocrSayfa: a.ocrSayfa, ocrNedenler: a.ocrNedenler, kodlama: a.kodlamaOnarildi,
        metin: a.bolumler ? a.bolumler.map(function (b) { return b.paragraflar.join('\n\n'); }).join('\n\n') : '' };
      if (ilk) {
        $('kitapAdi').value = a.kitapAdi || y.dosyaAdi.replace(/\.pdf$/i, '');
        $('yazar').value = a.yazar || '';
        $('son').value = a.sayfaSayisi;
        kapakCiz(a.pdf);
      }
      var notlar = [a.sayfaSayisi + ' sayfa'];
      if (a.kodlamaOnarildi) notlar.push('bozuk Türkçe karakterler onarıldı');
      if (a.ocrSayfa) notlar.push(a.ocrSayfa + ' sayfa görüntüden okundu (OCR)');
      $('dosyaDetay').textContent = notlar.join(' • ');
      goster('okunuyor', false);
      if (a.uyari) { uyari(a.uyari); goster('ayarKart', true); return; }
      var sec = $('yontem'); sec.innerHTML = '';
      a.secenekler.forEach(function (o) {
        var op = el('option', '', o.ad + ' — ' + o.bolumler.length + ' bölüm');
        op.value = o.anahtar; sec.appendChild(op);
      });
      sec.value = a.yontemAnahtari;
      yontemUygula(a.yontemAnahtari);
      goster('ayarKart', true); goster('bolumKart', true);
    } catch (e) {
      goster('okunuyor', false);
      uyari('PDF okunamadı: ' + (e && e.message ? e.message : e));
      goster('secAlani', true); goster('dosyaBilgi', false);
    }
  }

  function yontemUygula(anahtar) {
    var o = y.analiz.secenekler.find(function (x) { return x.anahtar === anahtar; });
    if (!o) return;
    y.bolumler = o.bolumler.map(function (b) { return { baslik: b.baslik, paragraflar: b.paragraflar.slice(), karakter: b.karakter }; });
    y.secili = y.bolumler.map(function () { return true; });
    y.acik = -1;
    bolumleriCiz();
  }

  async function kapakCiz(pdf) {
    try {
      var s = await pdf.getPage(1), v1 = s.getViewport({ scale: 1 });
      var vp = s.getViewport({ scale: Math.min(2, 480 / v1.width) });
      var c = $('kapak'); c.width = Math.round(vp.width); c.height = Math.round(vp.height);
      var ctx = c.getContext('2d'); ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, c.width, c.height);
      await s.render({ canvasContext: ctx, viewport: vp }).promise;
    } catch (e) { /* kapak isteğe bağlı */ }
  }
  function kapakBase64() {
    try { var c = $('kapak'); return c.width > 1 ? (c.toDataURL('image/jpeg', 0.85).split(',')[1] || '') : ''; } catch (e) { return ''; }
  }

  function bolumleriCiz() {
    var ul = $('bolumListe'); ul.innerHTML = '';
    y.bolumler.forEach(function (b, i) {
      var li = el('li');
      var satir = el('div', 'bolum');
      var cb = el('input'); cb.type = 'checkbox'; cb.checked = y.secili[i]; cb.setAttribute('aria-label', b.baslik);
      cb.onchange = function () { y.secili[i] = cb.checked; ozetGuncelle(); };
      var ad = el('div', 'ad');
      var s1 = el('span', '', numarali(i, b.baslik));
      var s2 = el('small'); s2.dataset.kar = b.karakter;
      ad.appendChild(s1); ad.appendChild(s2);
      ad.onclick = function () { y.acik = y.acik === i ? -1 : i; bolumleriCiz(); };
      var bak = el('button', 'duz', y.acik === i ? 'Kapat' : 'Göz at');
      bak.onclick = ad.onclick;
      satir.appendChild(cb); satir.appendChild(ad); satir.appendChild(bak);
      li.appendChild(satir);
      if (y.acik === i) {
        var arac = el('div', 'bolum-arac');
        var adlandir = el('button', 'ikincil', '✎ Adını değiştir');
        adlandir.onclick = function () {
          var inp = el('input'); inp.type = 'text'; inp.value = b.baslik;
          ad.replaceChildren(inp); inp.focus(); inp.select();
          var bitir = function () { var v = inp.value.trim(); if (v) b.baslik = v; bolumleriCiz(); };
          inp.onkeydown = function (e) { if (e.key === 'Enter') inp.blur(); };
          inp.onblur = bitir;
        };
        arac.appendChild(adlandir);
        if (i > 0) {
          var birles = el('button', 'ikincil', '⤒ Üsttekiyle birleştir');
          birles.onclick = function () {
            y.bolumler = K.birlestir(y.bolumler, i);
            y.secili.splice(i, 1); y.acik = i - 1; bolumleriCiz();
          };
          arac.appendChild(birles);
        }
        li.appendChild(arac);
        var on = el('div', 'onizleme');
        on.appendChild(el('div', 'kucuk', 'Bir paragrafa dokun, oradan yeni bölüm başlatabilirsin:'));
        b.paragraflar.forEach(function (p, k) {
          var pe = el('p', '', p.length > 600 ? p.slice(0, 600) + '…' : p);
          if (k > 0) pe.onclick = function () {
            on.querySelectorAll('.kes').forEach(function (x) { x.remove(); });
            on.querySelectorAll('p.secili').forEach(function (x) { x.classList.remove('secili'); });
            pe.classList.add('secili');
            var kes = el('button', 'kes', '✂ Buradan yeni bölüm başlat');
            kes.onclick = function (e) {
              e.stopPropagation();
              y.bolumler = K.bol(y.bolumler, i, k);
              y.secili.splice(i + 1, 0, true); y.acik = i + 1; bolumleriCiz();
            };
            pe.appendChild(kes);
          };
          on.appendChild(pe);
        });
        li.appendChild(on);
      }
      ul.appendChild(li);
    });
    ozetGuncelle();
  }

  function ozetGuncelle() {
    var kar = 0, adet = 0;
    document.querySelectorAll('#bolumListe small').forEach(function (s) {
      s.textContent = '~' + sureYazi(K.tahminiDakika(+s.dataset.kar, hiz()));
    });
    y.bolumler.forEach(function (b, i) { if (y.secili[i]) { kar += b.karakter; adet++; } });
    $('ozet').textContent = adet + ' bölüm seçili • yaklaşık ' + sureYazi(K.tahminiDakika(kar, hiz())) + ' ses';
    $('donustur').disabled = adet === 0;
    $('hepsi').textContent = adet === y.bolumler.length ? 'Hiçbirini seçme' : 'Tümünü seç';
  }

  function donustur() {
    if (!A) { uyari('Dönüştürme yalnızca uygulama içinde yapılabilir.'); return; }
    var kitapAdi = $('kitapAdi').value.trim() || y.dosyaAdi.replace(/\.pdf$/i, '');
    var bolumler = [];
    y.bolumler.forEach(function (b, i) {
      if (!y.secili[i]) return;
      var cp = K.cumleParcalari(b.paragraflar, 2000);
      if (cp.parcalar.length) bolumler.push({ baslik: b.baslik, cumleler: cp.cumleler, parcalar: cp.parcalar });
    });
    if (!bolumler.length) return;
    var is = { surum: 2, kitapId: 'k' + Date.now().toString(36), kitapAdi: kitapAdi, yazar: $('yazar').value.trim(),
      klasor: K.dosyaAdi(kitapAdi), ses: $('ses').value, hiz: hiz(), kapak: kapakBase64(), bolumler: bolumler };
    A.bildirimIzniIste();
    var hata = A.baslat(JSON.stringify(is));
    if (hata) { uyari(hata); return; }
    yeniSifirla();
    git('#kitaplik');
  }

  function yeniSifirla() {
    y.veri = null; y.analiz = null; y.bolumler = []; y.secili = [];
    goster('secAlani', true); goster('dosyaBilgi', false); goster('ayarKart', false); goster('bolumKart', false);
    $('dosya').value = ''; uyari('');
  }

  window.ornekDurum = function (m) {
    $('ornekMesaj').textContent = m || '';
    $('dene').disabled = /hazırlanıyor/i.test(m || '');
  };

  window.gelenPdfYukle = async function () {
    if (!A) return;
    var ad = A.gelenPdf();
    if (!ad) return;
    git('#yeni');
    try {
      var r = await fetch('/gelen/kitap.pdf');
      if (!r.ok) throw new Error('dosya açılamadı');
      await pdfYukle(new Uint8Array(await r.arrayBuffer()), ad);
    } catch (e) { uyari('Gelen PDF açılamadı: ' + e.message); }
  };

  $('yeniGeri').onclick = function () { git('#kitaplik'); };
  $('dosya').addEventListener('change', async function (e) {
    var f = e.target.files && e.target.files[0];
    if (f) await pdfYukle(new Uint8Array(await f.arrayBuffer()), f.name);
  });
  $('baskaPdf').onclick = function () { $('dosya').click(); };
  $('hiz').addEventListener('input', function () { $('hizYazi').textContent = (hiz() >= 0 ? '+' : '') + hiz() + '%'; ozetGuncelle(); ayarKaydet(); });
  $('ses').addEventListener('change', ayarKaydet);
  $('dene').onclick = function () {
    if (!A) { window.ornekDurum('Örnek ses yalnızca uygulama içinde çalışır.'); return; }
    var ses = $('ses').value;
    A.sesiDene(ses, hiz(), ses.indexOf('tr-') === 0
      ? 'Merhaba! Kitabın bu sesle ve bu hızda okunacak. Beğenmezsen sesi ya da hızı değiştirebilirsin.'
      : 'Hello! Your book will be read with this voice at this speed.');
  };
  $('yeniden').onclick = function () { cozumle(false); };
  $('dipnotlar').onchange = function () { cozumle(false); };
  $('yontem').onchange = function () { yontemUygula($('yontem').value); };
  $('hepsi').onclick = function () {
    var hepsi = y.secili.every(Boolean);
    y.secili = y.secili.map(function () { return !hepsi; });
    bolumleriCiz();
  };
  $('donustur').onclick = donustur;

  // ════════════════════════ OYNATICI ════════════════════════
  var o = { id: '', kitap: null, bolum: -1, cumleler: [], aktif: -1, zaman: null, yenile: null, elle: 0, surukle: false, token: 0, d: {} };

  function oynaticiDurum() { return A ? json(A.oynaticiDurum(), {}) : {}; }

  async function oynaticiGoster(id) {
    o.id = id; o.bolum = -1; o.aktif = -1; o.cumleler = [];
    $('metin').innerHTML = '<div class="bekliyor">Yükleniyor…</div>';
    try { o.kitap = await jsonGetir('/kitaplik/' + encodeURIComponent(id) + '/kitap.json'); }
    catch (e) { $('metin').innerHTML = ''; $('metin').appendChild(el('div', 'bekliyor', 'Kitap bulunamadı.')); return; }
    $('oyAd').textContent = o.kitap.kitapAdi || 'Kitap';
    $('oyKapak').src = '/kitaplik/' + encodeURIComponent(id) + '/kapak.jpg';
    $('oyKapak').onerror = function () { $('oyKapak').style.visibility = 'hidden'; };
    bolumSecDoldur();
    var d = oynaticiDurum();
    if (d.kitapId !== id && A) A.oynaticiAc(id, -1, 0, false);   // kayıtlı yerden yükle, kendiliğinden çalma
    clearInterval(o.zaman); o.zaman = setInterval(tik, 250);
    clearInterval(o.yenile);
    if (o.kitap.durum === 'donusuyor') o.yenile = setInterval(kitapYenile, 3000);
    tik();
  }
  function oynaticiDurdur() { clearInterval(o.zaman); clearInterval(o.yenile); }

  function bolumSecDoldur() {
    var s = $('bolumSec'); s.innerHTML = '';
    var b = o.kitap.bolumler || [];
    var hazir = b.filter(function (x) { return x.hazir; }).length;
    b.forEach(function (x, i) {
      var op = el('option', '', numarali(i, x.baslik) + (x.hazir ? '' : ' (hazırlanıyor)'));
      op.value = i; op.disabled = !x.hazir; s.appendChild(op);
    });
    var toplam = b.reduce(function (a, x) { return a + (x.sure || 0); }, 0);
    $('oyBilgi').textContent = (o.kitap.yazar ? o.kitap.yazar + ' • ' : '') +
      (o.kitap.durum === 'donusuyor' ? hazir + '/' + b.length + ' bölüm hazır' : b.length + ' bölüm • ' + saat(toplam));
  }

  async function kitapYenile() {
    try {
      var k = await jsonGetir('/kitaplik/' + encodeURIComponent(o.id) + '/kitap.json');
      var once = (o.kitap.bolumler || []).filter(function (x) { return x.hazir; }).length;
      o.kitap = k;
      var simdi = (k.bolumler || []).filter(function (x) { return x.hazir; }).length;
      if (simdi !== once) { bolumSecDoldur(); if (A) A.oynaticiGuncelle(o.id); if (!o.cumleler.length && o.bolum >= 0) metinYukle(o.bolum); }
      if (k.durum !== 'donusuyor') { clearInterval(o.yenile); bolumSecDoldur(); }
    } catch (e) { /* sonra tekrar dener */ }
  }

  async function metinYukle(n) {
    o.bolum = n; o.aktif = -1; o.cumleler = [];
    var tok = ++o.token;
    var m = $('metin');
    var b = (o.kitap.bolumler || [])[n];
    if (!b || !b.hazir) { m.innerHTML = ''; m.appendChild(el('div', 'bekliyor', 'Bu bölüm henüz dönüştürülüyor…')); return; }
    var veri;
    try { veri = await jsonGetir('/kitaplik/' + encodeURIComponent(o.id) + '/bolum_' + n + '.json'); }
    catch (e) { if (tok === o.token) { m.innerHTML = ''; m.appendChild(el('div', 'bekliyor', 'Bu bölümün metni bulunamadı.')); } return; }
    if (tok !== o.token) return;
    m.innerHTML = '';
    m.appendChild(el('h2', '', veri.baslik));
    var cumleler = [];
    (veri.paragraflar || []).forEach(function (p) {
      var pe = el('p');
      p.forEach(function (c) {
        var sp = el('span', '', c[1] + ' ');
        var t = c[0];
        sp.onclick = function () { if (A) A.oynaticiKomut('sar', n, t * 1000); o.elle = 0; };
        pe.appendChild(sp);
        cumleler.push({ t: t, el: sp });
      });
      m.appendChild(pe);
    });
    o.cumleler = cumleler;
    window.scrollTo(0, 0);
  }

  function cumleBul(sn) {
    var c = o.cumleler, lo = 0, hi = c.length - 1, r = -1;
    while (lo <= hi) { var mid = (lo + hi) >> 1; if (c[mid].t <= sn + 0.05) { r = mid; lo = mid + 1; } else hi = mid - 1; }
    return r;
  }

  function tik() {
    var d = oynaticiDurum(); o.d = d;
    if (d.kitapId !== o.id) return;
    if (d.bolum !== o.bolum) metinYukle(d.bolum);
    $('oynatIkon').innerHTML = d.caliyor ? '<path d="M7 5h4v14H7zM13 5h4v14h-4z"/>' : '<path d="M8 5v14l11-7z"/>';
    $('oynat').setAttribute('aria-label', d.caliyor ? 'Duraklat' : 'Oynat');
    var sure = (d.sureMs || 0) / 1000, konum = (d.konumMs || 0) / 1000;
    if (!o.surukle) {
      $('sarma').value = sure ? Math.round(1000 * konum / sure) : 0;
      $('gecen').textContent = saat(konum);
    }
    $('toplamSure').textContent = saat(sure);
    var toplam = (o.kitap && o.kitap.bolumler) ? o.kitap.bolumler.length : d.bolumSayisi;
    var uyku = d.uykuKalanMs > 0 ? ' • uyku ' + saat(d.uykuKalanMs / 1000) : (d.uykuBolumSonu ? ' • bölüm sonunda durur' : '');
    $('bolumYazi').textContent = 'Bölüm ' + (d.bolum + 1) + '/' + toplam + uyku;
    if (document.activeElement !== $('bolumSec')) $('bolumSec').value = d.bolum;
    if (document.activeElement !== $('dinlemeHizi')) {
      var h = String(Math.round(d.hiz * 100) / 100);
      if ([].some.call($('dinlemeHizi').options, function (x) { return x.value === h; })) $('dinlemeHizi').value = h;
    }
    if (!d.uykuKalanMs && !d.uykuBolumSonu && document.activeElement !== $('uyku')) $('uyku').value = '0';
    var i = cumleBul(konum);
    if (i !== o.aktif && o.cumleler.length) {
      if (o.aktif >= 0 && o.cumleler[o.aktif]) o.cumleler[o.aktif].el.classList.remove('su');
      o.aktif = i;
      if (i >= 0) {
        o.cumleler[i].el.classList.add('su');
        if (Date.now() - o.elle > 6000) kaydir(o.cumleler[i].el);
      }
    }
    goster('takipEt', Date.now() - o.elle <= 6000 && o.aktif >= 0 && d.caliyor);
  }

  function kaydir(e) {
    var r = e.getBoundingClientRect(), gorunur = window.innerHeight - 230;
    if (r.top < 70 || r.bottom > gorunur - 20) window.scrollBy({ top: r.top + r.height / 2 - gorunur / 2, behavior: 'smooth' });
  }

  ['touchmove', 'wheel'].forEach(function (ev) { window.addEventListener(ev, function () { if (aktifEkran === 'Oynatici') o.elle = Date.now(); }, { passive: true }); });
  $('takipEt').onclick = function () { o.elle = 0; if (o.aktif >= 0) kaydir(o.cumleler[o.aktif].el); };
  function komut(ad, a, b) { if (A) A.oynaticiKomut(ad, a || 0, b || 0); }
  $('oynat').onclick = function () {
    if (o.d.kitapId !== o.id) { if (A) A.oynaticiAc(o.id, -1, 0, true); return; }
    komut(o.d.caliyor ? 'duraklat' : 'oynat');
  };
  $('geri15').onclick = function () { komut('geri', 15); };
  $('ileri30').onclick = function () { komut('ileri', 30); };
  $('oncekiBolum').onclick = function () {
    if ((o.d.konumMs || 0) > 3000 || o.d.bolum === 0) komut('sar', o.d.bolum, 0);
    else komut('sar', o.d.bolum - 1, 0);
  };
  $('sonrakiBolum').onclick = function () { if (o.d.bolum + 1 < o.d.bolumSayisi) komut('sar', o.d.bolum + 1, 0); };
  $('sarma').addEventListener('input', function () {
    o.surukle = true;
    $('gecen').textContent = saat(($('sarma').value / 1000) * (o.d.sureMs || 0) / 1000);
  });
  $('sarma').addEventListener('change', function () {
    komut('sar', o.d.bolum, ($('sarma').value / 1000) * (o.d.sureMs || 0));
    o.surukle = false; o.elle = 0;
  });
  $('dinlemeHizi').onchange = function () { komut('hiz', parseFloat($('dinlemeHizi').value)); };
  $('uyku').onchange = function () { komut('uyku', parseFloat($('uyku').value)); };
  $('bolumSec').onchange = function () { komut('sar', parseInt($('bolumSec').value, 10), 0); o.elle = 0; };
  $('oyGeri').onclick = function () { git('#kitaplik'); };

  // ════════════════════════ BAŞLANGIÇ ════════════════════════
  ayarYukle();
  if (A) { try { $('surum').textContent = 'Sürüm ' + A.surum(); } catch (e) { /* yok */ } }
  rota();
  if (A) window.gelenPdfYukle();
})();
