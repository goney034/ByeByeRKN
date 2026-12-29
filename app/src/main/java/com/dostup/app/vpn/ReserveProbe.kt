package com.dostup.app.vpn

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume

/** Used only on a final handshaken tunnel after the ordinary search has failed. */
internal object ReserveProbe {
    const val TRACE = "https://1.0.0.1/cdn-cgi/trace"
    private const val INTERNET = "https://connectivitycheck.gstatic.com/generate_204"

    sealed interface Result {
        data class Warp(val exit: ExitInfo) : Result
        data object InternetOnly : Result
        data object Failed : Result
    }

    suspend fun check(client: OkHttpClient): Result = decide(
        get(client, TRACE)?.let { (code, body) -> if (code == 200) ExitInfo.parse(body) else null },
    ) { get(client, INTERNET)?.first }

    internal suspend fun decide(exit: ExitInfo?, internetCode: suspend () -> Int?): Result = when {
        exit?.warp == true -> Result.Warp(exit)
        // A confirmed warp=off cannot be overruled by a working web page.
        exit != null -> Result.Failed
        internetCode() == 204 -> Result.InternetOnly
        else -> Result.Failed
    }

    // Bound the entire call including Android DNS, which can outlive OkHttp's socket timeout.
    private suspend fun get(client: OkHttpClient, url: String): Pair<Int, String>? = withTimeoutOrNull(4_000L) {
        suspendCancellableCoroutine { result ->
            val call = client.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build())
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = result.resume(null)
                override fun onResponse(call: Call, response: Response) {
                    result.resume(runCatching {
                        response.use { it.code to it.peekBody(4096).string() }
                    }.getOrNull())
                }
            })
        }
    }
}
