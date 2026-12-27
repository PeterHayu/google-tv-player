package io.github.peterhayu.itv.vod

import org.json.JSONArray
import org.json.JSONObject

// Ported from source/VodNet.brs: the pure side of the downloads (VodTask.kt fetches). plan lists the
// addresses to fetch in groups: every group is asked at once, and inside a group the addresses are
// tried one after another until one gives a valid answer (accept). finish turns the groups' answers
// into the result.

/** What a screen asks VodTask.request for (Roku's VodTask request kinds). */
sealed class VodRequest {
    /** A Douban list. dbKind: movie | drama | variety | anime; tag "" = the kind's first; sort: Douban.sorts() value; page from 1. */
    data class DoubanList(val dbKind: String, val tag: String, val sort: String, val page: Int) : VodRequest()

    /** The sites' items updated in the last hours (24 when < 1), page from 1. */
    data class Recent(val hours: Int, val page: Int) : VodRequest()

    /** The first site group's class tree (ac=list). */
    data object Classes : VodRequest()

    /** One class's list of the first site group, newest first; typeId: a class id as text. */
    data class Category(val typeId: String, val page: Int) : VodRequest()

    /** A site item's detail with its lines, from its site, then its mirrors. */
    data class Detail(val sourceId: String, val vodId: String) : VodRequest()

    /** Every site group searched at once, merged. */
    data class Search(val keyword: String) : VodRequest()

    /** A Douban item looked up on the sites (title without its season). */
    data class Match(val title: String, val mediaType: String, val extId: String) : VodRequest()

    /**
     * The same title on the other source sites (the player's switch once every line failed): year
     * the title's, sourceId the site of the item playing, whose mirror group is not asked.
     */
    data class Alternates(val title: String, val year: String, val sourceId: String) : VodRequest()

    /** A share page (VodPlay.isSharePage) fetched for the stream it names. */
    data class Resolve(val url: String) : VodRequest()

    /** 设置's 一键测速: every site's class tree, each timed. */
    data object Ping : VodRequest()
}

/**
 * A request's answer. ok false: error is a short text for the screen (豆瓣加载失败, 片源加载失败,
 * 分类加载失败, 详情加载失败, 搜索失败, 片源搜索失败, 播放地址解析失败, 没有可用的片源, 没有可搜索的片名).
 * ok true with empty items is a valid empty list. Per kind: DoubanList, Recent, Category: items and
 * hasMore; Classes: classes; Detail: item; Search: items; Match: status, item (AUTO) and
 * candidates; Alternates: items, a copy per site group, in group order; Resolve: url; Ping:
 * times, each site's answer in ms (-1: none within 8 s), in Vod.sources() order.
 */
data class VodResult(
    val ok: Boolean,
    val error: String = "",
    val items: List<VodItem> = emptyList(),
    val hasMore: Boolean = false,
    val item: VodItem? = null,
    val status: MatchStatus = MatchStatus.NONE,
    val candidates: List<VodItem> = emptyList(),
    val url: String = "",
    val classes: List<VodClass> = emptyList(),
    val times: List<Int> = emptyList(),
)

// source: the site whose ids the answer's items take, not always the url's own: the site asked for a
// detail, else the first of the url's mirror group (idSource)
internal class PlanEntry(val url: String, val source: VodSource?)

// budgetMs: the whole request; tryMs: one address before the group's next
internal class Plan(
    val error: String,
    val groups: List<List<PlanEntry>>,
    val rules: List<DomainRule> = emptyList(),
    val names: Map<String, String> = emptyMap(),
    val keyword: String = "",
    val budgetMs: Int = 20000,
    val tryMs: Int = 6000,
)

// One address's valid answer, parsed; ms: from its start to its answer (一键测速)
internal data class Answer(
    val page: VodPage = VodPage(false, emptyList(), 1, 1, 0, emptyList()),
    val douban: DoubanPage = DoubanPage(emptyList(), false),
    val url: String = "",
    val ms: Int = 0,
)

internal object VodNet {
    // Groups of mirror sites: enabled sources with the same group name together, in the order they
    // first appear; a source with no group name is a group of its own
    fun groups(sources: List<VodSource>): List<List<VodSource>> {
        val out = ArrayList<MutableList<VodSource>>()
        val at = HashMap<String, Int>()
        for (s in sources) {
            if (!s.enabled) continue
            if (s.group == "") {
                out.add(mutableListOf(s))
                continue
            }
            val i = at[s.group]
            if (i != null) {
                out[i].add(s)
            } else {
                at[s.group] = out.size
                out.add(mutableListOf(s))
            }
        }
        return out
    }

    // The source a site's items are named after: the first enabled source of its mirror group, as
    // mirrors share item ids. So a title keeps one id, which history and the match map are keyed
    // by, whichever mirror answered.
    fun idSource(sources: List<VodSource>, s: VodSource): VodSource {
        if (s.group == "") return s
        return sources.firstOrNull { it.enabled && it.group == s.group } ?: s
    }

    // Where a site item's detail is asked: its own source, then the enabled mirrors of its group;
    // none when the source is no longer in sources.json
    fun detailOrder(sources: List<VodSource>, sourceId: String): List<VodSource> {
        val own = sources.lastOrNull { it.id == sourceId } ?: return emptyList()
        if (own.group == "") return listOf(own)
        return listOf(own) + sources.filter { it.enabled && it.group == own.group && it.id != own.id }
    }

    // cfg: the parsed sources.json; set: the 设置 tab's settings, whose site switches apply as
    // sources.json's enabled would
    fun plan(req: VodRequest, cfg: JSONObject?, set: UserSettings): Plan {
        if (req is VodRequest.DoubanList) {
            val url = Douban.url(req.dbKind, req.tag, req.sort, req.page)
            return Plan("", listOf(listOf(PlanEntry(url, null))), budgetMs = 10000, tryMs = 10000)
        }
        if (req is VodRequest.Resolve) {
            return Plan("", listOf(listOf(PlanEntry(req.url, null))), budgetMs = 8000, tryMs = 8000)
        }

        val sources = VodStore.sites(set, Vod.sources(cfg))
        val rules = Vod.rules(cfg)
        val names = HashMap<String, String>()
        for (s in sources) names[s.id] = s.name
        var error = ""
        var keyword = ""
        var budgetMs = 20000
        var tryMs = 6000
        val planned = ArrayList<List<PlanEntry>>()
        when (req) {
            is VodRequest.Recent -> {
                planned.add(sources.filter { it.enabled }.map { PlanEntry(Vod.recentUrl(it.url, req.hours, req.page), idSource(sources, it)) })
            }
            is VodRequest.Classes, is VodRequest.Category -> {
                // Class ids are a site group's own (红牛's 46 is not 短剧): only the first group is asked,
                // whose numbering LG's fallback table matches. Another group's list under the label
                // would be wrong.
                val group = ArrayList<PlanEntry>()
                val all = groups(sources)
                if (all.isNotEmpty()) {
                    val first = all[0]
                    for (s in first) {
                        val url = if (req is VodRequest.Category) Vod.categoryUrl(s.url, req.typeId, req.page) else Vod.classesUrl(s.url)
                        group.add(PlanEntry(url, first[0])) // first[0] = idSource(sources, s)
                    }
                }
                planned.add(group)
            }
            is VodRequest.Detail -> {
                val order = detailOrder(sources, req.sourceId)
                planned.add(order.map { PlanEntry(Vod.detailUrl(it.url, req.vodId), order[0]) })
            }
            is VodRequest.Search, is VodRequest.Match, is VodRequest.Alternates -> {
                keyword = when (req) {
                    is VodRequest.Search -> req.keyword
                    is VodRequest.Match -> VodMatch.extractSearchTitle(req.title)
                    else -> VodMatch.extractSearchTitle((req as VodRequest.Alternates).title)
                }
                if (keyword == "") error = "没有可搜索的片名"
                // Alternates: not the group of the site the item playing is named after, which may be
                // switched off since, or a mirror that is not its group's first (detailOrder)
                val own = if (req is VodRequest.Alternates) detailOrder(sources, req.sourceId).map { it.id }.toSet() else emptySet<String>()
                for (g in groups(sources)) {
                    if (g[0].id in own) continue
                    planned.add(g.map { PlanEntry(Vod.searchUrl(it.url, keyword), g[0]) }) // g[0] = idSource(sources, it)
                }
                budgetMs = 8000
                tryMs = 5000
            }
            is VodRequest.Ping -> {
                // LG's pingSource: every site, on or off, a group of its own, its class tree asked once
                for (s in sources) planned.add(listOf(PlanEntry(Vod.classesUrl(s.url), s)))
                budgetMs = 8000
                tryMs = 8000
            }
            else -> {}
        }
        if (error == "" && (planned.isEmpty() || planned[0].isEmpty())) error = "没有可用的片源"
        return Plan(error, planned, rules, names, keyword, budgetMs, tryMs)
    }

    // One address's answer (null: failed or not 2xx), parsed, when it is valid for the request
    fun accept(req: VodRequest, body: String?, source: VodSource?, rules: List<DomainRule>): Answer? {
        if (body == null) return null
        // A share page is HTML: valid when it names a stream
        if (req is VodRequest.Resolve) {
            val stream = VodPlay.shareStream(body, req.url)
            return if (stream == "") null else Answer(url = stream)
        }
        // An HTML error page is not valid: the group's next address is asked
        if (!body.trim().startsWith("{")) return null
        if (req is VodRequest.DoubanList) {
            val data = parseObject(body) ?: return null
            if (data.opt("subjects") !is JSONArray) return null
            return Answer(douban = Douban.parse(body, req.dbKind))
        }
        val res = Vod.parseResponse(body, source, rules)
        if (!res.ok) return null
        if (req is VodRequest.Detail && res.items.isEmpty()) return null
        if (req is VodRequest.Classes && res.classes.isEmpty()) return null // no tree: the next site may have one
        return Answer(page = res)
    }

    // answers: one per group of the plan, null where no address gave a valid answer
    fun finish(req: VodRequest, plan: Plan, answers: List<Answer?>): VodResult {
        if (plan.error != "") return VodResult(ok = false, error = plan.error)
        if (req is VodRequest.Ping) {
            // Each site's time, its answer's ms; -1 (不可达) for none valid within 8 s
            return VodResult(ok = true, times = answers.map { it?.ms ?: -1 })
        }
        val got = answers.filterNotNull()
        if (got.isEmpty()) return VodResult(ok = false, error = failText(req))
        val a = got[0]
        return when (req) {
            is VodRequest.DoubanList -> VodResult(ok = true, items = a.douban.items, hasMore = a.douban.hasMore)
            is VodRequest.Recent -> VodResult(ok = true, items = a.page.items, hasMore = a.page.page < a.page.pageCount)
            is VodRequest.Category -> VodResult(ok = true, items = cardItems(a.page.items), hasMore = a.page.page < a.page.pageCount)
            is VodRequest.Classes -> VodResult(ok = true, classes = a.page.classes)
            is VodRequest.Detail -> VodResult(ok = true, item = named(a.page.items[0], plan.names))
            is VodRequest.Resolve -> VodResult(ok = true, url = a.url)
            is VodRequest.Search -> VodResult(ok = true, items = merged(got, plan))
            is VodRequest.Alternates -> {
                // Each group's first item of the same title (normalizeTitle) and year when both have
                // one (above 1900, as scoreCandidate's) with a line, which always has an episode
                // (Vod.parsePlayUrls); not merged: Vod.mergeSearch keeps one copy of a title, the
                // first group's
                val title = VodMatch.normalizeTitle(req.title)
                val year = int(req.year)
                val copies = got.mapNotNull { answer ->
                    answer.page.items.firstOrNull {
                        val itYear = int(it.year)
                        val sameYear = year <= 1900 || itYear <= 1900 || itYear == year
                        it.lines.isNotEmpty() && sameYear && VodMatch.normalizeTitle(it.title) == title
                    }
                }
                VodResult(ok = true, items = copies.map { named(it, plan.names) })
            }
            is VodRequest.Match -> {
                val doubanId = if (req.extId.startsWith("douban:")) req.extId.substring(7) else ""
                val ranked = VodMatch.rankCandidates(ListItem(req.title, "", req.mediaType, doubanId), merged(got, plan))
                val d = VodMatch.decide(ranked)
                VodResult(ok = true, status = d.status, item = d.item, candidates = d.candidates)
            }
            else -> VodResult(ok = false, error = plan.error)
        }
    }

    // The session cache key of a list request (Douban lists by their address) or of the class tree;
    // "" when not cached
    fun cacheKey(req: VodRequest): String = when (req) {
        is VodRequest.DoubanList -> Douban.url(req.dbKind, req.tag, req.sort, req.page)
        is VodRequest.Recent -> "recent h=${req.hours} pg=${req.page}"
        is VodRequest.Category -> "category t=${req.typeId} pg=${req.page}"
        is VodRequest.Classes -> "classes"
        else -> ""
    }

    private fun failText(req: VodRequest): String = when (req) {
        is VodRequest.DoubanList -> "豆瓣加载失败"
        is VodRequest.Recent, is VodRequest.Category -> "片源加载失败"
        is VodRequest.Classes -> "分类加载失败"
        is VodRequest.Detail -> "详情加载失败"
        is VodRequest.Search -> "搜索失败"
        is VodRequest.Match, is VodRequest.Alternates -> "片源搜索失败"
        is VodRequest.Resolve -> "播放地址解析失败"
        else -> ""
    }

    // Every group's items merged (Vod.mergeSearch), each named after its site
    private fun merged(got: List<Answer>, plan: Plan): List<VodItem> =
        Vod.mergeSearch(got.map { it.page.items }, plan.keyword).map { named(it, plan.names) }

    // A class's list items with only what a card and opening one (always a detail request) use, as LG
    // slims list responses: a 短剧 page with every episode address is ~300 KB, and the pages paged
    // through stay in the session cache and the grid
    private fun cardItems(items: List<VodItem>): List<VodItem> = items.map {
        VodItem(id = it.id, vodId = it.vodId, sourceId = it.sourceId, title = it.title, pic = it.pic, remarks = it.remarks, score = it.score)
    }

    // The item with its source's name (for the picker)
    private fun named(item: VodItem, names: Map<String, String>): VodItem = item.copy(sourceName = names[item.sourceId] ?: "")
}
