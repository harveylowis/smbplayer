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
