package io.github.peterhayu.itv.live

import kotlin.math.floor

// Live TV channel list: parses M3U playlists into one merged, sorted list. Ported from
// source/Channels.brs of the Roku app, itself from live-app/js/channels.js of
// github.com/Tim-rppl/lg-webos-tv-player (MIT licence); the tables and naming rules derive from it.
//
// Entries of the same channel ("CCTV-1 (720p)", "CCTV1", "CCTV-1 HD") become one channel with
// several lines.

internal data class Line(val url: String, val res: String, val geo: Boolean, val part: Boolean)

internal data class Channel(
    val key: String,
    val name: String,
    val sub: String,
    val group: String,
    val order: Double,
    val logo: String,
    val lines: List<Line>,
    val num: Int,
)

// texts: one M3U text per playlist, in the order of sources.json (the merge depends on it).
// blockedHosts: domains whose lines are dropped (the host itself or any subdomain).
internal fun parseM3u(texts: List<String>, blockedHosts: List<String>): List<Channel> {
    val blocked = blockedHosts.map { it.lowercase() }
    val byKey = HashMap<String, Draft>()
    val seenUrl = HashSet<String>() // URLs are case-sensitive
    val list = ArrayList<Draft>()
    for (text in texts) parseInto(text, blocked, byKey, list, seenUrl)
    return finish(list)
}

// Channels to show: the favorites (in their order, numbered 1..n), or all of them (numbered in
// list order) when showAll (设置 -> 频道 全部), when there are no favorites or when none of them
// is in the list. A copy shares its lines with the original.
internal fun visibleChannels(all: List<Channel>, favorites: List<String>, showAll: Boolean): List<Channel> {
    if (showAll) return all
    val byKey = all.associateBy { it.key }
    val out = ArrayList<Channel>()
    for (f in favorites) {
        byKey[f]?.let { out.add(it.copy(num = out.size + 1)) }
    }
    return if (out.isEmpty()) all else out
}

// ---------- tables ----------

// Whitespace as JS \s sees it; the regexes below spell it out because Java's \s is ASCII only.
private const val SP = "[ \\t\\n\\r\\f\\x0B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]"

private fun isSpace(c: Char): Boolean {
    val n = c.code
    return n == 0x20 || n in 0x09..0x0D || n == 0xA0 || n == 0x1680 || n in 0x2000..0x200A ||
        n == 0x2028 || n == 0x2029 || n == 0x202F || n == 0x205F || n == 0x3000 || n == 0xFEFF
}

private val GROUP_IDS = listOf("cctv", "ws", "hk", "tw", "other")

private val CCTV_NAMES = mapOf(
    "1" to "综合", "2" to "财经", "3" to "综艺", "4" to "中文国际", "5" to "体育", "5+" to "体育赛事",
    "6" to "电影", "7" to "国防军事", "8" to "电视剧", "9" to "纪录", "10" to "科教", "11" to "戏曲",
    "12" to "社会与法", "13" to "新闻", "14" to "少儿", "15" to "音乐", "16" to "奥林匹克", "17" to "农业农村",
    "4K" to "超高清", "8K" to "超高清",
)

// Satellite channels, most watched first: English name pattern, Chinese name
private val SATELLITE: List<Pair<Regex, String>> = listOf(
    "^hunan (satellite )?tv$" to "湖南卫视",
    "^zhejiang (satellite )?tv$" to "浙江卫视",
    "^(dragon|shanghai dragon|oriental) tv( international)?$" to "东方卫视",
    "^jiangsu (satellite )?tv$" to "江苏卫视",
    "^beijing (satellite )?tv$" to "北京卫视",
    "^guangdong (satellite )?tv$" to "广东卫视",
    "^shenzhen (satellite )?tv$" to "深圳卫视",
    "^anhui (satellite )?tv$" to "安徽卫视",
    "^shandong (satellite )?tv$" to "山东卫视",
    "^tianjin (satellite )?tv$" to "天津卫视",
    "^hubei (satellite )?tv$" to "湖北卫视",
    "^henan (satellite )?tv$" to "河南卫视",
    "^jiangxi (satellite )?tv$" to "江西卫视",
    "^sichuan (satellite )?tv$" to "四川卫视",
    "^chongqing (satellite )?tv$" to "重庆卫视",
    "^(fujian )?southeast tv$" to "东南卫视",
    "^liaoning (satellite )?tv$" to "辽宁卫视",
    "^heilongjiang (satellite )?tv$" to "黑龙江卫视",
    "^jilin (satellite )?tv$" to "吉林卫视",
    "^hebei (satellite )?tv$" to "河北卫视",
    "^guangxi (satellite )?tv$" to "广西卫视",
    "^yunnan (satellite )?tv$" to "云南卫视",
    "^guizhou (satellite )?tv$" to "贵州卫视",
    "^hainan (satellite )?tv$" to "海南卫视",
    "^shaanxi (satellite )?tv$" to "陕西卫视",
    "^shanxi (satellite )?tv$" to "山西卫视",
    "^gansu (satellite )?tv$" to "甘肃卫视",
    "^qinghai (satellite )?tv$" to "青海卫视",
    "^ningxia (satellite )?tv$" to "宁夏卫视",
    "^(inner mongolia|nei mongol) (satellite )?tv$" to "内蒙古卫视",
    "^xinjiang (satellite )?tv$" to "新疆卫视",
    "^(tibet|xizang) (satellite )?tv$" to "西藏卫视",
    "^xiamen (satellite )?tv$" to "厦门卫视",
).map { (pattern, name) -> Regex(pattern) to name }

// English names in the iptv-org list -> Chinese name, group
private val ALIASES = mapOf(
    "cctv-billiards" to ("CCTV 台球" to "cctv"),
    "cctv-culture of quality" to ("CCTV 文化精品" to "cctv"),
    "cctv-golf & tennis" to ("CCTV 高尔夫网球" to "cctv"),
    "cctv-health" to ("CCTV 央视健康" to "cctv"),
    "cctv-nostalgia theater" to ("CCTV 怀旧剧场" to "cctv"),
    "cctv-storm football" to ("CCTV 风云足球" to "cctv"),
    "cctv-storm music" to ("CCTV 风云音乐" to "cctv"),
    "cctv-storm theater" to ("CCTV 风云剧场" to "cctv"),
    "cctv-the first theater" to ("CCTV 第一剧场" to "cctv"),
    "cctv-weapon & technology" to ("CCTV 兵器科技" to "cctv"),
    "cctv-women's fashion" to ("CCTV 女性时尚" to "cctv"),
    "cctv-world geography" to ("CCTV 世界地理" to "cctv"),
    "bingtuan satellite tv" to ("兵团卫视" to "ws"),
    "cetv-1" to ("中国教育 1 台" to "other"),
    "cetv-2" to ("中国教育 2 台" to "other"),
    "chc action" to ("CHC 动作电影" to "other"),
    "chc home theater" to ("CHC 家庭影院" to "other"),
    "china weather channel" to ("中国气象" to "other"),
    "golden eagle cartoon" to ("金鹰卡通" to "other"),
    "hunan economy channel" to ("湖南经视" to "other"),
    "guangzhou tv" to ("广州电视台" to "other"),
)

// Traditional characters seen in these names -> simplified, as pairs
private val TRAD = listOf(
    "聞", "闻", "視", "视", "臺", "台", "灣", "湾", "綜", "综", "藝", "艺", "樂", "乐", "東", "东",
    "華", "华", "衛", "卫", "鳳", "凤", "綫", "线", "線", "线", "無", "无", "歡", "欢", "劇", "剧",
    "經", "经", "財", "财", "資", "资", "訊", "讯", "電", "电", "緯", "纬", "來", "来", "亞", "亚",
    "門", "门", "戲", "戏", "體", "体", "語", "语", "會", "会", "採", "采", "偉", "伟", "幼", "幼",
)

private class Regional(val group: String, val name: String, val order: Int)

// Hong Kong / Macau / Taiwan channels. The lists spell each one many ways ("凤凰卫视",
// "鳳凰中文 HD", "Phoenix Chinese Channel", "「HK」翡翠台"): regionalName reduces a name to one
// form and this table gives the channel it belongs to.
private val REGIONAL: Map<String, Regional> = regionalTable()

private fun regionalTable(): Map<String, Regional> {
    // group, channel name, spellings (after regionalName)
    val rows = listOf(
        listOf("hk", "凤凰中文", "凤凰卫视 凤凰中文 凤凰卫视中文 phoenixchinesechannel phoenixchinese"),
        listOf("hk", "凤凰资讯", "凤凰资讯 凤凰卫视资讯 phoenixinfonewschannel phoenixinfonews"),
        listOf("hk", "凤凰香港", "凤凰香港 凤凰卫视香港 phoenixhongkongchannel phoenixhongkong"),
        listOf("hk", "TVB 翡翠台", "翡翠 tvb翡翠 tvbjade jade"),
        listOf("hk", "TVB 无线新闻", "无线新闻 tvb无线新闻 tvbnews tvbnewschannel"),
        listOf("hk", "TVB 明珠台", "明珠 tvb明珠 tvbpearl pearl"),
        listOf("hk", "TVB Plus", "tvbplus tvb+"),
        listOf("hk", "TVB 星河", "tvb星河 无线星河 tvb无线星河 tvbxinghe 星河"),
        listOf("hk", "ViuTV", "viutv viutv99"),
        listOf("hk", "港台电视 31", "港台电视31 rthk31 rhk31 rthktv31"),
        listOf("hk", "港台电视 32", "港台电视32 rthk32 rhk32 rthktv32"),
        listOf("hk", "Now 新闻台", "nownews now新闻"),
        listOf("hk", "有线新闻", "有线新闻 有线电视新闻 i-cablenews cablenews"),
        listOf("hk", "澳门资讯", "澳门资讯 澳视资讯"),
        listOf("hk", "澳门综艺", "澳门综艺 澳视综艺"),
        listOf("hk", "澳门体育", "澳门体育 澳视体育"),
        listOf("tw", "TVBS 新闻台", "tvbs新闻 tvbsnews"),
        listOf("tw", "TVBS 亚洲台", "tvbs亚洲 tvbs-asia tvbsasia"),
        listOf("tw", "三立新闻", "三立新闻 setnews"),
        listOf("tw", "台视新闻", "台视新闻 tw台视新闻 ttvnews"),
        listOf("tw", "东森新闻", "东森新闻 ebcnews"),
        listOf("tw", "中天新闻", "中天新闻 ctinews ctitvnews"),
        listOf("tw", "中视新闻", "中视新闻 ctvnews"),
        listOf("tw", "华视新闻", "华视新闻 华视新闻资讯 ctsnews"),
        listOf("tw", "民视新闻", "民视新闻 ftvnews"),
        listOf("tw", "东森财经新闻", "东森财经新闻 东森财经 ebcfinancialnews"),
        listOf("tw", "台视财经台", "台视财经"),
        listOf("tw", "东森超视", "东森超视 ebcsupertv"),
        listOf("tw", "纬来精采", "纬来精采"),
        listOf("tw", "纬来体育", "纬来体育"),
        listOf("tw", "中天综合台", "中天综合"),
        listOf("tw", "中天亚洲台", "中天亚洲"),
        listOf("tw", "三立台湾台", "三立台湾"),
        listOf("tw", "三立都会台", "三立都会"),
        listOf("tw", "三立综合台", "三立综合"),
        listOf("tw", "三立戏剧台", "三立戏剧"),
        listOf("tw", "民视第一台", "民视第一 ftvone"),
        listOf("tw", "民视台湾台", "民视台湾"),
        listOf("tw", "民视综艺台", "民视综艺"),
        listOf("tw", "民视影剧台", "民视影剧"),
        listOf("tw", "TVBS 欢乐台", "tvbs欢乐"),
        listOf("tw", "东森戏剧台", "东森戏剧"),
        listOf("tw", "东森电影台", "东森电影"),
        listOf("tw", "东森洋片台", "东森洋片"),
        listOf("tw", "东森幼幼台", "东森幼幼"),
        listOf("tw", "台视", "台视 ttv"),
        listOf("tw", "中视", "中视 ctv"),
        listOf("tw", "华视", "华视 cts"),
        listOf("tw", "民视", "民视 ftv"),
        listOf("tw", "公视", "公视 pts"),
        listOf("tw", "公视戏剧台", "公视戏剧"),
        listOf("tw", "公视台语台", "公视台语"),
    )
    val table = HashMap<String, Regional>()
    rows.forEachIndexed { i, row ->
        for (spelling in row[2].split(" ")) table[spelling] = Regional(row[0], row[1], i)
    }
    return table
}

// \d and \b are spelled out as ASCII: on Android they would match Unicode digits and letters,
// where the JS original and the Roku port did not.
private val HTTP = Regex("^https?://", RegexOption.IGNORE_CASE)
private val IPV6 = Regex("^https?://(?:[^/?#@]*@)?\\[", RegexOption.IGNORE_CASE)
private val HOST = Regex("^https?://(?:[^/?#@]*@)?([^/?#:]+)", RegexOption.IGNORE_CASE) // skips "user:pw@"
private val GROUP_TITLE = Regex("group-title=\"([^\"]*)\"")
private val LOGO = Regex("tvg-logo=\"([^\"]*)\"")
private val DATE = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}")

// splitName
private val BRACKET = Regex("\\[([^\\]]*)\\]")
private val PAREN = Regex("\\(([^)]*)\\)")
private val RES_TAG = Regex("^[0-9]{3,4}[pi]$", RegexOption.IGNORE_CASE)
private val QUAL = Regex("$SP+(?:HD|SD|FHD|UHD)(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
private val SPACES = Regex("$SP+")
private val RES = Regex("(1080[PI]|720[PI]|4K)$", RegexOption.IGNORE_CASE)

// cctvNumber
private val URL_4K = Regex("cctv-?([48])k", RegexOption.IGNORE_CASE)
private val URL_5P = Regex("cctv-?5(p|plus)(?![a-z])", RegexOption.IGNORE_CASE)
private val CCTV_K = Regex("^CCTV-?([48])K")
private val CCTV_NUM = Regex("^CCTV-?([0-9]{1,2})(\\+|PLUS|)(?![0-9K])")
private val CCTV_LIKE = Regex("^(?:CCTV|CGTN|央视)", RegexOption.IGNORE_CASE)

// regionalName
private val REG_PREFIX = Regex("^(?:「|\\[|【|\\(|（)$SP*(?:hk|tw|mo|港|澳|台)$SP*(?:」|\\]|】|\\)|）)", RegexOption.IGNORE_CASE)
private val BACKUP = Regex("（备用）|\\(备用\\)|backup", RegexOption.IGNORE_CASE)
private val TRAIL_QUAL = Regex("(高清|hd|fhd|1080[pi]|720[pi])$")
private val TRAIL_CHAN = Regex("(台|频道|channel)$")

// ---------- parsing ----------

private class Draft(val key: String, val name: String, val sub: String, val group: String, val order: Double, val logo: String) {
    val lines = ArrayList<Line>()
}

private fun parseInto(text: String, blocked: List<String>, byKey: HashMap<String, Draft>, list: ArrayList<Draft>, seenUrl: HashSet<String>) {
    var info = "" // the pending #EXTINF line, "" when none
    for (raw in text.split('\n')) {
        val line = trimSpaces(raw) // also drops the CR of CRLF endings
        if (line == "") continue
        if (line.startsWith("#EXTINF")) {
            info = line
        } else if (!line.startsWith("#") && info != "") { // not another directive (#EXTVLCOPT ...) nor a URL with no #EXTINF
            addEntry(info, line, blocked, byKey, list, seenUrl)
            info = ""
        }
    }
}

private fun addEntry(info: String, url: String, blocked: List<String>, byKey: HashMap<String, Draft>, list: ArrayList<Draft>, seenUrl: HashSet<String>) {
    if (!HTTP.containsMatchIn(url)) return
    // The Roku could not reach IPv6 hosts; the lists are the same, so the lines are too
    if (IPV6.containsMatchIn(url)) return
    val title = info.substringAfterLast(',', info) // text after the last comma
    val parts = splitName(trimSpaces(title))
    // Skip list metadata entries: an "update time" group, a date as channel name
    if (parts.base == "") return
    if (attr(GROUP_TITLE, info).contains("更新时间")) return
    if (DATE.containsMatchIn(parts.base)) return
    if (url in seenUrl || isBlocked(blocked, url)) return
    seenUrl.add(url)
    val c = classify(parts.base, url)
    val ch = byKey.getOrPut(c.key) {
        Draft(c.key, c.name, c.sub, c.group, c.order, attr(LOGO, info)).also { list.add(it) }
    }
    val tags = parts.tags.joinToString(" ")
    ch.lines.add(Line(url, parts.res, tags.contains("Geo"), tags.contains("Not 24/7")))
}

private fun trimSpaces(s: String): String = s.trim(::isSpace)

private fun attr(re: Regex, line: String): String = re.find(line)?.groupValues?.get(1) ?: ""

private class NameParts(val base: String, val res: String, val tags: List<String>)

// "CCTV-1 HD (1080p) [Geo-blocked]" -> base "CCTV-1", res "1080p", tags ["Geo-blocked"]
private fun splitName(raw: String): NameParts {
    val tags = BRACKET.findAll(raw).map { it.groupValues[1] }.toList()
    var s = BRACKET.replace(raw, " ")
    var res = ""
    for (found in PAREN.findAll(s)) {
        if (RES_TAG.containsMatchIn(found.groupValues[1])) res = found.groupValues[1].lowercase()
    }
    s = PAREN.replace(s, " ")
    s = QUAL.replace(s, " ")
    s = trimSpaces(SPACES.replace(s, " "))
    val q = RES.find(s.filterNot(::isSpace))
    if (q != null && res == "" && !s.startsWith("CCTV", ignoreCase = true)) res = q.groupValues[1].lowercase()
    return NameParts(s, res, tags)
}

private fun cctvNumber(base: String, url: String): String {
    // Some lists label the 4K/8K feeds "CCTV4"/"CCTV8": trust the address
    URL_4K.find(url)?.let { return it.groupValues[1] + "K" }
    if (URL_5P.containsMatchIn(url)) return "5+"
    val compact = base.filterNot { it == '_' || isSpace(it) }.uppercase()
    CCTV_K.find(compact)?.let { return it.groupValues[1] + "K" }
    val found = CCTV_NUM.find(compact) ?: return ""
    val plus = if (found.groupValues[2] != "") "+" else ""
    return found.groupValues[1].trimStart('0') + plus
}

private fun satelliteOrder(name: String): Int {
    val i = SATELLITE.indexOfFirst { it.second == name }
    return if (i < 0) 100 else i
}

// JS: /^([一-龥]{2,4}?)卫视/ -> "<prefix>卫视", or "" when no match. The first occurrence of 卫视
// whose prefix is 2-4 characters in U+4E00..U+9FA5 is the shortest fit, as with the lazy
// quantifier; a longer prefix can never fit.
private fun genericSatellite(base: String): String {
    var at = base.indexOf("卫视")
    while (at >= 0) {
        val prefix = base.substring(0, at)
        if (prefix.length > 4) return ""
        if (prefix.length >= 2 && prefix.all { it.code in 0x4E00..0x9FA5 }) return prefix + "卫视"
        at = base.indexOf("卫视", at + 1)
    }
    return ""
}

// "「HK」鳳凰中文台 HD" -> "凤凰中文", "TVB 翡翠台（备用）" -> "tvb翡翠"
private fun regionalName(base: String): String {
    var s = base
    for (i in TRAD.indices step 2) s = s.replace(TRAD[i], TRAD[i + 1])
    s = REG_PREFIX.replaceFirst(s, "")
    s = BACKUP.replace(s, "")
    s = s.filterNot(::isSpace).lowercase()
    s = TRAIL_QUAL.replaceFirst(s, "")
    return TRAIL_CHAN.replaceFirst(s, "")
}

private class Classified(val key: String, val name: String, val sub: String, val group: String, val order: Double)

private fun classify(base: String, url: String): Classified {
    val n = cctvNumber(base, url)
    if (n != "" && n != "0") {
        val order = when (n) {
            "4K" -> 50.0
            "8K" -> 51.0
            else -> (n.replace("+", "").toDoubleOrNull() ?: 0.0) + (if (n.contains("+")) 0.5 else 0.0) // JS parseFloat("5+") = 5
        }
        return Classified("cctv-" + n.lowercase(), "CCTV-$n", CCTV_NAMES[n] ?: "", "cctv", order)
    }
    val lower = base.lowercase()
    REGIONAL[regionalName(base)]?.let { return Classified(it.group + "-" + it.name, it.name, "", it.group, it.order.toDouble()) }
    ALIASES[lower]?.let { (name, group) ->
        return Classified("a-$lower", name, "", group, if (group == "cctv") 100.0 else 150.0)
    }
    SATELLITE.forEachIndexed { i, (re, name) ->
        if (re.containsMatchIn(lower)) return Classified("ws-$name", name, "", "ws", i.toDouble())
    }
    val wsName = genericSatellite(base)
    if (wsName != "") return Classified("ws-$wsName", wsName, "", "ws", satelliteOrder(wsName).toDouble())
    if (CCTV_LIKE.containsMatchIn(base)) return Classified("cctvx-$lower", base, "", "cctv", 200.0)
    return Classified("o-$lower", base, "", "other", 0.0)
}

private fun resRank(res: String): Int = res.takeWhile { it in '0'..'9' }.toIntOrNull() ?: 0

private fun groupIndex(id: String): Int {
    val i = GROUP_IDS.indexOf(id)
    return if (i < 0) GROUP_IDS.size else i
}

// True when line a goes after line b: geo-blocked last, then not 24/7, then lower resolution
private fun lineAfter(a: Line, b: Line): Boolean {
    if (a.geo != b.geo) return a.geo
    if (a.part != b.part) return a.part
    return resRank(b.res) > resRank(a.res)
}

// Stable insertion sort: a channel has few lines, and equal lines keep their order
private fun sortLines(lines: MutableList<Line>) {
    for (i in 1 until lines.size) {
        val x = lines[i]
        var j = i - 1
        while (j >= 0 && lineAfter(lines[j], x)) {
            lines[j + 1] = lines[j]
            j--
        }
        lines[j + 1] = x
    }
}

private fun finish(list: List<Draft>): List<Channel> {
    val keyed = list.map { ch ->
        sortLines(ch.lines)
        // Group index, then order (x10 so 5.5 for CCTV-5+ stays between 5 and 6, zero-padded so
        // strings compare like numbers), then name
        val order10 = floor(ch.order * 10 + 0.5).toInt()
        val sortKey = groupIndex(ch.group).toString() + order10.toString().padStart(6, '0') + ch.name
        sortKey to ch
    }
    return keyed.sortedBy { it.first }.mapIndexed { i, (_, ch) ->
        Channel(ch.key, ch.name, ch.sub, ch.group, ch.order, ch.logo, ch.lines.toList(), i + 1)
    }
}

private fun isBlocked(blocked: List<String>, url: String): Boolean {
    val host = HOST.find(url)?.groupValues?.get(1)?.lowercase() ?: return false
    return blocked.any { host == it || host.endsWith(".$it") }
}
