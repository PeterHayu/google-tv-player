package io.github.peterhayu.itv.vod

// Ported from source/VodPlay.brs: the pure parts of the player and of resolving a share page. The
// share page rule, the skip rules, the speeds and the menu's wording come from the LG app's
// player.js (preprocessUrl, updateProgressUi, switchEpisode, the skip panel).

/** A player menu row: id next | prev | episodes | speed | intro | outro | clear. */
data class MenuRow(val id: String, val text: String)

/** An episode found among lines (VodPlay.findEpisode): its line's position in them, its own in that line's episodes. */
data class EpisodeAt(val line: Int, val at: Int)

object VodPlay {
    private val SHARE = Regex("/share/[0-9a-z]+/?(?:[?#]|\$)", RegexOption.IGNORE_CASE)
    private val MAIN = Regex("var\\s+main\\s*=\\s*[\"']([^\"']+\\.m3u8[^\"']*)[\"']")
    private val ORIGIN = Regex("^(https?://[^/]+)", RegexOption.IGNORE_CASE)
    private val ONE_NUMBER = Regex("^\\D*(\\d+|\\d{4}\\D\\d\\d\\D\\d\\d)\\D*\$")
    private val NOT_DIGIT = Regex("\\D")
    private val LEAD_ZEROS = Regex("^0+(?=\\d)")
    private val SPEEDS = listOf("0.75", "1", "1.25", "1.5", "2")

    /** True when a line's address is a site's web player page (…/share/<id>), not a stream: VodRequest.Resolve it first. */
    fun isSharePage(url: String): Boolean = SHARE.containsMatchIn(url)

    // The stream a share page names in var main = "….m3u8", made absolute against the page's origin
    // when relative; "" when the page names none
    internal fun shareStream(html: String, pageUrl: String): String {
        val found = MAIN.find(html) ?: return ""
        val path = found.groupValues[1].replace("\\/", "/") // a JSON-escaped \/
        if (Vod.isHttp(path)) return path
        var base = ORIGIN.find(pageUrl)?.groupValues?.get(1) ?: ""
        if (!path.startsWith("/")) base += "/"
        return base + path
    }

    /** "hls" for an .m3u8 address (a query allowed), "mp4" otherwise. */
    fun streamFormat(url: String): String = if (Vod.isM3u8(url)) "hls" else "mp4"

    /** The title shown while an episode loads: the item's title and the episode's label. */
    fun title(title: String, label: String): String = if (label == "") title else "$title $label"

    /**
     * Where an episode is on another line or another site's copy: the one with the same label, else
     * the one with the same number (labelNumber: lines label and count episodes differently, a 预告
     * first), the one at the index (from 1) when several have it (an issue's 上 and 下), else the one
     * at the index. Not that one when both labels have a number of the same kind (an issue's date,
     * six digits or more, or a count), which then differ: the line numbers its episodes as the label
     * does and lacks this one (a line of one entry is the title itself: 1080P, 4K). Its position in
     * line.episodes, -1 when the line does not have the episode.
     */
    fun episodeOn(line: VodLine, label: String, index: Int): Int {
        val eps = line.episodes
        for (i in eps.indices) {
            if (eps[i].label == label) return i
        }
        val inRange = index >= 1 && index <= eps.size
        val number = labelNumber(label)
        if (number != "") {
            val atIndex = if (inRange) labelNumber(eps[index - 1].label) else ""
            if (atIndex == number) return index - 1
            for (i in eps.indices) {
                if (labelNumber(eps[i].label) == number) return i
            }
            val sameKind = (number.length >= 6) == (atIndex.length >= 6)
            if (atIndex != "" && sameKind && eps.size > 1) return -1
        }
        if (inRange) return index - 1
        return -1
    }

    /** The first of lines that has an episode (episodeOn), null when none has it. */
    fun findEpisode(lines: List<VodLine>, label: String, index: Int): EpisodeAt? {
        for (i in lines.indices) {
            val at = episodeOn(lines[i], label, index)
            if (at >= 0) return EpisodeAt(i, at)
        }
        return null
    }

    // The number a label carries: the digits of its one run of them, or of a date written apart
    // (2024-12-27), without leading zeros ("第02集", "02" and "2" give "2"); "" when it has none, or
    // several (第1-2集, 第02集1080P: which one is the episode's is not known). A string: a date's
    // eight digits are compared whole, and a long run would not fit an Int.
    private fun labelNumber(label: String): String {
        if (!ONE_NUMBER.containsMatchIn(label)) return ""
        return LEAD_ZEROS.replaceFirst(NOT_DIGIT.replace(label, ""), "")
    }

    /** The second an episode starts at: the title's intro when it would start from 0 and one is set; a resume from a saved position is kept. */
    fun startSec(sec: Int, intro: Int): Int = if (sec == 0 && intro > 0) intro else sec

    /**
     * What the position asks for while an episode plays (position, dur in seconds): "outro" when
     * the title's outro (seconds before the end) is reached and a next episode exists, which then
     * starts; "notice" (即将播放) 10 s before the end of one with a next episode, unless shown
     * already; else "". Neither for an episode of 30 s or less or of unknown duration. No outro
     * either when the intro and the outro leave 30 s or less between them: 设置's defaults on a 短剧
     * of two minutes would start every episode inside its outro, each going on to the next at once.
     */
    fun endAction(position: Double, dur: Double, intro: Int, outro: Int, hasNext: Boolean, shown: Boolean): String {
        if (!hasNext || dur <= 30) return ""
        val remain = dur - position
        if (outro > 0 && dur - intro - outro > 30 && remain <= outro) return "outro"
        if (!shown && remain <= 10) return "notice"
        return ""
    }

    /** The outro 设置片尾 sets at position (seconds): the whole seconds left, at least 5, or 90 when the duration is unknown. */
    fun outroSec(position: Double, dur: Double): Int {
        val p = Math.floor(position).toInt()
        val d = Math.floor(dur).toInt()
        if (d <= p) return 90
        if (d - p < 5) return 5
        return d - p
    }

    /** 125 -> "02:05", 3725 -> "01:02:05". */
    fun clock(sec: Int): String {
        var t = two((sec / 60) % 60) + ":" + two(sec % 60)
        if (sec >= 3600) t = two(sec / 3600) + ":" + t
        return t
    }

    /** The menu's header: 片头跳到 01:30 · 片尾跳过最后 02:00, 不跳过 for a side not set. */
    fun skipText(skip: Skip): String {
        val intro = if (skip.intro > 0) "跳到 " + clock(skip.intro) else "不跳过"
        val outro = if (skip.outro > 0) "跳过最后 " + clock(skip.outro) else "不跳过"
        return "片头$intro · 片尾$outro"
    }

    /** The speeds 倍速 steps through, as shown; each title starts at 1x (index 1). */
    fun speeds(): List<String> = SPEEDS

    /**
     * The menu's rows in order, each only when it applies: episode ep of count on the line playing,
     * speed the text of the speed chosen ("" leaves 倍速 out), intro and outro (seconds) what the
     * 设置片头 and 设置片尾 rows would set (the position, outroSec; outro 0 for no such row), skip
     * the title's setting. The two skip rows say what they do to every episode, not only where the
     * mark goes (the first wording was not understood).
     */
    fun menuRows(ep: Int, count: Int, speed: String, intro: Int, outro: Int, skip: Skip): List<MenuRow> {
        val rows = ArrayList<MenuRow>()
        if (ep < count) rows.add(MenuRow("next", "下一集"))
        if (ep > 1) rows.add(MenuRow("prev", "上一集"))
        if (count > 1) rows.add(MenuRow("episodes", "选集"))
        if (speed != "") rows.add(MenuRow("speed", "倍速 " + speed + "x"))
        rows.add(MenuRow("intro", "设置片头：以后每集从 " + clock(intro) + "（当前位置）开始播放"))
        if (outro > 0) rows.add(MenuRow("outro", "设置片尾：以后每集跳过最后 " + clock(outro)))
        if (skip.intro > 0 || skip.outro > 0) rows.add(MenuRow("clear", "取消跳过片头片尾"))
        return rows
    }

    private fun two(n: Int): String = ("0$n").takeLast(2)
}
