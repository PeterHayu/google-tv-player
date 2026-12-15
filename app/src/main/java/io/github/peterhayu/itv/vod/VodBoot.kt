package io.github.peterhayu.itv.vod

import android.content.Context

// What the VOD logic needs before any screen runs: the stored lists and the pinyin table.
// MainActivity.onCreate calls it right after Sources.load.
object VodBoot {
    fun init(context: Context) {
        VodStore.init(context.applicationContext)
        Ime.load(context.applicationContext)
    }
}
