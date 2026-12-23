package com.kaitaz.app.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    /** Nama header dalam huruf kecil. */
    val headers: Map<String, String>,
    val body: ByteArray,
    val remote: InetAddress
) {
    fun header(name: String): String? = headers[name.lowercase()]
    fun bodyText(): String = String(body, Charsets.UTF_8)
}

sealed class HttpResponse {
    class Bytes(
        val status: Int,
        val contentType: String,
        val body: ByteArray,
        val extraHeaders: Map<String, String> = emptyMap()
    ) : HttpResponse()

    /** Respons yang ditulis bertahap (streaming). Koneksi ditutup setelah selesai. */
    class Stream(val contentType: String, val writer: suspend (StreamWriter) -> Unit) : HttpResponse()

    companion object {
        fun json(status: Int, body: String) = Bytes(status, "application/json; charset=utf-8", body.toByteArray(Charsets.UTF_8))
        fun text(status: Int, body: String) = Bytes(status, "text/plain; charset=utf-8", body.toByteArray(Charsets.UTF_8))
    }
}

class StreamWriter(private val out: OutputStream) {
    /** Tulis satu baris (NDJSON) lalu langsung kirim. Melempar IOException bila klien sudah putus. */
    fun line(text: String) {
        out.write((text + "\n").toByteArray(Charsets.UTF_8))
        out.flush()
    }
}

/**
 * Server HTTP/1.1 kecil di atas ServerSocket (tanpa library tambahan).
 * Satu request per koneksi (Connection: close), cukup untuk satu-dua perangkat pribadi.
 */
class MiniHttpServer(
    private val scope: CoroutineScope,
    private val handler: suspend (HttpRequest) -> HttpResponse
) {
    private var server: ServerSocket? = null
    private var acceptJob: Job? = null

    val isRunning: Boolean get() = server?.isClosed == false

    @Throws(IOException::class)
    fun start(port: Int) {
        stop()
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))
        server = s
        acceptJob = scope.launch(Dispatchers.IO) {
            while (!s.isClosed) {
                val sock = try { s.accept() } catch (e: IOException) { break }
                launch(Dispatchers.IO) { handle(sock) }
            }
        }
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        acceptJob?.cancel()
        acceptJob = null
    }

    private suspend fun handle(sock: Socket) {
        try {
            sock.use { s ->
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) { write(out, HttpResponse.text(400, "Bad request")); return }
                val method = parts[0].uppercase()
                val target = parts[1]

                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    if (headers.size > 100) { write(out, HttpResponse.text(431, "Too many headers")); return }
                }

                val length = headers["content-length"]?.toIntOrNull() ?: 0
                if (length > (if (target.startsWith("/api/upload") && headers.containsKey("authorization")) MAX_UPLOAD else MAX_BODY)) { write(out, HttpResponse.text(413, "Body terlalu besar")); return }
                val body = readBody(input, length)

                val path = target.substringBefore('?')
                val query = parseQuery(target.substringAfter('?', ""))
                val req = HttpRequest(method, decode(path), query, headers, body, s.inetAddress)
                val res = try {
                    handler(req)
                } catch (e: Exception) {
                    HttpResponse.json(500, """{"error":"server","message":${jsonString(e.message ?: "Terjadi kesalahan")}}""")
                }
                write(out, res)
            }
        } catch (e: Exception) {
            // Klien putus / timeout: abaikan.
        }
    }

    private suspend fun write(out: OutputStream, res: HttpResponse) {
        when (res) {
            is HttpResponse.Bytes -> {
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(res.status).append(' ').append(reason(res.status)).append("\r\n")
                sb.append("Content-Type: ").append(res.contentType).append("\r\n")
                sb.append("Content-Length: ").append(res.body.size).append("\r\n")
                if ("Cache-Control" !in res.extraHeaders) sb.append("Cache-Control: no-store\r\n")
                sb.append("X-Content-Type-Options: nosniff\r\n")
                sb.append("Connection: close\r\n")
                res.extraHeaders.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
                sb.append("\r\n")
                out.write(sb.toString().toByteArray(Charsets.UTF_8))
                out.write(res.body)
                out.flush()
            }
            is HttpResponse.Stream -> {
                val head = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: ${res.contentType}\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "X-Accel-Buffering: no\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.UTF_8))
                out.flush()
                res.writer(StreamWriter(out))
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 16_384) return null
        }
        return buf.toString(Charsets.UTF_8.name())
    }

    private fun readBody(input: InputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val data = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(data, read, length - read)
            if (n == -1) break
            read += n
        }
        return if (read == length) data else data.copyOf(read)
    }

    companion object {
        const val MAX_BODY = 2 * 1024 * 1024
        const val MAX_UPLOAD = 25 * 1024 * 1024

        private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

        fun parseQuery(q: String): Map<String, String> =
            if (q.isBlank()) emptyMap()
            else q.split('&').mapNotNull { p ->
                val k = p.substringBefore('=')
                if (k.isBlank()) null else decode(k) to decode(p.substringAfter('=', ""))
            }.toMap()

        fun reason(code: Int): String = when (code) {
            200 -> "OK"; 201 -> "Created"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; 409 -> "Conflict"; 413 -> "Payload Too Large"
            423 -> "Locked"; 429 -> "Too Many Requests"; 431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"; 503 -> "Service Unavailable"
            else -> "Status"
        }

        /** String JSON yang aman (dengan tanda kutip). */
        fun jsonString(s: String): String = kotlinx.serialization.json.JsonPrimitive(s).toString()
    }
}
