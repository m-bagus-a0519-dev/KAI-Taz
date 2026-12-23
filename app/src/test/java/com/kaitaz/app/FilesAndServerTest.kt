package com.kaitaz.app

import com.kaitaz.app.data.remote.MediaJson
import com.kaitaz.app.domain.ModelSupport
import com.kaitaz.app.domain.OfficeText
import com.kaitaz.app.server.*
import com.kaitaz.app.tools.McpClient
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.*

class FilesAndServerTest {
    private fun res(n: String) = File(javaClass.classLoader!!.getResource(n)!!.toURI())

    @Test fun excel() { val (t, n) = OfficeText.xlsx(res("a.xlsx"), 10_000); assertTrue(t, "Penjualan" in t && "\"Kopi, bubuk\",25000.5,2026-12-22" in t && "<Teh>" in t); assertTrue(n >= 1) }
    @Test fun word() { val t = OfficeText.docx(res("a.docx"), 10_000); assertTrue(t, "Judul" in t && "Isi & paragraf" in t && "A" in t) }
    @Test fun powerpoint() { val (t, n) = OfficeText.pptx(res("a.pptx"), 10_000); assertTrue(t, "Slide satu" in t && "Poin" in t); assertEquals(1, n) }

    @Test fun hasilMedia() {
        fun o(s: String) = Json.parseToJsonElement(s) as JsonObject
        assertEquals("j1", MediaJson.jobId(o("""{"id":"j1","status":"queued"}""")))
        assertEquals("https://x.id/v.mp4", MediaJson.url(o("""{"data":[{"video":{"url":"https://x.id/v.mp4"}}]}""")))
        assertTrue(MediaJson.done(MediaJson.status(o("""{"status":"Succeeded"}"""))))
    }
    @Test fun penolakanModel() {
        assertTrue(ModelSupport.rejectsTools(400, "This model does not support tools")); assertFalse(ModelSupport.rejectsTools(500, "tools not supported"))
        val parts = ModelSupport.splitSpeech("Kalimat ini. ".repeat(600), 1000); assertTrue(parts.all { it.length <= 1000 }); assertTrue(parts.size >= 7)
    }
    @Test fun balasanMcpSse() {
        val m = McpClient.parseMessage("event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"x\"}\n\ndata: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"ok\":1}}\n\n", "text/event-stream", 3)
        assertNotNull(m!!["result"])
    }

    @Test fun serverMengalirDanBatasUkuran() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val s = MiniHttpServer(scope) { r -> if (r.path == "/s") HttpResponse.Stream("application/x-ndjson") { w -> w.line("satu"); delay(500); w.line("dua") } else HttpResponse.text(404, "tidak ada " + r.query["q"]) }
        s.start(port); s.start(port) // nyalakan ulang tidak boleh gagal
        val c = URL("http://127.0.0.1:$port/s").openConnection() as HttpURLConnection
        val rd = c.inputStream.bufferedReader(); val t0 = System.currentTimeMillis()
        assertEquals("satu", rd.readLine()); assertTrue("baris pertama tidak menunggu akhir", System.currentTimeMillis() - t0 < 400); assertEquals("dua", rd.readLine())
        val e = URL("http://127.0.0.1:$port/x?q=a%20b").openConnection() as HttpURLConnection
        assertEquals(404, e.responseCode); assertEquals("Not Found", e.responseMessage); assertEquals("tidak ada a b", e.errorStream.bufferedReader().readText())
        s.stop(); scope.cancel()
    }
}
