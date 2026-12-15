package io.github.peterhayu.itv.vod

import io.github.peterhayu.itv.Net
import io.github.peterhayu.itv.Sources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Ported from components/vod/VodTask.brs (every download) and the data side of
// components/vod/VodOpen.brs (MainScene): the session list cache, the sites' posters for Douban
// covers that failed, and opening an item. A screen calls these from its coroutine; cancelling it
// (Back on 正在查找…, a closed player) drops the answer, as the Roku views ignored a late one.

/** What opening an item (VodTask.open) found. */
sealed class Opened {
    /** Show VodDetail with this item (its lines loaded). */
    data class Detail(val item: VodItem) : Opened()

    /** Up to 8 candidates to choose from; the choice is saved with VodStore.matchSave and shown. */
    data class Picker(val candidates: List<VodItem>) : Opened()

    /** No site has the title: 暂时没有这部影片 with 去搜索 and 返回. */
    data object NotFound : Opened()

    /** Nothing answered: show error for 3 s. */
    data class Failed(val error: String) : Opened()
}

object VodTask {
    private const val CACHE_CAP = 100
    private const val POSTER_CAP = 500

    private val lock = Any()

    // Vt_CacheKey -> a list result, for the session; the least recently used goes past CACHE_CAP
    // (a Google TV box has less memory than the Roku session ever needed)
    private val cache = object : LinkedHashMap<String, VodResult>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VodResult>?): Boolean = size > CACHE_CAP
    }

    // 设置's site switches the cache was filled under
    private var cacheSites: Map<String, Boolean> = emptyMap()

    // Requests outlive the coroutine that waits for them only where Roku's did: an address given up
    // on (its answer is dropped) and a poster lookup other cards may be waiting for
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // title -> the poster found, "" for none; a title dropped past POSTER_CAP is looked up again
    private val posters = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > POSTER_CAP
    }
    private val posterRuns = HashMap<String, Deferred<String?>>() // titles being looked up
    private val posterGate = Semaphore(2) // LG's: 2 lookups at a time

    /**
     * Runs a request: a list (DoubanList, Recent, Category) or the class tree from the session cache
     * when it has it, else from the network. Never throws but CancellationException. Any thread;
     * the work runs on Dispatchers.Default and Net's IO.
     */
    suspend fun request(req: VodRequest): VodResult = withContext(Dispatchers.Default) {
        // 设置's site switches decide which site answers (and whose class ids a list has): what was
        // cached under other switches is asked again. The rest of 设置 changes no answer.
        val set = VodStore.settings()
        val key = VodNet.cacheKey(req)
        val cached = synchronized(lock) {
            if (set.site != cacheSites) {
                cacheSites = set.site
                cache.clear()
            }
            if (key != "") cache[key] else null
        }
        if (cached != null) return@withContext cached
        val res = runTask(req, set)
        // An empty list is asked again: its card offers OK to retry. So is one asked under site
        // switches changed since: it lists the sites that were on then.
        synchronized(lock) {
            if (res.ok && key != "" && set.site == cacheSites && (res.items.isNotEmpty() || res.classes.isNotEmpty())) {
                cache[key] = res
            }
        }
        res
    }

    /** The titles of the lists loaded this session, each once: pinyin phrases continue from them. */
    fun listTitles(): List<String> = synchronized(lock) {
        val out = LinkedHashSet<String>()
        for (res in cache.values) {
            for (item in res.items) {
                if (item.title != "") out.add(item.title)
            }
        }
        out.toList()
    }

    /**
     * The sites' poster for a Douban title whose cover failed at both sizes (LG's fallback): the
     * picture of a top search result with the same title, "" for none. Each title is looked up once
     * a session (a caller asking while it is looked up waits for that answer), 2 lookups at a time;
     * a search no site answered is not kept, so the title is looked up again on the next call.
     */
    suspend fun sitePoster(title: String): String {
        val pending = synchronized(lock) {
            val known = posters[title]
            if (known != null) return known
            posterRuns.getOrPut(title) { background.async { lookUpPoster(title) } }
        }
        return pending.await() ?: ""
    }

    /** The wait box's text while open(item) runs: 正在加载… for a site item, 正在查找… for a Douban one. */
    fun openText(item: VodItem): String = if (item.sourceId != "") "正在加载…" else "正在查找…"

    /**
     * Opens an item. A site item (search result, 最新更新, a 资源站 card, a favourite) loads its
     * detail. A Douban item opens the site item saved for it in the match map; when that site no
     * longer has it, or none is saved, the title is looked up: AUTO saves the match and opens the
     * detail, PICKER and NOT FOUND are for the screen, a lookup no site answered is Failed.
     */
    suspend fun open(item: VodItem): Opened {
        if (item.sourceId != "") return detailOf(request(VodRequest.Detail(item.sourceId, item.vodId)))
        val saved = VodStore.matchGet(item.extId)
        if (saved != null) {
            val res = request(VodRequest.Detail(saved.source, saved.vod))
            val found = res.item
            if (res.ok && found != null) return Opened.Detail(found)
            // The saved site no longer has it: look the title up again
        }
        val res = request(VodRequest.Match(item.title, item.mediaType, item.extId))
        if (!res.ok) return Opened.Failed(res.error)
        val found = res.item
        return when (res.status) {
            MatchStatus.AUTO -> {
                if (found == null) {
                    Opened.NotFound
                } else {
                    VodStore.matchSave(item.extId, found)
                    Opened.Detail(found)
                }
            }
            MatchStatus.PICKER -> Opened.Picker(res.candidates)
            MatchStatus.NONE -> Opened.NotFound
        }
    }

    private fun detailOf(res: VodResult): Opened {
        val found = res.item
        return if (res.ok && found != null) Opened.Detail(found) else Opened.Failed(res.error)
    }

    // An exact title's poster, or "" for none, kept for the session; null when no site answered
    private suspend fun lookUpPoster(title: String): String? {
        try {
            val res = posterGate.withPermit { request(VodRequest.Search(VodMatch.extractSearchTitle(title))) }
            val pic = if (res.ok) VodMatch.coverPic(title, res.items) else null
            if (pic != null) synchronized(lock) { posters[title] = pic }
            return pic
        } finally {
            synchronized(lock) { posterRuns.remove(title) }
        }
    }

    private suspend fun runTask(req: VodRequest, set: UserSettings): VodResult {
        val plan = VodNet.plan(req, Sources.json, set)
        val answers = if (plan.error == "") fetchGroups(req, plan) else emptyList()
        return VodNet.finish(req, plan, answers)
    }

    // Asks every group at once; inside a group the addresses go one after another, each given
    // plan.tryMs of its own, until one answers validly. All within plan.budgetMs. One answer (or
    // null) per group.
    private suspend fun fetchGroups(req: VodRequest, plan: Plan): List<Answer?> = coroutineScope {
        plan.groups.map { group ->
            async { withTimeoutOrNull(plan.budgetMs.toLong()) { fetchGroup(req, plan, group) } }
        }.awaitAll()
    }

    private suspend fun fetchGroup(req: VodRequest, plan: Plan, group: List<PlanEntry>): Answer? {
        val headers: Map<String, String> = if (req is VodRequest.DoubanList) Douban.HEADERS else emptyMap()
        for (entry in group) {
            val started = System.nanoTime()
            val body = fetch(entry.url, plan.tryMs, headers)
            val ms = ((System.nanoTime() - started) / 1_000_000L).toInt() // 一键测速's time, before the parse
            val answer = VodNet.accept(req, body, entry.source, plan.rules)
            if (answer != null) return answer.copy(ms = ms)
        }
        return null
    }

    // One address within timeoutMs. Net.get is not interrupted on time by a cancelled caller, so it
    // runs apart and is given up on when the time is up: the group's next address takes over
    private suspend fun fetch(url: String, timeoutMs: Int, headers: Map<String, String>): String? {
        val call = background.async { Net.get(url, timeoutMs, headers) }
        try {
            return withTimeoutOrNull(timeoutMs.toLong()) { call.await() }
        } finally {
            call.cancel()
        }
    }
}
