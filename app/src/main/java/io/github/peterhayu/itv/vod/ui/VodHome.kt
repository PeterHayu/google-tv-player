package io.github.peterhayu.itv.vod.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.github.peterhayu.itv.Keys
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import io.github.peterhayu.itv.vod.Card
import io.github.peterhayu.itv.vod.Douban
import io.github.peterhayu.itv.vod.HistoryRecord
import io.github.peterhayu.itv.vod.HomeRow
import io.github.peterhayu.itv.vod.UserSettings
import io.github.peterhayu.itv.vod.Vod
import io.github.peterhayu.itv.vod.VodItem
import io.github.peterhayu.itv.vod.VodRequest
import io.github.peterhayu.itv.vod.VodResult
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodTask
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Ported from components/vod/VodHome.brs + .xml: the 首页 tab, a banner above rows of poster cards.
// Each chart row loads on its own: 正在加载… until its answer, then its cards and a 查看更多 card that
// enters the row's tab, or 加载失败 / 暂无内容, which reloads the row on OK. A Douban chart that fails
// or is empty loads its site class instead (LG's rule); with 设置's 豆瓣榜单 off the rows ask their site
// classes at once. The rows 设置 hides are left out; the rows are built again when the tab shows after
// what they depend on changed. The banner shows slides from 热播剧集 and 热播电影 as they load. The
// focus is on the banner or on the rows (zone); the banner shows only in its zone, and the rows have
// the whole height while they have the focus.
class VodHome(private val shell: Shell) : Screen {
    // A row shown: its definition, how far its loading got and the cards it shows
    private class Line(val def: HomeRow) {
        var state = "loading" // "loading", "site" (its site class, Douban having failed), "ok", "failed"
        var items: List<VodItem> = emptyList() // what the cards stand for (查看更多 aside)
        var cards by mutableStateOf(listOf(LOADING))
        var focus by mutableIntStateOf(0) // the card focused in this row
        var first by mutableIntStateOf(0) // the first card in view: seven whole cards a row
        var want = 0 // the request awaited
        var job: Job? = null

        // New cards in place, so the other rows and the focus stay where they are
        fun putCards(c: List<Card>) {
            cards = c
            if (focus > c.size - 1) focus = maxOf(c.size - 1, 0)
            first = VodView.chipFirst(first, focus, 7)
        }

        fun moveTo(i: Int) {
            focus = i
            first = VodView.chipFirst(first, i, 7)
        }
    }

    private val rows = mutableStateListOf<Line>() // in the order shown
    private var historyDef: HomeRow? = null // 继续观看, unless 设置 hides it
    private var look: Any? = null // what of 设置 the rows were built for
    private var started = false // the rows started loading
    private var history: List<HistoryRecord>? = null // the records 继续观看 shows
    private var seq = 0
    private var active = false
    private var paused by mutableStateOf(false) // an overlay in front, or the app in the background
    private var noSites by mutableStateOf(false)
    private var zone by mutableStateOf("rows") // "rows" or "banner"
    private var rowAt by mutableIntStateOf(0) // the row focused
    private var rowTop by mutableIntStateOf(0) // the first row in view: two, or one under the banner
    private var slides by mutableStateOf<List<VodItem>>(emptyList())
    private var slide by mutableIntStateOf(0) // the slide shown
    private var bannerPic by mutableStateOf("")
    private var retried = false // the slide's poster was tried at the other size
    private var turnJob: Job? = null // the banner turning by itself
    private var sawMenu = false // the menu above had the focus

    // Every time the tab shows, 设置 is read: the rows are built again when what they depend on
    // changed. The first time after that every chart row starts loading; every time 继续观看 is read
    // again and the focus goes to the banner when it has slides (LG's default).
    override fun onEnter(arg: Any?) {
        active = true
        paused = false
        sawMenu = false
        noSites = Vod.sources().isEmpty()
        if (noSites) return
        val set = VodStore.settings()
        if (lookOf(set) != look) build(set)
        showHistory()
        if (!started) {
            started = true
            for (line in rows.toList()) {
                val req = line.def.req ?: continue
                load(line, req)
            }
        }
        if (slides.isNotEmpty()) zone = "banner"
        enterZone(zone)
    }

    override fun onLeave() {
        active = false
        showFocus()
    }

    override fun onPause() {
        paused = true
        showFocus()
    }

    // Back from an overlay (a detail page, the player): 继续观看 shows the new history, the focus
    // where it was
    override fun onResume() {
        paused = false
        if (noSites) return
        showHistory()
        enterZone(zone)
    }

    // The rows for settings set, each 正在加载… until it loads; no slides yet
    private fun build(set: UserSettings) {
        look = lookOf(set)
        for (line in rows) line.job?.cancel()
        rows.clear()
        historyDef = null
        for (def in VodView.homeRows(set)) {
            if (def.id == "history") {
                historyDef = def
            } else {
                rows.add(Line(def))
            }
        }
        started = false
        history = null
        slides = emptyList()
        slide = 0
        if (zone == "banner") zone = "rows" // no slides now
        rowAt = 0
        rowTop = 0
    }

    // What of 设置 the rows depend on: 豆瓣榜单, the rows hidden and the site switches (最新更新 and the
    // site classes list the sites that are on)
    private fun lookOf(set: UserSettings): Any = Triple(set.rank, set.hide, set.site)

    // The 继续观看 row first, from the saved history; no row when there is none or 设置 hides it
    private fun showHistory() {
        val def = historyDef ?: return
        val records = VodStore.history()
        if (records == history) return
        history = records
        val items = VodView.historyItems(records)
        val shown = rows.isNotEmpty() && rows[0].def.id == "history"
        if (items.isEmpty()) {
            if (shown) {
                rows.removeAt(0)
                // The focus keeps its place, as a RowList's does, on a row still there
                rowAt = rowAt.coerceAtMost(maxOf(rows.size - 1, 0))
                rowTop = VodView.chipFirst(rowTop, rowAt, 2)
            }
            return
        }
        val line = Line(def)
        line.state = "ok"
        line.items = items
        line.putCards(VodView.cards(items))
        if (shown) {
            rows[0] = line
        } else {
            rows.add(0, line)
        }
    }

    // Row line's request req (its own, or its site class after Douban failed); an answer to an
    // earlier request of the row is dropped
    private fun load(line: Line, req: VodRequest) {
        seq += 1
        val mine = seq
        line.want = mine
        line.job = shell.scope.launch {
            val res = VodTask.request(req)
            if (line.want == mine) take(line, res)
        }
    }

    private fun take(line: Line, res: VodResult) {
        val site = line.def.site
        if (res.ok && res.items.isNotEmpty()) {
            line.state = "ok"
            line.items = res.items
            // Every row loaded here has a tab (继续观看 is read in showHistory)
            line.putCards(VodView.cards(res.items) + Card("查看更多", line.def.title, ""))
            if (line.def.id == "drama" || line.def.id == "movie") setSlides()
        } else if (line.state == "loading" && line.def.req is VodRequest.DoubanList && site != null) {
            // LG's rule: a chart that failed or is empty, the site's own list of the row's class instead
            line.state = "site"
            load(line, site)
        } else {
            line.state = "failed"
            line.items = emptyList()
            line.putCards(listOf(Card(if (res.ok) "暂无内容" else "加载失败", "按 OK 重试", "")))
        }
    }

    // OK on card i of a row: open it, enter the row's tab (查看更多) or load a failed row again
    private fun select(line: Line, i: Int) {
        if (line.state == "ok") {
            val item = line.items.getOrNull(i)
            if (item != null) VodOpen.open(shell, item) else shell.openTab(line.def.tab)
        } else if (line.state == "failed") {
            val req = line.def.req ?: return
            line.state = "loading"
            line.putCards(listOf(LOADING))
            load(line, req)
        }
    }

    // The rows leave Up on their first row: the banner, when it has slides. On the banner Left and
    // Right change the slide (wrapping, a full 8 s on it), OK opens it, Down goes to the rows.
    override fun onKey(key: String): Boolean {
        if (noSites) return false
        if (zone == "rows") return rowsKey(key)
        val n = slides.size
        if (n == 0) return false
        when (key) {
            Keys.LEFT, Keys.RIGHT -> {
                slide = if (key == Keys.RIGHT) (slide + 1) % n else (slide + n - 1) % n
                showSlide()
                if (turnJob != null) startTurn()
                return true
            }
            Keys.OK -> {
                VodOpen.open(shell, slides[slide])
                return true
            }
            Keys.DOWN -> {
                enterZone("rows")
                return true
            }
        }
        return false // Up and Back go to the menu
    }

    private fun rowsKey(key: String): Boolean {
        val line = rows.getOrNull(rowAt)
        when (key) {
            Keys.UP -> {
                if (rowAt > 0) {
                    moveRow(rowAt - 1)
                    return true
                }
                if (slides.isNotEmpty()) {
                    enterZone("banner")
                    return true
                }
                return false // Up with no banner goes to the menu
            }
            Keys.DOWN -> {
                if (rowAt < rows.size - 1) moveRow(rowAt + 1)
                return true
            }
            Keys.LEFT -> {
                if (line != null && line.focus > 0) line.moveTo(line.focus - 1)
                return true
            }
            Keys.RIGHT -> {
                if (line != null && line.focus < line.cards.size - 1) line.moveTo(line.focus + 1)
                return true
            }
            Keys.OK -> {
                if (line != null) select(line, line.focus)
                return true
            }
        }
        return false // Back goes to the menu
    }

    private fun moveRow(r: Int) {
        rowAt = r
        rowTop = VodView.chipFirst(rowTop, r, 2)
    }

    // The banner and the rows below it, or the rows alone at the top
    private fun enterZone(z: String) {
        zone = z
        if (z == "banner") {
            // The first row under the banner: Down goes to it
            rowAt = 0
            rowTop = 0
        }
        showFocus()
    }

    // The focus back from the menu above: the banner when it has slides (LG's default); else the
    // zone it was in
    private fun fromMenu() {
        if (noSites) return
        if (slides.isNotEmpty()) zone = "banner"
        enterZone(zone)
    }

    // The banner turns every 8 s while it shows and the focus is on it or on the menu above it,
    // never with a row or an overlay in front
    private fun showFocus() {
        val turn = active && !paused && zone == "banner" && slides.size > 1
        if (turn == (turnJob != null)) return
        if (turn) {
            startTurn()
        } else {
            turnJob?.cancel()
            turnJob = null
        }
    }

    private fun startTurn() {
        turnJob?.cancel()
        turnJob = shell.scope.launch {
            while (true) {
                delay(8000)
                onTurn()
            }
        }
    }

    private fun onTurn() {
        if (slides.isEmpty()) return
        slide = (slide + 1) % slides.size
        showSlide()
    }

    // The slides from the two rows' items, taken as they load (no request of their own)
    private fun setSlides() {
        val drama = rows.firstOrNull { it.def.id == "drama" }?.items ?: emptyList()
        val movie = rows.firstOrNull { it.def.id == "movie" }?.items ?: emptyList()
        slides = VodView.slides(drama, movie)
        if (slide >= slides.size) slide = 0
        showSlide()
        showFocus()
    }

    private fun showSlide() {
        val item = slides.getOrNull(slide) ?: return
        retried = false
        bannerPic = VodView.card(item).pic // a Douban item's larger cover (m_ratio_poster)
    }

    // A Douban cover that fails at one size may load at the other (as VodCard): the other size, once
    private fun posterFailed(pic: String) {
        if (retried || pic != bannerPic) return
        val other = VodView.otherCover(pic)
        if (other == "") return
        retried = true
        bannerPic = other
    }

    private fun coverRequest(context: Context, url: String): ImageRequest =
        ImageRequest.Builder(context)
            .data(url)
            .apply { Douban.imageHeaders(url).forEach { (k, v) -> addHeader(k, v) } }
            .build()

    @Composable
    override fun Content() {
        val menu = shell.menuFocus
        LaunchedEffect(menu) {
            if (menu) {
                sawMenu = true
            } else if (sawMenu) {
                sawMenu = false
                fromMenu()
            }
        }
        val focused = !menu && !paused
        Box(Modifier.fillMaxSize()) {
            if (noSites) {
                Box(Modifier.offset(96.px, 24.px).size(1728.px, 810.px), contentAlignment = Alignment.Center) {
                    Label("未配置资源站", 40, GREY)
                }
            } else {
                val banner = zone == "banner"
                val listState = rememberLazyListState(rowTop)
                LaunchedEffect(rowTop, rows.size) { listState.scrollToItem(rowTop) }
                // Two rows of 452 px, 24 apart; one, one row lower, while the banner shows
                LazyColumn(
                    modifier = Modifier.offset(96.px, (if (banner) 500 else 24).px)
                        .size(1728.px, (if (banner) 452 else 928).px),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(24.px),
                    userScrollEnabled = false,
                ) {
                    itemsIndexed(rows) { r, line -> RowView(line, focused && !banner && r == rowAt) }
                }
                if (banner) Banner(focused)
            }
        }
    }

    // A row: its title, then its cards, seven whole ones in view
    @Composable
    private fun RowView(line: Line, focused: Boolean) {
        Box(Modifier.size(1728.px, 452.px)) {
            Box(Modifier.offset(6.px, 12.px).size(1716.px, 50.px), contentAlignment = Alignment.CenterStart) {
                Label(line.def.title, 36, Color.White)
            }
            // Keyed: a slot the column gives another row must not keep this row's scroll
            key(line) {
                val state = rememberLazyListState(line.first)
                LaunchedEffect(line.first) { state.scrollToItem(line.first) }
                LazyRow(
                    modifier = Modifier.offset(0.px, 62.px).size(1728.px, 390.px),
                    state = state,
                    horizontalArrangement = Arrangement.spacedBy(40.px),
                    userScrollEnabled = false,
                ) {
                    itemsIndexed(line.cards) { i, card -> VodCard(card, focused && i == line.focus, 212, 390) }
                }
            }
        }
    }

    // The banner, one row high: the slide's title, what it has, 立即播放 (blue while the banner has
    // the focus) and a dot per slide; its poster at the right
    @Composable
    private fun Banner(focused: Boolean) {
        val context = LocalContext.current
        val item = slides.getOrNull(slide)
        Box(Modifier.offset(96.px, 24.px).size(1728.px, 452.px).background(BANNER_BG)) {
            val pic = bannerPic
            if (pic != "") {
                val request = remember(pic) { coverRequest(context, pic) }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    modifier = Modifier.offset(1428.px, 1.px).size(300.px, 450.px),
                    contentScale = ContentScale.Crop,
                    onError = { posterFailed(pic) },
                )
            }
            if (item != null) {
                Box(Modifier.offset(64.px, 70.px).size(1300.px, 100.px), contentAlignment = Alignment.CenterStart) {
                    Label(item.title, 64, Color.White)
                }
                Box(Modifier.offset(64.px, 180.px).size(1300.px, 50.px), contentAlignment = Alignment.CenterStart) {
                    Label(VodView.slideMeta(item), 34, GREY)
                }
            }
            Box(
                Modifier.offset(64.px, 270.px).size(260.px, 80.px).background(if (focused) BLUE else PLAY_BG),
                contentAlignment = Alignment.Center,
            ) {
                Label("立即播放", 36, Color.White)
            }
            for (i in 0 until minOf(slides.size, 7)) {
                Box(
                    Modifier.offset((64 + i * 28).px, 400.px)
                        .size(14.px, 14.px)
                        .background(if (i == slide) Color.White else DOT)
                )
            }
        }
    }

    // One line of text, as a Roku Label: no wrap, cut with an ellipsis
    @Composable
    private fun Label(text: String, sizePx: Int, color: Color) {
        BasicText(
            text = text,
            style = TextStyle(color = color, fontSize = sizePx.pxSp),
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
            maxLines = 1,
        )
    }

    private companion object {
        val LOADING = Card("正在加载…", "", "")
        val BLUE = Color(0xFF2E7DF6)
        val GREY = Color(0xFFAAAAAA)
        val BANNER_BG = Color(0xFF1E1E1E)
        val PLAY_BG = Color(0xFF3A3A3A)
        val DOT = Color(0xFF555555)
    }
}
