package io.github.peterhayu.itv.live

import android.os.SystemClock
import io.github.peterhayu.itv.Net
import io.github.peterhayu.itv.Sources
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

// The playlist download (components/PlaylistTask.brs) and the line check (components/ProbeTask.brs)
// of the Roku app, as suspend functions. Both return to the caller's dispatcher.

private const val LIST_BUDGET_MS = 15_000 // every playlist, in total
private const val PROBE_BUDGET_MS = 6_000L // LG's PROBE_BUDGET
private const val PROBE_SETTLE_MS = 700L // once a line is "ok", wait at most this much more for a faster one (LG's PROBE_SETTLE)
private const val PROBE_MAX_LINES = 16 // the rest stay "pending"
private const val PROBE_MAX_REDIRECTS = 5
private const val PROBE_MAX_BYTES = 1 shl 20

// all: every channel, not just the favorites, so 设置's 常用/全部 needs no download
internal class ListResult(val all: List<Channel>, val favorites: List<String>, val error: String)

internal suspend fun loadChannels(): ListResult {
    val cfg = Sources.json
    val urls = strings(cfg.optJSONArray("playlists")).filter {
        val lower = it.lowercase()
        lower.startsWith("http://") || lower.startsWith("https://")
    }
    if (urls.isEmpty()) return failure("未配置播放列表")

    val texts = fetchAll(urls)
    if (texts.isEmpty()) return failure("频道列表下载失败")

    val all = withContext(Dispatchers.Default) { parseM3u(texts, strings(cfg.optJSONArray("blockedHosts"))) }
    if (all.isEmpty()) return failure("列表里没有可识别的频道")
    return ListResult(all, strings(cfg.optJSONArray("favorites")), "")
}

private fun failure(message: String) = ListResult(emptyList(), emptyList(), message)

// The strings of a sources.json array; it is hand-edited, so other entries are skipped
private fun strings(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    return (0 until array.length()).mapNotNull { array.opt(it) as? String }
}

// Downloads all URLs in parallel; returns the bodies of the answers that arrive within 15 seconds
// in total, in the order of urls: the merge in parseM3u depends on playlist order, so arrival
// order must not leak in.
private suspend fun fetchAll(urls: List<String>): List<String> {
    // Not children of the caller: a download still running at the deadline must not hold it up
    val downloads = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
        val jobs = urls.map { url -> downloads.async { Net.get(url, LIST_BUDGET_MS) } }
        withTimeoutOrNull(LIST_BUDGET_MS.toLong()) { jobs.forEach { it.join() } }
        return jobs.mapNotNull { if (it.isCompleted) it.await() else null }
    } finally {
        downloads.cancel()
    }
}

private class Fetched(val code: Int, val body: String, val url: String)

private class Answer(val i: Int, val url: String, val variant: Boolean, val got: Fetched)

// Asks every line (the first 16) for its playlist at once, judges each answer with lineStatus and
// returns the play order (indexes into urls). ads and seen are the caller's copies, updated in place
// with what this run learned. Takes at most 6 s.
internal suspend fun probeLines(
    urls: List<String>,
    channelKey: String,
    ads: MutableSet<String>,
    seen: MutableMap<String, String>,
): List<Int> = withContext(Dispatchers.Default) {
    val start = SystemClock.elapsedRealtime()
    val deadline = start + PROBE_BUDGET_MS
    val results = arrayOfNulls<LineResult>(urls.size)
    val answers = kotlinx.coroutines.channels.Channel<Answer>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    // Not children of this check: it ends at its deadline or settle time, not when the last fetch does
    val fetches = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val inFlight = HashMap<Int, Boolean>() // line index -> the fetch is its master's variant

    val open = OpenConns()

    fun startFetch(i: Int, url: String, variant: Boolean) {
        inFlight[i] = variant
        fetches.launch { answers.trySend(Answer(i, url, variant, probeFetch(url, deadline, open))) }
    }

    try {
        for (i in urls.indices) {
            if (i == PROBE_MAX_LINES) break
            startFetch(i, urls[i], false)
        }
        var settleAt = 0L
        while (inFlight.isNotEmpty()) {
            val now = SystemClock.elapsedRealtime() - start
            var leftMs = PROBE_BUDGET_MS - now
            if (settleAt > 0 && settleAt - now < leftMs) leftMs = settleAt - now
            if (leftMs <= 0) break
            val a = withTimeoutOrNull(leftMs) { answers.receive() } ?: break
            inFlight.remove(a.i)
            var status = lineStatus(a.got.code, a.got.body, a.url, a.got.url, channelKey, ads, seen, a.variant)
            if (status == "master") {
                val variant = firstVariantUrl(a.got.body, a.got.url)
                if (variant == "") status = "ok" else startFetch(a.i, variant, true)
            }
            if (status != "master") {
                val ms = SystemClock.elapsedRealtime() - start
                results[a.i] = LineResult(status, ms)
                if (status == "ok" && settleAt == 0L) settleAt = ms + PROBE_SETTLE_MS
            }
        }
        // A master playlist whose variant is still loading did answer
        val now = SystemClock.elapsedRealtime() - start
        for ((i, variant) in inFlight) {
            if (variant) results[i] = LineResult("ok", now)
        }
    } finally {
        fetches.cancel()
        open.close()
    }
    rankLines(urls.size, results.asList())
}

// One GET, blocking; done by the deadline. Net.get does not fit here: the check needs the status
// code, the address after redirects (a master's variant is written against it), and must stop
// reading a line that streams video forever instead of answering with a playlist.
private fun probeFetch(url: String, deadline: Long, open: OpenConns): Fetched {
    var current = url
    try {
        for (hop in 0..PROBE_MAX_REDIRECTS) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0 || open.closed) break
            val conn = URL(current).openConnection() as HttpURLConnection
            open.add(conn)
            try {
                // The player and the playlist download send this one too: a host that refuses
                // other clients must not fail the check and then play
                conn.setRequestProperty("User-Agent", Net.UA)
                // Followed here, across http and https too, so the address after them is known
                conn.instanceFollowRedirects = false
                conn.connectTimeout = left.toInt()
                conn.readTimeout = left.toInt()
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (code in 300..399 && location != null && hop < PROBE_MAX_REDIRECTS) {
                    current = URL(URL(current), location).toString()
                    continue
                }
                if (code != 200) return Fetched(code, "", current)
                return Fetched(code, readCapped(conn.inputStream, deadline, open), current)
            } finally {
                open.remove(conn)
                conn.disconnect()
            }
        }
    } catch (e: Exception) {
        // Blocking code, no coroutine to cancel: a network error or a bad address fails the line
    }
    return Fetched(-1, "", current)
}

private fun readCapped(input: InputStream, deadline: Long, open: OpenConns): String = input.use { s ->
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < PROBE_MAX_BYTES && SystemClock.elapsedRealtime() < deadline && !open.closed) {
        val n = s.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    String(out.toByteArray(), Charsets.UTF_8)
}

// The connections of one line check. A check that ends (the channel was left, or its answer is
// in) closes them: nothing else stops a blocked connect or read, and those would hold the IO
// threads the next channel's check needs.
private class OpenConns {
    @Volatile
    var closed = false
        private set
    private val conns = HashSet<HttpURLConnection>()

    fun add(conn: HttpURLConnection) {
        val late = synchronized(conns) {
            if (!closed) conns.add(conn)
            closed
        }
        if (late) conn.disconnect()
    }

    fun remove(conn: HttpURLConnection) {
        synchronized(conns) { conns.remove(conn) }
    }

    fun close() {
        val all = synchronized(conns) {
            closed = true
            conns.toList()
        }
        for (c in all) c.disconnect()
    }
}
