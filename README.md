# KAI Taz v1.0 — Ruang Kerja AI Lokal-Pertama (Android)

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
   - `run_python` ringan offline.
   - Rendering **Native SVG** offline via `AndroidSVG`, Diagram Mermaid, Grafik Data, dan Pratinjau HTML terisolasi (`:preview`).
4. **Catatan Markdown Lokal & Ruang Kerja (Proyek):**
   - *Live Canvas* Markdown dua arah dengan **Context Pin** + 4 alat AI offline (`buat_catatan`, `perbarui_catatan`, `cari_catatan`, `catat_memori`).
   - Ruang Kerja ber-System Prompt khusus.
5. **Workflow Studio v2:**
   - 3 tab Hub (*Alur Saya | Dijadwalkan | Riwayat*), 3 sub-tab Editor (*Langkah | Masukan & Aturan | Jadwal*), pemilih variabel instan `+ {{...}}`, **Tes Langkah (Dry-Run)**, *Undo Auto-Snapshot*, dukungan input **File & Gambar**, *Fallback Branch*, serta 12 tipe langkah (`ai`, `tool`, `code`, `if`, `loop`, `join`, `ask`, `note`, `http`, `subflow`, `delay`, `output`).
6. **Keamanan & Opsi Allow Fleksibel:**
   - Kebijakan konfirmasi 3 tingkat (*Tanya dulu*, *Otomatis baca*, *Izinkan semua*).
   - Sakelar global 2 lapis untuk Alur Kerja sebagai Alat AI, sakelar LAN/Localhost, baca PDF dari link, dan internet sandbox.
7. **Companion & Dual-Mode PWA + Backup Google Drive:**
   - Pairing 2 langkah (PIN 2 menit + persetujuan *Device Scope* di layar HP) + Mode Mandiri **BYOK** di browser dengan enkripsi **Web Crypto API (AES-GCM)**.
   - Backup lokal `.zip`/`.kzt` (terenkripsi AES-256-GCM) serta **Backup Google Drive Serverless** (*Credential Manager* + *Drive REST API v3*).

## Cara Build di Android Studio
1. Ekstrak `KAI-Taz-v1.0.zip`.
2. Buka folder `KAI-Taz` di **Android Studio (Ladybug / Meerkat atau lebih baru, JDK 17)**.
3. Tunggu **Gradle Sync** selesai, lalu tekan **Run**.

## Cara Mengaktifkan Backup Google Drive (Opsional)
1. Buka [Google Cloud Console](https://console.cloud.google.com/), buat proyek baru, dan aktifkan **Google Drive API**.
2. Atur **OAuth Consent Screen** (*External* → mode *Testing*, tambahkan email Gmail Anda sebagai *Test user*).
3. Buat dua **OAuth 2.0 Client ID**:
   - **Android Client ID**: Package `com.kaitaz.app` + SHA-1 dari `./gradlew signingReport`.
   - **Web Client ID**: Salin nilainya lalu tempel ke `app/src/main/res/values/strings.xml` pada tag `google_web_client_id`.
