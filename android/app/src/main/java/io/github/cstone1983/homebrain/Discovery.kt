package io.github.cstone1983.homebrain

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** A Home Brain server the app can set itself up with, as its own /discovery describes it. */
data class FoundServer(val name: String, val serverUrl: String, val issuer: String, val clientId: String) {
    val host: String get() = serverUrl.toHttpUrlOrNull()?.host ?: serverUrl
    val issuerHost: String get() = issuer.toHttpUrlOrNull()?.host ?: issuer
}

/** Reads a server's set-up details from <address>/discovery. Every way of finding a server ends
 *  here, so the app only ever uses what the server itself says over https. */
object SetupInfo {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /** "brain.example.com" or "https://brain.example.com/" -> "https://brain.example.com".
     *  Plain http is refused: sign-in tokens would travel in the clear. */
    fun normalise(input: String): String {
        val t = input.trim().trimEnd('/')
        if (t.isEmpty()) throw IOException("Type the server's address")
        if (t.startsWith("http://", ignoreCase = true)) throw IOException("The address must start with https://")
        val withScheme = if (t.startsWith("https://", ignoreCase = true)) t else "https://$t"
        val url = withScheme.toHttpUrlOrNull() ?: throw IOException("That isn't a web address")
        return url.toString().trimEnd('/')
    }

    suspend fun fetch(address: String): FoundServer = withContext(Dispatchers.IO) {
        val base = normalise(address)
        val req = Request.Builder().url("$base/discovery").header("Accept", "application/json").build()
        val (code, text) = try {
            http.newCall(req).execute().use { r -> r.code to (r.body?.string() ?: "") }
        } catch (e: IOException) {
            throw IOException("Couldn't reach ${base.removePrefix("https://")}: ${e.message ?: "no answer"}")
        }
        val j = try { JSONObject(text) } catch (e: Exception) { null }
        if (j == null || j.optString("service") != "homebrain") {
            throw IOException(if (code == 404) "That address isn't a Home Brain server, or it's an older one without set-up details"
                              else "That address didn't answer like a Home Brain server")
        }
        if (!j.optBoolean("ok")) {
            val problems = j.optJSONArray("problems").strings()
            throw IOException("That Home Brain server isn't set up for phones yet" +
                (if (problems.isEmpty()) "" else ": " + problems.joinToString("; ")))
        }
        val server = j.optString("server_url")
        val issuer = j.optString("issuer")
        if (!server.startsWith("https://") || !issuer.startsWith("https://") || j.optString("client_id").isBlank()) {
            throw IOException("That Home Brain server gave incomplete set-up details")
        }
        FoundServer(j.optString("name").ifBlank { "Home Brain" }, server.trimEnd('/'), issuer, j.optString("client_id"))
    }
}

/** Finds Home Brain servers announcing themselves on the local network (mDNS service
 *  _homebrain._tcp) and returns the addresses they announce. The caller checks each one with
 *  [SetupInfo.fetch] before using it. */
class NetworkFinder(private val context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    suspend fun find(timeoutMs: Long = 6000): List<String> {
        val nsd = nsd ?: throw IOException("This phone can't search the network")
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { found.trySend(info) }
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                found.close(IOException("The network search didn't start (code $code)"))
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
        }
        val urls = LinkedHashSet<String>()
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            withTimeoutOrNull(timeoutMs) {
                for (info in found) {
                    val resolved = resolve(nsd, info) ?: continue
                    val url = resolved.attributes["url"]?.let { String(it, Charsets.UTF_8) }?.trim().orEmpty()
                    if (url.startsWith("https://")) urls.add(url.trimEnd('/'))
                }
            }
        } finally {
            try { nsd.stopServiceDiscovery(listener) } catch (e: Exception) { }
        }
        return urls.toList()
    }

    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
        if (Build.VERSION.SDK_INT >= 34) {
            var callback: NsdManager.ServiceInfoCallback? = null
            try {
                return withTimeoutOrNull(3000) {
                    suspendCancellableCoroutine { cont ->
                        val cb = object : NsdManager.ServiceInfoCallback {
                            override fun onServiceInfoCallbackRegistrationFailed(code: Int) { if (cont.isActive) cont.resume(null) }
                            override fun onServiceUpdated(updated: NsdServiceInfo) { if (cont.isActive) cont.resume(updated) }
                            override fun onServiceLost() {}
                            override fun onServiceInfoCallbackUnregistered() {}
                        }
                        callback = cb
                        nsd.registerServiceInfoCallback(info, context.mainExecutor, cb)
                    }
                }
            } finally {
                callback?.let { try { nsd.unregisterServiceInfoCallback(it) } catch (e: Exception) { } }
            }
        }
        return withTimeoutOrNull(3000) {
            suspendCancellableCoroutine { cont ->
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, code: Int) { if (cont.isActive) cont.resume(null) }
                    override fun onServiceResolved(i: NsdServiceInfo) { if (cont.isActive) cont.resume(i) }
                })
            }
        }
    }

    companion object {
        const val SERVICE_TYPE = "_homebrain._tcp"
    }
}
