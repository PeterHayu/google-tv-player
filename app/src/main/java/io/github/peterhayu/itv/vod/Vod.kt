package io.github.peterhayu.itv.vod

import io.github.peterhayu.itv.Sources
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor

// Ported from source/Vod.brs: the pure parts of the Apple CMS v10 ("MacCMS") site client,
// itself from the LG app's maccms.js, store.js (source list) and net.js (domain rules).

/** A site of sources.json `vod`. enabled: sources.json's own flag (only `false` turns it off). */
data class VodSource(val id: String, val name: String, val url: String, val group: String, val enabled: Boolean)

/** A sources.json `domainRules` entry: every `from` in a picture or play address becomes `to`. */
data class DomainRule(val from: String, val to: String)

/** index counts from 1. */
data class VodEpisode(val index: Int, val label: String, val url: String, val isM3u8: Boolean)

/** id is unique within a title (a repeated site name gets " 2"); m3u8 lines come first. */
data class VodLine(val id: String, val name: String, val isM3u8: Boolean, val episodes: List<VodEpisode>)

/**
 * Every item the VOD screens show. A site item has sourceId, vodId and id "<sourceId>|<vodId>",
 * and doubanId when the site gives it one (vod_douban_id, "" for none or 0);
 * a Douban item has extId "douban:<id>", mediaType "movie" | "tv" and no sourceId; a 继续观看
 * item has the history record's media as id and its episode label as remarks.
 */
data class VodItem(
    val id: String = "",
    val vodId: String = "",
    val sourceId: String = "",
    val title: String = "",
    val pic: String = "",
    val remarks: String = "",
    val year: String = "",
    val area: String = "",
    val typeName: String = "",
    val typePid: Int = 0,
    val doubanId: String = "",
    val director: String = "",
    val actor: String = "",
    val intro: String = "",
    val score: Double = 0.0,
    val time: String = "",
    val lines: List<VodLine> = emptyList(),
    val extId: String = "",
    val mediaType: String = "",
    val sourceName: String = "",
)

/** A class of a site's class tree (ac=list). */
data class VodClass(val id: Int, val pid: Int, val name: String)

/** A kind's sub-category on the sites: a class id and its name. */
data class SubCat(val id: Int, val name: String)

internal data class VodPage(
    val ok: Boolean,
    val items: List<VodItem>,
    val page: Int,
    val pageCount: Int,
    val total: Int,
    val classes: List<VodClass>,
)

object Vod {
    private val HTTP = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val HOST = Regex("^https?://([^/?#]+)", RegexOption.IGNORE_CASE)
    private val NOT_ALNUM = Regex("[^a-z0-9]+")
    private val M3U8 = Regex("\\.m3u8(\\?.*)?\$", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]+>")
    private val NBSP = Regex("&nbsp;", RegexOption.IGNORE_CASE)
    private val AMP = Regex("&amp;", RegexOption.IGNORE_CASE)
    private val LT = Regex("&lt;", RegexOption.IGNORE_CASE)
    private val GT = Regex("&gt;", RegexOption.IGNORE_CASE)
    private val QUOT = Regex("&quot;", RegexOption.IGNORE_CASE)
    private const val LINE_SEP = "\$\$\$"
    private const val HEX = "0123456789ABCDEF"

    // LG's FALLBACK_SUBCATS: the class ids of the sites LG was made for (如意 numbers its classes so)
    private val FALLBACK = mapOf(
        "movie" to listOf(6 to "动作片", 7 to "喜剧片", 8 to "爱情片", 9 to "科幻片", 10 to "恐怖片", 11 to "剧情片", 12 to "战争片", 20 to "记录片", 34 to "伦理片", 45 to "预告片", 47 to "动画电影"),
        "drama" to listOf(13 to "国产剧", 14 to "香港剧", 15 to "韩国剧", 16 to "欧美剧", 21 to "台湾剧", 22 to "日本剧", 23 to "海外剧", 24 to "泰国剧", 46 to "短剧"),
        "variety" to listOf(25 to "大陆综艺", 26 to "港台综艺", 27 to "日韩综艺", 28 to "欧美综艺"),
        "anime" to listOf(29 to "国产动漫", 30 to "日韩动漫", 31 to "欧美动漫", 32 to "港台动漫", 33 to "海外动漫"),
        "short" to listOf(46 to "短剧"),
        "sports" to listOf(37 to "足球", 38 to "篮球", 39 to "网球", 40 to "斯诺克"),
    )

    /** The sites of the loaded sources.json; empty when it has none (the screens show 未配置资源站). */
    fun sources(): List<VodSource> = sources(Sources.json)

    /** cfg: a parsed sources.json. Entries whose url is not http(s) are dropped. */
    fun sources(cfg: JSONObject?): List<VodSource> {
        val list = cfg?.opt("vod") as? JSONArray ?: return emptyList()
        val out = ArrayList<VodSource>()
        val used = HashSet<String>()
        for (i in 0 until list.length()) {
            val s = list.opt(i) as? JSONObject ?: continue
            val url = s.opt("url") as? String ?: continue
            if (!HTTP.containsMatchIn(url)) continue
            val host = HOST.find(url)?.groupValues?.get(1) ?: "source"
            var id = "src-" + NOT_ALNUM.replace(host.lowercase(), "-")
            val given = s.opt("id") as? String
            if (given != null && given != "") id = given
            while (id in used) id += "-2"
            used.add(id)
            val givenName = s.opt("name") as? String
            val name = if (givenName != null && givenName != "") givenName else host
            val group = s.opt("group") as? String ?: ""
            val enabled = s.opt("enabled") as? Boolean ?: true
            out.add(VodSource(id, name, url, group, enabled))
        }
        return out
    }

    /** sources.json's domainRules; entries without a non-empty from and to are skipped. */
    internal fun rules(cfg: JSONObject?): List<DomainRule> {
        val list = cfg?.opt("domainRules") as? JSONArray ?: return emptyList()
        val out = ArrayList<DomainRule>()
        for (i in 0 until list.length()) {
            val r = list.opt(i) as? JSONObject ?: continue
            val from = r.opt("from") as? String ?: continue
            val to = r.opt("to") as? String ?: continue
            if (from != "" && to != "") out.add(DomainRule(from, to))
        }
        return out
    }

    // encodeURIComponent: the UTF-8 bytes, each as %XX except A-Z a-z 0-9 - _ . ! ~ * ' ( )
    internal fun encode(text: String): String {
        val out = StringBuilder()
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val keep = c in 48..57 || c in 65..90 || c in 97..122 ||
                c == 45 || c == 95 || c == 46 || c == 33 || c == 126 || c == 42 || c == 39 || c == 40 || c == 41
            if (keep) out.append(c.toChar()) else out.append('%').append(HEX[c shr 4]).append(HEX[c and 15])
        }
        return out.toString()
    }

    internal fun url(baseUrl: String, query: String): String {
        val clean = baseUrl.trim()
        if (clean == "") return ""
        if (clean.contains('?')) return "$clean&$query"
        return "$clean?$query"
    }

    // The category tree (the "class" list of the response)
    internal fun classesUrl(baseUrl: String): String = url(baseUrl, "ac=list")

    internal fun categoryUrl(baseUrl: String, typeId: String, page: Int): String =
        url(baseUrl, "ac=detail&t=" + encode(typeId) + "&pg=" + pageText(page))

    // Updated in the last <hours> hours (24 when hours < 1)
    internal fun recentUrl(baseUrl: String, hours: Int, page: Int): String {
        val h = if (hours < 1) 24 else hours
        return url(baseUrl, "ac=detail&h=$h&pg=" + pageText(page))
    }

    internal fun detailUrl(baseUrl: String, vodId: String): String = url(baseUrl, "ac=detail&ids=" + encode(vodId))

    internal fun searchUrl(baseUrl: String, keyword: String): String =
        url(baseUrl, "ac=detail&wd=" + encode(jsTrim(keyword)))

    // A response is valid when code = 1 (a number) or list is an array; ok is false otherwise
    internal fun parseResponse(jsonText: String, source: VodSource?, rules: List<DomainRule>): VodPage {
        val fail = VodPage(false, emptyList(), 1, 1, 0, emptyList())
        val data = parseObject(jsonText) ?: return fail
        val list = data.opt("list") as? JSONArray
        val code = data.opt("code")
        if (list == null && !(code is Number && code.toDouble() == 1.0)) return fail
        val items = ArrayList<VodItem>()
        var count = 0
        if (list != null) {
            for (i in 0 until list.length()) {
                val raw = list.opt(i) as? JSONObject ?: continue
                items.add(normalize(raw, source, rules))
            }
            count = list.length()
        }
        var page = int(data.opt("page"))
        if (page == 0) page = 1
        var pageCount = int(data.opt("pagecount"))
        if (pageCount == 0) pageCount = 1
        var total = int(data.opt("total"))
        if (total == 0) total = count
        val classes = ArrayList<VodClass>()
        val tree = data.opt("class") as? JSONArray
        if (tree != null) {
            for (i in 0 until tree.length()) {
                val c = tree.opt(i) as? JSONObject ?: continue
                classes.add(VodClass(int(c.opt("type_id")), int(c.opt("type_pid")), str(c.opt("type_name"))))
            }
        }
        return VodPage(true, items, page, pageCount, total, classes)
    }

    /**
     * A kind's sub-categories on the sites (LG's getSubCategoriesForChannel): the classes under the
     * kind's top class in the class tree (VodResult.classes of a VodRequest.Classes); LG's table when
     * the tree has none there (it failed, or the site numbers its classes otherwise). 短剧 (short) is
     * always its one class 46. kind: movie, drama, variety, anime, short or sports; any other: none.
     */
    fun subCats(kind: String, classes: List<VodClass>): List<SubCat> {
        val pid: Int? = when (kind) { // LG's CHANNEL_PID_MAP; short is class 46 of drama
            "movie" -> 1
            "drama" -> 2
            "variety" -> 3
            "anime" -> 4
            "sports" -> 36
            else -> null
        }
        if (pid != null) {
            val out = classes.filter { it.pid == pid }.map { SubCat(it.id, it.name) }
            if (out.isNotEmpty()) return out
        }
        return FALLBACK[kind]?.map { SubCat(it.first, it.second) } ?: emptyList()
    }

    // vod_play_from "a$$$b", vod_play_url "label$url#label$url$$$...": one line per $$$ part,
    // m3u8 lines first, otherwise in input order
    internal fun parsePlayUrls(playFrom: String, playUrl: String, rules: List<DomainRule>): List<VodLine> {
        val fromStr = jsTrim(playFrom)
        val urlStr = jsTrim(playUrl)
        if (urlStr == "") return emptyList()
        val fromParts = if (fromStr != "") fromStr.split(LINE_SEP) else emptyList()
        val m3u8Lines = ArrayList<VodLine>()
        val otherLines = ArrayList<VodLine>()
        // Line ids name the line to the player and in history: a site may repeat a name
        val used = HashSet<String>()
        for ((i, part) in urlStr.split(LINE_SEP).withIndex()) {
            var name = if (i < fromParts.size) jsTrim(fromParts[i]) else ""
            if (name == "") name = "线路 ${i + 1}"
            val episodes = ArrayList<VodEpisode>()
            var anyM3u8 = false
            for (rawEntry in part.split("#")) {
                val entry = jsTrim(rawEntry)
                var label = ""
                var url = ""
                val at = entry.indexOf('$')
                if (at >= 0) {
                    label = jsTrim(entry.substring(0, at))
                    url = jsTrim(entry.substring(at + 1))
                } else if (HTTP.containsMatchIn(entry)) {
                    url = entry
                }
                if (url != "" && HTTP.containsMatchIn(url)) {
                    url = applyRules(url, rules)
                    val index = episodes.size + 1
                    if (label == "") label = "第${index}集"
                    val isM3u8 = M3U8.containsMatchIn(url)
                    if (isM3u8) anyM3u8 = true
                    episodes.add(VodEpisode(index, label, url, isM3u8))
                }
            }
            if (episodes.isNotEmpty()) {
                while (name in used) name += " 2"
                used.add(name)
                val line = VodLine(name, name, anyM3u8, episodes)
                if (anyM3u8) m3u8Lines.add(line) else otherLines.add(line)
            }
        }
        return m3u8Lines + otherLines
    }

    internal fun isM3u8(url: String): Boolean = M3U8.containsMatchIn(url)

    internal fun isHttp(url: String): Boolean = HTTP.containsMatchIn(url)

    // Each rule replaces every "from" in the URL, in order
    internal fun applyRules(url: String, rules: List<DomainRule>): String {
        var out = url
        for (r in rules) {
            if (out.contains(r.from)) out = out.replace(r.from, r.to)
        }
        return out
    }

    // lists: one item list per site group, in site order. The first item of each title (lower-cased,
    // no whitespace) + year wins. Order: exact title, title starting with the keyword, title
    // containing it, the rest; then newest time; then the earlier item first.
    internal fun mergeSearch(lists: List<List<VodItem>>, keyword: String): List<VodItem> {
        val kw = jsTrim(keyword)
        if (kw == "") return emptyList()
        val seen = HashSet<String>()
        val rows = ArrayList<VodItem>()
        for (list in lists) {
            for (item in list) {
                if (seen.add(removeSpaces(item.title).lowercase() + "|" + item.year)) rows.add(item)
            }
        }
        val lkw = kw.lowercase()
        val ranked = rows.mapIndexed { i, item ->
            val lt = item.title.lowercase()
            val at = lt.indexOf(lkw)
            val rank = when {
                lt == lkw -> 3
                at == 0 -> 2
                at > 0 -> 1
                else -> 0
            }
            Triple(rank, i, item)
        }
        return ranked.sortedWith(
            compareByDescending<Triple<Int, Int, VodItem>> { it.first }
                .thenByDescending { it.third.time }
                .thenBy { it.second },
        ).map { it.third }
    }

    private fun normalize(raw: JSONObject, source: VodSource?, rules: List<DomainRule>): VodItem {
        val vodId = str(raw.opt("vod_id"))
        val sourceId = source?.id ?: ""
        var score = num(raw.opt("vod_douban_score"))
        if (score < 0) score = 0.0
        var intro = str(raw.opt("vod_content"))
        if (intro == "") intro = str(raw.opt("vod_blurb"))
        var doubanId = jsTrim(str(raw.opt("vod_douban_id")))
        if (doubanId == "0") doubanId = "" // the sites' value for an item they have no id for
        return VodItem(
            id = if (sourceId != "") "$sourceId|$vodId" else vodId,
            vodId = vodId,
            sourceId = sourceId,
            title = jsTrim(str(raw.opt("vod_name"))),
            pic = applyRules(str(raw.opt("vod_pic")), rules),
            remarks = jsTrim(str(raw.opt("vod_remarks"))),
            year = jsTrim(str(raw.opt("vod_year"))),
            area = jsTrim(str(raw.opt("vod_area"))),
            typeName = jsTrim(str(raw.opt("type_name"))),
            typePid = int(raw.opt("type_id_1")),
            doubanId = doubanId,
            director = jsTrim(str(raw.opt("vod_director"))),
            actor = jsTrim(str(raw.opt("vod_actor"))),
            intro = stripHtml(intro),
            score = score,
            time = jsTrim(str(raw.opt("vod_time"))),
            lines = parsePlayUrls(str(raw.opt("vod_play_from")), str(raw.opt("vod_play_url")), rules),
        )
    }

    private fun stripHtml(html: String): String {
        if (html == "") return ""
        var s = TAG.replace(html, " ")
        s = NBSP.replace(s, " ")
        s = AMP.replace(s, "&")
        s = LT.replace(s, "<")
        s = GT.replace(s, ">")
        s = QUOT.replace(s, "\"")
        s = SPACES.replace(s, " ")
        return jsTrim(s)
    }

    private fun pageText(page: Int): String = (if (page < 1) 1 else page).toString()
}

// ---------- shared helpers of the vod package ----------

// JS \s as a regex class body: Kotlin's trim() and Java's \s differ from it (U+FEFF, U+3000, U+00A0)
internal const val SPACE_CHARS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"

internal val SPACES = Regex("[$SPACE_CHARS]+")

internal fun isJsSpace(c: Char): Boolean {
    val code = c.code
    return code == 0x20 || code in 0x09..0x0D || code == 0xA0 || code == 0x1680 || code in 0x2000..0x200A ||
        code == 0x2028 || code == 0x2029 || code == 0x202F || code == 0x205F || code == 0x3000 || code == 0xFEFF
}

// JS String.prototype.trim
internal fun jsTrim(s: String): String = s.trim { isJsSpace(it) }

internal fun removeSpaces(s: String): String = s.filterNot { isJsSpace(it) }

// A JSON object, or null for an empty text, an error page or any other JSON value
internal fun parseObject(text: String): JSONObject? {
    if (text == "") return null
    return try {
        JSONObject(text)
    } catch (e: JSONException) {
        null
    }
}

// JS String(x) for the values a JSON response holds; "" for null and anything else
internal fun str(v: Any?): String = when (v) {
    is String -> v
    is Boolean -> v.toString()
    is Int, is Long, is Short, is Byte -> v.toString()
    is Number -> numText(v.toDouble())
    else -> ""
}

private fun numText(d: Double): String =
    if (d == floor(d) && abs(d) < 1e15) d.toLong().toString() else d.toString()

// Number(x) || 0 for numbers and numeric strings, read as BrightScript's Val reads them
internal fun num(v: Any?): Double = when (v) {
    is Number -> v.toDouble()
    is String -> valOf(v)
    else -> 0.0
}

private val LEADING_NUMBER = Regex("^\\s*[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")

internal fun valOf(s: String): Double = LEADING_NUMBER.find(s)?.value?.trim()?.toDoubleOrNull() ?: 0.0

// BrightScript Int(): the largest whole number not above the value
internal fun int(v: Any?): Int {
    val d = floor(num(v))
    return if (d.isNaN()) 0 else d.toInt()
}

internal fun long(v: Any?): Long {
    val d = floor(num(v))
    return if (d.isNaN()) 0L else d.toLong()
}
