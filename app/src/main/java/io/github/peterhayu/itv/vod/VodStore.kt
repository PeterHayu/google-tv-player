package io.github.peterhayu.itv.vod

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Ported from source/VodStore.brs (the LG app's store.js and the resume rules of its detail and
// player pages) and the registry reads and writes of the views: watch history, favourites, title
// match map, search history, skip settings and the 设置 tab's settings. One SharedPreferences file
// "vod", one JSON string per key as the Roku registry section "vod" had them (history, fav, match,
// recent, skip, set). The Roku byte budgets are replaced by count caps, oldest dropped first.

/**
 * A watched title. media: the item's id ("<sourceId>|<vodId>"), which finds the record; vod, source:
 * the site's ids; ep: episode index from 1, label: its label; line: the line id; sec: position and
 * dur: duration, in seconds; time: when saved, in seconds since the epoch.
 */
data class HistoryRecord(
    val media: String,
    val vod: String,
    val source: String,
    val title: String,
    val pic: String,
    val ep: Int,
    val label: String,
    val line: String,
    val sec: Int,
    val dur: Int,
    val time: Long = System.currentTimeMillis() / 1000,
)

/** A favourite: the site's ids, which find it, and its card. */
data class FavRecord(val vod: String, val source: String, val title: String, val pic: String)

/** The site item a Douban item opens (match map value); time in seconds since the epoch. */
data class MatchEntry(val vod: String, val source: String, val title: String, val time: Long)

/** A title's skip setting in seconds: intro, the second its episodes start at; outro, the seconds before their end where the next one starts. 0 = 不跳过. */
data class Skip(val intro: Int, val outro: Int)

/**
 * The 设置 tab's settings, LG's defaults filled in. site: the source ids switched otherwise than
 * sources.json (true = on); rank: 豆瓣榜单; next: 自动连播下一集; intro, outro: 默认片头 and 默认片尾
 * in seconds (0 = 不跳过); hide: the ids of the 首页 rows hidden (VodView.homeRows ids).
 */
data class UserSettings(
    val site: Map<String, Boolean> = emptyMap(),
    val rank: Boolean = true,
    val next: Boolean = true,
    val intro: Int = 0,
    val outro: Int = 0,
    val hide: List<String> = emptyList(),
)

internal data class ResumePoint(val ep: Int, val sec: Int, val line: String)

object VodStore {
    private const val HISTORY_CAP = 100
    private const val FAV_CAP = 100
    private const val MATCH_CAP = 300
    private const val RECENT_CAP = 12
    private const val SKIP_CAP = 300

    private lateinit var prefs: SharedPreferences

    internal fun init(context: Context) {
        prefs = context.getSharedPreferences("vod", Context.MODE_PRIVATE)
    }

    // ---------- 观看历史 ----------

    /** The watch history, newest first. */
    fun history(): List<HistoryRecord> {
        val arr = readArray("history") ?: return emptyList()
        val out = ArrayList<HistoryRecord>()
        for (i in 0 until arr.length()) {
            val o = arr.opt(i) as? JSONObject ?: continue
            out.add(
                HistoryRecord(
                    media = str(o.opt("media")),
                    vod = str(o.opt("vod")),
                    source = str(o.opt("source")),
                    title = str(o.opt("title")),
                    pic = str(o.opt("pic")),
                    ep = int(o.opt("ep")),
                    label = str(o.opt("label")),
                    line = str(o.opt("line")),
                    sec = int(o.opt("sec")),
                    dur = int(o.opt("dur")),
                    time = long(o.opt("time")),
                ),
            )
        }
        return out
    }

    /** The newest record of a media id (an item's id), or null. */
    fun historyFind(media: String): HistoryRecord? = history().firstOrNull { it.media == media }

    /** rec first, replacing the record of the same media and source; at most 100, oldest dropped. */
    @Synchronized
    fun historySave(rec: HistoryRecord) {
        val others = history().filter { !(it.media == rec.media && it.source == rec.source) }
        writeHistory(listOf(rec) + others.take(HISTORY_CAP - 1))
    }

    /** Removes the record of media and source (the same title from another site stays). */
    @Synchronized
    fun historyRemove(media: String, source: String) {
        writeHistory(history().filter { !(it.media == media && it.source == source) })
    }

    @Synchronized
    fun historyClear() {
        write("history", "[]")
    }

    // ---------- 我的收藏 ----------

    /** The favourites, newest first. */
    fun favs(): List<FavRecord> {
        val arr = readArray("fav") ?: return emptyList()
        val out = ArrayList<FavRecord>()
        for (i in 0 until arr.length()) {
            val o = arr.opt(i) as? JSONObject ?: continue
            out.add(FavRecord(str(o.opt("vod")), str(o.opt("source")), str(o.opt("title")), str(o.opt("pic"))))
        }
        return out
    }

    fun favHas(source: String, vod: String): Boolean = favs().any { it.source == source && it.vod == vod }

    /** rec first, replacing the record of the same source and vod; at most 100, oldest dropped. */
    @Synchronized
    fun favAdd(rec: FavRecord) {
        val others = favs().filter { !(it.source == rec.source && it.vod == rec.vod) }
        writeFavs(listOf(rec) + others.take(FAV_CAP - 1))
    }

    @Synchronized
    fun favRemove(source: String, vod: String) {
        writeFavs(favs().filter { !(it.source == source && it.vod == vod) })
    }

    @Synchronized
    fun favClear() {
        write("fav", "[]")
    }

    // ---------- match map: Douban extId -> site item ----------

    fun matchGet(extId: String): MatchEntry? = matchMap()[extId]

    /** The site item a Douban item (extId) opens; nothing for an empty extId. At most 300, the oldest time evicted, never the new one. */
    @Synchronized
    fun matchSave(extId: String, item: VodItem) {
        if (extId == "") return
        val map = matchMap()
        map[extId] = MatchEntry(item.vodId, item.sourceId, item.title, System.currentTimeMillis() / 1000)
        if (map.size > MATCH_CAP) {
            val oldest = map.entries.filter { it.key != extId }.sortedBy { it.value.time }.map { it.key }
            var i = 0
            while (map.size > MATCH_CAP) {
                map.remove(oldest[i])
                i++
            }
        }
        val o = JSONObject()
        for ((k, v) in map) {
            o.put(k, JSONObject().put("vod", v.vod).put("source", v.source).put("title", v.title).put("time", v.time))
        }
        write("match", o.toString())
    }

    private fun matchMap(): LinkedHashMap<String, MatchEntry> {
        val out = LinkedHashMap<String, MatchEntry>()
        val obj = readObject("match") ?: return out
        for (k in obj.keys()) {
            val o = obj.opt(k) as? JSONObject ?: continue
            out[k] = MatchEntry(str(o.opt("vod")), str(o.opt("source")), str(o.opt("title")), long(o.opt("time")))
        }
        return out
    }

    // ---------- 搜索历史 ----------

    /** The recent searches, newest first. */
    fun recent(): List<String> {
        val arr = readArray("recent") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.opt(i) as? String ?: continue
            out.add(s)
        }
        return out
    }

    /** text (trimmed) first and no other copy of it; at most 12. Empty text changes nothing. */
    @Synchronized
    fun recentAdd(text: String) {
        val clean = jsTrim(text)
        if (clean == "") return
        val out = listOf(clean) + recent().filter { it != clean }.take(RECENT_CAP - 1)
        val arr = JSONArray()
        for (s in out) arr.put(s)
        write("recent", arr.toString())
    }

    // ---------- skip settings: [[media, intro, outro], ...], newest first ----------

    /** A title's own setting, else defaults (设置's 默认片头 and 默认片尾, LG's getSkipConfig). */
    fun skipGet(media: String, defaults: Skip): Skip {
        val arr = readArray("skip") ?: return defaults
        for (i in 0 until arr.length()) {
            val e = arr.opt(i) as? JSONArray ?: continue
            if (e.length() != 3) continue
            if (str(e.opt(0)) == media) return Skip(int(e.opt(1)), int(e.opt(2)))
        }
        return defaults
    }

    /**
     * media's setting first, replacing its old one; both 0 (取消跳过片头片尾) is kept too, as LG's
     * setSkipConfig keeps it: the title then skips nothing whatever the defaults. At most 300, oldest
     * dropped (a convenience setting: unlike a favourite, losing one is fine).
     */
    @Synchronized
    fun skipSet(media: String, intro: Int, outro: Int) {
        val out = JSONArray()
        out.put(JSONArray().put(media).put(intro).put(outro))
        val arr = readArray("skip")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                if (out.length() >= SKIP_CAP) break
                val e = arr.opt(i) as? JSONArray ?: continue
                if (e.length() != 3) continue
                val id = str(e.opt(0))
                if (id != "" && id != media) out.put(e)
            }
        }
        write("skip", out.toString())
    }

    // ---------- 设置 ----------

    /** The saved settings, LG's defaults for anything not saved. */
    fun settings(): UserSettings {
        val o = readObject("set") ?: return UserSettings()
        val site = LinkedHashMap<String, Boolean>()
        val savedSite = o.opt("site") as? JSONObject
        if (savedSite != null) {
            for (k in savedSite.keys()) {
                val on = savedSite.opt(k) as? Boolean ?: continue
                site[k] = on
            }
        }
        val hide = ArrayList<String>()
        val savedHide = o.opt("hide") as? JSONArray
        if (savedHide != null) {
            for (i in 0 until savedHide.length()) {
                val id = savedHide.opt(i) as? String ?: continue
                hide.add(id)
            }
        }
        val intro = o.opt("intro")
        val outro = o.opt("outro")
        return UserSettings(
            site = site,
            rank = o.opt("rank") as? Boolean ?: true,
            next = o.opt("next") as? Boolean ?: true,
            intro = if (intro is Number) int(intro) else 0,
            outro = if (outro is Number) int(outro) else 0,
            hide = hide,
        )
    }

    /** Saves s at once, as only what differs from the defaults ("{}" for none). */
    @Synchronized
    fun saveSettings(s: UserSettings) {
        val o = JSONObject()
        if (s.site.isNotEmpty()) {
            val site = JSONObject()
            for ((k, v) in s.site) site.put(k, v)
            o.put("site", site)
        }
        if (!s.rank) o.put("rank", false)
        if (!s.next) o.put("next", false)
        if (s.intro > 0) o.put("intro", s.intro)
        if (s.outro > 0) o.put("outro", s.outro)
        if (s.hide.isNotEmpty()) {
            val hide = JSONArray()
            for (h in s.hide) hide.put(h)
            o.put("hide", hide)
        }
        write("set", o.toString())
    }

    /** Whether a site is on: its switch in the settings, else sources.json's enabled. */
    fun siteOn(s: UserSettings, source: VodSource): Boolean = s.site[source.id] ?: source.enabled

    /** s with a site switched on or off; a switch back to sources.json's own state is dropped. */
    fun siteSet(s: UserSettings, source: VodSource, on: Boolean): UserSettings {
        val site = LinkedHashMap(s.site)
        site.remove(source.id)
        if (on != source.enabled) site[source.id] = on
        return s.copy(site = site)
    }

    /**
     * True when the switches leave no site on: then every site is used (LG's rule). sources.json
     * alone turning every site off still leaves none.
     */
    fun sitesAllOff(s: UserSettings, sources: List<VodSource>): Boolean {
        if (s.site.isEmpty()) return false
        return sources.none { siteOn(s, it) }
    }

    // Copies of sources with enabled as the settings switch them, for the request planner: a site
    // switched off is as one sources.json turns off
    internal fun sites(s: UserSettings, sources: List<VodSource>): List<VodSource> {
        val all = sitesAllOff(s, sources)
        return sources.map { it.copy(enabled = all || siteOn(s, it)) }
    }

    fun rowShown(s: UserSettings, id: String): Boolean = id !in s.hide

    /** s with a 首页 row (its VodView.homeRows id) shown or hidden. */
    fun rowSet(s: UserSettings, id: String, shown: Boolean): UserSettings {
        val hide = s.hide.filter { it != id }
        return s.copy(hide = if (shown) hide else hide + id)
    }

    /** A default intro or outro after a step of delta seconds, within LG's 0..300. */
    fun stepSec(sec: Int, delta: Int): Int = (sec + delta).coerceIn(0, 300)

    // Where to start playing. The next episode from 0 when more than 180 s long, less than 120 s left
    // and a next episode exists; else the saved position when it is more than 5 s before the end,
    // else 0.
    internal fun resumePoint(rec: HistoryRecord?, episodeCount: Int): ResumePoint {
        if (rec == null) return ResumePoint(1, 0, "")
        val ep = if (rec.ep < 1) 1 else rec.ep
        val sec = rec.sec
        val dur = rec.dur
        if (dur > 180 && dur - sec < 120 && ep < episodeCount) return ResumePoint(ep + 1, 0, rec.line)
        if (sec > 0 && sec < dur - 5) return ResumePoint(ep, sec, rec.line)
        return ResumePoint(ep, 0, rec.line)
    }

    // ---------- internals ----------

    private fun writeHistory(list: List<HistoryRecord>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject()
                    .put("media", r.media).put("vod", r.vod).put("source", r.source)
                    .put("title", r.title).put("pic", r.pic).put("ep", r.ep).put("label", r.label)
                    .put("line", r.line).put("sec", r.sec).put("dur", r.dur).put("time", r.time),
            )
        }
        write("history", arr.toString())
    }

    private fun writeFavs(list: List<FavRecord>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(JSONObject().put("vod", r.vod).put("source", r.source).put("title", r.title).put("pic", r.pic))
        }
        write("fav", arr.toString())
    }

    private fun read(key: String): String? = prefs.getString(key, null)

    private fun write(key: String, text: String) {
        prefs.edit().putString(key, text).apply()
    }

    // A saved value that is not an array counts as nothing saved
    private fun readArray(key: String): JSONArray? {
        val text = read(key) ?: return null
        return try {
            JSONArray(text)
        } catch (e: JSONException) {
            null
        }
    }

    // A saved value that is not an object counts as nothing saved
    private fun readObject(key: String): JSONObject? {
        val text = read(key) ?: return null
        return parseObject(text)
    }
}
