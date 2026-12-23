package com.kaitaz.app.data.remote

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Permintaan HTTP yang benar-benar putus saat coroutine dibatalkan (tombol Stop / waktu habis). */
suspend fun <T> OkHttpClient.await(req: Request, block: (Response) -> T): T = suspendCancellableCoroutine { cont ->
    val call = newCall(req)
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            val r = runCatching { response.use(block) }
            if (cont.isActive) r.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
        }
    })
}
