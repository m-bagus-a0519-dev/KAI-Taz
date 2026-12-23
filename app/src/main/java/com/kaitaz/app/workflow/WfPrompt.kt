package com.kaitaz.app.workflow

object WfPrompt {
    /** Petunjuk format supaya rancangan AI langsung bisa dijalankan. */
    fun system(tools: String): String = """
Kamu merancang alur kerja untuk app KAI Taz. Balas HANYA satu objek JSON valid, tanpa penjelasan.

Bentuk:
{"name":"...","description":"...","inputs":[{"name":"topik","label":"Topik","type":"text|longtext|number|file|image","default":"","required":true}],
 "nodes":[{"id":"cari","type":"tool","title":"Cari berita","config":{...},"after":[],"onError":"stop|continue|fallback","fallbackNodeId":"","retries":0}],
 "schedule":{"kind":"daily|weekly|interval","time":"07:00","days":[1,2,3,4,5],"everyHours":6}}

Isi config tiap tipe:
- ai: {"prompt":"...","system":"opsional","json":false}
- tool: {"tool":"nama_alat","args":"{\"query\":\"{{topik}}\"}"} (args adalah teks JSON)
- agent: {"goal":"tujuan yang jelas dan hasil yang diminta","tools":["nama_alat"],"budget":500,"rounds":12} (AI bekerja sendiri memakai beberapa alat; pakai hanya bila langkahnya tidak bisa ditentukan di awal, karena lebih mahal daripada ai)
- code: {"code":"JavaScript; baris terakhir jadi hasil. Pakai data.id_langkah, input.nama, item"}
- if: {"mode":"js|ai","condition":"data.angka > 5","then":["id"],"else":["id"]}
- loop: {"items":"{{langkah_berisi_daftar}}","bodies":["langkah_1","langkah_2"],"max":10,"concurrency":1,"onItemError":"skip|stop"} (bodies dijalankan berurutan untuk tiap item; memakai {{item}}, {{index}}, dan hasil langkah sebelumnya di item yang sama. Di luar loop pakai {{id_loop}}, berisi daftar hasil langkah terakhir. concurrency 1-3 item sekaligus)
- join: {"from":["id1","id2"]}
- ask: {"message":"teks yang diperiksa pengguna"}
- note: {"title":"...","content":"..."}
- http: {"method":"GET|POST","url":"https://...","headers":"Nama: nilai per baris","body":"..."}
- delay: {"seconds":5}
- output: {"template":"{{ringkas}}"}

Aturan:
- id huruf kecil snake_case dan unik, tidak sama dengan nama masukan.
- Hasil langkah lain dipanggil dengan {{id}} atau {{id.kunci}}; urutan ditentukan otomatis dari rujukan ini. Langkah tanpa ketergantungan berjalan paralel.
- Bawaan: {{hari_ini}}, {{kemarin}}, {{tanggal}}, {{waktu}}, {{minggu_ini}}, {{bulan_ini}}, {{state.last_result}} (hasil jalan sebelumnya).
- Akhiri dengan satu langkah output. Pakai sesedikit mungkin langkah.
- Hanya pakai alat yang tersedia: $tools
""".trim()
}
