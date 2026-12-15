package io.github.peterhayu.itv.vod

// Ported from source/VodMatch.brs (the LG app's match.js): finding a ranking-list item (Douban)
// among the items the resource sites return.

/** A lookup's outcome: one clear match, a choice of up to 8, or nothing found. */
enum class MatchStatus { AUTO, PICKER, NONE }

// The Douban side of a match: mediaType "movie" | "tv" | ""
internal data class ListItem(val title: String, val year: String = "", val mediaType: String = "")

internal data class Ranked(val item: VodItem, val score: Int)

internal data class MatchDecision(val status: MatchStatus, val item: VodItem?, val candidates: List<VodItem>)

internal object VodMatch {
    private const val CN_DIGITS = "零一二两三四五六七八九十"
    private val SEASON = Regex("第([${CN_DIGITS}0-9]+)[季部]")
    // JS [\s·•・:：\-—_,，.。!！?？'‘’"“”()（）\[\]【】《》<>\/\\~～]+
    private val PUNCT = Regex(
        "[" + SPACE_CHARS + ":\\-_,.!?'\"()\\[\\]<>/\\\\~" +
            "\\u00B7\\u2022\\u30FB\\uFF1A\\u2014\\uFF0C\\u3002\\uFF01\\uFF1F\\u2018\\u2019" +
            "\\u201C\\u201D\\uFF08\\uFF09\\u3010\\u3011\\u300A\\u300B\\uFF5E]+",
    )
    private val SEASON_TAIL = Regex("[$SPACE_CHARS]*第[${CN_DIGITS}0-9]+[季部].*\$")
    private val SEASON_EN = Regex("[$SPACE_CHARS]*[Ss]eason[$SPACE_CHARS]*[0-9]+.*\$")
    private val DIGITS = Regex("[0-9]+")
    private val LEAD_ZEROS = Regex("^0+(?=[0-9])")
    private val MOVIE = Regex("片\$|电影")
    private val CN_NUM = mapOf(
        '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10,
    )

    // "二" -> "2", "十二" -> "12", "二十" -> "20", "二十三" -> "23", "02" -> "2"; anything else unchanged
    fun cnToArabic(cn: String): String {
        if (cn == "") return ""
        if (DIGITS.matches(cn)) return LEAD_ZEROS.replaceFirst(cn, "")
        if (cn == "十") return "10"
        // Every JS rule below needs all characters in the table: anything else is kept
        if (cn.any { it !in CN_NUM }) return cn
        val v = cn.map { CN_NUM.getValue(it) }
        val n = v.size
        return when {
            n == 1 -> v[0].toString()
            n == 2 && cn[0] == '十' -> (10 + v[1]).toString()
            n == 2 && cn[1] == '十' -> (v[0] * 10).toString()
            n == 3 && cn[1] == '十' -> (v[0] * 10 + v[2]).toString()
            else -> cn
        }
    }

    // Lower case, "第二季" / "第2部" -> "第2季", spaces and punctuation removed
    fun normalizeTitle(title: String): String {
        var s = jsTrim(title).lowercase()
        if (s == "") return ""
        s = SEASON.replace(s) { "第" + cnToArabic(it.groupValues[1]) + "季" }
        return PUNCT.replace(s, "")
    }

    // The title without a trailing season ("庆余年 第二季" -> "庆余年", "X Season 4" -> "X")
    fun extractSearchTitle(title: String): String {
        val whole = jsTrim(title)
        var s = SEASON_TAIL.replaceFirst(whole, "")
        s = jsTrim(SEASON_EN.replaceFirst(s, ""))
        return if (s == "") whole else s
    }

    fun isMovieSubcat(typeName: String, typePid: Int): Boolean =
        typePid == 1 || (MOVIE.containsMatchIn(typeName) && !typeName.contains("纪录片"))

    fun scoreCandidate(listItem: ListItem, candidate: VodItem): Int {
        val d = normalizeTitle(listItem.title)
        val c = normalizeTitle(candidate.title)
        var score = when {
            c == d -> 100
            c.startsWith(d) || d.startsWith(c) -> 65
            c.contains(d) || d.contains(c) -> 40
            else -> 0
        }
        val dYear = floorInt(valOf(listItem.year))
        val cYear = floorInt(valOf(candidate.year))
        if (dYear > 1900 && cYear > 1900) {
            val diff = Math.abs(dYear - cYear)
            if (diff == 0) score += 25 else if (diff == 1) score += 15
        }
        if (listItem.mediaType != "") {
            val candIsMovie = isMovieSubcat(candidate.typeName, candidate.typePid)
            if (listItem.mediaType == "movie" && candIsMovie) score += 15
            if (listItem.mediaType == "tv" && !candIsMovie) score += 15
        }
        return score
    }

    // Highest score first, equal scores in input order (a stable sort)
    fun rankCandidates(listItem: ListItem, candidates: List<VodItem>): List<Ranked> =
        candidates.map { Ranked(it, scoreCandidate(listItem, it)) }.sortedByDescending { it.score }

    // auto: one clear match (score >= 100 and at least 20 ahead of the next);
    // picker: the best 8 to choose from; none: no candidates
    fun decide(ranked: List<Ranked>): MatchDecision {
        if (ranked.isEmpty()) return MatchDecision(MatchStatus.NONE, null, emptyList())
        val top = ranked[0]
        if (top.score >= 100 && (ranked.size == 1 || top.score - ranked[1].score >= 20)) {
            return MatchDecision(MatchStatus.AUTO, top.item, ranked.map { it.item })
        }
        return MatchDecision(MatchStatus.PICKER, null, ranked.take(8).map { it.item })
    }

    // The poster of a Douban title whose covers failed, from the sites' search results: the top
    // candidate's picture when its title is the same (score >= 100 on the title alone, LG's rule
    // for artwork); "" when there is none
    fun coverPic(title: String, items: List<VodItem>): String {
        val ranked = rankCandidates(ListItem(title), items)
        if (ranked.isEmpty() || ranked[0].score < 100) return ""
        return ranked[0].item.pic
    }

    private fun floorInt(d: Double): Int = if (d.isNaN()) 0 else Math.floor(d).toInt()
}
