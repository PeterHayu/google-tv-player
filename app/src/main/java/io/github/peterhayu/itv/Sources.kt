package io.github.peterhayu.itv

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException

object Sources {
    lateinit var json: JSONObject // keys: playlists, favorites, blockedHosts, vod, domainRules

    // The user's list: what `adb push` and 设置's 资源链接 both write
    private fun file(context: Context) = File(context.getExternalFilesDir(null) ?: context.filesDir, "sources.json")

    private fun prefs(context: Context) = context.getSharedPreferences("sources", Context.MODE_PRIVATE)

    // The user's list wins; a missing or broken one falls back to the bundled sample
    fun load(context: Context) {
        val file = file(context)
        json = (if (file.exists()) parse { file.readText() } else null)
            ?: parse { context.assets.open("sources.json").bufferedReader().use { it.readText() } }
            ?: JSONObject()
    }

    /** True when the list has neither a playlist nor a site: a new install, on the bundled sample. */
    fun empty(): Boolean = (json.optJSONArray("playlists")?.length() ?: 0) == 0 && (json.optJSONArray("vod")?.length() ?: 0) == 0

    /** The link the list was downloaded from last (设置's 资源链接), "" for none. */
    fun link(context: Context): String = prefs(context).getString("link", "") ?: ""

    /** What was typed as a link, as an address: `https://` is assumed when no scheme was typed. */
    internal fun address(typed: String): String = typed.trim().let { if ("://" in it) it else "https://$it" }

    /**
     * Downloads the list from a typed link and keeps both: "" when done, else the reason to show.
     * Only load reads the list, at start-up, so the caller restarts the app after a "".
     */
    suspend fun download(context: Context, typed: String): String {
        val link = address(typed)
        val text = Net.get(link, 15000) ?: return "下载失败，请检查链接和网络"
        // A wrong link answers with a web page, or with JSON that is not a list of sources
        val list = parse { text }
        if (list == null || !(list.has("playlists") || list.has("vod"))) return "链接的内容不是 sources.json"
        try {
            withContext(Dispatchers.IO) { file(context).writeText(text) }
        } catch (e: IOException) {
            Log.d("iTv", "sources.json: $e")
            return "保存失败"
        }
        // commit, not apply: the restart that follows would lose a write still waiting
        prefs(context).edit().putString("link", link).commit()
        return ""
    }

    private fun parse(read: () -> String): JSONObject? = try {
        JSONObject(read().removePrefix("﻿"))
    } catch (e: Exception) {
        Log.d("iTv", "sources.json: $e")
        null
    }
}
