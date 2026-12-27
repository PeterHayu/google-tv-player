package io.github.peterhayu.itv.vod

import org.junit.Assert.assertEquals
import org.junit.Test

// An episode on another line or site (VodPlay.episodeOn, findEpisode), the cases of the Roku
// app's test/vodplayer_test.brs
class VodPlayTest {
    // A line of these labels, as the Roku test's fixtureLine
    private fun line(id: String, vararg labels: String): VodLine =
        VodLine(id, id, true, labels.mapIndexed { i, label -> VodEpisode(i + 1, label, "https://x/${i + 1}.m3u8", true) })

    private val offLine = line("o", "预告", "01", "02", "第3集完结")
    private val parts = line("p", "20241213期", "20241220期上", "20241220期下")

    @Test
    fun episodeOn() {
        assertEquals("the same label first", 1, VodPlay.episodeOn(line("x", "02", "第02集"), "第02集", 1))
        assertEquals(
            "else the same number however it is written, not the index",
            listOf(2, 2, 3),
            listOf(VodPlay.episodeOn(offLine, "第02集", 2), VodPlay.episodeOn(offLine, "第2集", 2), VodPlay.episodeOn(offLine, "第03集", 3)),
        )
        assertEquals(
            "else the index: a label without a number, or the one there without one",
            listOf(0, 0, -1),
            listOf(VodPlay.episodeOn(offLine, "正片", 1), VodPlay.episodeOn(offLine, "第09集", 1), VodPlay.episodeOn(offLine, "第09集", 5)),
        )
        assertEquals("a number the line does not have, another one at the index: not on the line", -1, VodPlay.episodeOn(offLine, "第09集", 2))
        assertEquals("nor does an issue's count say what a line of dates has: the index", 1, VodPlay.episodeOn(line("v", "20241213期", "20241220期"), "第2期", 2))
        assertEquals("but a line of one entry is the title, whatever its number", 0, VodPlay.episodeOn(line("m", "4K"), "1080P", 1))
        assertEquals(
            "several with the number (上, 下): the one at the index, else the first",
            listOf(2, 1),
            listOf(VodPlay.episodeOn(parts, "20241220下", 3), VodPlay.episodeOn(parts, "20241220下", 1)),
        )
        assertEquals(
            "a label with several numbers has none: no other episode's by chance",
            listOf(2, 1),
            listOf(VodPlay.episodeOn(line("j", "第1-2集", "第3集", "第12集"), "12", 2), VodPlay.episodeOn(offLine, "第02集1080P", 2)),
        )
        assertEquals("a date's digits are compared whole", 1, VodPlay.episodeOn(line("v", "20241220期", "20241227期"), "2024-12-27", 1))
    }

    @Test
    fun findEpisode() {
        assertEquals("the first line that has an episode", EpisodeAt(1, 0), VodPlay.findEpisode(listOf(offLine, parts), "20241213", 9))
        assertEquals("none", null, VodPlay.findEpisode(listOf(offLine), "第09集", 5))
    }
}
