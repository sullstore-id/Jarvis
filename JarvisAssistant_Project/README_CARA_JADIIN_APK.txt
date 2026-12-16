=========================================================
JARVIS ASSISTANT - PROYEK ANDROID SIAP BUILD MENJADI APK
=========================================================

FITUR YANG SUDAH DITANAMKAN DI DALAM KODE INI:
1. Background Abadi (Anti-Kill Recent Apps):
   - Menggunakan Foreground Service tipe Microphone.
   - Menggunakan START_STICKY + android:stopWithTask="false" + onTaskRemoved() + AlarmManager.
   - Jadi meskipun aplikasi Jarvis dihapus/di-swipe dari Recent Apps, service latar belakangnya otomatis hidup kembali.
   - Otomatis hidup juga saat HP baru dinyalakan/restart (BootReceiver).

2. Panggilan Suara & Respon Otomatis (Bahasa Indonesia):
   - Layar Mati / Terkunci -> Ucapkan "Jarvis bangun" -> Layar otomatis menyala + Jarvis jawab "Siap tuan" -> Mendengarkan perintah selama 8,5 detik.
   - Layar Menyala -> Ucapkan "Halo Jarvis" -> Jarvis jawab "Iya tuan" -> Mendengarkan perintah selama 8,5 detik.
   - Bisa juga langsung dalam 1 kalimat: "Halo Jarvis buka TikTok" atau "Jarvis bangun buka WhatsApp".

3. Buka Semua Aplikasi via Suara:
   - Mendukung perintah "Buka TikTok", "Buka YouTube", "Buka WhatsApp", "Buka Instagram", "Buka Mobile Legends", dan otomatis mendeteksi semua aplikasi yang terinstal di HP kamu.

---------------------------------------------------------
CARA MENGUBAH PROYEK INI MENJADI FILE .APK:
---------------------------------------------------------

CARA A: PAKAI LAPTOP / PC (ANDROID STUDIO) - PALING CEPAT
1. Extract file JarvisAssistant_Project.zip ini.
2. Buka Android Studio -> klik "Open" -> pilih folder "JarvisAssistant_Project".
3. Tunggu Gradle Sync selesai (pastikan internet aktif).
4. Klik menu di atas: Build -> Build Bundle(s) / APK(s) -> Build APK(s).
5. Setelah selesai, klik "locate" -> file "app-debug.apk" siap dipindah dan diinstal di HP kamu!

CARA B: TANPA LAPTOP (LEWAT HP PAKAI GITHUB ACTIONS GRATIS)
1. Buat akun gratis di github.com lewat browser HP, lalu buat repository baru (misal: jarvis-app).
2. Upload semua isi folder proyek ini ke repository tersebut (termasuk folder .github/workflows/build-apk.yml).
3. Buka tab "Actions" di repository GitHub kamu -> jalankan workflow "Build Jarvis Debug APK".
4. Tunggu sekitar 2-3 menit hingga centang hijau -> download "JarvisAssistant-APK" di bagian Artifacts!

---------------------------------------------------------
SETELAH APK DIINSTAL DI HP:
---------------------------------------------------------
1. Buka aplikasi Jarvis Assistant.
2. Klik tombol "1. Berikan Semua Izin Wajib" (izinkan Mikrofon, Notifikasi, Tampil di atas aplikasi lain, dan Abaikan optimasi baterai).
3. Klik tombol "2. Aktifkan Jarvis Background".
4. Sekarang kamu bebas hapus/tutup Jarvis dari Recent Apps. Coba kunci layar dan ucapkan "Jarvis bangun"!
