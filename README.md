# Kitap Seslendirici (Android)

PDF kitapları sesli kitaba çeviren Android uygulaması. Microsoft Edge'in doğal sesleri (Ahmet / Emel) ile her bölümü ayrı MP3 olarak `Müzik/Sesli Kitaplar/<Kitap>/` klasörüne kaydeder.

- Arayüz: `app/src/main/assets/web/` (HTML + pdf.js), PDF çözümleme `kitap-core.js`
- Ses motoru: `app/src/main/java/.../tts/` (Edge TTS protokolünün Java karşılığı, bağımlılıksız)
- Arka plan işi: `DonusturmeServisi.java` (ekran kapalıyken de çalışan ön plan servisi)

APK, her `main` gönderiminde GitHub Actions ile derlenir (`.github/workflows/apk.yml`).
