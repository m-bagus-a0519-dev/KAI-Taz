package com.kaitaz.app.engine

import android.content.Context

/**
 * Python dijalankan oleh aplikasi terpisah `com.kaitaz.pyengine` (CPython penuh lewat AIDL).
 * Tanpa aplikasi itu, alat run_python tidak ditawarkan ke model: penerjemah Python->JavaScript yang dulu
 * dipakai sebagai cadangan gagal untuk hampir semua kode nyata (while, try, class, slicing, comprehension).
 */
class PythonSandbox(private val ctx: Context) {
    val engineClient = PythonEngineClient(ctx)
    private var checkedAt = 0L
    private var installed = false

    /** Dicek ulang tiap 10 detik, jadi engine yang baru dipasang langsung terdeteksi. */
    val available: Boolean
        get() {
            val now = System.currentTimeMillis()
            if (now - checkedAt > 10_000) { installed = engineClient.isInstalled(); checkedAt = now }
            return installed
        }

    suspend fun run(code: String, attachments: Map<String, String>, maxOutput: Int = 16_000): PyEngineExecResult {
        val src = code.trim()
        if (src.isEmpty()) return PyEngineExecResult("Error: kode Python kosong", true, 0L)
        if (!available) return PyEngineExecResult("Error: KAI Python Engine belum terpasang. Pakai run_javascript.", true, 0L, engineUnavailable = true)
        return engineClient.runPython(src, attachments, timeoutMs = 30_000L, maxOutput = maxOutput)
    }
}
