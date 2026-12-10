# Asisten Order ID Pembaca v2.3.4 (revisi v6)

Aplikasi pendamping mandiri untuk **Lalamove Driver Indonesia** (`com.lalamove.global.driver.sea`) dengan dukungan **Shizuku Shell** untuk Android 15, **Floating Widget Overlay**, dan filter **Orderan Searah**.

- Package: `com.assistant.lalamoveauto.pembaca`
- minSdk 26 • targetSdk/compileSdk 35 (Android 15) • Kotlin 1.9.24 • AGP 8.7.3 • Gradle 8.9
- versionName `2.3.4` • versionCode `235`

## Yang baru di revisi v6

1. **Crash floating widget diperbaiki.** Layout overlay sekarang di-inflate dengan tema aplikasi. Di v5 atribut `?attr/selectableItemBackgroundBorderless` tidak bisa dibaca dari Service, sehingga aplikasi crash.
   - `startForeground()` selalu dipanggil lebih dulu dengan tipe `specialUse`.
   - Semua langkah dibungkus `try-catch`. Bila gagal, muncul Toast yang menjelaskan sebabnya dan saklar overlay **otomatis dimatikan**, jadi tidak ada lagi crash berulang.
   - Pill punya tombol **Lalamove** baru dan sekarang bisa digeser.
2. **Status Shizuku real-time.** Ada listener koneksi, verifikasi `ping()`, timeout 15 detik, dan pesan error yang spesifik.
3. **Filter Orderan Searah.** Order hanya diambil bila alamat **tujuan** mengandung salah satu kata kunci.
4. **Tombol BUKA LALAMOVE DRIVER** di layar utama.
5. **Dark mode premium** yang dipaksa konsisten, dengan latar aurora + partikel, kilau bingkai kartu, dan glow pada badge serta tombol utama.

## Cara pakai Orderan Searah
1. Aktifkan **"Aktifkan Filter Orderan Searah"**.
2. Isi kata kunci wilayah tujuan, dipisah koma. Contoh: `Bekasi, Pondok Gede, Cikarang, Cawang`.
3. Tekan **SIMPAN SEMUA PENGATURAN**.

Hal yang perlu diketahui:
- Pencocokan tidak membedakan huruf besar/kecil. `Pondok Gede` juga cocok dengan `Pondokgede`.
- Yang dicek hanya alamat **tujuan**, bukan alamat jemput.
- Bila alamat tujuan tidak bisa dibaca dari kartu order, order **tidak diambil** selama filter aktif. Alasannya tampil di bagian **"Terakhir dilewati"**.

## Cara Build APK Otomatis di GitHub
1. Buat repositori baru yang kosong di GitHub, atau hapus dulu seluruh file lama agar tidak tercampur.
2. Ekstrak seluruh isi file ZIP ini.
3. Unggah seluruh isi folder hasil ekstrak ke root repositori. Pastikan `.github`, `app`, `gradle`, `build.gradle.kts`, dan `settings.gradle.kts` berada langsung di halaman utama repositori.
4. Buka tab **Actions** dan pilih workflow **Build Android APK**. Tunggu sampai centang hijau, lalu unduh artefak **`Asisten-Order-ID-Pembaca-2.3.4-debug`**.

## Urutan izin di HP (Android 13–15)
1. **Aksesibilitas**: ketuk *Buka Pengaturan Aksesibilitas*. Bila opsinya abu-abu, buka Info Aplikasi → menu ⋮ → *Izinkan setelan terbatas*.
2. **Shizuku**: jalankan aplikasi Shizuku, lalu ketuk *Izin & Hubungkan Shizuku Shell*. Status berubah menjadi **TERHUBUNG ✓** begitu ping berhasil.
3. **Floating Widget**: nyalakan saklar. Aplikasi akan meminta izin *Tampilkan di atas aplikasi lain* dan izin notifikasi (Android 13+).
