package io.github.peterhayu.itv.vod

import android.content.Context

// What the VOD logic needs before any screen runs: the stored lists and the pinyin table.
// MainActivity.onCreate calls it right after Sources.load.
object VodBoot {
    fun init(context: Context) {
        VodStore.init(context.applicationContext)
        // 58 KB of JSON: parsed off the main thread, so the first frame does not wait for it.
        // It is in long before anyone can type in 搜索.
        val app = context.applicationContext
        Thread { Ime.load(app) }.start()
    }
}
