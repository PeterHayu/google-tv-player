package io.github.peterhayu.itv.vod

import kotlin.math.floor

// Ported from source/VodView.brs: the pure parts of the screens (cards, home rows, chips, paging,
// the picker, the detail page, 搜索's keys and 设置's rows). Chinese text is never cut here: the
// screens clip it (fixed width, maxLines).

/**
 * A 首页 row. id: history | drama | movie | variety | anime | recent (the ids 设置 hides). req: its
 * request (null for 继续观看, read from VodStore.history()). site: its site class, which a Douban list
 * that fails or is empty falls back to (LG's), null for the other rows. tab: the menu tab its
 * 查看更多 card enters (LG's targetTab), "" for none.
 */
data class HomeRow(val id: String, val title: String, val req: VodRequest?, val site: VodRequest.Category?, val tab: String)

/**
 * A poster card's text. line2: the score when there is one, else the remarks. pic "": a card that
 * stands for a message shows its title inside the poster box. sec, dur (seconds): a 历史 card's
 * progress bar (progress(sec, dur)), shown when dur > 0.
 */
data class Card(val title: String, val line2: String, val pic: String, val sec: Int = 0, val dur: Int = 0)

/** A VodKind chip. group: "sort" | "tag". */
data class Chip(val group: String, val value: String, val label: String)

/** A VodKind's choice: sort (a Douban sort value or "resource" for 资源站) and tag (a Douban tag or a class id). */
data class Chosen(val sort: String, val tag: String)

/** What the play button starts: lineId "" when there is nothing to play (label says so); episodeIndex from 1; sec in seconds. */
data class PlayStart(val label: String, val lineId: String, val episodeIndex: Int, val sec: Int)

/** A 设置 row. id: site (at: its index in Vod.sources()) | ping | rank | next | intro | outro | row (key: the 首页 row id) | key | version. */
data class SettingsRow(val id: String, val text: String, val at: Int = -1, val key: String = "")

data class SettingsSection(val title: String, val rows: List<SettingsRow>)

object VodView {
    /** A Douban list request. */
    fun doubanRequest(kind: String, tag: String, sort: String, page: Int): VodRequest =
        VodRequest.DoubanList(kind, tag, sort, page)

    /**
     * A kind's chart, Douban's 近期热门 of its first tag, page 1: 首页's row and 搜索's hot titles ask
     * the same list, so the second is answered from the session cache.
     */
    fun chartRequest(kind: String): VodRequest =
        doubanRequest(kind, Douban.tags(kind)[0], Douban.sorts()[0].value, 1)

    /**
     * The rows of 首页 in order, those 设置 hides left out. The chart rows ask Douban, or with 豆瓣榜单
     * off their site class (LG's fallbackTypeId: 电视剧 13, 电影 6, 综艺 25, 动漫 30).
     */
    fun homeRows(set: UserSettings): List<HomeRow> {
        val rows = ArrayList<HomeRow>()
        rows.add(HomeRow("history", "继续观看", null, null, ""))
        val charts = listOf(
            Triple("drama", "热播剧集", "13"),
            Triple("movie", "热播电影", "6"),
            Triple("variety", "热播综艺", "25"),
            Triple("anime", "热播动漫", "30"),
        )
        for ((kind, title, typeId) in charts) {
            val site = VodRequest.Category(typeId, 1)
            rows.add(HomeRow(kind, title, if (set.rank) chartRequest(kind) else site, site, kind))
        }
        rows.add(HomeRow("recent", "最新更新", VodRequest.Recent(24, 1), null, "movie"))
        return rows.filter { VodStore.rowShown(set, it.id) }
    }

    /**
     * The slides of 首页's banner: the first four items of 热播剧集 (drama) and of 热播电影 (movie)
     * interleaved, drama0, movie0, drama1, …, 7 at most (LG's fetchFeatured); none while neither has loaded.
     */
    fun slides(drama: List<VodItem>, movie: List<VodItem>): List<VodItem> {
        val out = ArrayList<VodItem>()
        for (i in 0..3) {
            if (i < drama.size) out.add(drama[i])
            if (i < movie.size && out.size < 7) out.add(movie[i])
        }
        return out
    }

    /** A banner slide's line under its title: what the item has of score, year and remarks. */
    fun slideMeta(item: VodItem): String {
        val scoreText = if (item.score > 0) score(item.score) + "分" else ""
        return join(listOf(scoreText, item.year, item.remarks), " · ")
    }

    /** A poster card; a Douban item's cover at the larger size (29 of 30 answered at m_ratio_poster, 15 at s_ratio_poster). */
    fun card(item: VodItem): Card {
        val line2 = if (item.score > 0) score(item.score) + "分" else item.remarks
        val pic = if (item.extId != "") Douban.cover(item.pic, "m_ratio_poster") else item.pic
        return Card(item.title, line2, pic)
    }

    fun cards(items: List<VodItem>): List<Card> = items.map { card(it) }

    /** 8.5 -> "8.5", 9 -> "9.0". */
    fun score(score: Double): String {
        val n = floor(score * 10 + 0.5).toInt()
        return "${n / 10}.${n % 10}"
    }

    /** The 继续观看 items from the history records, each a site item (id = media, remarks = the episode label). */
    fun historyItems(records: List<HistoryRecord>): List<VodItem> = records.map {
        VodItem(id = it.media, sourceId = it.source, vodId = it.vod, title = it.title, pic = it.pic, remarks = it.label)
    }

    /** The 我的收藏 items from the favourite records, each a site item. */
    fun favItems(records: List<FavRecord>): List<VodItem> = records.map {
        VodItem(id = it.source + "|" + it.vod, sourceId = it.source, vodId = it.vod, title = it.title, pic = it.pic)
    }

    /** The cards of the 历史 grid, newest first: the episode label as line2, the position and duration for the progress bar. */
    fun historyCards(records: List<HistoryRecord>): List<Card> = records.map {
        Card(it.title, it.label, it.pic, it.sec, it.dur)
    }

    /** The watched part of an episode for a progress bar, 0 to 1; 0 when its length is unknown. */
    fun progress(sec: Int, dur: Int): Float {
        if (dur <= 0) return 0f
        if (sec >= dur) return 1f
        return sec.toFloat() / dur
    }

    /**
     * The same Douban cover at the other size, for a card whose poster failed; "" for other
     * addresses. When that fails too: VodTask.sitePoster(title).
     */
    fun otherCover(url: String): String {
        var other = ""
        if (url.contains("/m_ratio_poster/")) other = Douban.cover(url, "s_ratio_poster")
        if (url.contains("/s_ratio_poster/")) other = Douban.cover(url, "m_ratio_poster")
        return if (other == url) "" else other
    }

    /**
     * The chips of a VodKind. 电影 电视剧 综艺 动漫: the Douban sorts and 资源站 (sort "resource", LG's
     * RESOURCE_RANK), then the tags of the sort chosen: the kind's Douban tags (the first stands for
     * the whole kind and shows as 全部) or, on 资源站, the site's sub-categories (Vod.subCats; none
     * until they are known). 短剧 (short) and 体育 (sports) have only their sub-categories; so does
     * every kind with 设置's 豆瓣榜单 off (rank false, LG's rule).
     */
    fun chips(kind: String, sort: String, subcats: List<SubCat>, rank: Boolean): List<Chip> {
        val out = ArrayList<Chip>()
        val siteOnly = kind == "short" || kind == "sports" || !rank
        if (!siteOnly) {
            for (s in Douban.sorts()) out.add(Chip("sort", s.value, s.label))
            out.add(Chip("sort", "resource", "资源站"))
        }
        if (siteOnly || sort == "resource") {
            for (c in subcats) out.add(Chip("tag", c.id.toString(), c.name))
            return out
        }
        val tags = Douban.tags(kind)
        for (i in tags.indices) out.add(Chip("tag", tags[i], if (i == 0) "全部" else tags[i]))
        return out
    }

    /** The choice at start: the first of each group; with no sorts (短剧 体育), 资源站. */
    fun chipDefault(chips: List<Chip>): Chosen = Chosen(
        sort = chips.firstOrNull { it.group == "sort" }?.value ?: "resource",
        tag = chips.firstOrNull { it.group == "tag" }?.value ?: "",
    )

    /**
     * The choice after OK on chip i: chip i replaces the choice of its group. A sort that moves
     * between Douban and 资源站 clears the tag, as the tags change with it.
     */
    fun chipPick(chips: List<Chip>, chosen: Chosen, i: Int): Chosen {
        val c = chips[i]
        val out = if (c.group == "sort") chosen.copy(sort = c.value) else chosen.copy(tag = c.value)
        if ((out.sort == "resource") != (chosen.sort == "resource")) return out.copy(tag = "")
        return out
    }

    fun chipOn(chip: Chip, chosen: Chosen): Boolean =
        if (chip.group == "sort") chosen.sort == chip.value else chosen.tag == chip.value

    /** The first chip shown in a window of n chips so that chip focus is inside it. */
    fun chipFirst(first: Int, focus: Int, n: Int): Int {
        if (focus < first) return focus
        if (focus >= first + n) return focus - n + 1
        return first
    }

    /** The request of a VodKind's choice: the Douban list, or on 资源站 the site's list of the chosen sub-category. */
    fun kindRequest(kind: String, chosen: Chosen, page: Int): VodRequest {
        if (chosen.sort == "resource") return VodRequest.Category(chosen.tag, page)
        return doubanRequest(kind, chosen.tag, chosen.sort, page)
    }

    /** True when the next page should load: there is more, none is loading, and the focused item's row is within two rows of the last row. */
    fun needMore(focus: Int, count: Int, columns: Int, hasMore: Boolean, loading: Boolean): Boolean {
        if (!hasMore || loading || count == 0) return false
        return focus / columns >= (count - 1) / columns - 2
    }

    /**
     * The columns of an episode grid (1264 wide, 16 between its cells) sized to its longest label:
     * 10 of 112 while that fits (第1000集), fewer and wider for a date (20251022: 9 of 126), never
     * under 4 of 304, where a longer label is cut short. A cell is 1280 / columns - 16 wide. The
     * label's width is an estimate of the cell's 24 px font, Roku's: 24 a Chinese character, 18 a
     * capital letter (HD, BD1080P), 14 any other.
     */
    fun episodeCols(labels: List<String>): Int {
        var need = 0 // the widest label
        for (l in labels) {
            var w = 0
            for (c in l) w += if (c.code > 255) 24 else if (c in 'A'..'Z') 18 else 14
            if (w > need) need = w
        }
        return (1280 / (need + 8 + 16)).coerceIn(4, 10) // a cell: its label, 4 on either side, and its gap
    }

    /** The picker's rows: title, year, type and site name of each candidate. */
    fun pickerRows(candidates: List<VodItem>): List<String> =
        candidates.map { join(listOf(it.title, it.year, it.typeName, it.sourceName), "   ") }

    /** The detail page's meta line: year, area, type and remarks. */
    fun meta(item: VodItem): String = join(listOf(item.year, item.area, item.typeName, item.remarks), " / ")

    /**
     * What the play button starts for an item and its history record (VodStore.historyFind(item.id),
     * null: not watched): the saved line while the item still has it, else the first; label 播放 or
     * 继续播放 第N集, 暂无播放地址 when the item has no line.
     */
    fun playStart(item: VodItem, rec: HistoryRecord?): PlayStart {
        val lines = item.lines
        if (lines.isEmpty()) return PlayStart("暂无播放地址", "", 0, 0)
        var line = lines[0]
        if (rec != null) {
            for (l in lines) {
                if (l.id == rec.line) line = l
            }
        }
        val count = line.episodes.size
        val p = VodStore.resumePoint(rec, count)
        var ep = p.ep
        var sec = p.sec
        if (ep > count) {
            ep = count
            sec = 0
        }
        val label = if (rec != null) "继续播放 第${ep}集" else "播放"
        return PlayStart(label, line.id, ep, sec)
    }

    /**
     * 历史's OK: the detail loaded for a history item, under the record's ids (a mirror site may have
     * answered), to play where playStart says.
     */
    fun resumeItem(hist: VodItem, detail: VodItem): VodItem = detail.copy(id = hist.id, sourceId = hist.sourceId)

    /** The non-empty texts joined by sep. */
    fun join(values: List<String>, sep: String): String = values.filter { it != "" }.joinToString(sep)

    /** The keys of 搜索's key grid, 6 a row: page "abc" the letters, "123" the digits. */
    fun searchKeys(page: String): List<String> {
        if (page == "123") return listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "删除", "清空", "ABC", "搜索")
        return ('A'..'Z').map { it.toString() } + listOf("删除", "清空", "空格", "搜索", "123", "字母")
    }

    /**
     * The key an arrow moves to in a grid of count keys, cols a row (the last row may be short); -1
     * when the arrow leaves the grid. Down onto a short row stops on its last key.
     */
    fun gridMove(count: Int, cols: Int, at: Int, key: String): Int {
        when (key) {
            "left" -> {
                if (at % cols == 0) return -1
                return at - 1
            }
            "right" -> {
                if (at % cols == cols - 1 || at == count - 1) return -1
                return at + 1
            }
            "up" -> {
                if (at < cols) return -1
                return at - cols
            }
            "down" -> {
                if (at / cols == (count - 1) / cols) return -1
                if (at + cols > count - 1) return count - 1
                return at + cols
            }
        }
        return -1
    }

    /**
     * The titles 搜索's pinyin phrases continue from, each once: the recent searches, the watched
     * titles, then the titles of the lists loaded this session. Read it when the tab shows and after
     * a search is added to the recent ones.
     */
    fun knownTitles(): List<String> {
        val titles = VodStore.recent() + VodStore.history().map { it.title } + VodTask.listTitles()
        return titles.filter { it != "" }.distinct()
    }

    /** 搜索's 大家都在搜: the titles of two lists' items interleaved (a0, b0, a1, …), each once, 12 at most. */
    fun hotTitles(a: List<VodItem>, b: List<VodItem>): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            for (list in listOf(a, b)) {
                if (i < list.size && out.size < 12) {
                    val t = list[i].title
                    if (t != "" && seen.add(t)) out.add(t)
                }
            }
        }
        return out
    }

    /**
     * The 设置 tab's rows under their captions, from settings set. 资源列表: link, where sources.json
     * was downloaded from last ("" for none), and 重新下载 once there is one. 资源站: a row a site of sources
     * (Vod.sources()), on or off and its 一键测速 text (speeds: source id -> pingText or 测速中...,
     * none before a test), then 一键测速; the caption says when every site is switched off. 浏览与播放:
     * 豆瓣榜单, 自动连播下一集, 默认片头 and 默认片尾. 首页栏目: a row a 首页 row, shown or hidden. 诊断:
     * key, the last key that reached the tab ("" before any); version, the app's.
     */
    fun settingsSections(set: UserSettings, sources: List<VodSource>, speeds: Map<String, String>, key: String, version: String, link: String): List<SettingsSection> {
        val list = ArrayList<SettingsRow>()
        list.add(SettingsRow("link", "资源链接　" + (if (link == "") "未设置" else link)))
        if (link != "") list.add(SettingsRow("reload", "重新下载"))
        val sites = ArrayList<SettingsRow>()
        for (i in sources.indices) {
            val state = if (VodStore.siteOn(set, sources[i])) "已启用" else "已停用"
            sites.add(SettingsRow("site", join(listOf(sources[i].name, state, speeds[sources[i].id] ?: ""), "　"), at = i))
        }
        sites.add(SettingsRow("ping", "一键测速"))
        val caption = if (VodStore.sitesAllOff(set, sources)) "资源站（已全部停用，仍会使用全部资源站）" else "资源站"
        val play = listOf(
            SettingsRow("rank", "豆瓣榜单　" + (if (set.rank) "已开启" else "已关闭")),
            SettingsRow("next", "自动连播下一集　" + (if (set.next) "开启" else "关闭")),
            SettingsRow("intro", "默认片头　" + (if (set.intro > 0) "${set.intro} 秒" else "不跳过")),
            SettingsRow("outro", "默认片尾　" + (if (set.outro > 0) "${set.outro} 秒" else "不跳过")),
        )
        // Every row, as the defaults show them all
        val home = homeRows(UserSettings()).map {
            SettingsRow("row", it.title + "　" + (if (VodStore.rowShown(set, it.id)) "显示" else "隐藏"), key = it.id)
        }
        val diag = listOf(
            SettingsRow("key", "按键检测：" + (if (key == "") "等待按键" else key)),
            SettingsRow("version", "版本 $version"),
        )
        return listOf(
            SettingsSection("资源列表（按 OK 填写 sources.json 的链接，下载后自动重启）", list),
            SettingsSection(caption, sites),
            SettingsSection("浏览与播放（默认片头片尾：左右键调整，每次 15 秒）", play),
            SettingsSection("首页栏目（再次进入首页时生效）", home),
            SettingsSection("诊断", diag),
        )
    }

    /** A site's 一键测速 result: its time, or 不可达 for -1 (no valid answer within 8 s). */
    fun pingText(ms: Int): String = if (ms < 0) "不可达" else "$ms ms"
}
