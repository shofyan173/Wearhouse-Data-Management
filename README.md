# Search Engine Android

Aplikasi pencarian data lokal dengan rancangan **offline-first** dan database hybrid (kolom tetap + kolom dinamis).

## Status pembangunan

Fondasi Android awal sedang dibangun pada branch `feature/android-foundation`.

### Fondasi yang sudah dimasukkan
- Android native dengan Kotlin dan Jetpack Compose.
- Tiga halaman: Cari, Import, dan Pengaturan Gemini.
- Room/SQLite sebagai penyimpanan lokal.
- Struktur dataset, metadata kolom dinamis, dan record dengan kolom standar.
- Pencarian lokal berdasarkan kode, nama, IMEI, tanggal, dan JSON data tambahan.
- Penyimpanan Gemini API key menggunakan enkripsi AES-GCM dengan Android Keystore.
- Workflow GitHub Actions untuk kompilasi APK debug.

### Tahap berikutnya
1. Parser Excel, PDF, dan Word.
2. Preview, pemetaan kolom tetap/dinamis, validasi, serta deteksi duplikat.
3. Import bertahap dengan progres dan pemulihan jika proses terhenti.
4. Integrasi Gemini untuk membantu ekstraksi dan pemetaan dokumen.
5. Pencarian terindeks/FTS, filter dataset, dan ekspor hasil.
6. Pengujian perangkat dan optimasi data besar.

## Persyaratan teknis
- Android minimum: API 23 (Android 6.0).
- Target SDK: 35.
- JDK: 17.
- Android Gradle Plugin: 8.7.3.
- Gradle: 8.9.

## Build lokal
Buka proyek di Android Studio (versi yang mendukung AGP 8.7.3), lalu jalankan task `assembleDebug`.

APK debug dihasilkan di `app/build/outputs/apk/debug/app-debug.apk`.

> Catatan: fondasi awal ini belum mengklaim parser dokumen atau pemanggilan Gemini sudah berfungsi. Fitur tersebut akan ditambahkan dan diuji pada tahap berikutnya.
