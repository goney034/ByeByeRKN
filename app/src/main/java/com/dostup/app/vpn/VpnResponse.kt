package com.dostup.app.vpn

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.resume

/** HTTPS response time, including setup on the first request. Never used to rank routes. */
internal object VpnResponse {
    private val base = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    suspend fun measure(factory: SocketFactory, url: String): Long? {
        // Reuse TLS within these three requests only, never across VPN sessions.
        val pool = ConnectionPool(1, 5, TimeUnit.SECONDS)
        val client = base.newBuilder().socketFactory(factory).connectionPool(pool).build()
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        return try {
            median(List(3) { sample(client.newCall(request)) })
        } finally {
            pool.evictAll()
        }
    }

    private suspend fun sample(call: Call): Long? = suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { call.cancel() }
        val start = System.nanoTime()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = result.resume(null)

            override fun onResponse(call: Call, response: Response) {
                val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                val verified = runCatching {
                    response.use { it.isSuccessful && ExitInfo.parse(it.body?.string().orEmpty())?.warp == true }
                }.getOrDefault(false)
                result.resume(ms.takeIf { verified })
            }
        })
    }

    fun median(samples: List<Long?>): Long? {
        val valid = samples.filterNotNull().sorted()
        return when (valid.size) {
            3 -> valid[1]
            2 -> (valid[0] + valid[1]) / 2
            else -> null
        }
    }
}
