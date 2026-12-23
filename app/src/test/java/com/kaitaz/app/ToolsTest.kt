package com.kaitaz.app

import com.kaitaz.app.data.remote.MediaJson
import com.kaitaz.app.domain.ModelSupport
import com.kaitaz.app.domain.OfficeText
import com.kaitaz.app.domain.RefDoc
import com.kaitaz.app.engine.ChatEngine
import com.kaitaz.app.tools.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ToolsTest {
    @Test fun httpIsian() {
        assertEquals("https://a.id/cari?q=kopi%20susu%26x", HttpTool.fillUrl("https://a.id/cari?q={{q}}", mapOf("q" to "kopi susu&x")))
        val b = HttpTool.fillBody("{\"t\":\"{{t}}\",\"n\":{{n}}}", buildJsonObject { put("t", "baris\n\"kutip\""); put("n", 5) })
        val o = Json.parseToJsonElement(b) as JsonObject
        assertEquals("baris\n\"kutip\"", (o["t"] as JsonPrimitive).content); assertEquals(5, (o["n"] as JsonPrimitive).int)
    }
    @Test fun domainAlatJs() {
        assertTrue(JsToolRunner.hostAllowed("api.contoh.id", listOf("*.contoh.id"))); assertTrue(JsToolRunner.hostAllowed("apa.saja", listOf("*")))
        assertFalse(JsToolRunner.hostAllowed("contoh.id.jahat.com", listOf("contoh.id"))); assertFalse(JsToolRunner.hostAllowed("a.id", emptyList()))
    }
    @Test fun pikiranDipisah() {
        val (t, r) = ChatEngine.splitThinkTags("<think>hitung dulu</think>Jawabannya 4")
        assertEquals("Jawabannya 4", t); assertEquals("hitung dulu", r)
        assertEquals("", ChatEngine.splitThinkTags("<think>belum selesai").first)
    }
    @Test fun dokumenAcuan() {
        val d = listOf(RefDoc("a.pdf", "/x/a.pdf", "isi \"kutip\"\nbaris")); assertEquals(d, RefDoc.decode(RefDoc.encode(d))); assertEquals(emptyList<RefDoc>(), RefDoc.decode(null))
    }
}
