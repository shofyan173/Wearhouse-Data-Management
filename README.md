# Search Engine Android

Aplikasi pencarian data lokal Android dengan pendekatan offline-first dan database hybrid.

## Fitur yang sudah masuk ke branch pengembangan
- Android native Kotlin + Jetpack Compose.
- Tiga halaman: Cari, Import, Pengaturan Gemini.
- Room/SQLite untuk dataset, metadata kolom dinamis, dan record.
- Pencarian lokal untuk kode, nama, IMEI, tanggal, serta data tambahan JSON.
- Import CSV, XLS/XLSX, PDF berbasis teks, DOC/DOCX, dan TXT secara offline melalui pemilih dokumen Android.
- Ekstraksi dokumen dan penyimpanan berjalan di thread IO; penulisan dataset, metadata kolom, dan record dilakukan dalam satu transaksi agar gagal di tengah proses tidak meninggalkan dataset setengah jadi.
- Pengenalan header umum ke kolom tetap dan penyimpanan kolom lain sebagai JSON dinamis.
- Pemetaan otomatis header umum ke kolom tetap (Kode Barang, Nama Barang, IMEI, Tanggal Masuk).
- Kolom lain disimpan sebagai data dinamis.
- Penyimpanan Gemini API key terenkripsi dengan Android Keystore.
- GitHub Actions untuk membangun APK debug.

## Belum selesai
- Preview sebelum simpan, pemetaan kolom manual, validasi tipe/format, dan deteksi duplikat.
- Integrasi Gemini end-to-end: tes koneksi, daftar model yang tersedia, pemetaan AI, validasi JSON, dan konfirmasi impor.
- Preview, pemetaan manual, validasi dan deteksi duplikat sebelum import.
- Progres import terukur, pembatalan, dan pemulihan proses.
- Indeks full-text (FTS), filter dataset, ekspor, dan pagination pencarian.
- OCR untuk PDF hasil scan dan pengujian perangkat nyata.
- Full-text search terindeks, filter dataset, ekspor dan pengujian performa skala besar.

## Teknologi
- Kotlin, Jetpack Compose, Room/SQLite, Apache POI, PDFBox Android, OkHttp.
- Minimum Android API 26 (Android 8.0) karena kompatibilitas dependensi parser Office.
- JDK 17, Android Gradle Plugin 8.7.3, Gradle 8.9, compile SDK 35.

## Build
Jalankan `gradle assembleDebug` dari root proyek dengan JDK 17 dan Android SDK Platform 35.
APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Catatan
Belum ada batas keras jumlah baris yang ditetapkan. Kapasitas aktual bergantung pada ruang penyimpanan dan performa perangkat. Import saat ini masih membaca dokumen ke memori sebelum pemrosesan. Untuk file sangat besar perlu streaming parser, pembatasan ukuran, dan uji performa pada perangkat target. Ekstraksi teks PDF tidak mencakup OCR dokumen hasil scan. Dukungan format Office/PDF berarti ekstraksi teks/tabel, bukan jaminan semua tata letak dokumen dapat dipetakan otomatis.
