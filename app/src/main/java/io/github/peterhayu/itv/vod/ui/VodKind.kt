package io.github.peterhayu.itv.vod.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import io.github.peterhayu.itv.Keys
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import io.github.peterhayu.itv.vod.Card
import io.github.peterhayu.itv.vod.Chip
import io.github.peterhayu.itv.vod.Chosen
import io.github.peterhayu.itv.vod.SubCat
import io.github.peterhayu.itv.vod.Vod
import io.github.peterhayu.itv.vod.VodItem
import io.github.peterhayu.itv.vod.VodRequest
import io.github.peterhayu.itv.vod.VodResult
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodTask
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Ported from components/vod/VodKind.brs + .xml: a kind's tab, 电影 电视剧 综艺 动漫 短剧 or 体育 (kind
// is the tab id). A row of chips (the sorts, then the tags) above a 7-column poster grid. One sort
// and one tag are always chosen; OK on a chip chooses it and reloads the grid from page 1. The sorts
// are Douban's and 资源站; the tags the kind's Douban tags or, on 资源站, the site's sub-categories,
// asked for (the class tree) the first time they are needed. 短剧 and 体育 are always on 资源站, with
// no sorts, and so is every kind while 设置's 豆瓣榜单 is off. A Douban list that fails on its first
// page falls back to 资源站 (LG's rule). The next page loads when the focus nears the grid's end.
// The focus is on the chips or in the grid (zone).
class VodKind(private val shell: Shell, private val kind: String) : Screen {
    private var zone by mutableStateOf("chips") // "chips" or "grid"
    private var chips by mutableStateOf<List<Chip>>(emptyList()) // of the kind and the sort chosen
    private var chosen by mutableStateOf(Chosen("", ""))
    private var subcats: List<SubCat> = emptyList() // the site's sub-categories, once the class tree answered
    private var chipAt by mutableIntStateOf(0) // the focused chip
    private var chipFirst by mutableIntStateOf(0) // the first chip in the window
    private val items = ArrayList<VodItem>() // what the grid's cards stand for
    private val cards = mutableStateListOf<Card>()
    private var page = 0 // the last page shown
    private var hasMore = false
    private var loading = false
    private var want = 0 // the request awaited, 0 for none
    private var wantPage = 0
    private var seq = 0
    private var job: Job? = null
    private var started = false
    private var rank = true // 设置's 豆瓣榜单 as the chips were built
    private var sites: Map<String, Boolean>? = null // 设置's site switches as the sub-categories were asked for
    private var message by mutableStateOf("")
    private var gridAt by mutableIntStateOf(0) // the focused card
    private var gridTop by mutableIntStateOf(0) // the first grid row in view: two rows show
    private var paused by mutableStateOf(false)
    private var noSites by mutableStateOf(false)

    // The first time the tab shows, the first chips' list; again whenever 设置's 豆瓣榜单 changed since
    // (short and sports never show Douban) or a site was switched, the tab starting over from its
    // first chip. Switched sites may leave another site group first, whose class ids are its own:
    // the sub-categories are asked for again.
    override fun onEnter(arg: Any?) {
        paused = false
        noSites = Vod.sources().isEmpty()
        if (noSites) {
            message = "未配置资源站"
            return
        }
        val set = VodStore.settings()
        if (started && set.site == sites && (set.rank == rank || kind == "short" || kind == "sports")) return
        if (set.site != sites) subcats = emptyList()
        started = true
        rank = set.rank
        sites = set.site
        chosen = VodView.chipDefault(VodView.chips(kind, "", subcats, rank))
        chipAt = 0
        zone = "chips"
        setChips()
        load(1)
    }

    override fun onPause() {
        paused = true
    }

    override fun onResume() {
        paused = false
    }

    // The chips of the sort chosen, whose tags change with 资源站; a tag that chipPick cleared
    // becomes the first of the new ones
    private fun setChips() {
        chips = VodView.chips(kind, chosen.sort, subcats, rank)
        if (chosen.tag == "") chosen = chosen.copy(tag = VodView.chipDefault(chips).tag)
        if (chipAt >= chips.size && chips.isNotEmpty()) chipAt = chips.size - 1
        showChips()
    }

    // The window of ten whole chips scrolled onto the focused one
    private fun showChips() {
        chipFirst = VodView.chipFirst(chipFirst, chipAt, 10)
    }

    // Left edge of chip i: 162 apart, and a wider gap between the sorts and the tags. 短剧 and 体育
    // have no chip until their sub-categories are known: the frame waits at chip 0's place.
    private fun chipX(i: Int): Int {
        val x = i * 162
        return if (i < chips.size && chips[i].group == "tag") x + 24 else x
    }

    // Page page of the choice; an answer to a request asked before is dropped (a choice since changed)
    private fun load(page: Int) {
        seq += 1
        val mine = seq
        // 资源站's tags first: the list asks for one of them
        val tree = chosen.sort == "resource" && subcats.isEmpty()
        val req = if (tree) VodRequest.Classes else VodView.kindRequest(kind, chosen, page)
        want = mine
        wantPage = page
        loading = true
        if (page == 1) {
            items.clear()
            cards.clear()
            hasMore = false
            gridAt = 0
            gridTop = 0
            message = "正在加载…"
        }
        job?.cancel()
        job = shell.scope.launch {
            val res = VodTask.request(req)
            if (want == mine) take(res, tree)
        }
    }

    private fun take(res: VodResult, tree: Boolean) {
        want = 0
        loading = false
        if (tree) {
            // The class tree: never empty after this, LG's table standing in when it failed
            subcats = Vod.subCats(kind, res.classes)
            setChips()
            load(1)
            return
        }
        if (!res.ok) {
            if (wantPage == 1 && chosen.sort != "resource") {
                // LG's rule: Douban unreachable on the first page, the site's own lists instead
                chosen = Chosen("resource", "")
                setChips()
                load(1)
                return
            }
            // A later page that failed is tried again on the next move, since hasMore stays
            if (wantPage == 1) message = "加载失败，按 OK 重试"
            return
        }
        page = wantPage
        hasMore = res.hasMore
        items.addAll(res.items)
        cards.addAll(VodView.cards(res.items))
        message = if (items.isEmpty()) "暂无内容" else ""
    }

    override fun onKey(key: String): Boolean {
        if (noSites) return false
        if (zone == "grid") {
            when (key) {
                Keys.UP, Keys.DOWN, Keys.LEFT, Keys.RIGHT -> {
                    val to = VodView.gridMove(cards.size, 7, gridAt, key)
                    if (to >= 0) {
                        moveGrid(to)
                        return true
                    }
                    if (key == Keys.UP) {
                        zone = "chips" // the grid leaves Up on its top row
                        return true
                    }
                    return false
                }
                Keys.OK -> {
                    val item = items.getOrNull(gridAt)
                    if (item != null) VodOpen.open(shell, item)
                    return true
                }
            }
            return false // Back goes to the menu
        }
        when (key) {
            Keys.LEFT, Keys.RIGHT -> {
                if (key == Keys.LEFT && chipAt > 0) chipAt -= 1
                if (key == Keys.RIGHT && chipAt < chips.size - 1) chipAt += 1
                showChips()
                return true
            }
            Keys.OK -> {
                if (chips.isEmpty()) return true // 短剧 and 体育 before their sub-categories are known
                chosen = VodView.chipPick(chips, chosen, chipAt)
                if (chosen.tag == "") setChips() else showChips() // between Douban and 资源站 the tags change
                load(1) // the chosen chip again reloads too: that is the retry after a failure
                return true
            }
            Keys.DOWN -> {
                if (items.isNotEmpty()) zone = "grid"
                return true
            }
        }
        return false // Up and Back go to the menu
    }

    // The focus on card to; the next page when it nears the end
    private fun moveGrid(to: Int) {
        gridAt = to
        gridTop = VodView.chipFirst(gridTop, to / 7, 2)
        if (VodView.needMore(to, items.size, 7, hasMore, loading)) load(page + 1)
    }

    @Composable
    override fun Content() {
        val focused = !shell.menuFocus && !paused
        val gridState = rememberLazyGridState(gridTop * 7)
        LaunchedEffect(gridTop) { gridState.scrollToItem(gridTop * 7) }
        Box(Modifier.fillMaxSize()) {
            // The chips scroll sideways inside a window of ten whole chips; the chosen ones filled
            // white, the focused one framed while the chips have the focus
            val shift = chipX(chipFirst)
            Box(Modifier.offset(88.px, 20.px).size(1648.px, 84.px).clipToBounds()) {
                if (focused && zone == "chips" && !noSites) {
                    Box(
                        Modifier.offset((8 + chipX(chipAt) - 4 - shift).px, 4.px)
                            .size(158.px, 72.px)
                            .background(BLUE)
                    )
                }
                chips.forEachIndexed { i, chip ->
                    val on = VodView.chipOn(chip, chosen)
                    Box(
                        Modifier.offset((8 + chipX(i) - shift).px, 8.px)
                            .size(150.px, 64.px)
                            .background(if (on) Color.White else CHIP_BG),
                        contentAlignment = Alignment.Center,
                    ) {
                        Label(chip.label, 30, if (on) CHIP_ON_TEXT else CHIP_TEXT)
                    }
                }
            }
            // Seven whole cards a row, two rows in view
            LazyVerticalGrid(
                columns = GridCells.Fixed(7),
                modifier = Modifier.offset(96.px, 130.px).size(1724.px, 810.px),
                state = gridState,
                verticalArrangement = Arrangement.spacedBy(30.px),
                horizontalArrangement = Arrangement.spacedBy(40.px),
                userScrollEnabled = false,
            ) {
                itemsIndexed(cards) { i, card -> VodCard(card, focused && zone == "grid" && i == gridAt, 212, 390) }
            }
            Box(Modifier.offset(96.px, 130.px).size(1728.px, 810.px), contentAlignment = Alignment.Center) {
                Label(message, 40, GREY)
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
        val BLUE = Color(0xFF2E7DF6)
        val GREY = Color(0xFFAAAAAA)
        val CHIP_BG = Color(0xFF333333)
        val CHIP_TEXT = Color(0xFFDDDDDD)
        val CHIP_ON_TEXT = Color(0xFF101010)
    }
}
