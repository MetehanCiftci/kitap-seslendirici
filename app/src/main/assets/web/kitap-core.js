/*
 * kitap-core.js — PDF kitabı okunabilir bölümlere ayırır (pdf.js kullanır).
 * Masaüstü sürümdeki (kitap_seslendir.py) mantığın JavaScript karşılığı:
 *   1) Metni satır satır çıkar, sayfa başlığı / sayfa numarası gibi tekrar eden kenar yazılarını at
 *   2) Satırları paragraflara birleştir, satır sonu tirelerini ve sayfa geçişlerini onar
 *   3) Bölümleri bul: PDF içindekiler (yer imleri) → "BÖLÜM 3" gibi başlıklar → sabit uzunluk
 *   4) Seslendirme için metni cümle sınırlarından parçalara böl
 * Tarayıcıda window.KitapCore, Node'da module.exports olarak kullanılır.
 */
(function (root) {
  'use strict';

  var SABIT_BOLUM_UZUNLUGU = 25000; // ~30 dk
  var KISA_BOLUM_ESIGI = 400;
  var HEDEF_BOLUM = 15000;           // varsayılan seviye seçiminde hedef ortalama bölüm (~18 dk)
  var SANIYEDE_KARAKTER = 14.0;

  var CUMLE_SONU = /[.!?…:;"”»')]$/;
  var SAYFA_NO_RE = /^[\s\-–—|]*(\d{1,4}|[ivxlcdm]{1,7})[\s\-–—|]*$/i;
  var BASLIK_RE = /^(?:\S+\s+){0,2}(BÖLÜM|Bölüm|KISIM|Kısım|ÜNİTE|Ünite|CHAPTER|Chapter|PART|Part)(?![\p{L}\p{N}_])/u;
  var ICINDEKILER_SATIRI = /(?:\.\s?){4,}\s*\d+|…{2,}\s*\d+/;
  var HARF_TIRE_SONU = /\p{L}\s?[-‐‑¬]$/u;
  function tireyiSil(t) { return t.replace(/\s?[-‐‑¬]$/, ''); }

  function kucukMu(c) {
    return !!c && c !== c.toLocaleUpperCase('tr') && c === c.toLocaleLowerCase('tr');
  }
  function normal(t) { return t.toLocaleLowerCase('tr').replace(/\d+/g, '#').trim(); }
  function sade(t) { return t.toLocaleLowerCase('tr').replace(/[^\p{L}\p{N}]+/gu, ''); }
  function temizle(t) {
    return t.replace(/­\s*$/, '-')                         // satır sonundaki yumuşak tire = heceleme tiresi
      .replace(/[­​-‍⁠﻿]/g, '')       // görünmez karakterler
      .replace(/[¹²³⁰-⁹]+/g, '')        // ¹²³ dipnot işaretleri (NFKC rakama çevirmeden önce)
      .normalize('NFKC')
      .replace(/[ \t ]{2,}/g, ' ');
  }

  // ───────────────────────── 1) Sayfaları satırlara çevir ─────────────────────────
  var DIPNOT_ISARETI = /^[\d*†‡§]{1,3}[,.]?$/;

  /** Bir satırdaki öğeleri metne çevirir. Harf harf yerleştirilmiş/aralıklı yazıda boşluğu aralığa göre seçer. */
  function satirMetni(l) {
    var ogeler = l.ogeler;
    var tekHarf = ogeler.filter(function (o) { return o.s.trim().length === 1; }).length;
    var esik = 0.15 * l.size;
    if (ogeler.length >= 4 && tekHarf / ogeler.length >= 0.7) {
      // harf harf: harfler arası tipik aralığın belirgin üstündeki boşluklar kelime arasıdır
      var araliklar = [];
      for (var i = 1; i < ogeler.length; i++) araliklar.push(ogeler[i].x - ogeler[i - 1].xEnd);
      araliklar.sort(function (a, b) { return a - b; });
      var tipik = araliklar[Math.floor(araliklar.length * 0.4)] || 0;
      esik = Math.max(esik, tipik + 0.12 * l.size, tipik * 1.8);
    }
    var t = '';
    ogeler.forEach(function (o, i) {
      if (i > 0) {
        var bosluk = o.x - ogeler[i - 1].xEnd;
        if (bosluk > esik && !/\s$/.test(t) && !/^\s/.test(o.s)) t += ' ';
      }
      t += o.s;
    });
    // "G Ö L G E L E R" gibi tamamen harf aralıklı yazıyı birleştir
    if (/^(\S ){3,}\S$/.test(t.trim())) t = t.trim().replace(/ (?=\S)/g, '');
    return t;
  }

  async function sayfaSatirlari(page) {
    var vp = page.getViewport({ scale: 1 });
    var H = vp.height || 1;
    var tc = await page.getTextContent();
    var satirlar = [];
    var cur = null;
    tc.items.forEach(function (it) {
      if (typeof it.str !== 'string') return;
      var tr = it.transform;
      var size = Math.hypot(tr[2], tr[3]) || it.height || 10;
      var p = vp.convertToViewportPoint(tr[4], tr[5]); // üstten y
      var x = p[0], y = p[1];
      var s = it.str;
      // üst simge dipnot numarası: küçük, yukarıda, yalnızca rakam/işaret → okunmasın
      if (cur && s.trim() && DIPNOT_ISARETI.test(s.trim()) && size < 0.82 * cur.size &&
          y < cur.y - 0.15 * cur.size && y > cur.y - 1.1 * cur.size && x >= cur.xEnd - 1) {
        cur.xEnd = x + (it.width || 0);
        return;
      }
      if (cur && Math.abs(y - cur.y) <= Math.max(2, 0.45 * Math.min(size, cur.size))) {
        if (s) {
          cur.ogeler.push({ s: s, x: x, xEnd: x + (it.width || 0) });
          cur.xEnd = x + (it.width || 0);
          cur.size = Math.max(cur.size, size);
        }
      } else if (s.trim()) {
        if (cur) satirlar.push(cur);
        cur = { ogeler: [{ s: s, x: x, xEnd: x + (it.width || 0) }], x: x, xEnd: x + (it.width || 0), y: y, size: size };
      }
      if (it.hasEOL && cur) { satirlar.push(cur); cur = null; }
    });
    if (cur) satirlar.push(cur);
    satirlar.forEach(function (l) { l.ham = satirMetni(l); l.text = temizle(l.ham).trim(); l.rel = l.y / H; delete l.ogeler; });
    return satirlar.filter(function (l) { return l.text; });
  }

  // ───────────────────────── 2) Satırlar → paragraflar ─────────────────────────
  function kenarda(l) { return l.rel < 0.10 || l.rel > 0.92; }

  // ───────── Kodlama onarımı ─────────
  // 1) Türkçe (Windows-1254) metin Windows-1252 gibi okunmuş: ý→ı, þ→ş, ð→ğ, Ý→İ, Þ→Ş, Ð→Ğ
  // 2) UTF-8 metin Windows-1252 gibi okunmuş: "Ã¼"→ü, "Ä±"→ı, "ÅŸ"→ş …
  var CP1254_HARITA = { 'ý': 'ı', 'þ': 'ş', 'ð': 'ğ', 'Ý': 'İ', 'Þ': 'Ş', 'Ð': 'Ğ' };
  var CP1252_OZEL = { '€': 0x80, '‚': 0x82, 'ƒ': 0x83, '„': 0x84, '…': 0x85, '†': 0x86, '‡': 0x87, 'ˆ': 0x88, '‰': 0x89,
    'Š': 0x8a, '‹': 0x8b, 'Œ': 0x8c, 'Ž': 0x8e, '‘': 0x91, '’': 0x92, '“': 0x93, '”': 0x94, '•': 0x95, '–': 0x96,
    '—': 0x97, '˜': 0x98, '™': 0x99, 'š': 0x9a, '›': 0x9b, 'œ': 0x9c, 'ž': 0x9e, 'Ÿ': 0x9f };
  var DEVAM_BAYTI = '[\\u0080-\\u00bf€‚ƒ„…†‡ˆ‰Š‹ŒŽ‘’“”•–—˜™š›œžŸ]';
  var UTF8_BOZUK = new RegExp('[\\u00c2-\\u00f4]' + DEVAM_BAYTI + '{1,3}', 'g');
  var utf8Cozucu = typeof TextDecoder !== 'undefined' ? new TextDecoder('utf-8', { fatal: true }) : null;
  function utf8Onar(t) {
    if (!utf8Cozucu) return t;
    return t.replace(UTF8_BOZUK, function (m) {
      var b = [];
      for (var i = 0; i < m.length; i++) { var c = m.charAt(i); b.push(CP1252_OZEL[c] != null ? CP1252_OZEL[c] : c.charCodeAt(0)); }
      try { var r = utf8Cozucu.decode(new Uint8Array(b)); return r.length === 1 || r.length === 2 ? r : m; } catch (e) { return m; }
    });
  }
  function kodlamaOnar(sayfalar) {
    var tum = '';
    sayfalar.forEach(function (s) { s.satirlar.forEach(function (l) { tum += l.ham + ' '; }); });
    var bozuk1254 = (tum.match(/[ýþðÝÞÐ]/g) || []).length;
    var dogru = (tum.match(/[ışğİŞĞ]/g) || []).length;
    var bozukUtf8 = (tum.match(UTF8_BOZUK) || []).length;
    var onarim = null, tur = '';
    if (bozukUtf8 >= 5 && bozukUtf8 > dogru) { onarim = utf8Onar; tur = 'utf8'; }
    else if (bozuk1254 >= 5 && bozuk1254 > 3 * dogru) {
      onarim = function (t) { return t.replace(/[ýþðÝÞÐ]/g, function (c) { return CP1254_HARITA[c]; }); };
      tur = 'cp1254';
    }
    if (!onarim) return '';
    // Onarım ancak gerçekten Türkçe harf üretiyorsa uygulanır (bozuk yazı tipindeki "ÊÁÌÔ" gibi çöpe dokunma)
    var turkce = /[ışğüöçİŞĞÜÖÇ]/g, kazanc = 0;
    var yeni = sayfalar.map(function (s) {
      return s.satirlar.map(function (l) {
        var r = onarim(l.ham);
        kazanc += (r.match(turkce) || []).length - (l.ham.match(turkce) || []).length;
        return r;
      });
    });
    if (kazanc < 5) return '';
    sayfalar.forEach(function (s, i) { s.satirlar.forEach(function (l, k) { l.text = temizle(yeni[i][k]).trim(); }); });
    return tur;
  }

  // ───────── Sayfa kalitesi: metin katmanı bozuk mu? ─────────
  // Bozuk yazı tipi eşlemeleri "Ê Á Ì Ô" gibi anlamsız karakterler ya da ünlüsüz "kelimeler" üretir;
  // taranmış sayfalarda metin hiç yoktur. Böyle sayfalar OCR ile okunur.
  var LATIN = /[a-zA-ZçğıöşüÇĞİÖŞÜâîûÂÎÛéèäëêôàáíóúñ]/;
  var UNLU_RE = /[aeıioöuüâîûAEIİOÖUÜÂÎÛéèáíóúäëêôà]/;
  function sayfaKotuMu(satirlar) {
    var t = satirlar.map(function (l) { return l.text; }).join(' ');
    var harf = (t.match(/\p{L}/gu) || []).length;
    if (harf < 40) return 'metin yok';
    var latin = 0;
    for (var i = 0; i < t.length; i++) if (LATIN.test(t.charAt(i))) latin++;
    var garip = (t.match(/[�-\u0000-\u0008\u000E-\u001F]/g) || []).length;
    var kelimeler = t.match(/\p{L}{3,}/gu) || [];
    var unlusuz = kelimeler.filter(function (w) { return !UNLU_RE.test(w); }).length;
    if (latin / harf < 0.85) return 'Latin dışı karakterler';
    if (garip / Math.max(1, t.length) > 0.02) return 'anlamsız karakterler';
    if (kelimeler.length >= 10 && unlusuz / kelimeler.length > 0.25) return 'ünlüsüz kelimeler';
    return '';
  }

  // ───────── Satır sonunda tiresiz bölünmüş kelimeler ─────────
  // (pdf.js yumuşak tireyi siler: "kita" + "plarını"). Kitabın kendi kelimeleriyle karar verilir.
  function sozluk(sayfalar) {
    var sayi = Object.create(null);
    sayfalar.forEach(function (s) { s.satirlar.forEach(function (l) {
      (l.text.toLocaleLowerCase('tr').match(/\p{L}+/gu) || []).forEach(function (w) { sayi[w] = (sayi[w] || 0) + 1; });
    }); });
    var kelimeler = Object.keys(sayi).sort();
    return {
      sayi: function (w) { return sayi[w] || 0; },
      onekVar: function (on, haric) {          // "on" ile başlayan, "haric" dışında bir kelime var mı?
        var lo = 0, hi = kelimeler.length;
        while (lo < hi) { var m = (lo + hi) >> 1; if (kelimeler[m] < on) lo = m + 1; else hi = m; }
        for (var i = lo; i < kelimeler.length && kelimeler[i].indexOf(on) === 0; i++) if (kelimeler[i] !== haric) return true;
        return false;
      }
    };
  }
  function bolunmusMu(sz, onceki, sonraki) {
    var b = (onceki.match(/(\p{L}+)$/u) || [])[1], s = (sonraki.match(/^(\p{L}+)/u) || [])[1];
    if (!b || !s || !kucukMu(s.charAt(0))) return false;
    b = b.toLocaleLowerCase('tr'); s = s.toLocaleLowerCase('tr');
    if (sz.sayi(b) > 1 || sz.sayi(s) > 1) return false;            // ikisi de başka yerde kelime olarak geçiyor
    var birlesik = b + s;
    if (sz.sayi(birlesik) > 0) return true;                         // birleşik hali kitapta geçiyor
    if (s.charAt(0) === 'ğ') return true;                           // Türkçede kelime ğ ile başlamaz
    return b.length >= 2 && sz.onekVar(b + s.slice(0, 2), birlesik);   // "kitapl…" ile başlayan başka kelime var
  }

  function paragraflaraBol(sayfalar, dipnotlariOku) {
    // Kenar yazıları: 3+ sayfada tekrar eden kısa satırlar ve sayfa numaraları
    var sayac = {};
    sayfalar.forEach(function (s) {
      var gorulen = {};
      s.satirlar.forEach(function (l) {
        if (kenarda(l) && l.text.length < 150) {
          var k = normal(l.text);
          if (!gorulen[k]) { sayac[k] = (sayac[k] || 0) + 1; gorulen[k] = 1; }
        }
      });
    });
    var sz = sozluk(sayfalar);
    var paragraflar = []; // {sayfa, text}
    sayfalar.forEach(function (s) {
      var lines = s.satirlar.filter(function (l) {
        return !(kenarda(l) && (SAYFA_NO_RE.test(l.text) || (sayac[normal(l.text)] || 0) >= 3));
      });
      if (!lines.length) return;
      // Sayfa altı dipnotları: alt kısımda, gövdeden küçük yazıyla, numara/işaretle başlayan satırdan itibaren
      if (!dipnotlariOku) {
        var boyutlar = lines.map(function (l) { return l.size; }).sort(function (a, b) { return a - b; });
        var govdeBoyut = boyutlar[Math.floor(boyutlar.length / 2)];
        var dip = lines.findIndex(function (l) {
          return l.rel > 0.55 && l.size <= 0.88 * govdeBoyut && /^([\d]{1,3}|[*†‡§])[\s.)]?\s*\S/.test(l.text);
        });
        if (dip > 0 && lines.slice(dip).every(function (l) { return l.size <= 0.92 * govdeBoyut; })) lines = lines.slice(0, dip);
      }
      // tipik satır aralığı ve sol kenar
      var araliklar = [];
      for (var i = 1; i < lines.length; i++) {
        var d = lines[i].y - lines[i - 1].y;
        if (d > 0) araliklar.push(d);
      }
      araliklar.sort(function (a, b) { return a - b; });
      var tipik = araliklar.length ? araliklar[Math.floor(araliklar.length / 2)] : 14;
      var xs = lines.map(function (l) { return l.x; }).sort(function (a, b) { return a - b; });
      var solKenar = xs[Math.floor(xs.length * 0.2)];
      var sagKenar = Math.max.apply(null, lines.map(function (l) { return l.xEnd; }));
      var tipikBoyut = lines.map(function (l) { return l.size; }).sort(function (a, b) { return a - b; })[Math.floor(lines.length / 2)];

      var blok = [];
      function blokBitir() {
        if (!blok.length) return;
        var t = '', boyut = 0;
        blok.forEach(function (l) {
          boyut = Math.max(boyut, l.size);
          if (!t) { t = l.text; return; }
          if (HARF_TIRE_SONU.test(t) && kucukMu(l.text.charAt(0))) t = tireyiSil(t) + l.text;
          else if (bolunmusMu(sz, t, l.text)) t += l.text;
          else t += ' ' + l.text;
        });
        paragraflar.push({ sayfa: s.no, text: t.replace(/\s{2,}/g, ' ').trim(), boyut: boyut });
        blok = [];
      }
      for (var j = 0; j < lines.length; j++) {
        var l = lines[j], once = lines[j - 1];
        var yeni = false;
        if (once) {
          var bosluk = l.y - once.y;
          var boyutFarki = Math.abs(l.size - once.size) > 0.12 * tipikBoyut;
          var girinti = l.x - solKenar > 0.8 * l.size && CUMLE_SONU.test(once.text);
          var kisaOnceki = once.xEnd < sagKenar - 3 * tipikBoyut && CUMLE_SONU.test(once.text) && !boyutFarki;
          yeni = bosluk > 1.45 * tipik || bosluk < 0 || boyutFarki || girinti || (kisaOnceki && l.x - solKenar > 0.5 * l.size);
        }
        if (yeni) blokBitir();
        blok.push(l);
      }
      blokBitir();
    });

    // içindekiler satırlarını at, sayfa / sütun geçişinde bölünen cümleleri birleştir
    var sonuc = [];
    paragraflar.forEach(function (p) {
      if (!/[\p{L}\p{N}]/u.test(p.text) || ICINDEKILER_SATIRI.test(p.text)) return;
      var onceki = sonuc[sonuc.length - 1];
      if (onceki && kucukMu(p.text.charAt(0))) {
        if (HARF_TIRE_SONU.test(onceki.text)) { onceki.text = tireyiSil(onceki.text) + p.text; return; }
        if (bolunmusMu(sz, onceki.text, p.text)) { onceki.text += p.text; return; }
        if (!CUMLE_SONU.test(onceki.text)) { onceki.text += ' ' + p.text; return; }
      }
      sonuc.push({ sayfa: p.sayfa, text: p.text, boyut: p.boyut });
    });
    return sonuc;
  }

  // ───────────────────────── 3) Bölümleme ─────────────────────────
  function Bolum(baslik, paragraflar) { return { baslik: baslik, paragraflar: paragraflar || [] }; }
  function karakter(b) { return b.paragraflar.reduce(function (a, p) { return a + p.length; }, 0); }

  async function icindekiler(pdf) {
    var outline;
    try { outline = await pdf.getOutline(); } catch (e) { outline = null; }
    if (!outline || !outline.length) return [];
    var liste = [];
    async function sayfaBul(dest) {
      try {
        if (typeof dest === 'string') dest = await pdf.getDestination(dest);
        if (!Array.isArray(dest) || !dest.length) return null;
        var ref = dest[0];
        if (typeof ref === 'number') return ref + 1;
        return (await pdf.getPageIndex(ref)) + 1;
      } catch (e) { return null; }
    }
    async function gez(items, seviye) {
      for (var i = 0; i < items.length; i++) {
        var it = items[i];
        var s = await sayfaBul(it.dest);
        if (s && it.title && it.title.trim()) liste.push([seviye, it.title.trim(), s]);
        if (it.items && it.items.length) await gez(it.items, seviye + 1);
      }
    }
    await gez(outline, 1);
    return liste;
  }

  /** İçindekilerde 2+ girişi olan her seviye (1 = en üst). */
  function tocSeviyeleri(toc, bas, son) {
    var seviyeler = Array.from(new Set(toc.map(function (t) { return t[0]; }))).sort(function (a, b) { return a - b; });
    return seviyeler.filter(function (L) {
      return toc.filter(function (t) { return t[0] <= L && t[2] >= bas && t[2] <= son; }).length >= 2;
    });
  }

  function tocBolumleri(paragraflar, toc, bas, son, seviye) {
    var girisler = toc.filter(function (t) { return t[0] <= seviye && t[2] >= bas && t[2] <= son; })
                      .map(function (t) { return [t[1], t[2]]; });
    if (girisler.length < 2) return null;
    girisler.sort(function (a, b) { return a[1] - b[1]; });

    var kesimler = [];
    girisler.forEach(function (g) {
      var baslik = g[0], sayfa = g[1];
      var i = paragraflar.findIndex(function (p) { return p.sayfa >= sayfa; });
      if (i < 0) return;
      var hedef = sade(baslik).slice(0, 25);
      for (var j = i; j < paragraflar.length && paragraflar[j].sayfa === paragraflar[i].sayfa; j++) {
        if (hedef && sade(paragraflar[j].text.slice(0, 80)).indexOf(hedef.slice(0, Math.max(4, hedef.length))) === 0) { i = j; break; }
      }
      var sonKesim = kesimler[kesimler.length - 1];
      if (sonKesim && i <= sonKesim[0]) {
        if (i === sonKesim[0]) sonKesim[1] = sonKesim[1] + ' — ' + baslik;
        return;
      }
      kesimler.push([i, baslik]);
    });
    if (kesimler.length < 2) return null;

    var bolumler = [];
    if (kesimler[0][0] > 0) bolumler.push(Bolum('Ön Kısım', paragraflar.slice(0, kesimler[0][0]).map(function (p) { return p.text; })));
    kesimler.forEach(function (k, n) {
      var bitis = n + 1 < kesimler.length ? kesimler[n + 1][0] : paragraflar.length;
      var ps = paragraflar.slice(k[0], bitis).map(function (p) { return p.text; });
      if (ps.length && sade(ps[0]).slice(0, 120).indexOf(sade(k[1]).slice(0, 12)) < 0) ps.unshift(k[1] + '.');
      bolumler.push(Bolum(k[1], ps));
    });
    return bolumler;
  }

  /**
   * Başlık yazı boyutuna göre bölümleme: gövde metninden belirgin büyük, kısa satırlar başlık sayılır.
   * Birden çok başlık boyutu varsa (kısım / bölüm / alt başlık) ortalama bölüm uzunluğu makul olan en büyük seviye seçilir.
   */
  function boyutSeviyeleri(paragraflar) {
    if (!paragraflar.length) return [];
    var olcum = paragraflar.filter(function (p) { return p.boyut; })
      .map(function (p) { return [p.boyut, p.text.length]; }).sort(function (a, b) { return a[0] - b[0]; });
    if (!olcum.length) return [];
    var toplamUz = olcum.reduce(function (a, x) { return a + x[1]; }, 0), birikim = 0, govde = olcum[0][0];
    for (var i = 0; i < olcum.length; i++) { birikim += olcum[i][1]; if (birikim >= toplamUz / 2) { govde = olcum[i][0]; break; } }

    // aday başlıklar: gövdeden belirgin büyük, kısa satırlar
    var adaylar = [];
    paragraflar.forEach(function (p, k) {
      var kelime = p.text.split(/\s+/).length;
      var metinli = /\p{L}/u.test(p.text) || /^[\dIVXLC]{1,6}[.)]?$/.test(p.text.trim());
      if (p.boyut >= 1.18 * govde && p.text.length <= 120 && kelime <= 15 && metinli && !ICINDEKILER_SATIRI.test(p.text)) adaylar.push(k);
    });
    var yuvarla = function (k) { return Math.round(paragraflar[k].boyut * 2) / 2; };
    var esikler = Array.from(new Set(adaylar.map(yuvarla))).sort(function (a, b) { return b - a; });
    var sonuc = [], oncekiSayi = 0;
    esikler.forEach(function (esik) {
      // bu seviyedeki başlıklar; aynı sayfada art arda gelenler tek başlık ("4" + "Dönüş")
      var gruplar = [];
      adaylar.filter(function (k) { return yuvarla(k) >= esik; }).forEach(function (k) {
        var son = gruplar[gruplar.length - 1];
        if (son && son.bitis === k - 1 && son.metinler.length < 3 && paragraflar[son.bitis].sayfa === paragraflar[k].sayfa) {
          son.bitis = k; son.metinler.push(paragraflar[k].text);
        } else gruplar.push({ bas: k, bitis: k, metinler: [paragraflar[k].text] });
      });
      if (gruplar.length < 2 || gruplar.length > 300) return;
      var ayniSayi = gruplar.length === oncekiSayi;   // aynı bölünme, daha ayrıntılı başlık ("1" → "1: Kayıp Şehir")
      oncekiSayi = gruplar.length;
      var bolumler = [];
      if (gruplar[0].bas > 0) bolumler.push(Bolum('Ön Kısım', paragraflar.slice(0, gruplar[0].bas).map(function (p) { return p.text; })));
      gruplar.forEach(function (g, n) {
        var bitis = n + 1 < gruplar.length ? gruplar[n + 1].bas : paragraflar.length;
        var baslik = g.metinler.reduce(function (a, m) { return a ? (CUMLE_SONU.test(a) ? a + ' ' + m : a + ': ' + m) : m; }, '');
        bolumler.push(Bolum(baslik.replace(/[ .:]+$/, ''), paragraflar.slice(g.bas, bitis).map(function (p) { return p.text; })));
      });
      if (ayniSayi) sonuc[sonuc.length - 1] = bolumler; else sonuc.push(bolumler);
    });
    return sonuc;
  }

  function baslikBolumleri(paragraflar) {
    var bolumler = [], simdiki = Bolum('Ön Kısım'), bulunan = 0;
    paragraflar.forEach(function (p) {
      var t = p.text;
      if (t.length < 100 && BASLIK_RE.test(t) && !/\.{3,}|…/.test(t)) {
        if (simdiki.paragraflar.length) bolumler.push(simdiki);
        simdiki = Bolum(t.replace(/[ .:]+$/, ''), [t]);
        bulunan++;
      } else simdiki.paragraflar.push(t);
    });
    if (simdiki.paragraflar.length) bolumler.push(simdiki);
    return bulunan >= 2 ? bolumler : null;
  }

  function sabitBolumler(paragraflar, uzunluk) {
    uzunluk = uzunluk || SABIT_BOLUM_UZUNLUGU;
    var bolumler = [], simdiki = Bolum('Kısım 1');
    paragraflar.forEach(function (p) {
      if (simdiki.paragraflar.length && karakter(simdiki) + p.text.length > uzunluk) {
        bolumler.push(simdiki);
        simdiki = Bolum('Kısım ' + (bolumler.length + 1));
      }
      simdiki.paragraflar.push(p.text);
    });
    if (simdiki.paragraflar.length) bolumler.push(simdiki);
    return bolumler;
  }

  function kisalariBirlestir(bolumler) {
    var sonuc = [], bekleyen = [];
    bolumler.forEach(function (b) {
      if (karakter(b) < KISA_BOLUM_ESIGI) { bekleyen = bekleyen.concat(b.paragraflar); return; }
      if (bekleyen.length) { b = Bolum(b.baslik, bekleyen.concat(b.paragraflar)); bekleyen = []; }
      sonuc.push(b);
    });
    if (bekleyen.length) {
      if (sonuc.length) sonuc[sonuc.length - 1].paragraflar = sonuc[sonuc.length - 1].paragraflar.concat(bekleyen);
      else sonuc.push(Bolum('Kısım 1', bekleyen));
    }
    return sonuc;
  }

  /**
   * Ana fonksiyon.
   * secenek: { bas: 1, son: 0 (=son sayfa), mod: 'otomatik' | 'sabit', ilerleme: fn(oran, mesaj) }
   */
  async function pdfAnaliz(pdfjsLib, veri, secenek) {
    secenek = secenek || {};
    var ilerleme = secenek.ilerleme || function () {};
    var pdf = await pdfjsLib.getDocument({ data: veri, isEvalSupported: false, useSystemFonts: true }).promise;
    var n = pdf.numPages;
    var son = (!secenek.son || secenek.son > n) ? n : secenek.son;
    var bas = Math.min(Math.max(1, secenek.bas || 1), son);
    var meta = {};
    try { meta = (await pdf.getMetadata()).info || {}; } catch (e) { /* yok */ }

    var sayfalar = [];
    for (var i = bas; i <= son; i++) {
      var page = await pdf.getPage(i);
      sayfalar.push({ no: i, satirlar: await sayfaSatirlari(page) });
      page.cleanup();
      if (i % 5 === 0 || i === son) ilerleme((i - bas + 1) / (son - bas + 1), 'Sayfa ' + i + ' / ' + son + ' okunuyor…');
    }
    var kodlama = kodlamaOnar(sayfalar);

    // Metin katmanı bozuk / taranmış sayfaları OCR ile oku (yalnızca bu sayfalar; sağlam sayfalar anında)
    var ocrSayfa = 0, ocrNedenler = {};
    if (secenek.ocr) {
      var adaylar = sayfalar.map(function (s) { return { s: s, neden: sayfaKotuMu(s.satirlar) }; }).filter(function (x) { return x.neden; });
      var kotu = [];
      for (var ai = 0; ai < adaylar.length; ai++) {
        // Neredeyse boş sayfa (kitap adı, "Birinci Kısım", boş sayfa) ancak görüntü içeriyorsa taranmıştır
        if (adaylar[ai].neden === 'metin yok') {
          try {
            var sp = await pdf.getPage(adaylar[ai].s.no);
            var ops = await sp.getOperatorList();
            var O = pdfjsLib.OPS;
            var resimli = ops.fnArray.some(function (f) { return f === O.paintImageXObject || f === O.paintInlineImageXObject || f === O.paintImageMaskXObject || f === O.paintJpegXObject; });
            sp.cleanup();
            if (!resimli) continue;
          } catch (e) { continue; }
        }
        ocrNedenler[adaylar[ai].neden] = (ocrNedenler[adaylar[ai].neden] || 0) + 1;
        kotu.push(adaylar[ai].s);
      }
      for (var oi = 0; oi < kotu.length; oi++) {
        ilerleme(oi / kotu.length, 'Bozuk/taranmış sayfalar görüntüden okunuyor… ' + (oi + 1) + ' / ' + kotu.length);
        try {
          var sayfaNesnesi = await pdf.getPage(kotu[oi].no);
          var satirlarOcr = await secenek.ocr(sayfaNesnesi);
          sayfaNesnesi.cleanup();
          if (satirlarOcr && satirlarOcr.length) {
            satirlarOcr.forEach(function (l) { l.ham = l.text; l.text = temizle(l.text).trim(); });
            kotu[oi].satirlar = satirlarOcr.filter(function (l) { return l.text; });
            ocrSayfa++;
          }
        } catch (e) { /* bu sayfa olduğu gibi kalır */ }
      }
    }
    var paragraflar = paragraflaraBol(sayfalar, !!secenek.dipnotlar);
    var anonim = /^\(?(anonymous|untitled|unknown|başlıksız)\)?$/i;
    var kitapAdi = (meta.Title || '').trim(); if (anonim.test(kitapAdi)) kitapAdi = '';
    var yazar = (meta.Author || '').trim(); if (anonim.test(yazar)) yazar = '';
    var toplam = paragraflar.reduce(function (a, p) { return a + p.text.length; }, 0);
    var sonuc = { pdf: pdf, kitapAdi: kitapAdi, yazar: yazar, sayfaSayisi: n, bas: bas, son: son, bolumler: [], yontem: '-', uyari: '',
                  kodlamaOnarildi: kodlama, ocrSayfa: ocrSayfa, ocrNedenler: ocrNedenler };
    if (toplam < 5 * (son - bas + 1)) {
      sonuc.uyari = "Bu PDF'te okunabilir metin yok gibi. Taranmış (fotoğraf) bir kitap olabilir; önce OCR ile metne çevrilmesi gerekir.";
      return sonuc;
    }
    var toc = await icindekiler(pdf);
    var hazirla = function (b) {
      return b ? kisalariBirlestir(b).map(function (x) { return { baslik: x.baslik, paragraflar: x.paragraflar, karakter: karakter(x) }; }) : null;
    };
    // Bütün yöntemler ve seviyeler bir kerede: arayüzde aralarında anında geçilebilir
    var secenekler = [];
    var ekle = function (anahtar, ad, tur, derinlik, b) {
      b = hazirla(b);
      if (!b || !b.length) return;
      var imza = b.map(function (x) { return x.baslik + ':' + x.karakter; }).join('|');
      if (secenekler.some(function (o) { return o.imza === imza; })) return;
      secenekler.push({ anahtar: anahtar, ad: ad, tur: tur, derinlik: derinlik, bolumler: b, imza: imza });
    };
    tocSeviyeleri(toc, bas, son).forEach(function (L, i) {
      ekle('icindekiler-' + L, 'İçindekiler, ' + L + '. seviye', 'icindekiler', i, tocBolumleri(paragraflar, toc, bas, son, L));
    });
    boyutSeviyeleri(paragraflar).forEach(function (b, i) {
      ekle('boyut-' + (i + 1), 'Başlık yazı boyutu, ' + (i + 1) + '. seviye', 'boyut', i, b);
    });
    ekle('desen', '"Bölüm" kelimeli başlıklar', 'desen', 0, baslikBolumleri(paragraflar));
    ekle('sabit', 'Sabit uzunluk (~30 dk)', 'sabit', 0, sabitBolumler(paragraflar));
    sonuc.secenekler = secenekler;

    // Varsayılan: içindekiler > yazı boyutu > "Bölüm" deseni > sabit. Seviyeler arasında
    // ortalama bölüm ~18 dk'ya (15000 karakter) en yakın olan; her alt seviye biraz cezalı.
    var puan = function (o) { return Math.abs(Math.log((toplam / o.bolumler.length) / HEDEF_BOLUM)) + 0.3 * o.derinlik; };
    var sec = null;
    var turler = secenek.mod && secenek.mod !== 'otomatik' ? [secenek.mod] : ['icindekiler', 'boyut', 'desen', 'sabit'];
    for (var ti = 0; ti < turler.length && !sec; ti++) {
      secenekler.filter(function (o) { return o.tur === turler[ti]; }).forEach(function (o) { if (!sec || puan(o) < puan(sec)) sec = o; });
    }
    sec = sec || secenekler[secenekler.length - 1];
    sonuc.yontemAnahtari = sec.anahtar;
    sonuc.bolumler = sec.bolumler;
    sonuc.yontem = sec.ad;
    return sonuc;
  }

  // ───────────────────────── 4) Seslendirme parçaları ─────────────────────────
  function parcala(metin, limit) {
    limit = limit || 1500;
    var birimler = [];
    metin.split('\n\n').forEach(function (paragraf) {
      var cumleler = paragraf.trim().split(/(?<=[.!?…])\s+/);
      cumleler.forEach(function (c) {
        while (c.length > limit) {
          var kes = c.lastIndexOf(' ', limit);
          kes = kes > 0 ? kes : limit;
          birimler.push(c.slice(0, kes));
          c = c.slice(kes).trim();
        }
        if (c) birimler.push(c);
      });
      if (birimler.length) {
        var s = birimler[birimler.length - 1].replace(/\s+$/, '');
        if (!CUMLE_SONU.test(s)) s += '.';   // başlıktan sonra duraklasın
        birimler[birimler.length - 1] = s + '\n';
      }
    });
    var parcalar = [], s = '';
    birimler.forEach(function (b) {
      if (s && s.length + b.length + 1 > limit) { parcalar.push(s.trim()); s = ''; }
      s += ((!s || /\n$/.test(s)) ? '' : ' ') + b;
    });
    if (s.trim()) parcalar.push(s.trim());
    return parcalar.filter(function (p) { return /[\p{L}\p{N}]/u.test(p); });
  }

  /** Bölüm → seslendirme yapısı: cümleler [[paragrafNo, metin]] ve parçalar [[başCümle, sonCümle)]. */
  function cumleParcalari(paragraflar, limit) {
    limit = limit || 2000;
    var cumleler = [];
    paragraflar.forEach(function (p, pi) {
      p.trim().split(/(?<=[.!?…])\s+/).forEach(function (c) {
        c = c.trim();
        while (c.length > limit) {
          var kes = c.lastIndexOf(' ', limit);
          kes = kes > 0 ? kes : limit;
          cumleler.push([pi, c.slice(0, kes)]);
          c = c.slice(kes).trim();
        }
        if (c && /[\p{L}\p{N}]/u.test(c)) cumleler.push([pi, c]);
      });
    });
    var parcalar = [], bas = 0, uz = 0;
    cumleler.forEach(function (c, i) {
      var ek = c[1].length + 1;
      if (i > bas && uz + ek > limit) { parcalar.push([bas, i]); bas = i; uz = 0; }
      uz += ek;
    });
    if (cumleler.length > bas) parcalar.push([bas, cumleler.length]);
    return { cumleler: cumleler, parcalar: parcalar };
  }

  /** i. bölümü bir öncekiyle birleştirir (öncekinin başlığı kalır). */
  function birlestir(bolumler, i) {
    if (i <= 0 || i >= bolumler.length) return bolumler;
    var a = bolumler[i - 1], b = bolumler[i];
    var yeni = { baslik: a.baslik, paragraflar: a.paragraflar.concat(b.paragraflar) };
    yeni.karakter = karakter(yeni);
    return bolumler.slice(0, i - 1).concat([yeni], bolumler.slice(i + 1));
  }

  /** i. bölümü k. paragraftan ikiye böler; yeni bölümün başlığı o paragrafın başı olur. */
  function bol(bolumler, i, k, baslik) {
    var b = bolumler[i];
    if (!b || k <= 0 || k >= b.paragraflar.length) return bolumler;
    var ilk = { baslik: b.baslik, paragraflar: b.paragraflar.slice(0, k) };
    var ikinci = { baslik: baslik || kisalt(b.paragraflar[k], 60), paragraflar: b.paragraflar.slice(k) };
    ilk.karakter = karakter(ilk); ikinci.karakter = karakter(ikinci);
    return bolumler.slice(0, i).concat([ilk, ikinci], bolumler.slice(i + 1));
  }

  function kisalt(t, n) {
    t = (t || '').replace(/\s+/g, ' ').trim();
    if (t.length <= n) return t.replace(/[ .:]+$/, '');
    var k = t.lastIndexOf(' ', n);
    return t.slice(0, k > n / 2 ? k : n) + '…';
  }

  function tahminiDakika(karakterSayisi, hiz) {
    return karakterSayisi / (SANIYEDE_KARAKTER * (1 + (hiz || 0) / 100)) / 60;
  }

  function dosyaAdi(s, n) {
    n = n || 60;
    s = (s || '').replace(/['’`´]/g, '').replace(/[^\p{L}\p{N}\s._-]/gu, ' ').replace(/\s+/g, ' ').trim().replace(/^[ .]+|[ .]+$/g, '');
    return s.slice(0, n).trim() || 'Bolum';
  }

  var api = { pdfAnaliz: pdfAnaliz, parcala: parcala, cumleParcalari: cumleParcalari, birlestir: birlestir, bol: bol,
              tahminiDakika: tahminiDakika, dosyaAdi: dosyaAdi, sayfaKotuMu: sayfaKotuMu,
              _ic: { paragraflaraBol: paragraflaraBol, baslikBolumleri: baslikBolumleri, boyutSeviyeleri: boyutSeviyeleri, kucukMu: kucukMu } };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.KitapCore = api;
})(typeof window !== 'undefined' ? window : this);
