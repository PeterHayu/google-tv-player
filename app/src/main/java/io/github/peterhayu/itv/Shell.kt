package io.github.peterhayu.itv

import android.content.Context
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import io.github.peterhayu.itv.live.LiveView
import io.github.peterhayu.itv.vod.ui.VodHistory
import io.github.peterhayu.itv.vod.ui.VodHome
import io.github.peterhayu.itv.vod.ui.VodKind
import io.github.peterhayu.itv.vod.ui.VodSearch
import io.github.peterhayu.itv.vod.ui.VodSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface Screen {
    fun onEnter(arg: Any? = null) {}   // tab opened from the menu or by openTab; overlay pushed
    fun onLeave() {}                   // another tab opened; overlay popped
    fun onPause() {}                   // covered by an overlay, or the app went to the background
    fun onResume() {}                  // the overlay above closed, or the app came back
    fun onKey(key: String): Boolean    // true = handled
    @Composable fun Content()
}

private const val CHANNELS = "channels"

// The menu, in order: each tab's id (saved for the next start; a VodKind's kind) and its label
private val TABS = listOf(
    CHANNELS to "频道",
    "home" to "首页",
    "movie" to "电影",
    "drama" to "电视剧",
    "variety" to "综艺",
    "anime" to "动漫",
    "short" to "短剧",
    "sports" to "体育",
    "search" to "搜索",
    "history" to "历史",
    "settings" to "设置",
)

// Left edge of tab i's slot in the menu: eleven slots of 157 px from x 96, so the last ends at
// 1823, the right margin as wide as the left
private fun tabX(i: Int): Int = 96 + i * 157

// The top menu and one tab's screen at a time (components/MainScene.brs), the overlays above
// them, the note at the top right and the exit hint
class Shell(val context: Context, val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("shell", Context.MODE_PRIVATE)

    // A tab's screen is created the first time the tab opens and kept, so it keeps its place
    private val screens = HashMap<String, Screen>()
    private val overlays = mutableStateListOf<Screen>()
    private var cur by mutableIntStateOf(0) // tab whose screen is shown
    private var pos by mutableIntStateOf(0) // tab the menu's focus is on
    private var entered: String? = null     // tab whose screen was entered and not left since
    private var stopped = false
    private var noteText by mutableStateOf("")
    private var noteJob: Job? = null
    private var exitHint by mutableStateOf(false)
    private var exitJob: Job? = null

    // True while the menu has the focus; 首页's banner turns then too
    var menuFocus by mutableStateOf(false)
        private set

    init {
        // The tab entered last; 频道 the first time, or for an id no tab has
        val saved = prefs.getString("tab", null)
        enterTab(TABS.indexOfFirst { it.first == saved }.coerceAtLeast(0))
    }

    // An overlay above the tabs: it gets every key
    fun push(screen: Screen) {
        showing().onPause()
        overlays.add(screen)
        screen.onEnter()
        // Pushed while the app is in the background (a lookup that answered late): it must not
        // start playing there. onAppStart resumes it.
        if (stopped) screen.onPause()
    }

    // Removes the top overlay, or the given one; what shows again resumes
    fun pop(screen: Screen? = null) {
        val gone = screen ?: overlays.lastOrNull() ?: return
        val wasTop = gone === overlays.lastOrNull()
        if (!overlays.remove(gone)) return
        gone.onLeave()
        if (wasTop) showing().onResume()
    }

    // Roku's note at the top right, as LiveView's showNote: 2.6 s (LG's toasts)
    fun note(text: String) {
        noteText = text
        noteJob?.cancel()
        noteJob = scope.launch {
            delay(2600)
            noteText = ""
        }
    }

    // Enters the tab as from the menu (首页's 查看更多, the not-found dialog's 去搜索)
    fun openTab(id: String, arg: Any? = null) {
        val i = TABS.indexOfFirst { it.first == id }
        if (i < 0) {
            Log.d("iTv", "openTab: no tab $id")
            return
        }
        enterTab(i, arg)
    }

    // Moves the focus to the menu, on the tab whose screen is shown
    fun focusMenu() {
        pos = cur
        menuFocus = true
    }

    fun onKey(key: String): Boolean {
        // An overlay keeps every key it leaves, so none reaches the menu under it; Back closes it
        overlays.lastOrNull()?.let { top ->
            if (!top.onKey(key) && key == Keys.BACK) pop(top)
            return true
        }
        if (menuFocus) return menuKey(key)
        val id = TABS[cur].first
        if (screens.getValue(id).onKey(key)) return true
        // Up reaches here from a tab's top row; in 频道 it changes channel instead
        if (key == Keys.BACK || (key == Keys.UP && id != CHANNELS)) {
            focusMenu()
            return true
        }
        return false
    }

    // The app went to the background: what shows pauses
    fun onAppStop() {
        stopped = true
        showing().onPause()
    }

    // The app came back. Not at launch: the tab shown was just entered.
    fun onAppStart() {
        if (!stopped) return
        stopped = false
        showing().onResume()
    }

    @Composable
    fun Content() {
        Box(Modifier.fillMaxSize()) {
            val id = TABS[cur].first
            val screen = screens.getValue(id)
            // Keyed: the VodKind tabs share one Content, which must not share its remembered state
            key(id) {
                if (id == CHANNELS) {
                    screen.Content() // full screen, the menu over it only while it has the focus
                } else {
                    // Below the 100 px menu, as Roku's vodViews group
                    Box(Modifier.fillMaxSize().padding(top = 100.px)) { screen.Content() }
                }
            }
            if (id != CHANNELS || menuFocus) Menu()
            for (overlay in overlays) {
                key(overlay) { overlay.Content() }
            }
            if (noteText != "") Note(noteText)
            if (exitHint) ExitHint()
        }
    }

    // The top overlay, else the tab's screen
    private fun showing(): Screen = overlays.lastOrNull() ?: screens.getValue(TABS[cur].first)

    // Shows tab i's screen and gives it the focus; every screen but LiveView keeps the menu above it
    private fun enterTab(i: Int, arg: Any? = null) {
        val id = TABS[i].first
        val screen = screens.getOrPut(id) { create(id) }
        val shown = entered
        cur = i
        pos = i
        menuFocus = false
        // The exit hint belongs to the menu: a Back in the tab entered is not the second one
        exitHint = false
        exitJob?.cancel()
        // Re-entering the tab shown from the menu over it must not enter it again (频道 would
        // tune again); an arg still reaches it, left and entered again with it
        if (shown != id || arg != null) {
            if (shown != null) screens.getValue(shown).onLeave()
            entered = id
            screen.onEnter(arg)
        }
        prefs.edit().putString("tab", id).apply()
    }

    private fun create(id: String): Screen = when (id) {
        CHANNELS -> LiveView(this)
        "home" -> VodHome(this)
        "search" -> VodSearch(this)
        "history" -> VodHistory(this)
        "settings" -> VodSettings(this)
        else -> VodKind(this, id)
    }

    // Every key while the menu has the focus; false: left to the system
    private fun menuKey(key: String): Boolean {
        when (key) {
            Keys.LEFT -> if (pos > 0) pos -= 1
            Keys.RIGHT -> if (pos < TABS.size - 1) pos += 1
            Keys.OK, Keys.DOWN -> enterTab(pos)
            Keys.BACK -> {
                // A second Back while the hint is up exits; one alone is easy to press by accident
                if (exitHint) return false
                exitHint = true
                exitJob?.cancel()
                exitJob = scope.launch {
                    delay(2000)
                    exitHint = false
                }
            }
            else -> return false
        }
        return true
    }

    // White text and an underline for the tab whose screen is shown; while the menu has the
    // focus, a box on the focused tab
    @Composable
    private fun Menu() {
        Box(Modifier.fillMaxWidth().height(100.px).background(Color(0xB3000000))) {
            // Both marks centred in the slot, as its label is: (157 - 150) / 2 and (157 - 60) / 2
            if (menuFocus) {
                Box(
                    Modifier.offset(x = (tabX(pos) + 3).px, y = 16.px)
                        .size(150.px, 68.px)
                        .background(Color(0xFF2E7DF6))
                )
            }
            Box(
                Modifier.offset(x = (tabX(cur) + 48).px, y = 88.px)
                    .size(60.px, 6.px)
                    .background(Color.White)
            )
            TABS.forEachIndexed { i, tab ->
                val lit = i == cur || (menuFocus && i == pos)
                Box(
                    Modifier.offset(x = tabX(i).px).size(157.px, 100.px),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tab.second,
                        color = if (lit) Color.White else Color(0xFFAAAAAA),
                        fontSize = 40.pxSp,
                        maxLines = 1,
                        style = TextStyle(),
                    )
                }
            }
        }
    }

    // LiveView's box at the top right, 80 px from the edge as on LG, its width fitted to the text
    @Composable
    private fun Note(text: String) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(top = 48.px, end = 80.px)
                    .height(150.px)
                    .background(Color(0xE60F1014))
                    .padding(horizontal = 48.px),
                contentAlignment = Alignment.Center,
            ) {
                Text(text, color = Color.White, fontSize = 96.pxSp, maxLines = 1, style = TextStyle())
            }
        }
    }

    @Composable
    private fun ExitHint() {
        Box(
            Modifier.offset(x = 610.px, y = 140.px)
                .size(700.px, 90.px)
                .background(Color(0xB3000000)),
            contentAlignment = Alignment.Center,
        ) {
            Text("再按一次返回键退出", color = Color.White, fontSize = 40.pxSp, maxLines = 1, style = TextStyle())
        }
    }
}
