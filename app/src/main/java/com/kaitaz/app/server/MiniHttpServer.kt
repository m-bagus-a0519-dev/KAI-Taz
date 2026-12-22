package com.kaitaz.app.server

import kotlinx.coroutines.*
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

data class HttpRequest(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: ByteArray, val remote: InetAddress) {
    fun header(name: String): String? = headers[name.lowercase()]
    fun bodyText(): String = body.toString(Charsets.UTF_8)
}
data class HttpResponse(val status: Int, val contentType: String, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
    companion object {
        fun text(code: Int, txt: String) = HttpResponse(code, "text/plain; charset=utf-8", txt.toByteArray())
        fun json(code: Int, raw: String) = HttpResponse(code, "application/json; charset=utf-8", raw.toByteArray())
    }
}

class MiniHttpServer(private val scope: CoroutineScope, private val handler: suspend (HttpRequest) -> HttpResponse) {
    private var server: ServerSocket? = null; private var job: Job? = null
    fun start(port: Int) {
        stop(); val ss = ServerSocket(port); server = ss
        job = scope.launch(Dispatchers.IO) { while (isActive && !ss.isClosed) { val sock = runCatching { ss.accept() }.getOrNull() ?: break; launch { handleSocket(sock) } } }
    }
    fun stop() { runCatching { server?.close() }; server = null; job?.cancel(); job = null }
    private suspend fun handleSocket(sock: Socket) {
        sock.use { s ->
            s.soTimeout = 15_000
            val req = readRequest(BufferedInputStream(s.getInputStream()), s.inetAddress) ?: return
            val res = runCatching { handler(req) }.getOrElse { HttpResponse.json(500, """{"error":"${it.message}"}""") }
            val out = s.getOutputStream()
            val head = buildString {
                append("HTTP/1.1 ${res.status} OK\r\nContent-Type: ${res.contentType}\r\nContent-Length: ${res.body.size}\r\nConnection: close\r\n")
                res.headers.forEach { (k, v) -> append("$k: $v\r\n") }; append("\r\n")
            }
            out.write(head.toByteArray(Charsets.US_ASCII)); out.write(res.body); out.flush()
        }
    }
    private fun readRequest(inp: BufferedInputStream, remote: InetAddress): HttpRequest? {
        val buf = ByteArrayOutputStream(); var count = 0
        while (count < 32_768) {
            val b = inp.read(); if (b < 0) return null; buf.write(b); count++
            val a = buf.toByteArray()
            if (a.size >= 4 && a[a.size - 4] == 13.toByte() && a[a.size - 3] == 10.toByte() && a[a.size - 2] == 13.toByte() && a[a.size - 1] == 10.toByte()) break
        }
        val lines = buf.toString("ISO-8859-1").split("\r\n").filter { it.isNotEmpty() }
        val parts = lines.firstOrNull()?.split(" ") ?: return null; if (parts.size < 2) return null
        val path = parts[1].substringBefore('?'); val qStr = parts[1].substringAfter('?', "")
        val query = if (qStr.isBlank()) emptyMap() else qStr.split('&').mapNotNull { val p = it.split('=', limit = 2); if (p[0].isBlank()) null else URLDecoder.decode(p[0], "UTF-8") to URLDecoder.decode(p.getOrElse(1) { "" }, "UTF-8") }.toMap()
        val headers = HashMap<String, String>()
        lines.drop(1).forEach { l -> val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
        val cl = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 5 * 1024 * 1024)
        val body = ByteArray(cl); var r = 0; while (r < cl) { val n = inp.read(body, r, cl - r); if (n < 0) break; r += n }
        return HttpRequest(parts[0].uppercase(), path, query, headers, body, remote)
    }
}
