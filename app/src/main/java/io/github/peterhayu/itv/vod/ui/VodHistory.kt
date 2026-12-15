package io.github.peterhayu.itv.vod.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import io.github.peterhayu.itv.Keys
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import io.github.peterhayu.itv.vod.Card
import io.github.peterhayu.itv.vod.VodItem
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodView

// Ported from components/vod/VodHistory.brs + .xml: the 历史 tab. Two sub-tabs, 观看历史 (OK resumes
// the title in the player) and 我的收藏 (OK opens the detail), each a grid of a list as VodStore keeps
// it (newest first), read again each time the tab shows, it gets the focus back or the player
// closes, and rebuilt only when it changed, so the focus keeps its card. The focus is on the
// sub-tab row, in the grid or in the * menu that deletes (zone).
class VodHistory(private val shell: Shell) : Screen {
    // A sub-tab's list: the records its grid was built from, the site items its cards stand for
    private class Shelf(val label: String, val empty: String, val menu: List<String>) {
        var shown: List<Any>? = null
        var items by mutableStateOf<List<VodItem>>(emptyList())
        var cards by mutableStateOf<List<Card>>(emptyList())
    }

    private val lists = listOf(
        Shelf("观看历史", "暂无观看记录", listOf("删除这条记录", "清空全部观看历史", "取消")),
        Shelf("我的收藏", "暂无收藏", listOf("取消收藏", "清空全部收藏", "取消")),
    )
    private var tab by mutableIntStateOf(0) // the sub-tab shown
    private var zone by mutableStateOf("grid") // "tabs", "grid" or "menu"
    private var gridAt by mutableIntStateOf(0) // the focused card
    private var gridTop by mutableIntStateOf(0) // the first grid row in view: two rows show
    private var menuAt = 0 // the card the menu is for
    private var menuRow by mutableIntStateOf(0) // the menu's focused row
    private var menuTitle by mutableStateOf("")
    private var paused by mutableStateOf(false)
    private var sawMenu = false // the menu above had the focus

    override fun onEnter(arg: Any?) {
        paused = false
        sawMenu = false
        focusIn()
    }

    override fun onPause() {
        paused = true
    }

    // Back from an overlay: a detail page opened from here may have changed the favourites, the
    // player the history
    override fun onResume() {
        paused = false
        focusIn()
    }

    // The lists read again, then the zone it was in takes the focus; an empty grid leaves it to the
    // sub-tabs
    private fun focusIn() {
        showRecords()
        if (zone == "grid" && lists[tab].items.isEmpty()) zone = "tabs"
    }

    // A list's cards are built again only when its records changed, so the focus keeps its card
    private fun showRecords() {
        val history = VodStore.history()
        val h = lists[0]
        if (history != h.shown) {
            h.shown = history
            h.items = VodView.historyItems(history)
            h.cards = VodView.historyCards(history)
            if (tab == 0) gridReset()
        }
        val favs = VodStore.favs()
        val f = lists[1]
        if (favs != f.shown) {
            f.shown = favs
            f.items = VodView.favItems(favs)
            f.cards = VodView.cards(f.items)
            if (tab == 1) gridReset()
        }
    }

    // New cards in the grid: the focus on the first
    private fun gridReset() {
        gridAt = 0
        gridTop = 0
    }

    override fun onKey(key: String): Boolean {
        if (zone == "menu") {
            // It keeps every key its list leaves; Back closes it
            val rows = lists[tab].menu.size
            when (key) {
                Keys.UP -> {
                    if (menuRow > 0) menuRow -= 1
                }
                Keys.DOWN -> {
                    if (menuRow < rows - 1) menuRow += 1
                }
                Keys.OK -> pick(menuRow)
                Keys.BACK -> closeMenu()
            }
            return true
        }
        val l = lists[tab]
        if (zone == "grid") {
            when (key) {
                Keys.UP, Keys.DOWN, Keys.LEFT, Keys.RIGHT -> {
                    val to = VodView.gridMove(l.cards.size, 7, gridAt, key)
                    if (to >= 0) {
                        gridAt = to
                        gridTop = VodView.chipFirst(gridTop, to / 7, 2)
                        return true
                    }
                    if (key == Keys.UP) {
                        zone = "tabs" // the grid leaves Up on its top row
                        return true
                    }
                    return false
                }
                Keys.OK -> {
                    val item = l.items.getOrNull(gridAt) ?: return true
                    if (tab == 0) VodOpen.resume(shell, item) else VodOpen.open(shell, item)
                    return true
                }
                Keys.OPTIONS -> {
                    openMenu()
                    return true
                }
            }
            return false // Back goes to the menu
        }
        when (key) {
            Keys.LEFT, Keys.RIGHT -> {
                val want = if (key == Keys.RIGHT) 1 else 0
                if (want != tab) {
                    tab = want
                    gridReset()
                }
                return true
            }
            Keys.DOWN, Keys.OK -> {
                if (l.items.isNotEmpty()) zone = "grid"
                return true
            }
        }
        return false // Up and Back go to the menu
    }

    // * on a card: the menu for the list shown, titled with the card's title
    private fun openMenu() {
        val item = lists[tab].items.getOrNull(gridAt) ?: return
        menuAt = gridAt
        menuRow = 0
        menuTitle = item.title
        zone = "menu"
    }

    // 删除这条记录 / 取消收藏 deletes the card's record (a history record by its media and source), the
    // second row the whole list, 取消 nothing
    private fun pick(row: Int) {
        val item = lists[tab].items.getOrNull(menuAt)
        if (item != null) {
            when {
                row == 0 && tab == 0 -> VodStore.historyRemove(item.id, item.sourceId)
                row == 0 -> VodStore.favRemove(item.sourceId, item.vodId)
                row == 1 && tab == 0 -> VodStore.historyClear()
                row == 1 -> VodStore.favClear()
            }
        }
        closeMenu()
    }

    // The menu goes; the grid shows the list as saved now, the focus on the card the menu was for
    // or the one now in its place, or on the sub-tabs when the list is empty
    private fun closeMenu() {
        showRecords()
        val count = lists[tab].items.size
        if (count == 0) {
            zone = "tabs"
            return
        }
        if (menuAt > count - 1) menuAt = count - 1
        gridAt = menuAt
        gridTop = VodView.chipFirst(gridTop, menuAt / 7, 2)
        zone = "grid"
    }

    @Composable
    override fun Content() {
        val menu = shell.menuFocus
        // The focus back from the menu above: the lists read again
        LaunchedEffect(menu) {
            if (menu) {
                sawMenu = true
            } else if (sawMenu) {
                sawMenu = false
                focusIn()
            }
        }
        val focused = !menu && !paused
        val l = lists[tab]
        val gridState = rememberLazyGridState(gridTop * 7)
        LaunchedEffect(gridTop, tab) { gridState.scrollToItem(gridTop * 7) }
        Box(Modifier.fillMaxSize()) {
            // The sub-tabs with their counts: the underline under the one shown and, while the row
            // has the focus, the box behind it
            val x = 96 + tab * 340
            if (focused && zone == "tabs") {
                Box(Modifier.offset(x.px, 19.px).size(320.px, 64.px).background(BLUE))
            }
            Box(Modifier.offset((x + 130).px, 80.px).size(60.px, 6.px).background(Color.White))
            lists.forEachIndexed { i, s ->
                Box(Modifier.offset((96 + i * 340).px, 16.px).size(320.px, 70.px), contentAlignment = Alignment.Center) {
                    Label(s.label + "（" + s.items.size + "）", 36, if (i == tab) Color.White else GREY)
                }
            }
            if (l.items.isNotEmpty()) {
                Box(Modifier.offset(1224.px, 16.px).size(600.px, 70.px), contentAlignment = Alignment.CenterEnd) {
                    Label("长按 OK 键删除", 28, GREY)
                }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(7),
                modifier = Modifier.offset(96.px, 120.px).size(1724.px, 810.px),
                state = gridState,
                verticalArrangement = Arrangement.spacedBy(30.px),
                horizontalArrangement = Arrangement.spacedBy(40.px),
                userScrollEnabled = false,
            ) {
                itemsIndexed(l.cards) { i, card -> VodCard(card, focused && zone == "grid" && i == gridAt, 212, 390) }
            }
            if (l.items.isEmpty()) {
                Box(Modifier.offset(96.px, 120.px).size(1728.px, 810.px), contentAlignment = Alignment.Center) {
                    Label(l.empty, 40, GREY)
                }
            }
            if (zone == "menu") DeleteMenu(l)
        }
    }

    // The * menu on a card: its title and what can be deleted, over the dimmed tab
    @Composable
    private fun DeleteMenu(l: Shelf) {
        Box(Modifier.fillMaxSize().background(DIM)) {
            Box(Modifier.offset(660.px, 250.px).size(600.px, 420.px).background(MENU_BG)) {
                Box(Modifier.offset(40.px, 20.px).size(520.px, 90.px), contentAlignment = Alignment.CenterStart) {
                    Label(menuTitle, 36, Color.White)
                }
                l.menu.forEachIndexed { i, text ->
                    val on = i == menuRow
                    Box(
                        Modifier.offset(40.px, (120 + i * 84).px)
                            .size(520.px, 84.px)
                            .background(if (on) Color.White else Color.Transparent)
                            .padding(horizontal = 12.px),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Label(text, 34, if (on) ROW_FOCUSED_TEXT else ROW_TEXT)
                    }
                }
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
        val DIM = Color(0xB3000000)
        val MENU_BG = Color(0xFF141414)
        val ROW_TEXT = Color(0xFFDDDDDD) // Roku's LabelList colours, as 频道's lists
        val ROW_FOCUSED_TEXT = Color(0xFF262626)
    }
}
