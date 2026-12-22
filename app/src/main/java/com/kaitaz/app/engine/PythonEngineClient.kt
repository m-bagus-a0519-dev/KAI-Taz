package com.kaitaz.app.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Base64
import com.kaitaz.pyengine.IPythonEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

data class PyEngineExecResult(
    val output: String,
    val error: Boolean,
    val ms: Long,
    val images: List<String> = emptyList(),
    val engineUnavailable: Boolean = false
)

/**
 * Klien AIDL untuk menghubungkan KAI Taz ke aplikasi terpisah `com.kaitaz.pyengine`.
 */
class PythonEngineClient(private val ctx: Context) {

    fun isInstalled(): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(ENGINE_PKG, 0)
        true
    }.getOrDefault(false)

    suspend fun getEngineInfo(): String? = withBoundService { svc ->
        runCatching { svc.engineInfo }.getOrNull()
    }

    suspend fun runPython(
        code: String,
        attachments: Map<String, String>,
        timeoutMs: Long = 30_000L,
        maxOutput: Int = 16_000
    ): PyEngineExecResult {
        if (!isInstalled()) {
            return PyEngineExecResult("KAI Python Engine belum terpasang.", true, 0L, engineUnavailable = true)
        }
        val execId = UUID.randomUUID().toString().take(8)
        val attJson = buildJsonObject { attachments.forEach { (k, v) -> put(k, v) } }.toString()

        val raw = withBoundService { svc ->
            withContext(Dispatchers.IO) {
                runCatching {
                    // Jika lampiran > 400 KB, kirim lewat ParcelFileDescriptor
                    if (attJson.length > 400_000) {
                        val tmp = File(ctx.cacheDir, "py_att_$execId.json").apply { writeText(attJson) }
                        try {
                            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                svc.runPythonWithFile(execId, code, "attachments.json", pfd, timeoutMs)
                            }
                        } finally {
                            runCatching { tmp.delete() }
                        }
                    } else {
                        svc.runPython(execId, code, attJson, timeoutMs)
                    }
                }.getOrNull()
            }
        } ?: return PyEngineExecResult(
            "Gagal terhubung ke KAI Python Engine (pastikan keystore sama).", true, 0L, engineUnavailable = true
        )

        return parseResponse(raw, maxOutput)
    }

    private fun parseResponse(raw: String, maxOutput: Int): PyEngineExecResult {
        val o = runCatching { Json.parseToJsonElement(raw) as JsonObject }.getOrNull()
            ?: return PyEngineExecResult(raw.take(maxOutput), false, 0L)
        val ok = (o["ok"] as? JsonPrimitive)?.booleanOrNull ?: false
        val stdout = (o["stdout"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val stderr = (o["stderr"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val value = (o["value"] as? JsonPrimitive)?.contentOrNull
        val err = (o["error"] as? JsonPrimitive)?.contentOrNull
        val ms = (o["ms"] as? JsonPrimitive)?.longOrNull ?: 0L

        val imgPaths = ArrayList<String>()
        val genDir = File(ctx.filesDir, "generated").apply { mkdirs() }
        (o["artifacts"] as? JsonArray).orEmpty().forEachIndexed { idx, el ->
            val ao = el as? JsonObject ?: return@forEachIndexed
            val b64 = (ao["base64"] as? JsonPrimitive)?.contentOrNull
            val uriStr = (ao["uri"] as? JsonPrimitive)?.contentOrNull
            val outFile = File(genDir, "py_${System.currentTimeMillis()}_$idx.png")
            when {
                !b64.isNullOrBlank() -> runCatching {
                    outFile.writeBytes(Base64.decode(b64, Base64.DEFAULT))
                    imgPaths.add(outFile.absolutePath)
                }
                !uriStr.isNullOrBlank() -> runCatching {
                    ctx.contentResolver.openInputStream(Uri.parse(uriStr))?.use { inp ->
                        outFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                    imgPaths.add(outFile.absolutePath)
                }
            }
        }

        val text = buildString {
            if (stdout.isNotBlank()) append(stdout.trimEnd())
            if (!value.isNullOrBlank() && value != "None") {
                if (isNotEmpty()) append('\n')
                append("⇒ ").append(value)
            }
            if (stderr.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(stderr.trimEnd())
            }
            if (!err.isNullOrBlank()) {
                if (isNotEmpty()) append('\n')
                append("Error: ").append(err)
            }
            if (isEmpty()) append(if (imgPaths.isNotEmpty()) "(grafik berhasil dibuat)" else "(selesai tanpa keluaran)")
        }.take(maxOutput)

        return PyEngineExecResult(text, !ok, ms, imgPaths, engineUnavailable = false)
    }

    private suspend fun <T> withBoundService(block: suspend (IPythonEngine) -> T): T? {
        val intent = Intent(ACTION_RUN).setPackage(ENGINE_PKG)
        var boundConn: ServiceConnection? = null
        val service: IPythonEngine? = withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        val svc = IPythonEngine.Stub.asInterface(binder)
                        if (cont.isActive) cont.resume(svc)
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                boundConn = conn
                val ok = runCatching { ctx.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                if (!ok && cont.isActive) cont.resume(null)
            }
        }
        return try {
            if (service != null) block(service) else null
        } finally {
            boundConn?.let { runCatching { ctx.unbindService(it) } }
        }
    }

    companion object {
        const val ENGINE_PKG = "com.kaitaz.pyengine"
        const val ACTION_RUN = "com.kaitaz.pyengine.ACTION_RUN"
    }
}
