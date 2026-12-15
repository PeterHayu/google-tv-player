package io.github.peterhayu.itv.vod

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

// Ported from source/Ime.brs (the LG app's ime.js): the candidate characters for the pinyin letters
// typed so far. assets/pinyin.json maps a syllable to its characters (tools/make_pinyin.py).

object Ime {
    // Written by the loading thread, read by the main one
    @Volatile
    private var dict: Map<String, List<String>> = emptyMap()

    @Volatile
    private var keys: List<String> = emptyList() // the syllables, sorted

    // Called by VodBoot.init; the table is 58 KB, read once
    internal fun load(context: Context) {
        if (dict.isNotEmpty()) return
        try {
            val text = context.assets.open("pinyin.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val obj = JSONObject(text)
            val out = HashMap<String, List<String>>()
            for (key in obj.keys()) {
                val chars = obj.opt(key) as? JSONArray ?: continue
                val list = ArrayList<String>()
                for (i in 0 until chars.length()) {
                    val c = chars.opt(i) as? String ?: continue
                    list.add(c)
                }
                out[key] = list
            }
            val sorted = out.keys.sorted()
            // dict first: lookup reads dict for every key it finds in keys
            dict = out
            keys = sorted
        } catch (e: IOException) {
            Log.d("iTv", "pinyin.json: $e")
        } catch (e: JSONException) {
            Log.d("iTv", "pinyin.json: $e")
        }
    }

    /**
     * pinyin: the letters typed (anything but a-z is ignored). confirmed: the characters chosen so
     * far, in order. knownTitles: VodView.knownTitles(). At most 80 characters: phrase
     * continuations from the titles first (per title, the candidates that follow the last confirmed
     * character, in the order the title has them), then the exact syllable, then the syllables
     * that start with the letters.
     */
    fun lookup(pinyin: String, confirmed: List<String>, knownTitles: List<String>): List<String> {
        val py = pinyin.lowercase().filter { it in 'a'..'z' }
        if (py == "") return emptyList()

        // Character lists of every syllable starting with py, the exact one first
        val groups = ArrayList<List<String>>()
        dict[py]?.let { groups.add(it) }
        for (key in keys) {
            if (key != py && key.startsWith(py)) groups.add(dict.getValue(key))
        }

        val results = ArrayList<String>()
        val seen = HashSet<String>()
        fun push(c: String) {
            if (c != "" && seen.add(c)) results.add(c)
        }

        // 1. Phrase continuation
        if (confirmed.isNotEmpty()) {
            val last = confirmed[confirmed.size - 1]
            for (title in knownTitles) {
                if (!title.contains(last)) continue
                val hits = ArrayList<Pair<Int, String>>()
                for (chars in groups) {
                    for (c in chars) {
                        val at = title.indexOf(last + c)
                        if (at >= 0) hits.add(at to c)
                    }
                }
                for (h in hits.sortedBy { it.first }) push(h.second)
            }
        }

        // 2. The exact syllable, 3. the longer syllables, until 80 are found
        for (chars in groups) {
            for (c in chars) {
                if (results.size >= 80) break
                push(c)
            }
        }
        return if (results.size > 80) results.subList(0, 80).toList() else results
    }
}
