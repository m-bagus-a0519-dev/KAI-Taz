# KAI Taz v1.2 — Ruang Kerja AI Lokal-Pertama (Android)

**KAI Taz** adalah evolusi menyeluruh dari *Obrolin* menjadi aplikasi ruang kerja AI pribadi berbasis Android (*local-first*) yang memadukan estetika hangat ala **Claude**, kapabilitas multimodal ala **Kenari Studio**, navigasi **Workflow & Jadwal** ala **Gemini**, **Catatan Markdown Lokal**, **PWA Mode Ganda (Companion + BYOK)**, serta **Backup Opsional Akun Google Drive**.

## Fitur Utama yang Sudah Terimplementasi
1. **6 Pilihan Palet Tema Warna + Mode Terang/Gelap/Sistem:**
   - **Terakota Hangat** *(Claude)*, **Biru Muda** *(Langit)*, **Abu-abu** *(Minimalis)*, **Hitam Pekat** *(AMOLED / Monokrom)*, **Hijau Sage**, dan **Ungu Lembut** *(Lavender)* — tersedia di Android maupun PWA Web.
   - Logo vektor adaptif **KAI Taz** (*senyum sipit*) yang otomatis menyesuaikan warna tema aktif.
2. **Chat Multimodal & Kontrol Penalaran:**
   - Pemilih model terpadu dengan kontrol `Penalaran (Auto / Mati / Rendah / Sedang / Tinggi)` (`reasoning_effort`).
   - Mode `Teks`, `Agent`, `Gambar`, `Suara (TTS)`, `Transkrip (STT)`, `Video`, dan `Lagu`.
   - Tab adaptif `Percakapan | Catatan | Hasil (Artifacts)` + Slash Command `/` di *Floating Composer*.
3. **Mesin Kode Hybrid Offline & Visual Native:**
   - `kalkulator` berbasis `BigDecimal` instan (<5 ms, tanpa VM).
   - `run_javascript` (anti-timeout + opsi **Allow Internet** via `httpGet()` terproteksi `NetGuard`).
   - `run_python` hanya aktif bila app terpisah **KAI Python Engine** terpasang.
   - Rendering **Native SVG** offline via `AndroidSVG`, Diagram Mermaid dan Grafik Chart.js **offline**, dan Pratinjau HTML terisolasi (`:preview`).
4. **Catatan Markdown Lokal & Ruang Kerja (Proyek):**
   - *Live Canvas* Markdown dua arah dengan **Context Pin** + 4 alat AI offline (`buat_catatan`, `perbarui_catatan`, `cari_catatan`, `catat_memori`).
   - Ruang Kerja ber-System Prompt khusus.
5. **Workflow Studio v2:**
   - 3 tab Hub (*Alur Saya | Dijadwalkan | Riwayat*), 3 sub-tab Editor (*Langkah | Masukan & Aturan | Jadwal*), pemilih variabel instan `+ {{...}}`, **Tes Langkah (Dry-Run)**, *Undo Auto-Snapshot*, dukungan input **File & Gambar**, *Fallback Branch*, serta 13 tipe langkah (`ai`, `agent`, `tool`, `code`, `if`, `loop`, `join`, `ask`, `note`, `http`, `subflow`, `delay`, `output`).
6. **Keamanan & Opsi Allow Fleksibel:**
   - Kebijakan konfirmasi 3 tingkat (*Tanya dulu*, *Otomatis baca*, *Izinkan semua*).
   - Sakelar global 2 lapis untuk Alur Kerja sebagai Alat AI, sakelar LAN/Localhost, baca PDF dari link, dan internet sandbox.
7. **Companion & Dual-Mode PWA + Backup Google Drive:**
   - Pairing 2 langkah (PIN 2 menit + persetujuan *Device Scope* di layar HP) + Mode Mandiri **BYOK** di browser dengan enkripsi **Web Crypto API (AES-GCM)**.
   - Backup lokal `.zip`/`.kzt` (terenkripsi AES-256-GCM) serta **Backup Google Drive Serverless** (*Credential Manager* + *Drive REST API v3*).

## Yang Baru di v1.2
- **Video, lagu, gambar:** formulir sendiri dengan pilihan dan perkiraan harga dari penyedia, video dari gambar awal, lirik dibantu AI, dan edit gambar lanjutan ("Edit ini").
- **Pencarian di HP:** catatan, dokumen proyek (dengan nomor halaman PDF), dan memori dicari tanpa internet. Hanya bagian yang cocok yang dikirim ke model. Sinonim belum dikenali.
- **Memori:** "Selalu diingat" dan "Diingat bila relevan"; fakta baru mengganti yang lama dan bisa dikembalikan.
- **Agent:** panel rencana dan biaya, bertanya dengan pilihan, arahan sambil jalan, lanjut setelah app tertutup, pemeriksaan akhir, dan simpan jadi alur.
- **Alur kerja:** langkah Agent, Ulangi dengan beberapa langkah (1–3 item sekaligus, item gagal bisa dilewati dan diulang sendiri), "Ubah dengan AI" dengan daftar perubahan, tujuan di menu Bagikan, dan pintasan layar utama.
- **Data:** migrasi database 4 → 5.

## Yang Baru di v1.1
- **Data:** migrasi database 3 → 4 (tidak lagi menghapus data), backup lengkap berikut berkasnya, sandi untuk backup Drive otomatis.
- **Chat:** Stop tidak menghilangkan teks, biaya selalu tercatat, batas biaya dan jumlah alat per jawaban, mode Agent yang benar-benar berbeda.
- **Alat buatan sendiri:** JavaScript (`run(args, app)`), HTTP/webhook, dan klien MCP, di Pengaturan › Alat Buatan Sendiri.
- **Media:** pemutar audio/video, rekam suara, alat `buat_gambar`, lampiran Excel/PowerPoint/PDF hasil scan.
- **Web companion:** jawaban mengalir, riwayat, Stop, kartu izin, lampiran, grafik, catatan, alur kerja, pemakaian.
- **Catatan & proyek:** simpan otomatis, riwayat versi, pencarian, tag; halaman proyek dengan dokumen acuan dan model bawaan.
- **Alur kerja:** cabang, loop, sub-alur, coba ulang, dan jadwal bisa diatur penuh dari layar; riwayat tetap ada setelah app ditutup.

## Catatan Pengembang
- Setiap menaikkan `version` di `AppDatabase`, tulis `Migration` baru. Tanpa itu app gagal dibuka (data tetap aman).
- Tes unit: `./gradlew testDebugUnitTest` (folder `app/src/test`).
- Library web di `assets/web/lib` dipakai bersama oleh app Android dan PWA; lisensinya di `LICENSES.txt`.

## Cara Build di Android Studio
1. Ekstrak `KAI-Taz-v1.2.zip`.
2. Buka folder `KAI-Taz` di **Android Studio (Ladybug / Meerkat atau lebih baru, JDK 17)**.
3. Tunggu **Gradle Sync** selesai, lalu tekan **Run**.

## Cara Mengaktifkan Backup Google Drive (Opsional)
1. Buka [Google Cloud Console](https://console.cloud.google.com/), buat proyek baru, dan aktifkan **Google Drive API**.
2. Atur **OAuth Consent Screen** (*External* → mode *Testing*, tambahkan email Gmail Anda sebagai *Test user*).
3. Buat dua **OAuth 2.0 Client ID**:
   - **Android Client ID**: Package `com.kaitaz.app` + SHA-1 dari `./gradlew signingReport`.
   - **Web Client ID**: Salin nilainya lalu tempel ke `app/src/main/res/values/strings.xml` pada tag `google_web_client_id`.
