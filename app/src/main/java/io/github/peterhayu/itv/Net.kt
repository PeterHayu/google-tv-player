package io.github.peterhayu.itv

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object Net {
    // Some sites and stream hosts refuse a client that does not look like a browser
    internal const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    // The body as UTF-8, or null on any failure or non-2xx answer
    suspend fun get(url: String, timeoutMs: Int = 8000, headers: Map<String, String> = emptyMap()): String? =
        withContext(Dispatchers.IO) {
            try {
                fetch(url, timeoutMs, headers)
            } catch (e: Exception) {
                Log.d("iTv", "get $url: $e")
                null
            }
        }

    private fun CoroutineScope.fetch(url: String, timeoutMs: Int, headers: Map<String, String>): String? {
        // timeoutMs bounds the whole request, redirects and body included, as the Roku tasks'
        // waits bound theirs; connect and read timeouts alone would let a slow host run on
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var target = URL(url)
        for (hop in 0..5) { // the request, then at most 5 redirects
            val left = (deadline - SystemClock.elapsedRealtime()).toInt()
            if (left <= 0) return null
            val conn = target.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = left
                conn.readTimeout = left
                // Followed by hand: HttpURLConnection never follows one between http and https
                conn.instanceFollowRedirects = false
                if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    conn.setRequestProperty("User-Agent", UA)
                }
                for ((name, value) in headers) conn.setRequestProperty(name, value)
                val code = conn.responseCode
                if (code in 300..399) {
                    target = URL(target, conn.getHeaderField("Location") ?: return null)
                    continue
                }
                if (code !in 200..299) return null
                val body = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        body.write(buf, 0, n)
                        if (!isActive || SystemClock.elapsedRealtime() > deadline) return null
                    }
                }
                // A UTF-8 byte order mark would break JSON parsing and the M3U header check
                return String(body.toByteArray(), Charsets.UTF_8).removePrefix("﻿")
            } finally {
                conn.disconnect()
            }
        }
        return null
    }
}
