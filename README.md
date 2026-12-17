# SMB Player

Aplikasi Android sederhana: telusuri folder share di PC Windows 10 lewat Wi-Fi (SMB),
unduh video ke HP (hanya lewat Wi-Fi), lalu putar dengan decoder hardware (Media3 / ExoPlayer).

Video tersimpan di Movies/SMBPlayer, jadi juga terlihat di Galeri / pemutar Samsung.

## Cara build tanpa Android Studio
1. Buat repository baru di github.com (boleh private).
2. Upload SEMUA isi folder ini (termasuk folder .github) ke repository.
3. Buka tab Actions > "Build APK" > tunggu hijau.
4. Buka run itu > bagian Artifacts > download "SMBPlayer-apk" > ekstrak > install app-debug.apk.

## Level suara kiri/kanan
Saat memutar video, ketuk tombol "🔊 L/R" di kanan atas (muncul bersama kontrol) lalu geser slider Kiri / Kanan (0-150%).
Pengaturan disimpan terpisah untuk tiap arah rotasi layar, jadi landscape kiri dan landscape kanan bisa berbeda.

## Versi Android
Android 8.0+ (termasuk LG V50). Android 10+ menyimpan ke Movies/SMBPlayer; Android 8-9 menyimpan di folder aplikasi.

## Kecepatan dan kunci layar
Tombol kanan atas pemutar: 🔒 kunci layar, kecepatan (langkah 0.1x, 0.1x - 4.0x), 🔊 L/R level suara.
Saat terkunci, sentuhan diabaikan dan rotasi layar ikut terkunci. Sentuh layar sekali untuk memunculkan tombol buka kunci, lalu TAHAN tombol itu untuk membuka.

## Tab Lokal
Menampilkan semua video di HP (perlu izin akses video, diminta sekali). Ada kolom cari dan tombol "Pilih file" untuk membuka satu file lewat pemilih file Android.

## Gaya nPlayer
- Daftar video memakai thumbnail (di-cache supaya tidak decode ulang) dan baris "Lanjut nonton" dengan bar progres.
- Di pemutar: geser vertikal di separuh kiri = kecerahan, separuh kanan = volume, geser mendatar = maju/mundur (satu lebar layar = 90 detik). Ketuk sekali = tampil/sembunyi kontrol.
- Jam dan persen baterai muncul di kiri atas bersama kontrol.

## Jaringan: cari PC otomatis
Tab Jaringan memindai Wi-Fi untuk PC/NAS yang berbagi file (SMB), menampilkan nama komputernya, lalu minta username + password dan menampilkan daftar folder share. Pilihan disimpan, jadi berikutnya langsung terbuka. Tombol "Ganti PC" di bagian atas untuk memilih ulang.

## Tab Lokal: jelajah folder
Menampilkan folder dulu (DCIM, Download, Movies, ...). Ketuk folder untuk masuk. Kolom cari menampilkan hasil dari semua folder.

## Pemutar
Sisi layar hitam pekat. Subtitle putih tebal dengan garis tepi hitam tanpa kotak latar.
