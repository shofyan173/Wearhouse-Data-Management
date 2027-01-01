# Search Engine Android

Aplikasi pencarian data lokal Android dengan pendekatan offline-first dan database hybrid.

## Fitur yang sudah masuk ke branch pengembangan
- Android native Kotlin + Jetpack Compose.
- Tiga halaman: Cari, Import, Pengaturan Gemini.
- Room/SQLite untuk dataset, metadata kolom dinamis, dan record.
- Pencarian lokal untuk kode, nama, IMEI, tanggal, serta data tambahan JSON.
- Import CSV UTF-8 secara offline melalui pemilih dokumen Android.
- Pemetaan otomatis header umum ke kolom tetap (Kode Barang, Nama Barang, IMEI, Tanggal Masuk).
- Kolom lain disimpan sebagai data dinamis.
- Penyimpanan Gemini API key terenkripsi dengan Android Keystore.
- GitHub Actions untuk membangun APK debug.

## Belum selesai
- Parser Excel XLS/XLSX, PDF, Word DOC/DOCX.
- Preview, pemetaan manual, validasi dan deteksi duplikat sebelum import.
- Progres import terukur, pembatalan, dan pemulihan proses.
- Integrasi Gemini API untuk ekstraksi/pemetaan dokumen serta tes koneksi dan pilihan model.
- Full-text search terindeks, filter dataset, ekspor dan pengujian performa skala besar.

## Teknologi
- Kotlin, Jetpack Compose, Room.
- Minimum Android API 23.
- JDK 17, Android Gradle Plugin 8.7.3, Gradle 8.9, compile SDK 35.

## Build
Jalankan `gradle assembleDebug` dari root proyek dengan JDK 17 dan Android SDK Platform 35.
APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Catatan
Belum ada batas keras jumlah baris yang ditetapkan. Kapasitas aktual bergantung pada ruang penyimpanan dan performa perangkat. Import CSV saat ini membaca berkas ke memori sebelum pemrosesan; streaming/chunk parsing untuk berkas sangat besar masih perlu diterapkan.
