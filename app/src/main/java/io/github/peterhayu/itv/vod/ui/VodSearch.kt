package io.github.peterhayu.itv.vod.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.github.peterhayu.itv.Key_Digit
import io.github.peterhayu.itv.Keys
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import io.github.peterhayu.itv.vod.Card
import io.github.peterhayu.itv.vod.Ime
import io.github.peterhayu.itv.vod.Vod
import io.github.peterhayu.itv.vod.VodItem
import io.github.peterhayu.itv.vod.VodRequest
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodTask
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The 搜索 tab, ported from components/vod/VodSearch.brs and VodSearch.xml of the Roku app (layout
// in 1920x1080 Roku pixels from below the menu, through .px / .pxSp). Letters build the pinyin
// being typed (py); a candidate picked joins the query, a list of confirmed characters, so no
// Chinese text is ever cut. The search runs on 搜索, and 0.6 s after the last confirmed character
// unless pinyin is being typed. The focus is on the keys, the candidates, the list at the right
// (the recent searches or the results: SIDE) or the hot titles (HOT).
// Constants, enums and helpers live inside the class: the other screens of this package are
// written at the same time and must not clash with them.
class VodSearch(private val shell: Shell) : Screen {
    private enum class Zone { KEYS, CANDS, SIDE, HOT }

    // With a query: the search's state
    private enum class Found { IDLE, SEARCHING, NONE, FAILED, RESULTS }

    // 大家都在搜: FAILED = none to show
    private enum class Hot { IDLE, LOADING, OK, FAILED }

    private companion object {
        const val SEARCH_DELAY_MS = 600L
        const val MAX_PINYIN = 10
        const val CANDS_PAGE = 8
        const val KEY_COLS = 6
        const val GRID_COLS = 4

        val QUERY_BG = Color(0xFF2A2A2A)
        val HINT_TEXT = Color(0xFF777777)
        val PINYIN_TEXT = Color(0xFF5C9DFF)
        val ARROW_TEXT = Color(0xFFAAAAAA)
        val CAND_HINT = Color(0xFF888888)
        val LIT = Color(0xFF2E7DF6)
        val KEY_BG = Color(0xFF333333)
        val ACTION_BG = Color(0xFF222222)
        val ACTION_TEXT = Color(0xFFBBBBBB)
        val GREY_TEXT = Color(0xFFAAAAAA)

        // Roku defaults: Label text, LabelList text, and dark text on the white focus bar
        val LABEL_TEXT = Color(0xFFDDDDDD)
        val ROW_TEXT = Color(0xFFDDDDDD)
        val FOCUSED_TEXT = Color(0xFF262626)

        fun isLetterKey(k: String) = k.length == 1 && k[0] in 'A'..'Z'

        fun isDigitKey(k: String) = k.length == 1 && k[0] in '0'..'9'
    }

    // sources.json is read once at start: with no site nothing can be searched
    private val noSites = Vod.sources().isEmpty()

    // What Content() draws
    private var zone by mutableStateOf(Zone.KEYS)
    private var keys by mutableStateOf(VodView.searchKeys("abc"))
    private var keyAt by mutableIntStateOf(0)
    private var py by mutableStateOf("") // lower case, at most 10 letters
    private var query by mutableStateOf(emptyList<String>()) // one entry per character; a Latin run, a digit or a recent search is one entry
    private var cands by mutableStateOf(emptyList<String>()) // Ime.lookup's candidates for py, shown 8 a page
    private var candPage by mutableIntStateOf(0)
    private var candAt by mutableIntStateOf(0) // the focused candidate on the page
    private var recent by mutableStateOf(emptyList<String>()) // the recent searches, newest first
    private var recentAt by mutableIntStateOf(0)
    private var hot by mutableStateOf(emptyList<String>()) // 大家都在搜's titles
    private var hotAt by mutableIntStateOf(0)
    private var hotState by mutableStateOf(Hot.IDLE)
    private var found by mutableStateOf(Found.IDLE)
    private var failText by mutableStateOf("")
    private var results by mutableStateOf(emptyList<VodItem>())
    private var cards by mutableStateOf(emptyList<Card>())
    private var gridAt by mutableIntStateOf(0)
    private var gridTop by mutableIntStateOf(0) // the grid's first row shown; two rows show
    private var covered by mutableStateOf(false) // an overlay (a result's detail, its wait box) has the focus

    private var page = "abc"
    private var started = false
    private var known = emptyList<String>() // VodView.knownTitles(): the titles pinyin phrases continue from
    private var hotRank = true // 设置's 豆瓣榜单 when the hot titles were asked
    private var hotRound = 0 // the hot titles' load awaited; an older one's answer is dropped
    private var hotJob: Job? = null
    private var seq = 0
    private var want = 0 // the search awaited, 0 for none
    private var searchJob: Job? = null
    private var debounceJob: Job? = null
    private var debounceHeld = false // the 0.6 s wait was running when the tab was left or covered

    // The first time the tab shows: the recent searches and the hot titles. Every time: the hot
    // titles again when they were dropped on leaving or 设置's 豆瓣榜单 changed since, and the titles
    // the pinyin phrases continue from, as history and lists may have grown. A title (去搜索 on the
    // not-found dialog) is searched at once, as a recent search is.
    override fun onEnter(arg: Any?) {
        covered = false
        if (!started) {
            started = true
            loadRecent()
            loadHot()
        } else if (hotState == Hot.LOADING || VodStore.settings().rank != hotRank) {
            loadHot()
        }
        known = VodView.knownTitles()
        resumeTimers()
        if (arg is String && arg != "") searchFor(arg)
        fixZone()
    }

    // Roku never fixed it: a hot-title list asked before the tab was left (and 豆瓣榜单 switched)
    // answered later and replaced the newer titles. Leaving drops the load; entering asks again.
    override fun onLeave() {
        covered = false
        holdTimers()
        hotJob?.cancel()
        hotJob = null
        hotRound += 1
    }

    override fun onPause() {
        covered = true
        holdTimers()
    }

    // Back from a result's detail: the focus is where it was, on that card
    override fun onResume() {
        covered = false
        resumeTimers()
        fixZone()
    }

    override fun onKey(key: String): Boolean {
        fixZone()
        val digit = Key_Digit(key)
        if (digit != "") {
            // A remote's digit, from any zone: the letters typed kept as they are (as 字母), then
            // the digit as on the 123 page; the candidates are gone and the list at the right is
            // gone or about to be
            commitLetters()
            pressKey(digit)
            zone = Zone.KEYS
            return true
        }
        return when (zone) {
            Zone.SIDE -> sideKey(key)
            Zone.HOT -> hotKey(key)
            Zone.CANDS -> candKey(key)
            Zone.KEYS -> gridKey(key)
        }
    }

    // The key grid: arrows move, OK presses; Up from the top row goes to the candidates, else to
    // the menu; Right from a row's last key goes to the list at the right (the hot titles when it
    // is the only one); Back goes to the menu
    private fun gridKey(key: String): Boolean {
        if (key == Keys.OK) {
            pressKey(keys[keyAt])
            return true
        }
        if (key != Keys.LEFT && key != Keys.RIGHT && key != Keys.UP && key != Keys.DOWN) return false
        val at = VodView.gridMove(keys.size, KEY_COLS, keyAt, key)
        if (at >= 0) {
            keyAt = at
        } else if (key == Keys.UP) {
            if (cands.isEmpty()) return false
            zone = Zone.CANDS
        } else if (key == Keys.RIGHT && sideShown) {
            zone = Zone.SIDE
        } else if (key == Keys.RIGHT && hotShown) {
            zone = Zone.HOT
        }
        return true
    }

    // The candidates: Left/Right move and turn the page at its ends, OK picks, Down or Back go
    // back to the keys, Up goes to the menu
    private fun candKey(key: String): Boolean {
        val first = candPage * CANDS_PAGE
        when (key) {
            Keys.LEFT -> {
                if (candAt > 0) {
                    candAt -= 1
                } else if (candPage > 0) {
                    candPage -= 1
                    candAt = CANDS_PAGE - 1
                }
            }
            Keys.RIGHT -> {
                if (candAt < CANDS_PAGE - 1 && first + candAt + 1 < cands.size) {
                    candAt += 1
                } else if (first + CANDS_PAGE < cands.size) {
                    candPage += 1
                    candAt = 0
                }
            }
            Keys.OK -> cands.getOrNull(first + candAt)?.let { pick(it) }
            Keys.DOWN, Keys.BACK -> zone = Zone.KEYS
            else -> return false
        }
        return true
    }

    // The recent searches or the results: the list or grid moves first (Roku's LabelList and
    // MarkupGrid), and what it leaves comes below. Left or Back go to the keys, Right from the
    // recent searches to the hot titles, Up from the top row to the menu.
    private fun sideKey(key: String): Boolean {
        if (recentShown) {
            if (key == Keys.UP && recentAt > 0) {
                recentAt -= 1
                return true
            }
            if (key == Keys.DOWN && recentAt < recent.size - 1) {
                recentAt += 1
                return true
            }
            if (key == Keys.OK) {
                recent.getOrNull(recentAt)?.let { searchFor(it) }
                return true
            }
        } else {
            if (key == Keys.UP || key == Keys.DOWN || key == Keys.LEFT || key == Keys.RIGHT) {
                val at = VodView.gridMove(results.size, GRID_COLS, gridAt, key)
                if (at >= 0) {
                    moveGrid(at)
                    return true
                }
            }
            if (key == Keys.OK) {
                results.getOrNull(gridAt)?.let { VodOpen.open(shell, it) }
                return true
            }
        }
        if (key == Keys.LEFT || key == Keys.BACK) {
            zone = Zone.KEYS
            return true
        }
        if (key == Keys.RIGHT && hotShown) {
            zone = Zone.HOT
            return true
        }
        return false
    }

    // The hot titles: Left goes to the recent searches, or the keys when there are none; Back to
    // the keys; Up from the top row to the menu; OK searches the title
    private fun hotKey(key: String): Boolean {
        if (key == Keys.UP && hotAt > 0) {
            hotAt -= 1
            return true
        }
        if (key == Keys.DOWN && hotAt < hot.size - 1) {
            hotAt += 1
            return true
        }
        when (key) {
            Keys.OK -> hot.getOrNull(hotAt)?.let { searchFor(it) }
            Keys.LEFT -> zone = if (sideShown) Zone.SIDE else Zone.KEYS
            Keys.BACK -> zone = Zone.KEYS
            else -> return false
        }
        return true
    }

    // The grid keeps the focused card in its two rows shown
    private fun moveGrid(at: Int) {
        gridAt = at
        val row = at / GRID_COLS
        if (row < gridTop) gridTop = row
        if (row > gridTop + 1) gridTop = row - 1
    }

    private fun pressKey(k: String) {
        when {
            isLetterKey(k) -> {
                if (py.length >= MAX_PINYIN) return
                py += k.lowercase()
                lookup()
            }
            isDigitKey(k) -> {
                query = query + k
                queryChanged()
            }
            k == "删除" -> {
                if (py != "") {
                    py = py.dropLast(1)
                    lookup()
                } else if (query.isNotEmpty()) {
                    query = query.dropLast(1)
                    queryChanged()
                }
            }
            k == "清空" -> {
                py = ""
                query = emptyList()
                lookup()
                queryChanged()
            }
            // As LG: the first candidate of the page shown; with none, the letters as they are
            k == "空格" -> if (cands.isNotEmpty()) pick(cands[candPage * CANDS_PAGE]) else commitLetters()
            k == "字母" -> commitLetters()
            k == "搜索" -> startSearch()
            k == "123" || k == "ABC" -> {
                // As LG: the pinyin being typed is dropped on the way to the digits
                if (k == "123" && py != "") {
                    py = ""
                    lookup()
                }
                page = if (k == "123") "123" else "abc"
                keys = VodView.searchKeys(page)
                // On the key that goes back, so OK again returns
                val back = keys.indexOf(if (k == "123") "ABC" else "123")
                if (back >= 0) keyAt = back
            }
        }
    }

    // The letters typed join the query as they are, for a Latin title (CCTV, Season)
    private fun commitLetters() {
        if (py == "") return
        query = query + py.uppercase()
        py = ""
        lookup()
        queryChanged()
    }

    private fun pick(c: String) {
        query = query + c
        py = ""
        lookup()
        if (zone == Zone.CANDS) zone = Zone.KEYS
        queryChanged()
    }

    private fun lookup() {
        cands = if (py != "") Ime.lookup(py, query, known) else emptyList()
        candPage = 0
        candAt = 0
    }

    // The confirmed query changed: the search runs 0.6 s later; an empty query shows the recent
    // searches and drops the search awaited
    private fun queryChanged() {
        debounceJob?.cancel()
        debounceJob = null
        if (query.isEmpty()) {
            want = 0
            searchJob?.cancel()
            found = Found.IDLE
        } else {
            startDebounce()
        }
    }

    private fun startDebounce() {
        debounceJob?.cancel()
        debounceJob = shell.scope.launch {
            delay(SEARCH_DELAY_MS)
            debounceJob = null
            if (py == "") startSearch() // not while pinyin is still being typed
        }
    }

    // Timers stop while the tab is left or covered; the 0.6 s wait starts again on return, so a
    // query typed just before is still searched
    private fun holdTimers() {
        if (debounceJob?.isActive == true) debounceHeld = true
        debounceJob?.cancel()
        debounceJob = null
    }

    private fun resumeTimers() {
        if (!debounceHeld) return
        debounceHeld = false
        startDebounce()
    }

    private fun startSearch() {
        if (noSites) return
        val text = query.joinToString("")
        if (text == "") return
        debounceJob?.cancel()
        debounceJob = null
        debounceHeld = false
        searchJob?.cancel()
        seq += 1
        val id = seq
        want = id
        found = Found.SEARCHING
        results = emptyList()
        cards = emptyList()
        if (zone == Zone.SIDE || zone == Zone.HOT) zone = Zone.KEYS // the list it was on is gone
        searchJob = shell.scope.launch {
            val res = VodTask.request(VodRequest.Search(text))
            if (want != id) return@launch // an older query's answer
            want = 0
            if (!res.ok) {
                failText = res.error
                found = Found.FAILED
                return@launch
            }
            results = res.items
            cards = VodView.cards(res.items)
            gridAt = 0
            gridTop = 0
            if (res.items.isEmpty()) {
                found = Found.NONE
            } else {
                found = Found.RESULTS
                addRecent(text)
            }
        }
    }

    // Searches a text at once (a recent search, a hot title, 去搜索): the whole text is one entry
    private fun searchFor(text: String) {
        query = listOf(text)
        py = ""
        lookup()
        startSearch()
    }

    // A search that found something goes first in the recent searches, and its title is known
    private fun addRecent(text: String) {
        VodStore.recentAdd(text)
        loadRecent()
        known = VodView.knownTitles()
    }

    private fun loadRecent() {
        recent = VodStore.recent()
        recentAt = 0
    }

    // 大家都在搜 (LG's): the first titles of Douban's 电视剧 and 电影 近期热门, the lists 首页 and those
    // tabs start with (so often in the session cache); when either fails or both are empty, or
    // with 设置's 豆瓣榜单 off, the sites' latest list. Only the newest round's answer is taken.
    private fun loadHot() {
        if (noSites) return
        hotJob?.cancel()
        hotRound += 1
        val round = hotRound
        hotState = Hot.LOADING
        val rank = VodStore.settings().rank
        hotRank = rank
        hotJob = shell.scope.launch {
            var titles = emptyList<String>()
            if (rank) {
                val drama = async { VodTask.request(VodView.chartRequest("drama")) }
                val movie = async { VodTask.request(VodView.chartRequest("movie")) }
                val dramaRes = drama.await()
                val movieRes = movie.await()
                if (dramaRes.ok && movieRes.ok) titles = VodView.hotTitles(dramaRes.items, movieRes.items)
            }
            if (titles.isEmpty()) {
                val res = VodTask.request(VodRequest.Recent(24, 1))
                if (res.ok) titles = VodView.hotTitles(res.items, emptyList())
            }
            if (round != hotRound) return@launch
            showHot(titles)
        }
    }

    // None hides the column; the focus does not stay on it
    private fun showHot(titles: List<String>) {
        hot = titles
        hotAt = 0
        hotState = if (titles.isEmpty()) Hot.FAILED else Hot.OK
        fixZone()
    }

    // Never leave the focus on a list that is gone: the keys take it
    private fun fixZone() {
        if (zone == Zone.SIDE && !sideShown) zone = Zone.KEYS
        if (zone == Zone.HOT && !hotShown) zone = Zone.KEYS
        if (zone == Zone.CANDS && cands.isEmpty()) zone = Zone.KEYS
    }

    // The right side: with an empty query the recent searches (or a hint) and beside them the hot
    // titles (正在加载… until they are in, nothing when there are none), else the search's state;
    // with no site, 未配置资源站 alone
    private val recentShown: Boolean get() = !noSites && query.isEmpty() && recent.isNotEmpty()
    private val hotShown: Boolean get() = !noSites && query.isEmpty() && hot.isNotEmpty()
    private val hotHeadingShown: Boolean get() = !noSites && query.isEmpty() && hotState != Hot.FAILED
    private val hotLoadingShown: Boolean get() = !noSites && query.isEmpty() && hotState == Hot.LOADING
    private val gridShown: Boolean get() = !noSites && query.isNotEmpty() && found == Found.RESULTS
    private val sideShown: Boolean get() = recentShown || gridShown

    private val heading: String
        get() = when {
            noSites -> ""
            query.isEmpty() -> "搜索历史"
            else -> "搜索结果"
        }

    private val message: String
        get() = when {
            noSites -> "未配置资源站"
            query.isEmpty() -> if (recent.isEmpty()) "暂无搜索历史\n按字母输入拼音，\n选字后自动搜索" else "" // 3 lines: the column is narrow
            found == Found.SEARCHING -> "正在搜索…"
            found == Found.NONE -> "没有找到相关影片"
            found == Found.FAILED -> failText + "，按 搜索 重试"
            else -> ""
        }

    @Composable
    override fun Content() {
        // Nothing is lit while the menu or an overlay has the focus
        val focused = !shell.menuFocus && !covered
        Box(Modifier.fillMaxSize()) {
            // The query line: the confirmed characters, then the pinyin being typed in blue
            Box(Modifier.offset(96.px, 24.px).size(684.px, 96.px).clipToBounds().background(QUERY_BG)) {
                Row(Modifier.fillMaxSize().padding(start = 24.px), verticalAlignment = Alignment.CenterVertically) {
                    val text = query.joinToString("")
                    if (text == "" && py == "") {
                        Label("输入拼音搜索片名", 44, HINT_TEXT, TextOverflow.Clip)
                    } else {
                        Label(text, 44, Color.White, TextOverflow.Clip)
                        Spacer(Modifier.width(6.px))
                        Label(py, 44, PINYIN_TEXT, TextOverflow.Clip)
                    }
                }
            }
            Candidates(focused && zone == Zone.CANDS)
            KeyGrid(focused && zone == Zone.KEYS)
            Side(focused)
        }
    }

    // Up to 8 candidates; the arrows show when there is a page before or after
    @Composable
    private fun Candidates(lit: Boolean) {
        Box(Modifier.offset(96.px, 140.px).size(684.px, 80.px)) {
            if (cands.isEmpty()) {
                val hint = if (py != "") "没有对应的字：按 字母 原样输入" else "按字母输入拼音，按上键选字"
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Label(hint, 30, CAND_HINT) }
            } else {
                val first = candPage * CANDS_PAGE
                if (candPage > 0) {
                    Box(Modifier.size(32.px, 80.px), contentAlignment = Alignment.Center) { Label("‹", 44, ARROW_TEXT) }
                }
                val shown = minOf(CANDS_PAGE, cands.size - first)
                for (i in 0 until shown) {
                    Box(
                        Modifier.offset((40 + i * 76).px, 0.px)
                            .size(70.px, 80.px)
                            .background(if (lit && i == candAt) LIT else KEY_BG),
                        contentAlignment = Alignment.Center,
                    ) { Label(cands[first + i], 44, LABEL_TEXT) }
                }
                if (first + CANDS_PAGE < cands.size) {
                    Box(Modifier.offset(650.px, 0.px).size(32.px, 80.px), contentAlignment = Alignment.Center) {
                        Label("›", 44, ARROW_TEXT)
                    }
                }
            }
        }
    }

    // The key grid, 6 a row
    @Composable
    private fun KeyGrid(lit: Boolean) {
        keys.forEachIndexed { i, k ->
            val on = lit && i == keyAt
            val plain = isLetterKey(k) || isDigitKey(k)
            Box(
                Modifier.offset((96 + (i % KEY_COLS) * 116).px, (244 + (i / KEY_COLS) * 88).px)
                    .size(104.px, 76.px)
                    .background(if (on) LIT else if (plain) KEY_BG else ACTION_BG),
                contentAlignment = Alignment.Center,
            ) { Label(k, 36, if (on || plain) Color.White else ACTION_TEXT) }
        }
    }

    @Composable
    private fun Side(focused: Boolean) {
        val head = heading
        if (head != "") {
            Box(Modifier.offset(852.px, 24.px).size(968.px, 60.px), contentAlignment = Alignment.CenterStart) {
                Label(head, 36, Color.White)
            }
        }
        if (recentShown) {
            Column(Modifier.offset(852.px, 100.px)) {
                recent.forEachIndexed { i, s -> ListRow(s, focused && zone == Zone.SIDE && i == recentAt) }
            }
        }
        if (hotHeadingShown) {
            Box(Modifier.offset(1360.px, 24.px).size(460.px, 60.px), contentAlignment = Alignment.CenterStart) {
                Label("大家都在搜", 36, Color.White)
            }
        }
        if (hotShown) {
            Column(Modifier.offset(1360.px, 100.px)) {
                hot.forEachIndexed { i, s -> ListRow("${i + 1}  $s", focused && zone == Zone.HOT && i == hotAt) }
            }
        } else if (hotLoadingShown) {
            // Only while no titles show: titles asked again keep the old ones until they are in
            Box(Modifier.offset(1376.px, 100.px).size(444.px, 64.px), contentAlignment = Alignment.CenterStart) {
                Label("正在加载…", 34, GREY_TEXT)
            }
        }
        if (gridShown) {
            // Remembered only while the grid shows, so new results never draw at an old position
            val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = gridTop * GRID_COLS)
            LaunchedEffect(gridTop) { gridState.scrollToItem(gridTop * GRID_COLS) }
            // Four whole cards a row, two rows shown
            LazyVerticalGrid(
                columns = GridCells.Fixed(GRID_COLS),
                modifier = Modifier.offset(852.px, 100.px).size(968.px, 810.px),
                state = gridState,
                verticalArrangement = Arrangement.spacedBy(30.px),
                horizontalArrangement = Arrangement.spacedBy(40.px),
                userScrollEnabled = false,
            ) {
                itemsIndexed(cards) { i, card -> VodCard(card, focused && zone == Zone.SIDE && i == gridAt, 212, 390) }
            }
        }
        val text = message
        if (text != "") {
            // With an empty query the hint has its column beside the hot titles
            val widthPx = if (!noSites && query.isEmpty()) 460 else 968
            Box(Modifier.offset(852.px, 100.px).size(widthPx.px, 810.px), contentAlignment = Alignment.Center) {
                Text(
                    text,
                    color = GREY_TEXT,
                    fontSize = 36.pxSp,
                    lineHeight = 64.pxSp, // Roku's lineSpacing 12 on a 36 px line
                    textAlign = TextAlign.Center,
                    style = TextStyle(),
                )
            }
        }
    }

    // One line of text, as a Roku Label: no wrap
    @Composable
    private fun Label(text: String, sizePx: Int, color: Color, overflow: TextOverflow = TextOverflow.Ellipsis) {
        Text(text, color = color, fontSize = sizePx.pxSp, maxLines = 1, softWrap = false, overflow = overflow, style = TextStyle())
    }

    // A row of the recent searches or the hot titles; the focused one as Roku's focus bar
    @Composable
    private fun ListRow(text: String, focused: Boolean) {
        Box(
            Modifier.size(460.px, 64.px).background(if (focused) Color.White else Color.Transparent).padding(horizontal = 12.px),
            contentAlignment = Alignment.CenterStart,
        ) { Label(text, 34, if (focused) FOCUSED_TEXT else ROW_TEXT) }
    }
}
