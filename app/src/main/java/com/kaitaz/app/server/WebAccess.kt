package com.kaitaz.app.server

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.net.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

data class PairedDevice(val id: String, val name: String, val scope: String = "full", val tokenHash: String, val createdAt: Long, val lastSeen: Long)
data class PendingPairApproval(val id: String, val deviceName: String, val remoteIp: String)
data class ServerAddress(val label: String, val host: String, val isTailscale: Boolean)

object IpFilter {
    fun isAllowed(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress) return true
        val b = addr.address
        return when (addr) {
            is Inet4Address -> (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64
            is Inet6Address -> (b[0].toInt() and 0xFE) == 0xFC
            else -> false
        }
    }
    fun isTailscale(addr: InetAddress) = addr is Inet4Address && (addr.address[0].toInt() and 0xFF) == 100 && (addr.address[1].toInt() and 0xC0) == 64
}

class WebAccess(context: Context) {
    private val prefs = context.getSharedPreferences("kaitaz_web_access", Context.MODE_PRIVATE)
    private val rnd = SecureRandom()
    private val _devices = MutableStateFlow(loadDevices())
    val devices: StateFlow<List<PairedDevice>> = _devices.asStateFlow()
    private val _pairingPin = MutableStateFlow(newPin())
    val pairingPin: StateFlow<String> = _pairingPin.asStateFlow()
    private var pinExpiresAt = System.currentTimeMillis() + 2 * 60_000L
    private val _pendingApprovals = MutableStateFlow<List<PendingPairApproval>>(emptyList())
    val pendingApprovals: StateFlow<List<PendingPairApproval>> = _pendingApprovals.asStateFlow()
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<String?>>()

    var port: Int get() = prefs.getInt("port", 8080); set(v) = prefs.edit().putInt("port", v).apply()
    var requireTwoStepApproval: Boolean get() = prefs.getBoolean("requireTwoStep", true); set(v) = prefs.edit().putBoolean("requireTwoStep", v).apply()
    private var failures = 0; private var lockedUntil = 0L

    fun lockedSeconds(): Long = maxOf(0L, (lockedUntil - System.currentTimeMillis()) / 1000)
    fun regeneratePin() { _pairingPin.value = newPin(); pinExpiresAt = System.currentTimeMillis() + 2 * 60_000L }
    private fun newPin() = (100_000 + rnd.nextInt(900_000)).toString()

    suspend fun pairWithApproval(pin: String, name: String, remoteIp: String): Pair<String?, String?> {
        if (lockedSeconds() > 0) return null to "Terkunci (${lockedSeconds()} dtk)."
        if (System.currentTimeMillis() > pinExpiresAt) { regeneratePin(); return null to "PIN kedaluwarsa. Lihat PIN baru di HP." }
        if (pin.trim() != _pairingPin.value) { if (++failures >= 5) { lockedUntil = System.currentTimeMillis() + 5 * 60_000L; failures = 0 }; return null to "PIN salah." }
        failures = 0
        val scope = if (requireTwoStepApproval) {
            val reqId = "pair_" + randomHex(4)
            val d = CompletableDeferred<String?>(); waiters[reqId] = d
            _pendingApprovals.value = _pendingApprovals.value + PendingPairApproval(reqId, name.trim().take(40).ifBlank { "Browser" }, remoteIp)
            try { withTimeoutOrNull(90_000L) { d.await() } } finally { waiters.remove(reqId); _pendingApprovals.value = _pendingApprovals.value.filterNot { it.id == reqId } }
        } else "full"
        if (scope == null) return null to "Ditolak dari layar HP."
        val token = randomHex(32); val now = System.currentTimeMillis()
        saveDevices(_devices.value + PairedDevice("d_" + randomHex(4), name.trim().take(40).ifBlank { "Perangkat" }, scope, sha256(token), now, now))
        regeneratePin()
        return token to scope
    }

    fun respondApproval(id: String, scopeOrNull: String?) { waiters.remove(id)?.complete(scopeOrNull) }
    fun verify(token: String?): PairedDevice? = if (token.isNullOrBlank()) null else _devices.value.firstOrNull { it.tokenHash == sha256(token) }
    fun revoke(id: String) = saveDevices(_devices.value.filterNot { it.id == id })

    fun addresses(): List<ServerAddress> {
        val out = ArrayList<ServerAddress>()
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { nif ->
                if (!nif.isUp || nif.isLoopback) return@forEach
                nif.inetAddresses.toList().filterIsInstance<Inet4Address>().forEach { a ->
                    val host = a.hostAddress ?: return@forEach
                    val label = when { IpFilter.isTailscale(a) -> "Tailscale"; nif.name.startsWith("wlan") -> "Wi-Fi"; a.isSiteLocalAddress -> "LAN (${nif.name})"; else -> return@forEach }
                    out.add(ServerAddress(label, host, IpFilter.isTailscale(a)))
                }
            }
        }
        return out.sortedBy { if (it.isTailscale) 0 else 1 }
    }

    private fun loadDevices(): List<PairedDevice> = prefs.getString("devices", null)?.let { raw ->
        runCatching { (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { val o = it as? JsonObject ?: return@mapNotNull null; PairedDevice((o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (o["name"] as? JsonPrimitive)?.contentOrNull ?: "Perangkat", (o["scope"] as? JsonPrimitive)?.contentOrNull ?: "full", (o["tokenHash"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (o["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L, (o["lastSeen"] as? JsonPrimitive)?.longOrNull ?: 0L) } }.getOrDefault(emptyList())
    } ?: emptyList()

    @Synchronized private fun saveDevices(list: List<PairedDevice>) {
        _devices.value = list
        prefs.edit().putString("devices", buildJsonArray { list.forEach { d -> add(buildJsonObject { put("id", d.id); put("name", d.name); put("scope", d.scope); put("tokenHash", d.tokenHash); put("createdAt", d.createdAt); put("lastSeen", d.lastSeen) }) } }.toString()).apply()
    }
    private fun randomHex(bytes: Int) = ByteArray(bytes).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    companion object { fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
}
