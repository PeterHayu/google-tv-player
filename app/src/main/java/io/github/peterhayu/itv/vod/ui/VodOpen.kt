package io.github.peterhayu.itv.vod.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import io.github.peterhayu.itv.vod.Opened
import io.github.peterhayu.itv.vod.VodItem
import io.github.peterhayu.itv.vod.VodRequest
import io.github.peterhayu.itv.vod.VodResult
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodTask
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Opening an item: MainScene's part of components/vod/VodOpen.brs (its look in MainScene.xml).
// The wait box (Back cancels the lookup), then the detail page, the picker, the not-found dialog
// or a note saying why it failed; 历史's resume goes from the wait box straight into the player.
// Every box is an overlay: it keeps every key it does not use, and Back closes only the top one.

object VodOpen {
    /** OK on a card, a banner slide, a search result or a favourite. */
    fun open(shell: Shell, item: VodItem) {
        busy<Opened>(shell, VodTask.openText(item), { VodTask.open(item) }) { box, opened ->
            when (opened) {
                is Opened.Detail -> replace(shell, box, VodDetail(shell, opened.item))
                is Opened.Picker -> replace(shell, box, picker(shell, item, opened.candidates))
                Opened.NotFound -> replace(shell, box, notFound(shell, item))
                is Opened.Failed -> {
                    shell.pop(box)
                    shell.note(opened.error)
                }
            }
        }
    }

    /** OK on a 观看历史 card: its detail is loaded for the lines, then it plays where it was left, without the detail page. */
    fun resume(shell: Shell, hist: VodItem) {
        busy<VodResult>(shell, "正在加载…", { VodTask.request(VodRequest.Detail(hist.sourceId, hist.vodId)) }) { box, res ->
            val detail = res.item
            if (!res.ok || detail == null) {
                shell.pop(box)
                shell.note(res.error)
                return@busy
            }
            // Under the record's ids: a mirror site may have answered
            val item = VodView.resumeItem(hist, detail)
            val start = VodView.playStart(item, VodStore.historyFind(hist.id))
            if (start.lineId == "") {
                shell.pop(box)
                shell.note(start.label)
                return@busy
            }
            replace(shell, box, VodPlayer(shell, item, start.lineId, start.episodeIndex, start.sec))
        }
    }

    // Shows text in the wait box until fetch answers, then done. Back closes the box, which
    // cancels fetch; an answer that comes anyway is ignored.
    private fun <T> busy(shell: Shell, text: String, fetch: suspend () -> T, done: (WaitBox, T) -> Unit) {
        val box = WaitBox(text)
        shell.push(box)
        // Started once assigned, so the box can always cancel it
        val job = shell.scope.launch(start = CoroutineStart.LAZY) {
            val answer = fetch()
            if (!box.isOpen) return@launch
            box.job = null // finished: closing the box must not cancel this coroutine
            done(box, answer)
        }
        box.job = job
        job.start()
    }

    // The next overlay is pushed before the box is removed, so the tab under them is not
    // resumed and paused again in between
    private fun replace(shell: Shell, box: Screen, next: Screen) {
        shell.push(next)
        shell.pop(box)
    }

    // Up to 8 candidates; the choice is remembered for the Douban item and its detail opens (a
    // candidate already has its lines)
    private fun picker(shell: Shell, item: VodItem, candidates: List<VodItem>): Screen =
        ListBox("选择「${item.title}」的片源", "", VodView.pickerRows(candidates)) { box, i ->
            val chosen = candidates[i]
            VodStore.matchSave(item.extId, chosen)
            replace(shell, box, VodDetail(shell, chosen))
        }

    // No site has the title (LG's dialog): 去搜索 runs the title in 搜索, 返回 is Back
    private fun notFound(shell: Shell, item: VodItem): Screen =
        ListBox("暂时没有这部影片", "可以试试搜索「${item.title}」", listOf("去搜索", "返回")) { box, i ->
            shell.pop(box)
            if (i == 0) shell.openTab("search", item.title)
        }

    // MainScene's busy box, over the tab view; it holds the focus until the answer
    private class WaitBox(private val text: String) : Screen {
        var job: Job? = null
        var isOpen = true

        override fun onEnter(arg: Any?) {}

        override fun onLeave() {
            isOpen = false
            job?.cancel()
            job = null
        }

        // Back cancels (the shell closes the box); every other key waits too
        override fun onKey(key: String): Boolean = key != Keys.BACK

        @Composable
        override fun Content() {
            Box(
                Modifier.offset(610.px, 470.px).size(700.px, 140.px).background(Color(0xE6000000)),
                contentAlignment = Alignment.Center,
            ) { OverlayText(text, 44, Color.White) }
        }
    }

    // MainScene's picker nodes, full screen: a title, a line under it (the not-found dialog's)
    // and a LabelList of up to 8 rows
    private class ListBox(
        private val title: String,
        private val text: String,
        private val rows: List<String>,
        private val pick: (ListBox, Int) -> Unit,
    ) : Screen {
        private var focus by mutableIntStateOf(0)
        private var top by mutableIntStateOf(0)

        override fun onEnter(arg: Any?) {}

        override fun onKey(key: String): Boolean {
            when (key) {
                Keys.UP -> if (focus > 0) moveTo(focus - 1)
                Keys.DOWN -> if (focus < rows.size - 1) moveTo(focus + 1)
                Keys.OK -> if (rows.isNotEmpty()) pick(this, focus)
                Keys.BACK -> return false
            }
            return true
        }

        private fun moveTo(i: Int) {
            focus = i
            top = floatTop(top, i, 8)
        }

        @Composable
        override fun Content() {
            Box(Modifier.fillMaxSize().background(Color(0xFF141414))) {
                OverlayLabel(title, 96, 60, 1728, 90, 48, Color.White)
                OverlayLabel(text, 96, 140, 1728, 44, 34, Color(0xFFAAAAAA))
                OverlayRows(rows, focus, top, 8, 96, 190, 1728, 96, 38)
            }
        }
    }
}

// Roku LabelList colours: light rows, dark text on the white focus bar (as LiveView's lists)
private val ROWS_TEXT = Color(0xFFDDDDDD)
private val ROWS_FOCUSED_TEXT = Color(0xFF262626)

// One line of text, as a Roku Label: no wrap, cut with an ellipsis
@Composable
internal fun OverlayText(text: String, sizePx: Int, color: Color) {
    BasicText(
        text = text,
        style = TextStyle(color = color, fontSize = sizePx.pxSp),
        overflow = TextOverflow.Ellipsis,
        softWrap = false,
        maxLines = 1,
    )
}

// A Roku Label at (x, y), w x h Roku pixels, the text aligned in it
@Composable
internal fun OverlayLabel(
    text: String,
    x: Int,
    y: Int,
    w: Int,
    h: Int,
    sizePx: Int,
    color: Color,
    align: Alignment = Alignment.CenterStart,
) {
    Box(Modifier.offset(x.px, y.px).size(w.px, h.px), contentAlignment = align) { OverlayText(text, sizePx, color) }
}

// A LabelList at (x, y): visible rows of w x rowH from row top, the focused one on the white bar
@Composable
internal fun OverlayRows(rows: List<String>, focus: Int, top: Int, visible: Int, x: Int, y: Int, w: Int, rowH: Int, sizePx: Int) {
    Column(Modifier.offset(x.px, y.px)) {
        for (i in top until minOf(rows.size, top + visible)) {
            val on = i == focus
            Box(
                Modifier.size(w.px, rowH.px).background(if (on) Color.White else Color.Transparent).padding(horizontal = 24.px),
                contentAlignment = Alignment.CenterStart,
            ) { OverlayText(rows[i], sizePx, if (on) ROWS_FOCUSED_TEXT else ROWS_TEXT) }
        }
    }
}

// Roku's floatingFocus: the first row of a window of visible rows, moved only when focus passes
// one of its edges
internal fun floatTop(top: Int, focus: Int, visible: Int): Int = when {
    focus < top -> focus
    focus >= top + visible -> focus - visible + 1
    else -> top
}
