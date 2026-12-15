package io.github.peterhayu.itv.live

import android.content.Context
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.VideoSurface
import io.github.peterhayu.itv.newPlayer
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

// The 频道 tab: full-screen live player with the channel list, its groups and 设置, the * menu,
// number keys, the banner and the notes at the top right. Ported from components/LiveView.brs
// and LiveView.xml of the Roku app (layout in 1920x1080 Roku pixels, through .px / .pxSp).

private const val TAG = "iTv"
private const val ROW_PX = 84 // a row of the lists and the menu
private const val LIST_ROWS = 11 // rows the channel list shows at once
private const val TUNE_MS = 450L // debounce: holding Up/Down only loads where it stops
private const val START_MS = 12_000L // a line that has not started by then fails
private const val PROBE_TIMER_MS = 8_000L // backstop for a line check that never answers (its own budget is 6 s)
private const val BANNER_MS = 5_000L
private const val NUM_MS = 1_500L // a channel number tunes this long after its last digit
private const val NOTE_MS = 2_600L
private const val HLS = "application/x-mpegURL" // as Roku's streamFormat "hls": not every line's URL ends in .m3u8

private val BANNER_BG = Color(0xB3000000)
private val SUB_TEXT = Color(0xFFC8C8C8)
private val PANEL_BG = Color(0xCC000000)
private val MARK = Color(0x40FFFFFF)
private val MENU_BG = Color(0xE6141414)
private val NUM_BG = Color(0xE60F1014)
private val NUM_GREEN = Color(0xFF00C060)
// Roku LabelList defaults: light text, and dark text on the white focus bar
private val ROW_TEXT = Color(0xFFDDDDDD)
private val FOCUSED_TEXT = Color(0xFF262626)

private val MENU_ROWS = listOf("这条线路在播广告，换一条", "显示频道信息", "取消")

private class Tab(val label: String, val indexes: List<Int>)

class LiveView(private val shell: Shell) : Screen {
    private val prefs = shell.context.getSharedPreferences("live", Context.MODE_PRIVATE)

    // What Content() draws
    private var player: ExoPlayer? by mutableStateOf(null)
    private var status by mutableStateOf("")
    private var bannerVisible by mutableStateOf(false)
    private var bannerNum by mutableStateOf("")
    private var bannerName by mutableStateOf("")
    private var bannerSub by mutableStateOf("")
    private var panelVisible by mutableStateOf(false)
    private var groupsFocused by mutableStateOf(false) // else the channel list has the focus
    private var groupLabels by mutableStateOf(emptyList<String>())
    private var tabContent by mutableStateOf(emptyList<List<String>>()) // rows of each tab, built once so changing group is instant; 设置 last
    private var tabIdx by mutableStateOf(0) // tab the list shows, also the groups column's focus
    private var listRow by mutableStateOf(0) // the list's focused row
    private var listTop by mutableStateOf(0) // the list's first row shown
    private var menuVisible by mutableStateOf(false)
    private var menuRow by mutableStateOf(0) // the * menu's row marked
    private var numVisible by mutableStateOf(false)
    private var numText by mutableStateOf("")
    private var numColor by mutableStateOf(Color.White)
    private var numWidth by mutableStateOf(260)

    private var all = emptyList<Channel>() // every channel of the playlists, kept so 设置's 常用/全部 needs no download
    private var favorites = emptyList<String>() // the favorites of sources.json
    private var showAll = false // 设置: 频道 全部 rather than 常用
    private var setRow = 0 // the 设置 row chosen last, where that group opens
    private var channels = emptyList<Channel>()
    private var curIdx = 0
    private var lineIdx = 0
    private var order = emptyList<Int>() // line indexes in play order
    private var orderPos = 0 // position of the current line in order
    private var failed = false // all lines of the current channel failed
    private var tuning = false // a channel change is waiting for its debounce or its line check
    private var startRunning = false // the start timer runs
    private var lineStarted = false // the current line has begun loading (seen buffering or playing)
    private var tried = 0 // lines that failed in a row since the channel last played
    private var savedKey = "" // the channel saved as the last one played
    private var good = HashMap<String, String>() // channel key -> URL of the line that last played
    private var checkKey = "" // channel whose line check is awaited, "" when none
    private var checkIdx = emptyList<Int>() // line indexes sent to that check, in the order sent
    private var adDirs: MutableSet<String> = HashSet() // learned ad folders and clips (see isAd), and lines reported in the * menu
    private var seen: MutableMap<String, String> = HashMap() // segment -> channel key, this session only
    private var tabs = emptyList<Tab>() // group tabs of the channel list (see groupTabs)
    private var task: Job? = null // the playlist download, started when the view is active with none (again after a failed one)
    private var numBuffer = "" // the channel number being typed
    private var active = false // shown and not paused: Roku's active field
    private var paused = false // left active by onPause, so onResume tunes again
    private var lineListener: Player.Listener? = null // the current line's; events of a line replaced are dropped

    private var probeJob: Job? = null
    private var tuneTimer: Job? = null
    private var startTimer: Job? = null
    private var probeTimer: Job? = null
    private var bannerTimer: Job? = null
    private var numTimer: Job? = null

    override fun onEnter(arg: Any?) {
        if (active) return // re-entering 频道 from the menu over it must not tune again
        paused = false
        setActive(true)
    }

    override fun onLeave() {
        paused = false
        if (active) setActive(false)
        releasePlayer()
    }

    override fun onPause() {
        if (!active) return
        paused = true
        setActive(false)
        releasePlayer()
    }

    override fun onResume() {
        if (!paused) return
        paused = false
        setActive(true)
    }

    // Roku's onActive: true tunes the current channel again (with no channel list and no download
    // running: loads the playlists); false stops the stream, its timers and late events.
    private fun setActive(on: Boolean) {
        active = on
        if (on) {
            if (task == null) {
                status = "正在加载频道..."
                loadList()
            } else if (channels.isNotEmpty()) {
                tune(curIdx)
            }
        } else {
            checkKey = "" // a line check still running no longer counts
            tuneTimer?.cancel()
            probeTimer?.cancel()
            stopStartTimer()
            stopVideo()
        }
    }

    // The download's answer: the list at start, or 设置's refresh when a list is already there
    private fun onResult(res: ListResult) {
        if (res.error != "") {
            if (channels.isNotEmpty()) { // a refresh: the list that was there stays
                Log.d(TAG, "refresh failed: ${res.error}")
                showNote("刷新失败，请稍后再试", 1060)
                return
            }
            status = res.error
            task = null // coming back to the view downloads the lists again
            return
        }
        all = res.all
        favorites = res.favorites

        if (channels.isNotEmpty()) { // a refresh: the channel playing tunes again from the new list, the first if it is gone
            showChannels(channels[curIdx].key)
            showNote("已更新：${channels.size} 个频道", 1000)
        } else {
            val last = prefs.getString("last", "") ?: ""
            savedKey = last
            showAll = prefs.getBoolean("all", false)
            prefs.getString("good", null)?.let { text ->
                try {
                    val saved = JSONObject(text)
                    good = HashMap()
                    saved.keys().forEach { k -> good[k] = saved.optString(k) }
                } catch (e: JSONException) {
                    Log.d(TAG, "remembered lines unreadable: $e")
                }
            }
            prefs.getStringSet("addirs", null)?.let { adDirs = HashSet(it) }
            showChannels(last)
        }
        if (active) tune(curIdx) // else the view was left before the answer came: entering again tunes it
    }

    // Shows 常用 or 全部 of the channels downloaded: the list's rows, its group tabs and, last, 设置.
    // curIdx becomes the channel keyed keep, or the first channel when the list has none (false).
    private fun showChannels(keep: String): Boolean {
        channels = visibleChannels(all, favorites, showAll)
        val rows = channels.map { ch ->
            var row = "${ch.num}  ${ch.name}"
            if (ch.sub != "") row += "  ${ch.sub}"
            if (ch.lines.size > 1) row += "  ${ch.lines.size}线"
            row
        }
        tabs = groupTabs(channels)
        tabContent = tabs.map { t -> t.indexes.map { rows[it] } } + listOf(settingRows()) // 设置, after the channel groups as on LG; not in tabs
        groupLabels = tabs.map { "${it.label} ${it.indexes.size}" } + "设置"

        var found = false
        curIdx = 0
        for (i in channels.indices) {
            if (channels[i].key == keep) {
                curIdx = i
                found = true
            }
        }
        if (panelVisible) showTab(tabs.size) // 设置's toggle or refresh: the list stays open there
        return found
    }

    // The rows of 设置 (LG's settingRows, without its player row)
    private fun settingRows(): List<String> {
        val mode = if (showAll) "全部" else "常用"
        return listOf("频道　$mode", "刷新频道列表", "重新检测线路")
    }

    // OK on a row of 设置 (LG's runSetting); the list stays open on it
    private fun runSetting(row: Int) {
        setRow = row
        when (row) {
            0 -> { // 常用 <-> 全部 from the channels in memory; the channel playing plays on if the new list has it
                showAll = !showAll
                if (showAll) prefs.edit().putBoolean("all", true).apply() else prefs.edit().remove("all").apply()
                if (!showChannels(channels[curIdx].key)) tune(0)
            }
            1 -> { // the playlists again; onResult keeps the list there if this fails
                showNote("正在刷新...", 560)
                loadList()
            }
            else -> { // every channel's lines are checked again on its next visit
                good = HashMap()
                adDirs = HashSet()
                prefs.edit().remove("good").remove("addirs").apply()
                if (checkKey != "") checkLines(-1) // a check under way would bring the old folders back
                showNote("已清除，下次换台时重新检测", 1340)
            }
        }
    }

    // Downloads the playlists: at start, after a failed start, and on 设置's refresh. Only the latest
    // download's answer counts.
    private fun loadList() {
        task?.cancel()
        // Started once assigned: a download that ends at once (no playlists) clears task in onResult
        val job = shell.scope.launch(start = CoroutineStart.LAZY) { onResult(loadChannels()) }
        task = job
        job.start()
    }

    private fun tune(idx: Int) {
        val n = channels.size
        if (n == 0) return
        curIdx = ((idx % n) + n) % n
        lineIdx = goodLine(channels[curIdx])
        if (lineIdx < 0) lineIdx = 0 // what the banner shows until a check picks the line
        tried = 0
        failed = false
        tuning = true
        checkKey = "" // a check still running for the old channel no longer counts
        // Stop the old channel now so its late errors or start timeout cannot count against the
        // new channel during the debounce.
        stopStartTimer()
        stopVideo()
        status = "正在加载..."
        showBanner()

        tuneTimer?.cancel()
        tuneTimer = after(TUNE_MS) { onTuned() }
    }

    // The debounce ended: a remembered line plays at once, as does a lone line; otherwise every
    // line is checked first and onProbe starts the best one.
    private fun onTuned() {
        if (!active) return // a fire queued before the view was left
        val ch = channels[curIdx]
        if (goodLine(ch) < 0 && ch.lines.size > 1) {
            checkLines(-1)
        } else {
            order = naturalOrder(ch.lines.size)
            orderPos = lineIdx
            startLine()
        }
    }

    // Asks every line but skip (-1: none) for its playlist at once
    private fun checkLines(skip: Int) {
        val ch = channels[curIdx]
        tuning = true // nothing plays until the result is in
        stopVideo()
        status = "正在加载..."
        checkKey = ch.key
        checkIdx = ch.lines.indices.filter { it != skip }
        val key = ch.key
        val urls = checkIdx.map { ch.lines[it].url }
        // The check works on copies: what it learns counts only if its answer does
        val ads = HashSet(adDirs)
        val seenNow = HashMap(seen)
        probeJob?.cancel() // a new check per channel: the old one's answer no longer counts
        probeJob = shell.scope.launch {
            val ranked = probeLines(urls, key, ads, seenNow)
            onProbe(key, ranked, ads, seenNow)
        }
        probeTimer?.cancel()
        probeTimer = after(PROBE_TIMER_MS) { onProbeTimeout() }
    }

    // The check has a 6 s budget of its own. If no answer came at all, play in list order rather
    // than leave the channel on the loading screen.
    private fun onProbeTimeout() {
        if (checkKey == "") return
        checkKey = ""
        order = checkIdx
        orderPos = 0
        lineIdx = order[0]
        startLine()
        showBanner()
    }

    private fun onProbe(channelKey: String, ranked: List<Int>, ads: MutableSet<String>, seenNow: MutableMap<String, String>) {
        if (channelKey != checkKey) return // the user has left the channel or picked a line
        checkKey = ""
        probeTimer?.cancel()
        val learned = ads.size != adDirs.size
        adDirs = ads
        seen = seenNow
        if (learned) saveAds()
        order = ranked.map { checkIdx[it] }
        orderPos = 0
        lineIdx = order[0]
        startLine()
        showBanner()
    }

    private fun startLine() {
        if (channels.isEmpty()) return
        tuneTimer?.cancel()
        tuning = false
        checkKey = "" // a line is starting: a check still running no longer counts
        failed = false
        lineStarted = false
        val ch = channels[curIdx]

        stopVideo()
        val p = player ?: newPlayer(shell.context).also { player = it }
        val listener = lineEvents()
        lineListener = listener
        p.addListener(listener)
        p.setMediaItem(MediaItem.Builder().setUri(ch.lines[lineIdx].url).setMimeType(HLS).build())
        p.prepare()
        p.playWhenReady = true

        status = "正在加载..."
        startStartTimer()
    }

    // The player's events for the line just started, as Roku's Video states
    private fun lineEvents(): Player.Listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (lineListener !== this) return // a line already replaced
            when (playbackState) {
                Player.STATE_BUFFERING -> onVideoState("buffering")
                Player.STATE_READY -> onVideoState("playing")
                Player.STATE_ENDED -> onVideoState("finished")
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (lineListener !== this) return
            Log.d(TAG, "player error ${error.errorCode}: ${error.message}")
            // Fell behind a short live window (a stall on Wi-Fi): the line is alive, so go back
            // to the live edge instead of failing it and forgetting it
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                player?.let {
                    it.seekToDefaultPosition()
                    it.prepare()
                }
                return
            }
            onVideoState("error")
        }
    }

    private fun onVideoState(state: String) {
        if (channels.isEmpty()) return
        // Nothing plays during the debounce: an event still arriving from the old channel must not
        // fail a line of the new one.
        if (tuning) return
        if (!active) return // the stopped stream's late events must not start another line
        if (state == "buffering" || state == "playing") lineStarted = true
        when (state) {
            "playing" -> {
                status = ""
                stopStartTimer()
                // Remember only channels that really play, and keep writes off the key-repeat path
                val key = channels[curIdx].key
                if (key != savedKey) {
                    savedKey = key
                    prefs.edit().putString("last", key).apply()
                }
                tried = 0
                val url = channels[curIdx].lines[lineIdx].url
                if (good[key] != url) {
                    good[key] = url
                    saveGood()
                }
            }
            "buffering" -> if (!startRunning) startStartTimer()
            "error" -> lineFailed()
            // A failed line may still report its end after the next line was requested
            "finished" -> if (lineStarted) lineFailed()
        }
    }

    private fun onStartTimer() {
        if (!startRunning) return // a fire queued before the timer was stopped
        startRunning = false
        if (channels.isEmpty()) return
        if (player?.playbackState != Player.STATE_READY) lineFailed()
    }

    private fun lineFailed() {
        stopStartTimer()
        lineStarted = false // this line is over: its late end must not fail it twice
        val ch = channels[curIdx]
        Log.d(TAG, "line failed: ${ch.lines[lineIdx].url}")

        var forgot = false
        if (good[ch.key] == ch.lines[lineIdx].url) { // the remembered line stopped working: forget it
            good.remove(ch.key)
            saveGood()
            forgot = true
        }

        // Wrap around: a remembered or hand-picked start leaves earlier lines untried.
        tried++
        val n = ch.lines.size
        if (forgot && tried == 1 && n > 2) {
            checkLines(lineIdx) // rank the other lines before going on
        } else if (tried < n) {
            orderPos = (orderPos + 1) % order.size
            lineIdx = order[orderPos]
            startLine()
        } else {
            stopVideo()
            failed = true
            status = "暂时无法播放，请换台"
        }
        showBanner() // its line counter names the line now being tried; stays up when all failed
    }

    private fun showBanner() {
        val ch = channels[curIdx]
        bannerNum = ch.num.toString()
        bannerName = ch.name
        var subText = ch.sub
        val n = ch.lines.size
        if (n > 1) subText += "  线路 ${lineIdx + 1}/$n"
        bannerSub = subText
        bannerVisible = !panelVisible // the open list covers the banner's place
        bannerTimer?.cancel()
        bannerTimer = after(BANNER_MS) { onBannerTimer() }
    }

    private fun onBannerTimer() {
        if (!failed) bannerVisible = false
    }

    // OK on a row of the list
    private fun onItemSelected() {
        if (channels.isEmpty()) return
        if (confirmNumber()) return
        if (tabIdx == tabs.size) { // 设置
            runSetting(listRow)
            return
        }
        closePanel()
        tune(tabs[tabIdx].indexes[listRow])
    }

    private fun openPanel() {
        showTab(tabOf(tabs, curIdx))
        panelVisible = true
        bannerVisible = false
        groupsFocused = false
    }

    // OK in the groups column
    private fun onGroupSelected() {
        if (confirmNumber()) return
        groupsFocused = false
    }

    // Shows that tab in the list, focused on the current channel if it is there, else on the first
    // row; 设置, after the channel groups, on the row chosen last
    private fun showTab(i: Int) {
        tabIdx = i
        var row = setRow
        if (i < tabs.size) {
            row = 0
            tabs[i].indexes.forEachIndexed { r, idx -> if (idx == curIdx) row = r }
        }
        listTop = 0 // new content starts at its top
        focusRow(row)
    }

    // The list's focus floats over the rows shown; they scroll only when it passes an edge
    private fun focusRow(row: Int) {
        listRow = row
        if (row < listTop) listTop = row
        if (row >= listTop + LIST_ROWS) listTop = row - LIST_ROWS + 1
    }

    private fun closePanel() {
        panelVisible = false
    }

    // * with the list closed: LG's RED and YELLOW keys as a menu over the picture, which plays on.
    // A menu, not a key that acts at once: one stray press would mark a good line as adverts.
    private fun openMenu() {
        menuRow = 0
        menuVisible = true
    }

    // OK on a row of the * menu: it closes, then the row acts (取消 only closes)
    private fun menuPick() {
        menuVisible = false
        if (menuRow == 0) {
            reportAd()
        } else if (menuRow == 1) {
            showBanner() // for its 5 s again
        }
    }

    // LG's reportAd: the line on screen shows adverts. Its URL joins the learned ad set, so every
    // later check ranks it with the ad loops until 重新检测线路, and the channel goes on as if the
    // line had failed: its next line, or the "no line works" state when none is left.
    private fun reportAd() {
        val onScreen = player?.playbackState == Player.STATE_READY // Roku: playing or paused
        if (tuning || failed || !onScreen) return // no line is on screen to report
        val url = channels[curIdx].lines[lineIdx].url
        adDirs.add(url) // not learnAd: a full set still takes what the viewer reports
        saveAds()
        showNote("已跳过广告线路", 760)
        lineFailed() // also forgets the line if it was the one remembered, as it is once it has played
    }

    private fun startStartTimer() {
        startTimer?.cancel()
        startTimer = after(START_MS) { onStartTimer() }
        startRunning = true
    }

    private fun stopStartTimer() {
        startTimer?.cancel()
        startRunning = false
    }

    override fun onKey(key: String): Boolean {
        if (channels.isEmpty()) return false

        if (key.length == 1 && key[0] in '0'..'9') { // a channel number, with the list open or closed: tuned 1.5 s after its last digit
            numBuffer = if (numBuffer.length >= 3) key else numBuffer + key // at most 3 digits; one more starts a new number
            showNum(numBuffer, NUM_GREEN, 260, NUM_MS)
            return true
        }

        if (menuVisible) { // Up/Down move, OK acts, Back closes; no other key gets past it
            if (key == "up" && menuRow > 0) menuRow--
            if (key == "down" && menuRow < MENU_ROWS.size - 1) menuRow++
            if (key == "back") menuVisible = false
            if (key == "OK" && !confirmNumber()) menuPick()
            return true
        }

        if (panelVisible) {
            if (groupsFocused) {
                when (key) {
                    "up" -> if (tabIdx > 0) showTab(tabIdx - 1)
                    "down" -> if (tabIdx < groupLabels.size - 1) showTab(tabIdx + 1)
                    "OK" -> onGroupSelected()
                    "right" -> groupsFocused = false
                    "back", "left" -> closePanel()
                }
            } else {
                val rows = tabContent[tabIdx].size
                when (key) {
                    "up" -> if (listRow > 0) focusRow(listRow - 1)
                    "down" -> if (listRow < rows - 1) focusRow(listRow + 1)
                    "OK" -> onItemSelected()
                    "left" -> groupsFocused = true
                    "back" -> closePanel()
                }
            }
            return true // swallow the rest so Back cannot leave while the panel is open
        }

        when (key) {
            "up" -> tune(curIdx - 1)
            "down" -> tune(curIdx + 1)
            "left", "right" -> {
                val n = channels[curIdx].lines.size
                val delta = if (key == "left") -1 else 1
                lineIdx = ((lineIdx + delta) % n + n) % n
                order = naturalOrder(n) // failover from a hand-picked line goes on in list order
                orderPos = lineIdx
                tried = 0
                startLine()
                showBanner()
            }
            "OK" -> if (!confirmNumber()) openPanel()
            "options" -> openMenu() // Roku's * key
            else -> return false // Back goes to the shell's menu
        }
        return true
    }

    // The number typed: its channel tunes at once, else 没有 N 号频道 shows for 2.6 s. With no
    // number typed, that message's time is up.
    private fun onNumTimer() {
        numVisible = false
        if (numBuffer == "") return
        val n = numBuffer.toInt()
        numBuffer = ""
        for (i in channels.indices) {
            if (channels[i].num == n) {
                if (panelVisible) closePanel() // first, so the banner shows
                menuVisible = false // its rows were about the channel left
                tune(i)
                tuneTimer?.cancel() // no Up/Down debounce: the channel was chosen
                onTuned()
                return
            }
        }
        Log.d(TAG, "no channel: $n")
        showNum("没有 $n 号频道", Color.White, 760, NOTE_MS)
    }

    // OK, wherever the focus is: a number being typed is confirmed at once and OK does nothing
    // else; false when none is
    private fun confirmNumber(): Boolean {
        if (numBuffer == "") return false
        numTimer?.cancel() // its commit is now
        onNumTimer()
        return true
    }

    // The box at the top right, 80 px from the edge, for ms (then onNumTimer)
    private fun showNum(text: String, color: Color, width: Int, ms: Long) {
        numText = text
        numColor = color
        numWidth = width
        numVisible = true
        numTimer?.cancel()
        numTimer = after(ms) { onNumTimer() }
    }

    // A note in that box for 2.6 s (LG's toasts), white as 没有 N 号频道, width fitted to the text.
    // A number being typed keeps the box, its text and its timer: the note is dropped.
    private fun showNote(text: String, width: Int) {
        if (numBuffer != "") return
        showNum(text, Color.White, width, NOTE_MS)
    }

    // Index of the line that last played on this channel, or -1
    private fun goodLine(ch: Channel): Int {
        val url = good[ch.key] ?: return -1
        return ch.lines.indexOfFirst { it.url == url }
    }

    private fun saveGood() {
        prefs.edit().putString("good", JSONObject(good).toString()).apply()
    }

    private fun saveAds() {
        prefs.edit().putStringSet("addirs", HashSet(adDirs)).apply()
    }

    private fun after(ms: Long, action: () -> Unit): Job = shell.scope.launch {
        delay(ms)
        action()
    }

    // Stops the line playing (the picture goes black) and drops its events
    private fun stopVideo() {
        val p = player ?: return
        lineListener?.let { p.removeListener(it) }
        lineListener = null
        p.stop()
        p.clearMediaItems()
    }

    private fun releasePlayer() {
        val p = player ?: return
        lineListener?.let { p.removeListener(it) }
        lineListener = null
        player = null
        p.release()
    }

    @Composable
    override fun Content() {
        val listState = rememberLazyListState()
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            player?.let { VideoSurface(it, Modifier.fillMaxSize()) }

            if (status != "") {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Label(status, 56, Color.White) }
            }

            if (bannerVisible) {
                Box(Modifier.offset(y = 800.px).size(1920.px, 280.px).background(BANNER_BG)) {
                    Box(Modifier.offset(80.px, 30.px).size(300.px, 220.px), contentAlignment = Alignment.CenterStart) {
                        Label(bannerNum, 140, Color.White)
                    }
                    Box(Modifier.offset(400.px, 50.px).size(1440.px, 100.px), contentAlignment = Alignment.CenterStart) {
                        Label(bannerName, 72, Color.White)
                    }
                    Box(Modifier.offset(400.px, 160.px).size(1440.px, 70.px), contentAlignment = Alignment.CenterStart) {
                        Label(bannerSub, 44, SUB_TEXT)
                    }
                }
            }

            if (panelVisible) {
                Box(Modifier.size(820.px, 1080.px).background(PANEL_BG)) {
                    // Marks the chosen group under the groups column
                    Box(Modifier.offset(20.px, (78 + tabIdx * ROW_PX).px).size(170.px, ROW_PX.px).background(MARK))
                    // Up to six channel groups, then 设置: all seven fit, so the column never scrolls
                    Column(Modifier.offset(20.px, 78.px)) {
                        groupLabels.forEachIndexed { i, label -> ListRow(label, groupsFocused && i == tabIdx, 170, 36) }
                    }
                    val rows = tabContent.getOrElse(tabIdx) { emptyList() }
                    LaunchedEffect(tabIdx, listTop) { listState.scrollToItem(listTop) }
                    LazyColumn(
                        modifier = Modifier.offset(220.px, 78.px).size(570.px, (ROW_PX * LIST_ROWS).px),
                        state = listState,
                        userScrollEnabled = false,
                    ) {
                        itemsIndexed(rows) { i, text -> ListRow(text, !groupsFocused && i == listRow, 570, 40) }
                    }
                }
            }

            // The * menu over the picture, which plays on
            if (menuVisible) {
                Box(Modifier.offset(600.px, 200.px).size(720.px, 300.px).background(MENU_BG)) {
                    Box(Modifier.offset(20.px, (24 + menuRow * ROW_PX).px).size(680.px, ROW_PX.px).background(MARK))
                    MENU_ROWS.forEachIndexed { i, text ->
                        Box(Modifier.offset(60.px, (24 + i * ROW_PX).px).size(640.px, ROW_PX.px), contentAlignment = Alignment.CenterStart) {
                            Label(text, 36, Color.White)
                        }
                    }
                }
            }

            // The channel number being typed, 没有 N 号频道 or a note, above the video, the list and the menu
            if (numVisible) {
                Box(
                    Modifier.offset((1840 - numWidth).px, 48.px).size(numWidth.px, 150.px).background(NUM_BG),
                    contentAlignment = Alignment.Center,
                ) { Label(numText, 96, numColor) }
            }
        }
    }
}

// Tabs of the channel list: 全部, then each group that has channels; indexes point into channels
private fun groupTabs(channels: List<Channel>): List<Tab> {
    val groups = listOf("all" to "全部", "cctv" to "央视", "ws" to "卫视", "hk" to "港澳", "tw" to "台湾", "other" to "其他")
    return groups
        .map { (id, label) -> Tab(label, channels.indices.filter { id == "all" || channels[it].group == id }) }
        .filter { it.indexes.isNotEmpty() }
}

// The tab to open the list on: the channel's own group rather than 全部
private fun tabOf(tabs: List<Tab>, channelIndex: Int): Int {
    for (t in 1 until tabs.size) {
        if (channelIndex in tabs[t].indexes) return t
    }
    return 0
}

private fun naturalOrder(n: Int): List<Int> = List(n) { it }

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

// A row of the groups column or the channel list; the focused one as Roku's focus bar
@Composable
private fun ListRow(text: String, focused: Boolean, widthPx: Int, sizePx: Int) {
    Box(
        Modifier.size(widthPx.px, ROW_PX.px).background(if (focused) Color.White else Color.Transparent).padding(horizontal = 12.px),
        contentAlignment = Alignment.CenterStart,
    ) { Label(text, sizePx, if (focused) FOCUSED_TEXT else ROW_TEXT) }
}
