package io.github.peterhayu.itv.live

import kotlin.math.abs

// Line check: recordings, ad loops and the play order of a channel's lines. Ported from
// source/Lines.brs of the Roku app, itself from live-app/js/channels.js of
// github.com/Tim-rppl/lg-webos-tv-player (MIT licence): isRecording, the ad-loop checks
// (SEED_AD_DIR, judgeSegment, judgeAbsolute), rankLines and reportAd's rule. No network here:
// LiveTasks.kt fetches the playlists.

private val ABSOLUTE = Regex("^https?://", RegexOption.IGNORE_CASE)
private val RECORDING = Regex("#EXT-X-ENDLIST|#EXT-X-PLAYLIST-TYPE:\\s*VOD", RegexOption.IGNORE_CASE)
// Real feeds keep segments in a folder named after the channel; ads come from shared ones
private val SEED_AD_DIR = Regex("^(mkt|byt|yss|ad|ads|[0-9]{3})$", RegexOption.IGNORE_CASE)
private val FRAGMENT = Regex("#.*$")
private val QUERY = Regex("[?#].*$")
private val ORIGIN = Regex("^https?://[^/?#]+", RegexOption.IGNORE_CASE)
private val LAST_PART = Regex("[^/]*$")
private val URL_HOST = Regex("^https?://([^/?#]+)", RegexOption.IGNORE_CASE)

// The learned set stops growing here (a line the viewer reports still joins it, in LiveView)
private const val LEARNED_ADS_MAX = 50

// A finished video, not a broadcast: some lists carry recordings
internal fun isRecording(text: String): Boolean = RECORDING.containsMatchIn(text)

// A master playlist lists variant streams instead of segments
internal fun isMaster(text: String): Boolean = text.contains("#EXT-X-STREAM-INF")

// Absolute URL of a master playlist's first variant, "" when it has none
internal fun firstVariantUrl(text: String, baseUrl: String): String {
    val uri = firstSegment(text)
    if (uri == "") return ""
    return resolveUrl(baseUrl, uri)
}

// First URI line of a playlist as written: a segment, or a master's first variant
internal fun firstSegment(text: String): String {
    for (raw in text.split('\n')) {
        // Kotlin's trim() keeps U+FEFF: a byte-order mark would make "#EXTM3U" look like a URI
        val line = raw.trim { it.isWhitespace() || it.code == 0xFEFF }
        if (line != "" && !line.startsWith("#")) return line
    }
    return ""
}

// Is the stream an ad loop or fake feed instead of the channel? seg: its first segment as
// written; baseUrl: the URL of the playlist it came from. ads: learned "host|folder" and clip
// URL keys, kept by the caller across runs. seen: segment -> channel key, this session. Both are
// updated in place. What LG cannot judge (no segment, "/x" or "../x" paths, no folder) counts as real.
internal fun isAd(seg: String, baseUrl: String, channelKey: String, ads: MutableSet<String>, seen: MutableMap<String, String>): Boolean {
    if (seg == "") return false
    if (ABSOLUTE.containsMatchIn(seg)) {
        // An ad relay hands every channel the same clip. The query stays in the key: some relays
        // tell channels apart only by it.
        val clip = FRAGMENT.replaceFirst(seg, "")
        if (clip in ads) return true
        return seenElsewhere(clip, channelKey, clip, ads, seen)
    }
    if (seg.startsWith("/") || seg.startsWith("../")) return false
    val slash = seg.indexOf('/')
    if (slash < 1) return false
    val dir = seg.substring(0, slash)
    val host = urlHost(baseUrl)
    val dirKey = "$host|$dir"
    if (dirKey in ads) return true
    if (SEED_AD_DIR.containsMatchIn(dir)) return true
    val segKey = host + "|" + QUERY.replaceFirst(seg, "")
    return seenElsewhere(segKey, channelKey, dirKey, ads, seen)
}

// The very same segment under two different channels is an ad loop: adKey is learned for good
private fun seenElsewhere(segKey: String, channelKey: String, adKey: String, ads: MutableSet<String>, seen: MutableMap<String, String>): Boolean {
    val other = seen[segKey]
    if (other != null && other != channelKey) {
        learnAd(adKey, ads)
        return true
    }
    seen[segKey] = channelKey
    return false
}

// Adds a key to the learned ad set: a host|folder or a clip URL. A full set learns no more. (A
// line the viewer reported as showing adverts, LG's reportAd, joins the set in LiveView, full or
// not; lineStatus ranks it with the ad loops.)
internal fun learnAd(key: String, ads: MutableSet<String>) {
    if (ads.size < LEARNED_ADS_MAX) ads.add(key)
}

// Status of a line from one playlist answer: "ok", "ad", "failed", "pending" (a redirect not
// followed) or "master" (fetch its first variant next). url: the address asked, as the line or
// the variant has it; base: where the answer came from after redirects, which its relative
// segments and variants are written against. variant: this answer is that variant.
internal fun lineStatus(
    code: Int,
    body: String,
    url: String,
    base: String,
    channelKey: String,
    ads: MutableSet<String>,
    seen: MutableMap<String, String>,
    variant: Boolean,
): String {
    if (code in 300..399) {
        if (variant) return "ok" // the master answered; its variant cannot be judged
        return "pending"
    }
    if (code != 200 || !body.contains("#EXTM3U")) return "failed"
    if (url in ads) return "ad" // a line the viewer reported, while it answers
    if (!variant && isMaster(body)) return "master"
    // A recording is not the channel either: it goes back with the ad loops
    if (isRecording(body)) return "ad"
    if (isAd(firstSegment(body), base, channelKey, ads, seen)) return "ad"
    return "ok"
}

internal class LineResult(val status: String, val ms: Long)

private class Ranked(val i: Int, val k: Int, val ms: Long)

private val RANK = mapOf("ok" to 0, "pending" to 1, "ad" to 2, "failed" to 3)

// Line indexes in play order: "ok" first, faster first (but two within 300 ms keep their list
// order), then "pending", "ad", "failed". A missing result counts as "pending". Unlike LG nothing
// is dropped: a line that looks dead here may still play.
internal fun rankLines(count: Int, results: List<LineResult?>): List<Int> {
    val items = MutableList(count) { i ->
        val r = results.getOrNull(i) ?: LineResult("pending", 0)
        Ranked(i, RANK.getValue(r.status), r.ms)
    }
    // Insertion sort: the 300 ms rule is not transitive, so the order must not depend on a library sort
    for (i in 1 until items.size) {
        val x = items[i]
        var j = i - 1
        while (j >= 0 && rankedAfter(items[j], x)) {
            items[j + 1] = items[j]
            j--
        }
        items[j + 1] = x
    }
    return items.map { it.i }
}

private fun rankedAfter(a: Ranked, b: Ranked): Boolean {
    if (a.k != b.k) return a.k > b.k
    if (a.k == 0 && abs(a.ms - b.ms) > 300) return a.ms > b.ms
    return a.i > b.i
}

// rel resolved against the playlist URL base (its query dropped), as LG's resolveUrl
internal fun resolveUrl(base: String, rel: String): String {
    if (ABSOLUTE.containsMatchIn(rel)) return rel
    if (rel.startsWith("/")) {
        val origin = ORIGIN.find(base) ?: return rel
        return origin.value + rel
    }
    val dir = QUERY.replaceFirst(base, "")
    return LAST_PART.replaceFirst(dir, "") + rel
}

internal fun urlHost(url: String): String = URL_HOST.find(url)?.groupValues?.get(1)?.lowercase() ?: ""
