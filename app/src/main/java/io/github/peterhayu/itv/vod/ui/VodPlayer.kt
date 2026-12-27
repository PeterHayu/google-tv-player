package io.github.peterhayu.itv.vod.ui

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import io.github.peterhayu.itv.Keys
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.VideoSurface
import io.github.peterhayu.itv.newPlayer
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.vod.HistoryRecord
import io.github.peterhayu.itv.vod.MenuRow
import io.github.peterhayu.itv.vod.Skip
import io.github.peterhayu.itv.vod.VodItem
import io.github.peterhayu.itv.vod.VodPlay
import io.github.peterhayu.itv.vod.VodRequest
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodTask
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The player (components/vod/VodPlayer.brs and .xml): an episode of a site item on one of its
// lines, a full-screen overlay above the detail page or the 历史 tab. The position goes to the
// watch history every 30 s while playing, on pause, at the episode's end and on Back; at the end
// the next episode starts (设置's 自动连播下一集; off, the player closes); on an error or no
// playback within 15 s the episode is tried on the next line at the same position, and once every
// line has failed on the same title of another source site (VodRequest.Alternates). Each stream
// gets its own listener, and events and timer fires are checked against isOpen and lineStarted:
// a stopped stream's late events must not act on what plays next or on a closed player. An
// episode from 0 starts after the title's intro; its outro starts the next episode (with 自动连播
// only, as LG's). Down or Up opens a menu (zone): episodes, speed and the title's skip setting.
// No Media3 controller: OK/play pause, Left/Right and rev/fwd seek 10 s (the contract's
// transport, Roku's own controls do not exist here).

private const val START_MS = 15_000L // a line that has not played by then fails
private const val NOTE_MS = 5_000L
private const val SEARCHING_NOTE = "正在查找其他片源…"
private const val TITLE_MS = 5_000L // the title stays this long into the picture
private const val BAR_MS = 3_000L // the progress bar after the last seek, while playing
private const val SAVE_TICKS = 30 // the position is saved every 30 ticks of a second
private const val SEEK_SEC = 10
private const val MENU_ROWS = 4
private const val HLS_MIME = "application/x-mpegURL" // MimeTypes.APPLICATION_M3U8
private val PLAYER_BLUE = Color(0xFF2E7DF6)

class VodPlayer(
    private val shell: Shell,
    private val home: VodItem, // the site item started with, its lines: history and the skip setting stay under it
    private val lineId: String,
    private val episodeIndex: Int, // from 1
    private val fromSec: Int,
) : Screen {
    // What Content() draws
    private var player: ExoPlayer? by mutableStateOf(null)
    private var titleText by mutableStateOf("")
    private var titleVisible by mutableStateOf(false)
    private var noteText by mutableStateOf("")
    private var noteVisible by mutableStateOf(false)
    private var failed by mutableStateOf(false) // every line failed: the message shows
    private var zone by mutableStateOf("video") // "video", the menu's "menu" or "episodes"
    private var menuTitle by mutableStateOf("")
    private var menuRows by mutableStateOf(emptyList<MenuRow>()) // VodPlay.menuRows
    private var menuFocus by mutableIntStateOf(0)
    private var menuTop by mutableIntStateOf(0)
    private var gridLabels by mutableStateOf(emptyList<String>()) // 选集's episodes
    private var gridCols by mutableIntStateOf(10)
    private var gridFocus by mutableIntStateOf(0)
    private var gridTop by mutableIntStateOf(0)
    private var barVisible by mutableStateOf(false)
    private var barSec by mutableIntStateOf(0)
    private var barDur by mutableIntStateOf(0)

    private var isOpen = false // from onEnter to close
    private var suspended = false // onPause released the stream; onResume starts it again
    private var item: VodItem = home // the site item playing: home, or another site's copy of it
    private var lineIdx = 0 // the line playing
    private var ep = 1 // the episode playing: its index on that line, from 1
    private var wantLabel = "" // the episode as chosen, which other lines and sites are searched for
    private var wantIndex = 1 // (VodPlay.episodeOn): its label, and its index on the line it was chosen on
    private var resumeSec = 0 // where the episode starts, on this line or the next one tried
    private var tried = 0 // lines that failed in a row since the episode last played
    private var lineStarted = false // the current stream has begun loading (seen buffering or playing)
    private var played = false // the current stream has played
    private var lengthChecked = false // the current stream's start was checked against its length
    private var startRunning = false // the start timer runs
    private var resolveId = 0 // the share page being resolved, 0 when none
    private var alts: MutableList<VodItem>? = null // the other sites' copies still untried; null: not asked since a stream played on
    private var altId = 0 // the alternates request in flight, 0 when none
    private var seq = 0
    private var skip = Skip(0, 0) // the title's skip setting
    private var autoNext = true // 设置's 自动连播下一集 as the title started
    private var noticed = false // 即将播放 has shown for this episode
    private var speed = 1 // the speed chosen, its index in VodPlay.speeds(): 1x at each title's start
    private var menuAt = 0 // the row last chosen
    private var menuSkip = Skip(0, 0) // what the 设置片头 and 设置片尾 rows say they set
    private var titleRunning = false // the title's timer runs
    private var paused = false // paused with OK or play
    private var streamListener: Player.Listener? = null // the current stream's; a replaced stream's events are dropped

    private var startJob: Job? = null
    private var resolveJob: Job? = null
    private var altJob: Job? = null
    private var tickJob: Job? = null
    private var noteJob: Job? = null
    private var titleJob: Job? = null
    private var barJob: Job? = null

    // Roku's onStart
    override fun onEnter(arg: Any?) {
        lineIdx = 0
        for (i in item.lines.indices) {
            if (item.lines[i].id == lineId) lineIdx = i
        }
        ep = episodeIndex.coerceIn(1, item.lines[lineIdx].episodes.size)
        chooseEpisode()
        val set = VodStore.settings()
        autoNext = set.next
        skip = VodStore.skipGet(item.id, Skip(set.intro, set.outro))
        resumeSec = VodPlay.startSec(fromSec, skip.intro)
        noticed = false
        speed = 1
        tried = 0
        failed = false
        isOpen = true
        startTicker()
        playEpisode()
        if (resumeSec != fromSec) showNote("已跳过片头")
    }

    // The app went to the background: the position is saved and the stream released
    override fun onPause() {
        if (!isOpen || suspended) return
        suspended = true
        if (played) {
            val sec = positionSec().toInt()
            save(sec)
            keepPosition(sec)
        }
        lineStarted = false
        played = false
        stopAll()
    }

    // Back from the background: the same episode again where it was left
    override fun onResume() {
        if (!suspended) return
        suspended = false
        if (!isOpen) return
        startTicker()
        if (failed) return
        // Every line had failed and the other sites were being asked: asked again, not the last line again
        if (tried >= item.lines.size) nextSource() else playEpisode()
    }

    override fun onLeave() {
        if (isOpen && played) save(positionSec().toInt()) // closed other than by Back or the end
        isOpen = false
        stopAll()
    }

    // The episode now chosen (ep of the current line) is the one failover looks for
    private fun chooseEpisode() {
        wantLabel = item.lines[lineIdx].episodes[ep - 1].label
        wantIndex = ep
    }

    // Starts episode ep of line lineIdx at resumeSec; a share page is resolved first. The title
    // shows it while it loads.
    private fun playEpisode() {
        if (zone != "video") closeMenu() // its rows are about the episode and line left
        val e = item.lines[lineIdx].episodes[ep - 1]
        titleText = VodPlay.title(item.title, e.label)
        showTitle()
        stopVideo()
        lineStarted = false
        played = false
        startStartTimer() // the resolve counts within the 15 s
        resolveId = 0
        resolveJob?.cancel()
        // A stream chosen meanwhile (the menu) drops the search for another site and the note saying it runs
        if (altId != 0) noteVisible = false
        altId = 0
        altJob?.cancel()
        if (VodPlay.isSharePage(e.url)) {
            seq += 1
            val id = seq
            resolveId = id
            resolveJob = shell.scope.launch {
                val res = VodTask.request(VodRequest.Resolve(e.url))
                if (!isOpen || resolveId != id) return@launch // closed, or the line was given up meanwhile
                resolveId = 0
                if (res.ok) startStream(res.url) else lineFailed()
            }
        } else {
            startStream(e.url)
        }
    }

    private fun startStream(url: String) {
        val p = player ?: newPlayer(shell.context).also { player = it }
        val listener = streamEvents()
        streamListener = listener
        p.addListener(listener)
        val media = MediaItem.Builder().setUri(url)
        if (VodPlay.streamFormat(url) == "hls") media.setMimeType(HLS_MIME)
        lengthChecked = false
        p.setMediaItem(media.build(), resumeSec * 1000L)
        p.prepare()
        p.playWhenReady = true
    }

    // The player's events for the stream just started, as Roku's Video states
    private fun streamEvents(): Player.Listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (streamListener !== this) return // a stream already replaced
            when (playbackState) {
                Player.STATE_BUFFERING -> onVideoState("buffering")
                Player.STATE_READY -> if (player?.playWhenReady == true) onVideoState("playing")
                Player.STATE_ENDED -> onVideoState("finished")
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (streamListener !== this) return
            Log.d("iTv", "vod player error ${error.errorCode}: ${error.message}")
            onVideoState("error")
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (streamListener !== this) return
            checkLength()
        }
    }

    private fun onVideoState(state: String) {
        if (!isOpen) return // the closed player's stream
        if (state == "buffering" || state == "playing") lineStarted = true
        // A failed stream may still report its end after the next one was requested
        if (!lineStarted) return
        when (state) {
            "buffering" -> showTitle()
            "playing" -> {
                startTitleTimer() // the title stays a few seconds into the picture
                if (!played) applySpeed() // a new stream, which may have started at 1x
                played = true
                tried = 0
                stopStartTimer()
            }
            "error" -> lineFailed()
            "finished" -> if (played) episodeEnded() else lineFailed()
        }
    }

    // An intro (or any start) at or past the episode's end would end the stream at once and fail
    // the line: once the length is known, such a start goes back to 0. Roku never fixed this.
    private fun checkLength() {
        if (lengthChecked || played) return
        val dur = durationSec()
        if (dur <= 0) return
        lengthChecked = true
        if (resumeSec >= dur) {
            resumeSec = 0
            player?.seekTo(0)
        }
    }

    private fun onStartTimer() {
        if (!startRunning) return // a fire queued before the timer was stopped
        startRunning = false
        lineFailed()
    }

    // Each second while the player is open: the 30 s save, the end of the episode, the bar
    private fun startTicker() {
        tickJob?.cancel()
        tickJob = shell.scope.launch {
            var ticks = 0
            while (true) {
                delay(1000)
                ticks += 1
                if (ticks % SAVE_TICKS == 0) onSaveTimer()
                onPosition()
                if (barVisible) showBarPosition()
            }
        }
    }

    private fun onSaveTimer() {
        if (isOpen && player?.isPlaying == true) save(positionSec().toInt())
    }

    // While a stream plays: the title's outro starts the next episode; 10 s before the end of an
    // episode with a next one, 即将播放 says which, once. Neither without 自动连播 (LG's).
    private fun onPosition() {
        if (!isOpen || !played) return // nothing playing yet
        if (player?.isPlaying != true) return // the position moves only while playing
        val eps = item.lines[lineIdx].episodes
        val action = VodPlay.endAction(positionSec(), durationSec(), skip.intro, skip.outro, autoNext && ep < eps.size, noticed)
        if (action == "outro") {
            leaveEpisode(ep + 1, "已跳过片尾")
        } else if (action == "notice") {
            noticed = true
            showNote("即将播放 " + eps[ep].label)
        }
    }

    // The stream failed: the same episode on the next line that has it, at the same position
    private fun lineFailed() {
        stopStartTimer()
        lineStarted = false // this stream is over: its late events must not fail the next one
        resolveId = 0
        resolveJob?.cancel()
        Log.d("iTv", "vod line failed: ${item.lines[lineIdx].id}")
        if (played) {
            keepPosition(positionSec().toInt())
            played = false
        }
        tried += 1
        playOnLine((lineIdx + 1) % item.lines.size)
    }

    // Where a stream that played stopped is where the next one starts. It played on (10 s) from
    // where it started: a later run of failures asks the other sites afresh. Not when it failed
    // where the last one did: two sites with the same broken stream would hand over to each other
    // without end.
    private fun keepPosition(sec: Int) {
        if (sec >= resumeSec + 10) alts = null
        if (sec > 0) resumeSec = sec
    }

    // Plays the episode wanted on line first or the next line that has it; a line without it
    // counts as failed. When every line has failed: another source site.
    private fun playOnLine(first: Int) {
        val n = item.lines.size
        var i = first
        while (tried < n) {
            val at = VodPlay.episodeOn(item.lines[i], wantLabel, wantIndex)
            if (at >= 0) {
                lineIdx = i
                ep = at + 1
                playEpisode()
                return
            }
            tried += 1
            i = (i + 1) % n
        }
        nextSource()
    }

    // Every line has failed: the other sites are asked for the title once a run of failures, then
    // their copies are tried in turn, each from its first line, for the same episode at the same
    // position. None left: the message.
    private fun nextSource() {
        val left = alts
        if (left == null) {
            stopVideo()
            showTitle()
            showNote(SEARCHING_NOTE)
            noteJob?.cancel() // the note stays until the answer, which can take longer than a note shows
            seq += 1
            val id = seq
            altId = id
            // The title opened and its year: a copy playing may give no year, which would let any year pass
            val req = VodRequest.Alternates(home.title, home.year, item.sourceId)
            altJob = shell.scope.launch {
                val res = VodTask.request(req)
                if (!isOpen || altId != id) return@launch // closed, or a stream was chosen meanwhile
                altId = 0
                alts = if (res.ok) res.items.toMutableList() else mutableListOf()
                nextSource()
            }
            return
        }
        // A copy without the episode is passed over before it becomes item: lineIdx and ep are
        // always that item's
        while (left.isNotEmpty()) {
            val alt = left.removeAt(0)
            if (VodPlay.findEpisode(alt.lines, wantLabel, wantIndex) != null) {
                item = alt
                tried = 0
                Log.d("iTv", "vod source: ${item.sourceId}")
                showNote("已切换到 " + item.sourceName)
                playOnLine(0)
                return
            }
        }
        giveUp()
    }

    private fun giveUp() {
        stopVideo()
        failed = true
        hideTitle()
        noteJob?.cancel()
        noteVisible = false
        zone = "video"
    }

    // OK on the message: the episode again from the first line, at the same position, then the
    // other sites again
    private fun retry() {
        failed = false
        tried = 0
        alts = null
        playOnLine(0)
    }

    // The episode played to its end: the next one on the same line from 0 (with 自动连播), else
    // the player closes
    private fun episodeEnded() {
        lineStarted = false
        save(durationSec().toInt()) // the duration, so a resume lands on the next episode
        val eps = item.lines[lineIdx].episodes
        if (autoNext && ep < eps.size) {
            switchEpisode(ep + 1, "下一集 " + eps[ep].label)
        } else {
            finish()
        }
    }

    // The outro, or 下一集, 上一集 or an episode of 选集 in the menu: the position left is saved,
    // as on Back, then episode to starts
    private fun leaveEpisode(to: Int, note: String) {
        if (played) save(positionSec().toInt())
        switchEpisode(to, note)
    }

    // Episode to of the line playing from its start, after the title's intro when one is set;
    // note: what the note says before 已跳过片头, "" for nothing
    private fun switchEpisode(to: Int, note: String) {
        ep = to
        chooseEpisode()
        resumeSec = VodPlay.startSec(0, skip.intro)
        noticed = false
        tried = 0
        alts = null // another episode: the copies left over were searched for the last one
        playEpisode()
        var text = note
        if (resumeSec > 0) text = VodView.join(listOf(note, "已跳过片头"), "，")
        if (text != "") showNote(text)
    }

    // The episode's position to the watch history, newest first; never a position of 0. Under the
    // title opened, whichever site plays it.
    private fun save(sec: Int) {
        if (sec <= 0) return
        var line = item.lines[lineIdx]
        var recEp = ep
        if (item.id != home.id) {
            // Another site's copy plays: saved as the same episode (VodPlay.episodeOn) on the opened
            // title's first line that has it, where resuming looks (VodView.playStart knows only its lines)
            val found = VodPlay.findEpisode(home.lines, wantLabel, wantIndex)
            if (found != null) {
                line = home.lines[found.line]
                recEp = found.at + 1
            }
        }
        VodStore.historySave(
            HistoryRecord(
                media = home.id,
                vod = home.vodId,
                source = home.sourceId,
                title = home.title,
                pic = home.pic,
                ep = recEp,
                label = line.episodes[recEp - 1].label,
                line = line.id,
                sec = sec,
                dur = durationSec().toInt(),
            )
        )
    }

    // Back: the position is saved, the player closes
    private fun closePlayer() {
        if (played) save(positionSec().toInt())
        finish()
    }

    // The player closes: what opened it shows again (onLeave stops the rest)
    private fun finish() {
        isOpen = false
        failed = false
        shell.pop(this)
    }

    // The stream, its timers and what is drawn over it; the player itself is released
    private fun stopAll() {
        stopStartTimer()
        resolveId = 0
        resolveJob?.cancel()
        altId = 0
        altJob?.cancel()
        tickJob?.cancel()
        noteJob?.cancel()
        noteVisible = false
        hideTitle()
        zone = "video"
        releasePlayer()
    }

    override fun onKey(key: String): Boolean {
        if (zone == "menu") { // the menu keeps every key its list leaves; Back closes it
            when (key) {
                Keys.UP -> if (menuFocus > 0) focusMenuRow(menuFocus - 1)
                Keys.DOWN -> if (menuFocus < menuRows.size - 1) focusMenuRow(menuFocus + 1)
                Keys.OK -> onMenuPick(menuFocus)
                Keys.BACK -> closeMenu()
            }
            return true
        }
        if (zone == "episodes") { // so does 选集's grid; Back goes back to the rows
            when (key) {
                Keys.UP, Keys.DOWN, Keys.LEFT, Keys.RIGHT -> {
                    val to = VodView.gridMove(gridLabels.size, gridCols, gridFocus, key)
                    if (to >= 0) {
                        gridFocus = to
                        gridTop = VodView.chipFirst(gridTop, to / gridCols, EPISODE_ROWS)
                    }
                }
                Keys.OK -> onEpisodePick(gridFocus)
                Keys.BACK -> showMenu(menuAt)
            }
            return true
        }
        if (key == Keys.BACK) {
            if (isOpen) closePlayer()
            return true
        }
        if (failed) { // the message: OK retries, every other key is kept
            if (key == Keys.OK) retry()
            return true
        }
        if (!isOpen) return true
        when (key) {
            Keys.DOWN, Keys.UP -> openMenu()
            Keys.OK, Keys.PLAY -> togglePause()
            Keys.LEFT, Keys.REV -> seekBy(-SEEK_SEC)
            Keys.RIGHT, Keys.FWD -> seekBy(SEEK_SEC)
        }
        return true
    }

    // OK or play: pause (the title and the bar show, the position is saved, as on Roku's pause) or
    // play on. Not before the stream has played: a paused start would run into the 15 s limit.
    private fun togglePause() {
        val p = player ?: return
        if (!played) return
        if (paused) {
            paused = false
            p.playWhenReady = true
            startTitleTimer()
            showBar()
        } else {
            paused = true
            p.playWhenReady = false
            showTitle()
            save(positionSec().toInt())
            showBar()
        }
    }

    // 10 s back or on (held: the key repeats), short of the end
    private fun seekBy(deltaSec: Int) {
        val p = player ?: return
        if (!played) return
        var to = p.currentPosition + deltaSec * 1000L
        val dur = p.duration
        if (dur > 0 && to > dur - 1000) to = dur - 1000
        if (to < 0) to = 0
        p.seekTo(to)
        showBar()
    }

    // The progress bar: while paused, else until 3 s after the last seek
    private fun showBar() {
        showBarPosition()
        barVisible = true
        barJob?.cancel()
        if (!paused) barJob = after(BAR_MS) { barVisible = false }
    }

    private fun showBarPosition() {
        barSec = positionSec().toInt()
        barDur = durationSec().toInt()
    }

    private fun hideBar() {
        barJob?.cancel()
        barVisible = false
    }

    // The menu over the bottom of the picture, which keeps playing
    private fun openMenu() {
        menuAt = 0
        showMenu(0)
    }

    // The menu's rows, the focus on row at, the title's skip setting above them
    private fun showMenu(at: Int) {
        val pos = positionSec()
        // The rows name the seconds they set, so OK saves these, not the position it is pressed
        // at. No 设置片尾 row (0) with 自动连播 off: the outro only ever moves on to the next episode.
        menuSkip = Skip(pos.toInt(), if (autoNext) VodPlay.outroSec(pos, durationSec()) else 0)
        val rows = VodPlay.menuRows(ep, item.lines[lineIdx].episodes.size, VodPlay.speeds()[speed], menuSkip.intro, menuSkip.outro, skip)
        menuRows = rows
        focusMenuRow(at.coerceIn(0, rows.size - 1))
        // As the row: no outro is skipped with 自动连播 off
        menuTitle = VodPlay.skipText(Skip(skip.intro, if (autoNext) skip.outro else 0))
        zone = "menu"
    }

    private fun focusMenuRow(i: Int) {
        menuFocus = i
        menuTop = VodView.chipFirst(menuTop, i, MENU_ROWS)
    }

    // Back on the menu, or a row that acts: the menu goes
    private fun closeMenu() {
        zone = "video"
    }

    private fun onMenuPick(i: Int) {
        if (zone != "menu") return
        menuAt = i
        when (val id = menuRows[i].id) {
            "next" -> leaveEpisode(ep + 1, "")
            "prev" -> leaveEpisode(ep - 1, "")
            "episodes" -> showEpisodes()
            "speed" -> {
                speed = (speed + 1) % VodPlay.speeds().size
                applySpeed()
                showMenu(menuAt)
            }
            else -> setSkip(id)
        }
    }

    // 选集: the line's episodes in place of the rows, the focus on the one playing
    private fun showEpisodes() {
        val eps = item.lines[lineIdx].episodes
        gridLabels = eps.map { it.label }
        gridCols = VodView.episodeCols(gridLabels)
        gridFocus = ep - 1
        val rows = (eps.size + gridCols - 1) / gridCols
        gridTop = minOf(gridFocus / gridCols, maxOf(0, rows - EPISODE_ROWS))
        menuTitle = "选集"
        zone = "episodes"
    }

    private fun onEpisodePick(i: Int) {
        if (zone != "episodes") return
        leaveEpisode(i + 1, "")
    }

    // 设置片头, 设置片尾 or 取消跳过片头片尾: the title's setting changed and saved under the media
    // id of the title opened, the menu closed
    private fun setSkip(id: String) {
        val s = when (id) {
            "intro" -> Skip(menuSkip.intro, skip.outro)
            "outro" -> Skip(skip.intro, menuSkip.outro)
            else -> Skip(0, 0)
        }
        val note = when (id) {
            "intro" -> "以后每集从 " + VodPlay.clock(s.intro) + " 开始播放"
            "outro" -> "以后每集跳过最后 " + VodPlay.clock(s.outro)
            else -> "已取消跳过"
        }
        skip = s
        VodStore.skipSet(home.id, s.intro, s.outro)
        closeMenu()
        showNote(note)
    }

    // The speed chosen, set again on each new stream
    private fun applySpeed() {
        player?.setPlaybackSpeed(VodPlay.speeds()[speed].toFloat())
    }

    private fun showNote(text: String) {
        noteText = text
        noteVisible = true
        noteJob?.cancel()
        noteJob = after(NOTE_MS) { onNoteTimer() }
    }

    private fun onNoteTimer() {
        if (altId != 0) {
            noteText = SEARCHING_NOTE // still asked: back after a note the menu showed meanwhile
            return
        }
        noteVisible = false
    }

    private fun showTitle() {
        titleJob?.cancel()
        titleRunning = false
        titleVisible = true
    }

    private fun hideTitle() {
        titleJob?.cancel()
        titleRunning = false
        titleVisible = false
    }

    private fun startTitleTimer() {
        titleJob?.cancel()
        titleJob = after(TITLE_MS) { onTitleTimer() }
        titleRunning = true
    }

    private fun onTitleTimer() {
        if (!titleRunning) return // a fire queued before the timer was stopped
        hideTitle()
    }

    private fun startStartTimer() {
        startJob?.cancel()
        startJob = after(START_MS) { onStartTimer() }
        startRunning = true
    }

    private fun stopStartTimer() {
        startJob?.cancel()
        startRunning = false
    }

    private fun after(ms: Long, action: () -> Unit): Job = shell.scope.launch {
        delay(ms)
        action()
    }

    // Seconds, as Roku's Video position and duration; 0 for an unknown length (C.TIME_UNSET)
    private fun positionSec(): Double = (player?.currentPosition ?: 0L) / 1000.0

    private fun durationSec(): Double {
        val ms = player?.duration ?: return 0.0
        return if (ms > 0) ms / 1000.0 else 0.0
    }

    // Stops the stream playing (the picture goes black) and drops its events
    private fun stopVideo() {
        paused = false
        hideBar()
        val p = player ?: return
        streamListener?.let { p.removeListener(it) }
        streamListener = null
        p.stop()
        p.clearMediaItems()
    }

    private fun releasePlayer() {
        paused = false
        hideBar()
        val p = player ?: return
        streamListener?.let { p.removeListener(it) }
        streamListener = null
        player = null
        p.release()
    }

    @Composable
    override fun Content() {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            player?.let { VideoSurface(it, Modifier.fillMaxSize()) }
            // The title (VodPlay.title) while a stream loads or is paused and for its first seconds
            if (titleVisible) OverlayLabel(titleText, 96, 80, 1728, 80, 44, Color.White)
            // A note for a few seconds below the title, wide enough for two joined
            if (noteVisible) {
                Box(Modifier.offset(96.px, 180.px).size(800.px, 96.px).background(Color(0xB3000000))) {
                    OverlayLabel(noteText, 32, 0, 736, 96, 44, Color.White)
                }
            }
            if (failed) {
                Box(Modifier.offset(460.px, 390.px).size(1000.px, 300.px).background(Color(0xE6000000))) {
                    OverlayLabel("暂时无法播放", 0, 60, 1000, 100, 56, Color.White, Alignment.Center)
                    OverlayLabel("OK 重试 · 返回 退出", 0, 170, 1000, 70, 36, Color(0xFFC8C8C8), Alignment.Center)
                }
            }
            if (barVisible && zone == "video" && !failed) Bar()
            if (zone != "video") Menu()
        }
    }

    // Position / length at the bottom, over the picture
    @Composable
    private fun Bar() {
        Box(Modifier.offset(96.px, 950.px).size(1728.px, 90.px).background(Color(0xB3000000))) {
            Box(Modifier.offset(32.px, 39.px).size(1200.px, 12.px).background(Color(0x55FFFFFF))) {
                if (barDur > 0) {
                    val done = (barSec.toFloat() / barDur).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxHeight().fillMaxWidth(done).background(PLAYER_BLUE))
                }
            }
            val text = if (barDur > 0) VodPlay.clock(barSec) + " / " + VodPlay.clock(barDur) else VodPlay.clock(barSec)
            OverlayLabel(text, 1264, 0, 432, 90, 36, Color.White, Alignment.CenterEnd)
        }
    }

    // The menu over the bottom of the picture: the title's skip setting (or 选集), then the rows
    // or the line's episodes in their place
    @Composable
    private fun Menu() {
        Box(Modifier.offset(0.px, 580.px).size(1920.px, 500.px).background(Color(0xE6141414))) {
            OverlayLabel(menuTitle, 96, 16, 1728, 70, 36, Color.White)
            if (zone == "episodes") {
                EpisodeGrid(gridLabels, gridCols, gridFocus, gridTop, true, 96, 100)
            } else {
                OverlayRows(menuRows.map { it.text }, menuFocus, menuTop, MENU_ROWS, 96, 100, 960, 84, 34)
            }
        }
    }
}
