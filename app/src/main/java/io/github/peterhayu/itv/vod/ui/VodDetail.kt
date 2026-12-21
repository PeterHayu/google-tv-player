package io.github.peterhayu.itv.vod.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.github.peterhayu.itv.Key_Digit
import io.github.peterhayu.itv.Key_EpisodeBuffer
import io.github.peterhayu.itv.Keys
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import io.github.peterhayu.itv.vod.Douban
import io.github.peterhayu.itv.vod.FavRecord
import io.github.peterhayu.itv.vod.PlayStart
import io.github.peterhayu.itv.vod.VodItem
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The detail page, a full-screen overlay (components/vod/VodDetail.brs and .xml, the episode
// cells of VodEpisode). The focus is on the buttons, 播放 and 收藏 (button says which), or in the
// episode grid, shown when the first line has more than one episode: zone. Number keys type an
// episode of the first line. Back is left to the shell, which closes the page.

internal const val EPISODE_ROWS = 4 // rows a grid shows at once

private val DETAIL_BLUE = Color(0xFF2E7DF6)
private val DETAIL_GREY = Color(0xFF3A3A3A)
private val DETAIL_META = Color(0xFFC8C8C8)
private val DETAIL_GREEN = Color(0xFF00C060)

class VodDetail(private val shell: Shell, private val item: VodItem) : Screen {
    private val line = item.lines.firstOrNull() // the line the grid and the number keys play
    private val labels = line?.episodes?.map { it.label } ?: emptyList()
    private val gridShown = labels.size > 1
    private val cols = VodView.episodeCols(labels)

    private var start by mutableStateOf(PlayStart("", "", 0, 0)) // what 播放 plays
    private var fav by mutableStateOf(false)
    private var zone by mutableStateOf("button")
    private var button by mutableIntStateOf(0) // 0 播放, 1 收藏
    private var epFocus by mutableIntStateOf(0)
    private var epTop by mutableIntStateOf(0) // the grid's first row shown
    private var badgeVisible by mutableStateOf(false)
    private var badgeNum by mutableStateOf("")
    private var badgeMessage by mutableStateOf("") // else the number being typed shows

    private var digits = "" // the episode number being typed
    private var digitJob: Job? = null

    override fun onEnter(arg: Any?) {
        refresh()
    }

    // Covered by the player, or the app went away: a number being typed dies with the page
    override fun onPause() {
        clearBadge()
    }

    // The player closed: the button shows the new resume point
    override fun onResume() {
        refresh()
    }

    override fun onLeave() {
        clearBadge()
    }

    // The play button from the item's watch history, and whether it is a favourite
    private fun refresh() {
        start = VodView.playStart(item, VodStore.historyFind(item.id))
        fav = VodStore.favHas(item.sourceId, item.vodId)
    }

    override fun onKey(key: String): Boolean {
        val digit = Key_Digit(key)
        if (digit != "") { // an episode number, in either zone: played 0.9 s after its last digit
            digits = Key_EpisodeBuffer(digits, digit)
            showBadge(digits, "", 900)
            return true
        }
        if (zone == "episodes") {
            when (key) {
                Keys.UP, Keys.DOWN, Keys.LEFT, Keys.RIGHT -> {
                    val to = VodView.gridMove(labels.size, cols, epFocus, key)
                    if (to >= 0) {
                        epFocus = to
                        epTop = VodView.chipFirst(epTop, to / cols, EPISODE_ROWS)
                    } else if (key == Keys.UP) {
                        zone = "button" // the grid leaves Up on its top row
                    }
                }
                Keys.OK -> onEpisode(epFocus)
                Keys.BACK -> return false
            }
            return true
        }
        when (key) {
            Keys.OK -> {
                if (confirmNumber()) return true
                if (button == 1) {
                    toggleFav()
                } else if (start.lineId != "") {
                    play(start.lineId, start.episodeIndex, start.sec)
                }
            }
            Keys.LEFT -> button = 0
            Keys.RIGHT -> button = 1
            Keys.DOWN -> if (gridShown) zone = "episodes"
            Keys.BACK -> return false
        }
        return true // the page keeps every other key from the menu under it
    }

    private fun onEpisode(i: Int) {
        if (confirmNumber()) return
        val l = line ?: return
        play(l.id, i + 1, 0)
    }

    private fun play(lineId: String, episodeIndex: Int, sec: Int) {
        shell.push(VodPlayer(shell, item, lineId, episodeIndex, sec))
    }

    // The number typed: that episode of the first line from its start, else 没有第 N 集 for 2.6 s.
    // With no number typed, the badge's time is up.
    private fun onDigitTimer() {
        badgeVisible = false
        if (digits == "") return
        val n = digits.toInt()
        digits = ""
        val l = line
        if (l != null && n >= 1 && n <= l.episodes.size) {
            play(l.id, n, 0)
        } else {
            showBadge("", "没有第 $n 集", 2600)
        }
    }

    // OK, on the buttons or in the grid: a number being typed is confirmed at once and OK does
    // nothing else (unlike LG, where OK also acted under it); false when none is
    private fun confirmNumber(): Boolean {
        if (digits == "") return false
        digitJob?.cancel() // its commit is now
        onDigitTimer()
        return true
    }

    // The badge at the top right for ms (then onDigitTimer): 第 num 集, or the message if any
    private fun showBadge(num: String, message: String, ms: Long) {
        badgeNum = num
        badgeMessage = message
        badgeVisible = true
        digitJob?.cancel()
        digitJob = shell.scope.launch {
            delay(ms)
            onDigitTimer()
        }
    }

    private fun clearBadge() {
        digitJob?.cancel()
        digitJob = null
        digits = ""
        badgeVisible = false
    }

    // 收藏 adds the item to the favourites, first; 已收藏 removes it (LG's toasts in the badge)
    private fun toggleFav() {
        if (fav) {
            VodStore.favRemove(item.sourceId, item.vodId)
            fav = false
            showBadge("", "已取消收藏", 2000)
        } else {
            VodStore.favAdd(FavRecord(item.vodId, item.sourceId, item.title, item.pic))
            fav = true
            showBadge("", "已收藏", 2000)
        }
    }

    @Composable
    override fun Content() {
        Box(Modifier.fillMaxSize().background(Color(0xFF141414))) {
            Box(Modifier.offset(96.px, 96.px).size(400.px, 600.px).background(Color(0xFF2A2A2A))) {
                if (item.pic != "") {
                    val context = shell.context
                    val request = remember(item.pic) {
                        ImageRequest.Builder(context)
                            .data(item.pic)
                            .apply { Douban.imageHeaders(item.pic).forEach { (k, v) -> addHeader(k, v) } }
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            OverlayLabel(item.title, 560, 88, 1264, 80, 56, Color.White)
            if (item.score > 0) OverlayLabel("评分 " + VodView.score(item.score), 560, 176, 1264, 44, 32, Color(0xFFF5C518))
            OverlayLabel(VodView.meta(item), 560, 226, 1264, 44, 30, DETAIL_META)
            if (item.director != "") OverlayLabel("导演：" + item.director, 560, 278, 1264, 44, 30, DETAIL_META)
            if (item.actor != "") OverlayLabel("主演：" + item.actor, 560, 326, 1264, 44, 30, DETAIL_META)
            // At most four lines, cut at a line's end
            Box(Modifier.offset(560.px, 392.px).size(1264.px, 168.px)) {
                BasicText(
                    text = item.intro,
                    style = TextStyle(color = Color(0xFFAAAAAA), fontSize = 28.pxSp, lineHeight = 40.pxSp),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 4,
                )
            }
            // The chosen button is blue while the buttons have the focus, the other grey
            val onButtons = zone == "button"
            Box(
                Modifier.offset(560.px, 588.px).size(440.px, 84.px)
                    .background(if (onButtons && button == 0) DETAIL_BLUE else DETAIL_GREY),
                contentAlignment = Alignment.Center,
            ) { OverlayText(start.label, 36, Color.White) }
            Box(
                Modifier.offset(1024.px, 588.px).size(240.px, 84.px)
                    .background(if (onButtons && button == 1) DETAIL_BLUE else DETAIL_GREY),
                contentAlignment = Alignment.Center,
            ) { OverlayText(if (fav) "已收藏" else "收藏", 36, Color.White) }
            if (gridShown) EpisodeGrid(labels, cols, epFocus, epTop, zone == "episodes", 560, 712)
            if (badgeVisible) Badge()
        }
    }

    // The episode number being typed, 第 N 集 with the number green in a slot of its own, or a
    // message such as 没有第 N 集; as on LG, 80 px from the right edge
    @Composable
    private fun Badge() {
        Box(Modifier.offset(1560.px, 44.px).size(280.px, 72.px).background(DETAIL_GREEN)) {
            Box(Modifier.offset(2.px, 2.px).size(276.px, 68.px).background(Color(0xFF0F1014)))
            if (badgeMessage == "") {
                OverlayLabel("第", 36, 0, 60, 72, 36, Color.White, Alignment.CenterEnd)
                OverlayLabel(badgeNum, 104, 0, 72, 72, 36, DETAIL_GREEN, Alignment.Center)
                OverlayLabel("集", 184, 0, 60, 72, 36, Color.White)
            } else {
                OverlayLabel(badgeMessage, 0, 0, 280, 72, 36, Color.White, Alignment.Center)
            }
        }
    }
}

// A MarkupGrid of VodEpisode cells at (x, y): cols columns (VodView.episodeCols) filling 1264,
// 10 of 112 x 64 unless a label needs more, with 16 and 14 between,
// EPISODE_ROWS rows from row top; the focused cell blue while the grid has the focus
@Composable
internal fun EpisodeGrid(labels: List<String>, cols: Int, focus: Int, top: Int, focused: Boolean, x: Int, y: Int) {
    val w = 1280 / cols - 16
    val last = minOf(labels.size, (top + EPISODE_ROWS) * cols)
    for (i in top * cols until last) {
        val col = i % cols
        val row = i / cols - top
        Box(
            Modifier.offset((x + col * (w + 16)).px, (y + row * 78).px).size(w.px, 64.px)
                .background(if (focused && i == focus) DETAIL_BLUE else Color(0xFF333333)),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size((w - 8).px, 64.px), contentAlignment = Alignment.Center) { OverlayText(labels[i], 24, Color.White) }
        }
    }
}
