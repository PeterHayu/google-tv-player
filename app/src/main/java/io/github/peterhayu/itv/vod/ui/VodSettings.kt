package io.github.peterhayu.itv.vod.ui

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import io.github.peterhayu.itv.Keys
import io.github.peterhayu.itv.MainActivity
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell
import io.github.peterhayu.itv.Sources
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import io.github.peterhayu.itv.vod.SettingsRow
import io.github.peterhayu.itv.vod.UserSettings
import io.github.peterhayu.itv.vod.Vod
import io.github.peterhayu.itv.vod.VodRequest
import io.github.peterhayu.itv.vod.VodStore
import io.github.peterhayu.itv.vod.VodTask
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Ported from components/vod/VodSettings.brs + .xml: the 设置 tab, rows under section captions
// (VodView.settingsSections), a line each in a window that scrolls. Up and Down move the box between
// the rows; Up from the first row and Back go to the menu. OK acts on the row (资源链接 typed, the
// list downloaded again, a site, 豆瓣榜单, 自动连播下一集 or a 首页 row switched, 一键测速); Left / Right
// change 默认片头 and 默认片尾. A change is saved at once and read by each part of the app when it
// next starts its work; a downloaded sources.json restarts the app. 按键检测 shows the last key
// that reached the tab, named as onKey received it.
class VodSettings(private val shell: Shell) : Screen {
    // A line of the window: a section's caption or a row
    private class Line(val text: String, val caption: Boolean)

    private val sources = Vod.sources() // sources.json's sites, read when the tab first shows
    private val link = Sources.link(shell.context) // where sources.json was downloaded from last
    private var linkJob: Job? = null
    private val version: String =
        shell.context.packageManager.getPackageInfo(shell.context.packageName, 0).versionName ?: ""
    private var settings = UserSettings() // read again each time the tab shows
    private val speeds = HashMap<String, String>() // source id -> its 一键测速 text, for the session (LG's: not saved)
    private var pingSeq = 0 // the 一键测速 awaited
    private var pingJob: Job? = null
    private var lastKey = "" // the last key that reached the tab
    private var rows: List<SettingsRow> = emptyList() // in order
    private var rowLine: List<Int> = emptyList() // the line each row is on
    private var lines by mutableStateOf<List<Line>>(emptyList())
    private var at by mutableIntStateOf(0) // the focused row
    private var first by mutableIntStateOf(0) // the first line in the window
    private var note by mutableStateOf("") // 测速完成 at the top right
    private var paused by mutableStateOf(false)

    override fun onEnter(arg: Any?) {
        paused = false
        settings = VodStore.settings()
        showRows()
    }

    override fun onPause() {
        paused = true
    }

    override fun onResume() {
        paused = false
    }

    // The rows as they are now
    private fun showRows() {
        val out = ArrayList<Line>()
        val all = ArrayList<SettingsRow>()
        val where = ArrayList<Int>()
        for (sec in VodView.settingsSections(settings, sources, speeds, lastKey, version, link)) {
            out.add(Line(sec.title, true))
            for (row in sec.rows) {
                where.add(out.size)
                out.add(Line(row.text, false))
                all.add(row)
            }
        }
        rows = all
        rowLine = where
        lines = out
        showFocus()
    }

    // The window scrolled so that the focused row shows, and the caption above it when it is the
    // first of its section: 15 lines of 60 px
    private fun showFocus() {
        val line = rowLine[at]
        var top = line
        if (at == 0) {
            top = 0
        } else if (rowLine[at - 1] < line - 1) {
            top = line - 1
        }
        if (top < first) first = top
        if (line > first + 14) first = line - 14
    }

    override fun onKey(key: String): Boolean {
        lastKey = key
        val row = rows[at]
        var handled = true
        if (key == Keys.UP && at > 0) {
            at -= 1
        } else if (key == Keys.DOWN) {
            if (at < rows.size - 1) at += 1
        } else if (key == Keys.OK) {
            choose(row)
        } else if ((key == Keys.LEFT || key == Keys.RIGHT) && (row.id == "intro" || row.id == "outro")) {
            stepSec(row.id, key)
        } else {
            handled = false // Up from the first row and Back go to the menu
        }
        showRows()
        return handled
    }

    // OK on a row: 资源链接 asked for, the list downloaded again, a site, 豆瓣榜单, 自动连播下一集 or a
    // 首页 row switched, 一键测速 started; nothing on the default intro and outro (Left / Right) nor
    // on the 诊断 rows
    private fun choose(row: SettingsRow) {
        when (row.id) {
            "link" -> return askLink()
            "reload" -> return download(link)
            "ping" -> return ping()
        }
        val s = settings
        val next = when (row.id) {
            "site" -> {
                val src = sources[row.at]
                VodStore.siteSet(s, src, !VodStore.siteOn(s, src))
            }
            "rank" -> s.copy(rank = !s.rank)
            "next" -> s.copy(next = !s.next)
            "row" -> VodStore.rowSet(s, row.key, !VodStore.rowShown(s, row.key))
            else -> return
        }
        save(next)
    }

    // Left / Right on 默认片头 or 默认片尾: 15 s less or more, within 0..300 (LG's)
    private fun stepSec(id: String, key: String) {
        val delta = if (key == Keys.LEFT) -15 else 15
        val s = settings
        save(if (id == "intro") s.copy(intro = VodStore.stepSec(s.intro, delta)) else s.copy(outro = VodStore.stepSec(s.outro, delta)))
    }

    private fun save(s: UserSettings) {
        VodStore.saveSettings(s)
        settings = s
        note = ""
    }

    // 资源链接: the system's own dialog and keyboard. The dialog is a window of its own, so its keys
    // do not pass MainActivity's, and a phone used as the TV's remote can paste into its field.
    private fun askLink() {
        val input = EditText(shell.context)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        input.setText(link)
        input.setSelection(link.length)
        val dialog = AlertDialog.Builder(shell.context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("资源链接（sources.json 的网址）")
            .setView(input)
            .setPositiveButton("下载") { _, _ -> download(input.text.toString()) }
            .setNegativeButton("取消", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
    }

    // Downloads sources.json from the link, then starts the app again: the list is read at
    // start-up only, as after adb push's force-stop
    private fun download(typed: String) {
        if (typed.isBlank()) return
        note = "下载中..."
        linkJob?.cancel()
        linkJob = shell.scope.launch {
            val error = Sources.download(shell.context, typed)
            if (error != "") {
                note = error
                return@launch
            }
            val context = shell.context
            context.startActivity(Intent.makeRestartActivityTask(ComponentName(context, MainActivity::class.java)))
            Runtime.getRuntime().exit(0)
        }
    }

    // 一键测速 (LG's): every site, on or off, asked at once; 测速中... until the answer, which an
    // earlier test's does not replace
    private fun ping() {
        pingSeq += 1
        val mine = pingSeq
        for (src in sources) speeds[src.id] = "测速中..."
        note = ""
        pingJob?.cancel()
        pingJob = shell.scope.launch {
            val res = VodTask.request(VodRequest.Ping)
            if (mine != pingSeq) return@launch
            for (i in sources.indices) speeds[sources[i].id] = VodView.pingText(res.times.getOrElse(i) { -1 })
            note = "测速完成"
            showRows()
        }
    }

    @Composable
    override fun Content() {
        val focused = !shell.menuFocus && !paused
        val ls = lines
        Box(Modifier.fillMaxSize()) {
            // The box on the focused row while the tab has the focus, behind its line
            if (focused && at < rowLine.size) {
                Box(
                    Modifier.offset(80.px, (30 + (rowLine[at] - first) * 60).px)
                        .size(1760.px, 60.px)
                        .background(BLUE)
                )
            }
            for (i in first until minOf(first + 15, ls.size)) {
                val l = ls[i]
                Box(
                    Modifier.offset(96.px, (30 + (i - first) * 60).px).size(1728.px, 60.px),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (l.caption) Label(l.text, 28, CAPTION) else Label(l.text, 34, Color.White)
                }
            }
            if (note != "") {
                Box(Modifier.offset(1224.px, 30.px).size(600.px, 60.px), contentAlignment = Alignment.CenterEnd) {
                    Label(note, 28, GREY)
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
        val CAPTION = Color(0xFF888888)
    }
}
