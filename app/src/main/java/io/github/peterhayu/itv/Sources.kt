package io.github.peterhayu.itv

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

object Sources {
    lateinit var json: JSONObject // keys: playlists, favorites, blockedHosts, vod, domainRules

    // The file pushed with adb wins; a missing or broken one falls back to the bundled sample
    fun load(context: Context) {
        val file = context.getExternalFilesDir(null)?.let { File(it, "sources.json") }
        json = (if (file != null && file.exists()) parse { file.readText() } else null)
            ?: parse { context.assets.open("sources.json").bufferedReader().use { it.readText() } }
            ?: JSONObject()
    }

    private fun parse(read: () -> String): JSONObject? = try {
        JSONObject(read().removePrefix("﻿"))
    } catch (e: Exception) {
        Log.d("iTv", "sources.json: $e")
        null
    }
}
