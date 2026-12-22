package com.kaitaz.app.tools

import java.net.InetAddress
import java.net.URI

object NetGuard {
    fun checkUrl(url: String, allowLocal: Boolean = false) {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") { "Hanya http/https yang diizinkan" }
        val host = uri.host?.lowercase() ?: throw IllegalArgumentException("Host tidak valid")
        if (allowLocal) return
        if (host == "localhost" || host.endsWith(".local")) throw SecurityException("Akses LAN/localhost ($host) diblokir. Aktifkan di Pengaturan.")
        for (a in runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()) {
            if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress) {
                throw SecurityException("Akses IP privat (${a.hostAddress}) diblokir. Aktifkan 'Izinkan LAN / Localhost' di Pengaturan.")
            }
        }
    }
}
