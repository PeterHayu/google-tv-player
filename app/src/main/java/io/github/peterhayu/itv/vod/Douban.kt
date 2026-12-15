package io.github.peterhayu.itv.vod

import org.json.JSONArray
import org.json.JSONObject

// Ported from source/Douban.brs (the LG app's douban.js): Douban ranking lists
// (movie.douban.com/j/search_subjects): tags, URL, parsing, covers.
// Kinds: movie, drama, variety, anime; any other kind is treated as movie.

/** A Douban sort: value for VodRequest.DoubanList, label for the screen. */
data class DbSort(val value: String, val label: String)

internal data class DoubanPage(val items: List<VodItem>, val hasMore: Boolean)

object Douban {
    private class Kind(val dbType: String, val mediaType: String, val tags: List<String>)

    private val DRAMA = Kind("tv", "tv", listOf("热门", "国产剧", "港剧", "韩剧", "日剧", "美剧", "英剧"))
    private val VARIETY = Kind("tv", "tv", listOf("综艺"))
    private val ANIME = Kind("tv", "tv", listOf("日本动画"))
    private val MOVIE = Kind("movie", "movie", listOf("热门", "华语", "欧美", "韩国", "日本", "动作", "喜剧", "爱情", "科幻", "悬疑", "恐怖", "治愈"))
    private val SORTS = listOf(DbSort("hits_week", "近期热门"), DbSort("time", "最新"), DbSort("rank", "高分"))
    private val COVER = Regex("^https?://img\\d+\\.doubanio\\.com/view/photo/[a-z_]+/(public/[^?#]+)", RegexOption.IGNORE_CASE)
    private val DOUBANIO = Regex("^https?://[^/?#]*doubanio\\.com(?:[/?#:]|\$)", RegexOption.IGNORE_CASE)

    // Douban's image hosts refuse requests without a Douban Referer. The Roku app could not send one
    // (it rewrites to img1, which lets most covers through); Coil and Net can, so both send it.
    internal val HEADERS = mapOf("Referer" to "https://movie.douban.com/")

    /** The Douban tags of a kind; the first one is the kind as a whole (shown as 全部). */
    fun tags(kind: String): List<String> = kindOf(kind).tags

    /** The sort choices: 近期热门, 最新, 高分. */
    fun sorts(): List<DbSort> = SORTS

    // tag "" means the kind's first tag; an unknown sort means hits_week; page counts from 1
    internal fun url(kind: String, tag: String, sort: String, page: Int): String {
        val k = kindOf(kind)
        val t = if (tag == "") k.tags[0] else tag
        val sortParam = if (sort == "time" || sort == "rank") sort else "recommend"
        val p = if (page < 1) 1 else page
        return "https://movie.douban.com/j/search_subjects?type=" + k.dbType + "&tag=" + Vod.encode(t) +
            "&sort=" + sortParam + "&page_limit=30&page_start=" + (p - 1) * 30
    }

    // Douban gives no page count: a full page of 30 means there is more
    internal fun parse(jsonText: String, kind: String): DoubanPage {
        val data = parseObject(jsonText) ?: return DoubanPage(emptyList(), false)
        val subjects = data.opt("subjects") as? JSONArray ?: return DoubanPage(emptyList(), false)
        val mediaType = kindOf(kind).mediaType
        val items = ArrayList<VodItem>()
        for (i in 0 until subjects.length()) {
            val s = subjects.opt(i) as? JSONObject ?: continue
            items.add(
                VodItem(
                    extId = "douban:" + str(s.opt("id")),
                    title = str(s.opt("title")),
                    pic = cover(str(s.opt("cover")), ""),
                    score = num(s.opt("rate")),
                    remarks = str(s.opt("episodes_info")),
                    mediaType = mediaType,
                ),
            )
        }
        return DoubanPage(items, subjects.length() >= 30)
    }

    // A Douban cover on img1.doubanio.com at a size: "" means s_ratio_poster (270 px),
    // m_ratio_poster is 540 px. Other addresses come back unchanged.
    internal fun cover(url: String, size: String): String {
        val found = COVER.find(url) ?: return url
        val s = if (size == "") "s_ratio_poster" else size
        return "https://img1.doubanio.com/view/photo/" + s + "/" + found.groupValues[1]
    }

    /**
     * The request headers to load a picture with (Coil's ImageRequest.Builder.addHeader): Douban's
     * Referer for a doubanio.com address, none for any other (site posters need none).
     */
    fun imageHeaders(url: String): Map<String, String> =
        if (DOUBANIO.containsMatchIn(url)) HEADERS else emptyMap()

    private fun kindOf(kind: String): Kind = when (kind) {
        "drama" -> DRAMA
        "variety" -> VARIETY
        "anime" -> ANIME
        else -> MOVIE
    }
}
