package com.kaitaz.app.server

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kaitaz.app.AppContainer
import com.kaitaz.app.R
import com.kaitaz.app.data.db.*
import com.kaitaz.app.engine.Notifier
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.io.IOException

class WebServer(private val ctx: Context, private val c: AppContainer) {
    val access = WebAccess(ctx)
    private val http = MiniHttpServer(c.appScope) { handle(it) }
    private val _running = MutableStateFlow(false); val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _error = MutableStateFlow<String?>(null); val error: StateFlow<String?> = _error.asStateFlow()

    fun start(): Boolean = try {
        http.start(access.port); access.regeneratePin(); _error.value = null; _running.value = true; WebServerService.start(ctx); true
    } catch (e: IOException) { _error.value = "Port ${access.port} gagal: ${e.message}"; _running.value = false; false }

    fun stop() { http.stop(); _running.value = false; WebServerService.stop(ctx) }

    private fun asset(path: String, mime: String) = runCatching {
        HttpResponse(200, mime, ctx.assets.open(path).use { it.readBytes() }, mapOf("Cache-Control" to "no-cache"))
    }.getOrElse { HttpResponse.text(404, "Aset tidak ada") }

    private suspend fun handle(req: HttpRequest): HttpResponse {
        if (!IpFilter.isAllowed(req.remote)) return HttpResponse.text(403, "Hanya jaringan lokal / Tailscale")
        when (req.path) {
            "/", "/index.html" -> return asset("web/index.html", "text/html; charset=utf-8")
            "/manifest.json" -> return asset("web/manifest.json", "application/manifest+json")
            "/sw.js" -> return asset("web/sw.js", "application/javascript; charset=utf-8")
            "/icon.svg" -> return asset("web/icon.svg", "image/svg+xml")
            "/icon-192.png" -> return asset("web/icon-192.png", "image/png")
            "/icon-512.png" -> return asset("web/icon-512.png", "image/png")
        }
        if (req.path == "/api/pair" && req.method == "POST") {
            val o = runCatching { Json.parseToJsonElement(req.bodyText()) as? JsonObject }.getOrNull() ?: return HttpResponse.json(400, """{"error":"JSON tidak valid"}""")
            val (tok, info) = access.pairWithApproval((o["pin"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["name"] as? JsonPrimitive)?.contentOrNull ?: "Browser", req.remote.hostAddress ?: "lokal")
            return if (tok != null) HttpResponse.json(200, buildJsonObject { put("token", tok); put("scope", info ?: "full") }.toString())
            else HttpResponse.json(401, buildJsonObject { put("error", info ?: "Ditolak") }.toString())
        }
        if (!req.path.startsWith("/api/")) return HttpResponse.text(404, "Not found")
        val device = access.verify(req.header("authorization")?.removePrefix("Bearer ")?.trim()) ?: return HttpResponse.json(401, """{"error":"Belum dipasangkan"}""")
        val p = req.path
        return when {
            p == "/api/me" -> HttpResponse.json(200, buildJsonObject { put("device", device.name); put("scope", device.scope) }.toString())
            p == "/api/conversations" -> HttpResponse.json(200, buildJsonArray { c.chats.getAllConversations().filter { !it.isPrivate }.forEach { add(buildJsonObject { put("id", it.id); put("title", it.title); put("modelId", it.modelId) }) } }.toString())
            p.startsWith("/api/conversations/") -> {
                val cid = p.removePrefix("/api/conversations/")
                val cv = c.chats.getConversation(cid) ?: return HttpResponse.json(404, """{"error":"Tidak ada"}""")
                if (cv.isPrivate) return HttpResponse.json(403, """{"error":"Chat privat terkunci"}""")
                HttpResponse.json(200, buildJsonObject { put("id", cv.id); put("title", cv.title); put("messages", buildJsonArray { c.chats.getMessages(cid).forEach { add(buildJsonObject { put("id", it.id); put("role", it.role); put("content", it.content) }) } }) }.toString())
            }
            p == "/api/chat" && req.method == "POST" -> {
                val o = Json.parseToJsonElement(req.bodyText()) as JsonObject
                val text = (o["text"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                val prov = c.providers.getActive() ?: return HttpResponse.json(400, """{"error":"Penyedia belum aktif"}""")
                val key = c.providers.keyFor(prov) ?: return HttpResponse.json(400, """{"error":"API key kosong"}""")
                val modelId = prov.lastModelId ?: c.models.getAll(prov.id).firstOrNull()?.id ?: "claude-sonnet-4"
                val cid = (o["conversationId"] as? JsonPrimitive)?.contentOrNull
                val conv = cid?.let { c.chats.getConversation(it) } ?: ConversationEntity(c.chats.newId(), text.take(48), prov.id, modelId).also { c.chats.createConversation(it) }
                c.chats.upsertMessage(MessageEntity(c.chats.newId(), conv.id, "user", text))
                c.engine.generate(conv, prov, key, modelId, c.models.get(prov.id, modelId))
                HttpResponse.json(200, buildJsonObject { put("conversationId", conv.id) }.toString())
            }
            p == "/api/notes" && req.method == "POST" -> {
                if (device.scope == "chat_only") return HttpResponse.json(403, """{"error":"Izin hanya Chat"}""")
                val o = Json.parseToJsonElement(req.bodyText()) as JsonObject
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: c.notes.newId()
                c.notes.save(NoteEntity(id, (o["title"] as? JsonPrimitive)?.contentOrNull ?: "Web Clip", (o["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()))
                HttpResponse.json(201, buildJsonObject { put("id", id) }.toString())
            }
            p.startsWith("/api/wf/") && p.endsWith("/run") && req.method == "POST" -> {
                if (device.scope != "full") return HttpResponse.json(403, """{"error":"Butuh izin penuh"}""")
                val wf = c.workflows.get(p.removePrefix("/api/wf/").removeSuffix("/run")) ?: return HttpResponse.json(404, """{"error":"Alur tidak ditemukan"}""")
                val o = runCatching { Json.parseToJsonElement(req.bodyText()) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
                val runId = c.wfRunner.start(wf, o.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }, trigger = "webhook")
                HttpResponse.json(200, buildJsonObject { put("runId", runId) }.toString())
            }
            else -> HttpResponse.json(404, """{"error":"Endpoint tidak ada"}""")
        }
    }
}

class WebServerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(102, NotificationCompat.Builder(this, Notifier.CH_CHAT).setSmallIcon(R.drawable.ic_launcher).setContentTitle("Server Companion KAI Taz aktif").setOngoing(true).build())
        return START_NOT_STICKY
    }
    companion object {
        fun start(ctx: Context) = runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, WebServerService::class.java)) }
        fun stop(ctx: Context) = runCatching { ctx.stopService(Intent(ctx, WebServerService::class.java)) }
    }
}
