package com.kaitaz.app

import com.kaitaz.app.domain.TextDiff
import com.kaitaz.app.workflow.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class WorkflowTest {
    private fun cfg(vararg p: Pair<String, Any>) = buildJsonObject { p.forEach { (k, v) -> when (v) { is List<*> -> putJsonArray(k) { v.forEach { add(JsonPrimitive(it.toString())) } }; else -> put(k, v.toString()) } } }
    private fun n(id: String, type: String, vararg p: Pair<String, Any>) = WfNode(id, type, config = cfg(*p))

    private val branch = Workflow("w", "Cabang", nodes = listOf(
        n("cek", "if", "condition" to "true", "then" to listOf("a"), "else" to listOf("b")),
        n("a", "ai", "prompt" to "A"), n("b", "ai", "prompt" to "B"),
        n("a2", "ai", "prompt" to "{{a}}"), n("b2", "ai", "prompt" to "{{b}}"),
        n("gabung", "ai", "prompt" to "{{a2}} {{b2}}"), n("hasil", "output", "template" to "{{b2}} {{lepas}}"), n("lepas", "ai", "prompt" to "x")
    ))

    @Test fun cabangYangTidakDipilihDilewatiBeruntun() {
        val out = mapOf("cek" to "ya"); val st = HashMap(mapOf("cek" to "done"))
        fun skip(id: String) = WfGraph.shouldSkip(branch.nodes.first { it.id == id }, branch, st, out).also { st[id] = if (it) "skipped" else "done" }
        assertFalse(skip("a")); assertTrue(skip("b")); assertFalse(skip("a2")); assertTrue(skip("b2"))
        assertFalse("penggabung tetap jalan bila satu cabang jalan", skip("gabung"))
        assertFalse(skip("lepas")); assertFalse("keluaran tetap muncul", skip("hasil"))
    }

    @Test fun gantiIdMemperbaruiSemuaRujukan() {
        val r = WfGraph.rename(branch.nodes + n("k", "code", "code" to "data.a + data['a'] + data.a2"), "a", "baru")
        assertEquals("{{baru}}", r.first { it.id == "a2" }.s("prompt"))
        assertEquals(listOf("baru"), r.first { it.id == "cek" }.list("then"))
        assertEquals("data.baru + data['baru'] + data.a2", r.first { it.id == "k" }.s("code"))
    }

    @Test fun validasi() {
        assertEquals(emptyList<String>(), WfGraph.validate(branch, emptySet()))
        val bad = Workflow("w", "X", nodes = listOf(n("a", "ai", "prompt" to "{{tidak_ada}}"), n("l", "loop", "items" to "a")))
        val e = WfGraph.validate(bad, emptySet()).joinToString()
        assertTrue(e, "tidak_ada" in e); assertTrue(e, "diulang" in e)
        val siklus = Workflow("w", "X", nodes = listOf(n("a", "ai", "prompt" to "{{b}}"), n("b", "ai", "prompt" to "{{a}}")))
        assertTrue(WfGraph.validate(siklus, emptySet()).any { "melingkar" in it })
    }

    @Test fun contohBawaanValid() = WfTemplates.all.forEach { assertEquals(it.label, emptyList<String>(), WfGraph.validate(it.wf, setOf("cari_web"))) }

    @Test fun simpanDanBacaLagiTetapSama() {
        val w = branch.copy(chatId = "c1", schedule = WfSchedule(true, "weekly", "06:30", listOf(1, 7), missed = "skip"), updatedAt = 5)
        assertEquals(w, WfJson.decode(WfJson.encode(w)) { "x" })
        assertFalse("ekspor untuk dibagikan mematikan jadwal", WfJson.decode(WfJson.encode(w, false)) { "x" }!!.schedule.enabled)
    }

    @Test fun template() {
        val v = mapOf("x" to "a \"b\" & c", "o" to "{\"k\":[10,20]}")
        assertEquals("20", WfTemplate.render("{{o.k.1}}", v))
        assertEquals("{\"q\":\"a \\\"b\\\" & c\"}", WfTemplate.render("{\"q\":\"{{x}}\"}", v, true))
        assertEquals("https://s.id/?q=a%20%22b%22%20%26%20c", WfTemplate.renderUrl("https://s.id/?q={{x}}", v))
        assertEquals(listOf("satu", "dua"), WfTemplate.items("- satu\n- dua"))
    }

    @Test fun teksBiasaBukanJson() {
        listOf("halo", "[gambar]", "<a-1>", "007").forEach { assertNull(it, WfJson.parseOrNull(it)) }
        listOf("5", "-1.5e3", "true", "[1,\"a\"]", "{\"a\":null}").forEach { assertNotNull(it, WfJson.parseOrNull(it)) }
        assertEquals("\"halo\"", WfTemplate.render("{{x|json}}", mapOf("x" to "halo")))
    }

    @Test fun jadwal() {
        val z = ZoneId.of("Asia/Jakarta"); fun t(d: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, z).toInstant().toEpochMilli() // 22 Des = Selasa
        assertEquals(t(23, 7), WfTime.next(WfSchedule(true, "daily", "07:00"), t(22, 7)))
        assertEquals(t(27, 7), WfTime.next(WfSchedule(true, "weekly", "07:00", listOf(7)), t(22, 8)))
        assertEquals(t(22, 13), WfTime.next(WfSchedule(true, "interval", "07:00", everyHours = 6), t(22, 8)))
    }

    @Test fun beda() = assertEquals(listOf(' ' to "a", '-' to "b", '+' to "x", ' ' to "c"), TextDiff.lines("a\nb\nc", "a\nx\nc"))
}
