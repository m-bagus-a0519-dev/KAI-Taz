package com.kaitaz.app

import com.kaitaz.app.data.db.MemoryEntity
import com.kaitaz.app.domain.*
import com.kaitaz.app.workflow.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class V12Test {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun n(id: String, type: String, cfg: String = "{}") = WfNode(id, type, config = obj(cfg))

    @Test fun pencarianUrutanKataDanImbuhan() {
        val docs = listOf(LocalSearch.Doc("a", "Garansi laptop", "Klaim garansi dilakukan di toko."), LocalSearch.Doc("b", "Resep", "Cara memasak rendang"), LocalSearch.Doc("c", "Belanja", "beli telur dan kopi"))
        assertEquals("a", LocalSearch.rank("laptop garansinya", docs).first().id)
        assertEquals("b", LocalSearch.rank("masak rendang", docs).first().id)
        assertTrue(LocalSearch.rank("pesawat", docs).isEmpty())
        assertTrue(LocalSearch.rank("", docs).isEmpty())
        val t = "Cara memasak rendang"; assertEquals(listOf("memasak"), LocalSearch.matches(t, "masak").map { t.substring(it) })
    }

    @Test fun dokumenPanjangDipotongDenganHalaman() {
        val text = "[Halaman 1]\n" + "pembukaan umum. ".repeat(300) + "\n[Halaman 2]\n" + "isi biasa. ".repeat(300) + "\n[Halaman 14]\nGaransi berlaku 24 bulan sejak pembelian."
        val d = RefDoc("manual.pdf", text = text)
        assertFalse(DocIndex.isWhole(d))
        val hit = DocIndex.search(listOf(d), "berapa lama garansi", 3).first()
        assertEquals("manual.pdf, hal. 14", hit.title); assertTrue(hit.text, hit.text.contains("24 bulan"))
        assertTrue("" + DocIndex.tokensPerMessage(listOf(d)) + " " + Tokens.estimate(text), DocIndex.tokensPerMessage(listOf(d)) <= Tokens.estimate(text))
        assertEquals(1000, DocIndex.chunks("x", "a".repeat(5000)).maxOf { it.text.length })
    }

    @Test fun aturanMemori() {
        assertTrue(MemoryRules.sameKey("Laptop", "laptop_ku")); assertTrue(MemoryRules.sameKey("laptop", "laptopnya")); assertFalse(MemoryRules.sameKey("laptop", "laptop kerja"))
        assertTrue(MemoryRules.coreByDefault("nama_panggilan")); assertFalse(MemoryRules.coreByDefault("motor"))
        val all = (1..12).map { MemoryEntity("fakta_$it", "hal $it") } + MemoryEntity("laptop", "ThinkPad T14") + MemoryEntity("nama", "Bagus", core = true)
        val p = MemoryRules.pick(all, "laptop apa yang kupakai", 10).map { it.key }
        assertTrue("nama" in p); assertTrue("laptop" in p); assertFalse("fakta_3" in p)
    }

    @Test fun kemampuanDanTarifMedia() {
        val veo = MediaCaps.decode(MediaCaps.fromModel(obj("""{"id":"veo","video_durations":[4,6,8],"video_resolutions":["720p"],"video_aspects":["16:9"],"pricing_lines":[{"unit":"second","variant":"720p","micro_idr":500000000}]}""")))
        assertEquals(listOf(4, 6, 8), veo.durations); assertEquals(4000L, veo.estimate("video", 8, "720p")); assertNull(veo.estimate("video", 8, "4k"))
        val lagu = MediaCaps.decode(MediaCaps.fromModel(obj("""{"id":"l","formats":["mp3"],"pricing_lines":[{"unit":"song","variant":null,"micro_idr":1000000000}]}""")))
        assertTrue(lagu.lyricsRequired); assertEquals(1000L, lagu.estimate("music"))
        assertNull(MediaCaps.fromModel(obj("""{"id":"gpt"}""")))
    }

    @Test fun isiPermintaanMedia() {
        val v = MediaPayload.video("m", MediaOptions("video", "kucing", 6, "720p", "9:16"), "data:image/png;base64,AA")
        assertEquals("9:16", v["aspect_ratio"]!!.jsonPrimitive.content); assertEquals("data:image/png;base64,AA", v["image_url"]!!.jsonPrimitive.content)
        assertTrue(MediaPayload.video("m", MediaOptions("video", "x"), "data:x", true)["input_images"] is JsonArray)
        assertTrue(MediaPayload.music("m", MediaOptions("music", "jazz")).getValue("instrumental").jsonPrimitive.boolean)
        val opt = MediaPayload.music("m", MediaOptions("music", "jazz"), lyricsRequired = false); assertFalse(opt.getValue("instrumental").jsonPrimitive.boolean); assertNull(opt["lyrics"])
        assertEquals("la la", MediaPayload.music("m", MediaOptions("music", "jazz", lyrics = "la la"))["lyrics"]!!.jsonPrimitive.content)
        val o = MediaOptions("video", "x", 6, "720p", "16:9", "/a.png"); assertEquals(o, MediaOptions.of(ArtifactJson.encode(listOf(o.toArtifact()))))
    }

    @Test fun kemajuanAgent() {
        val steps = AgentState.parseSteps(obj("""{"langkah":[{"teks":"Cari","status":"selesai"},{"teks":"Banding","status":"jalan"},"Simpan"]}"""))
        val st = AgentState("tujuan", steps, spent = 300); assertEquals(1, st.doneCount); assertEquals(2, st.current); assertEquals(600L, st.remainingEstimate())
        assertEquals(st, AgentState.of(ArtifactJson.encode(listOf(st.toArtifact()))))
        val http = ToolStep("kirim", "{}", kind = "http", title = "Kirim WA", running = true); val cari = ToolStep("cari_web", "{}", kind = "search", title = "Cari", running = true)
        assertEquals(listOf("kirim"), AgentState.unsure(listOf(http, cari, http.copy(running = false, output = "ok"))).map { it.name })
        assertTrue(AgentState.resumeNote(st, listOf(http), "", false).contains("Cari"))
        val msgs = (0..9).map { buildJsonObject { put("role", "tool"); put("content", "x".repeat(8000)) } }.toMutableList()
        assertEquals(6, AgentContext.compact(msgs, (0..9).map { it to it })); assertEquals(8000, msgs[9]["content"]!!.jsonPrimitive.content.length)
    }

    private val loop = Workflow("w", "L", inputs = listOf(WfInput("kota", default = "Solo")), nodes = listOf(
        n("cari", "ai", """{"prompt":"daftar di {{kota}}"}"""), n("ringkas", "ai", """{"prompt":"{{item}}"}"""), n("terjemah", "ai", """{"prompt":"{{ringkas}}"}"""),
        n("ulang", "loop", """{"items":"{{cari}}","bodies":["ringkas","terjemah"]}"""), n("hasil", "output", """{"template":"{{ulang}}"}""")))

    @Test fun loopBanyakLangkah() {
        assertEquals(emptyList<String>(), WfGraph.validate(loop, emptySet()))
        assertEquals(setOf("cari"), WfGraph.deps(loop.nodes[3], loop)); assertEquals(setOf("ringkas", "terjemah"), WfGraph.loopBodies(loop))
        assertEquals(listOf("inti", "terjemah"), WfGraph.bodiesOf(WfGraph.rename(loop.nodes, "ringkas", "inti")[3]))
        assertEquals(listOf("isi"), WfGraph.bodiesOf(n("l", "loop", """{"items":"a","body":"isi"}""")))
        val bocor = loop.copy(nodes = loop.nodes.dropLast(1) + n("hasil", "output", """{"template":"{{terjemah}}"}"""))
        assertTrue(WfGraph.validate(bocor, emptySet()).joinToString().contains("hanya ada di dalam Ulangi"))
        assertTrue(WfGraph.validate(loop.copy(nodes = loop.nodes + n("ag", "agent", """{"goal":"x","tools":["tak_ada"]}""")), emptySet()).joinToString().contains("tak_ada"))
        assertTrue(WfGraph.mermaid(loop).contains("ringkas -.-> terjemah"))
    }

    @Test fun yangBolehDipakaiUlang() {
        val done = NodeRun("done", "x")
        val run = WfRun("r", "w", "L", nodes = mapOf("cari" to done, "ulang" to done.copy(items = listOf(ItemRun("a", "done", "1"), ItemRun("b", "failed"))), "hasil" to done))
        assertEquals(1, run.failedItems); assertEquals(setOf("cari"), WfGraph.reusable(loop, run))
    }

    @Test fun bedaAlurDanMasukanTetap() {
        val baru = loop.copy(nodes = listOf(loop.nodes[0].copy(config = obj("""{"prompt":"lain"}"""))) + loop.nodes.drop(1).dropLast(1) + n("catat", "note", """{"content":"{{ulang}}"}"""))
        val d = WfGraph.diff(loop, baru).associate { it.second.id to it.first }
        assertEquals(WfGraph.Change.DIUBAH, d["cari"]); assertEquals(WfGraph.Change.TETAP, d["ringkas"]); assertEquals(WfGraph.Change.BARU, d["catat"]); assertEquals(WfGraph.Change.DIHAPUS, d["hasil"])
        val f = WfGraph.fixInputs(loop, setOf("kota")); assertTrue(f.inputs.isEmpty()); assertEquals("daftar di Solo", f.nodes[0].s("prompt"))
        val q = Workflow("q", "Q", inputs = listOf(WfInput("t", default = "a \"b\"")), nodes = listOf(n("x", "tool", """{"tool":"k","args":"{\"q\":\"{{t}}\"}"}"""), n("y", "code", """{"code":"input.t + 1"}""")))
        val g = WfGraph.fixInputs(q, setOf("t")); assertEquals("a \"b\"", obj(g.nodes[0].s("args"))["q"]!!.jsonPrimitive.content); assertEquals("\"a \\\"b\\\"\" + 1", g.nodes[1].s("code"))
    }

    @Test fun masukanUntukKiriman() {
        val w = Workflow("w", "S", inputs = listOf(WfInput("t"), WfInput("f", type = "file")))
        assertEquals("t", WfGraph.shareInput(w, false, false)?.name); assertEquals("f", WfGraph.shareInput(w, true, true)?.name); assertNull(WfGraph.shareInput(loop, true, false))
    }
}
