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
  var HARF_TIRE_SONU = /[\p{L}][-‐]$/u;

  function kucukMu(c) {
    return !!c && c !== c.toLocaleUpperCase('tr') && c === c.toLocaleLowerCase('tr');
  }
  function normal(t) { return t.toLocaleLowerCase('tr').replace(/\d+/g, '#').trim(); }
  function sade(t) { return t.toLocaleLowerCase('tr').replace(/[^\p{L}\p{N}]+/gu, ''); }
  function temizle(t) { return t.normalize('NFKC').replace(/­/g, '').replace(/[ \t ]{2,}/g, ' '); }

  // ───────────────────────── 1) Sayfaları satırlara çevir ─────────────────────────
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
      if (cur && Math.abs(y - cur.y) <= Math.max(2, 0.45 * Math.min(size, cur.size))) {
        if (s) {
          var bosluk = x - cur.xEnd;
          if (bosluk > 0.15 * size && !/\s$/.test(cur.text) && !/^\s/.test(s)) cur.text += ' ';
          cur.text += s;
          cur.xEnd = x + (it.width || 0);
          cur.size = Math.max(cur.size, size);
        }
      } else if (s.trim()) {
        if (cur) satirlar.push(cur);
        cur = { text: s, x: x, xEnd: x + (it.width || 0), y: y, size: size };
      }
      if (it.hasEOL && cur) { satirlar.push(cur); cur = null; }
    });
    if (cur) satirlar.push(cur);
    satirlar = satirlar.filter(function (l) { return l.text.trim(); });
    satirlar.forEach(function (l) { l.text = temizle(l.text).trim(); l.rel = l.y / H; });
    return satirlar;
  }

  // ───────────────────────── 2) Satırlar → paragraflar ─────────────────────────
  function kenarda(l) { return l.rel < 0.10 || l.rel > 0.92; }

  function paragraflaraBol(sayfalar) {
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
    var paragraflar = []; // {sayfa, text}
    sayfalar.forEach(function (s) {
      var lines = s.satirlar.filter(function (l) {
        return !(kenarda(l) && (SAYFA_NO_RE.test(l.text) || (sayac[normal(l.text)] || 0) >= 3));
      });
      if (!lines.length) return;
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
          if (HARF_TIRE_SONU.test(t) && kucukMu(l.text.charAt(0))) t = t.slice(0, -1) + l.text;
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
        if (HARF_TIRE_SONU.test(onceki.text)) { onceki.text = onceki.text.slice(0, -1) + p.text; return; }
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
    var paragraflar = paragraflaraBol(sayfalar);
    var anonim = /^\(?(anonymous|untitled|unknown|başlıksız)\)?$/i;
    var kitapAdi = (meta.Title || '').trim(); if (anonim.test(kitapAdi)) kitapAdi = '';
    var yazar = (meta.Author || '').trim(); if (anonim.test(yazar)) yazar = '';
    var toplam = paragraflar.reduce(function (a, p) { return a + p.text.length; }, 0);
    var sonuc = { pdf: pdf, kitapAdi: kitapAdi, yazar: yazar, sayfaSayisi: n, bas: bas, son: son, bolumler: [], yontem: '-', uyari: '' };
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
              tahminiDakika: tahminiDakika, dosyaAdi: dosyaAdi,
              _ic: { paragraflaraBol: paragraflaraBol, baslikBolumleri: baslikBolumleri, boyutSeviyeleri: boyutSeviyeleri, kucukMu: kucukMu } };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.KitapCore = api;
})(typeof window !== 'undefined' ? window : this);
