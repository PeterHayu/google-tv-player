package io.github.peterhayu.itv.vod

import org.junit.Assert.assertEquals
import org.junit.Test

// VodNet.finish for the player's source switch (Alternates) and a Douban card's lookup (Match), the
// cases of the Roku app's test/vodplayer_test.brs and test/vodview_test.brs. The answers are built
// here, not parsed: Vod.parseResponse needs org.json, which local unit tests do not have.
class VodNetTest {
    private val names = mapOf("hn" to "红牛", "ff" to "非凡", "a1" to "A1")
    private val plan = Plan("", emptyList(), names = names, keyword = "庆余年")
    private val altReq = VodRequest.Alternates("庆余年 第二季", "2024", "ry")
    private val eps = listOf(VodLine("m3u8", "m3u8", true, listOf(VodEpisode(1, "第1集", "https://x/1.m3u8", true), VodEpisode(2, "第2集", "https://x/2.m3u8", true))))

    // A site's search result, with no line when withLines is false
    private fun item(source: String, id: Int, title: String, year: String, withLines: Boolean = true): VodItem =
        VodItem(id = "$source|$id", vodId = "$id", sourceId = source, title = title, year = year, typeName = "国产剧", lines = if (withLines) eps else emptyList())

    // One group's answer of these items
    private fun answer(vararg items: VodItem): Answer = Answer(page = VodPage(true, items.toList(), 1, 1, items.size, emptyList()))

    private fun altIds(req: VodRequest, answers: List<Answer?>): String = VodNet.finish(req, plan, answers).items.joinToString(" ") { it.id }

    @Test
    fun alternates() {
        assertEquals(
            "per group that answered, in group order, its first item of the same title (第二季 = 第2季) and year with an episode",
            "hn|3 ff|8",
            altIds(
                altReq,
                listOf(
                    answer(item("hn", 1, "庆余年", "2024"), item("hn", 2, "庆余年第二季", "2023"), item("hn", 3, "庆余年第2季", "2024"), item("hn", 4, "庆余年 第二季", "2024")),
                    answer(item("ff", 7, "庆余年第二季", "2024", withLines = false), item("ff", 8, "庆余年 第二季", "")),
                ),
            ),
        )
        assertEquals("a different title is not the same title", "", altIds(altReq, listOf(answer(item("hn", 1, "庆余年", "2024")), null)))
        assertEquals("nor a different year when both have one", "", altIds(altReq, listOf(answer(item("hn", 2, "庆余年第二季", "2023")), null)))
        assertEquals(
            "a year missing on either side does not exclude",
            listOf("hn|8", "hn|2"),
            listOf(
                altIds(altReq, listOf(answer(item("hn", 8, "庆余年第二季", "")), null)),
                altIds(VodRequest.Alternates("庆余年 第二季", "", "ry"), listOf(answer(item("hn", 2, "庆余年第二季", "2023")), null)),
            ),
        )
        assertEquals("nor does a year a site gives as 0 (known: above 1900, as scoreCandidate's)", "hn|8", altIds(altReq, listOf(answer(item("hn", 8, "庆余年第二季", "0")), null)))
        assertEquals("nor an item with no line", "", altIds(altReq, listOf(answer(item("hn", 7, "庆余年第二季", "2024", withLines = false)), null)))
        var res = VodNet.finish(altReq, plan, listOf(answer(item("hn", 3, "庆余年第2季", "2024")), answer(item("ff", 3, "庆余年第2季", "2024"))))
        assertEquals(
            "not merged as a search would: the same title and year from two groups, each named after its site",
            listOf(true, 2, "红牛", "非凡"),
            listOf(res.ok, res.items.size, res.items[0].sourceName, res.items[1].sourceName),
        )
        res = VodNet.finish(altReq, plan, listOf(answer(item("hn", 1, "庆余年", "2024")), null))
        assertEquals("groups answered with nothing the same: ok, no items", listOf(true, 0, ""), listOf(res.ok, res.items.size, res.error))
        res = VodNet.finish(altReq, plan, listOf(null, null))
        assertEquals("no group answered: a failure with a short text", listOf(false, "片源搜索失败"), listOf(res.ok, res.error))
    }

    @Test
    fun matchByDoubanId() {
        val matchReq = VodRequest.Match("庆余年 第二季", "tv", "douban:1")
        val older = item("a1", 21, "庆余年第二季", "2024").copy(time = "2024-05-01 10:00:00")
        val twin = item("a1", 22, "庆余年第二季", "2023").copy(time = "2024-05-02 10:00:00")
        var res = VodNet.finish(matchReq, plan, listOf(answer(older, twin), null, null))
        assertEquals("two equal candidates: the picker", listOf(MatchStatus.PICKER, 2, null), listOf(res.status, res.candidates.size, res.item))
        res = VodNet.finish(matchReq, plan, listOf(answer(older, twin.copy(doubanId = "1")), null, null)) // the card's: extId douban:1
        assertEquals("of two equal candidates, the one with the card's Douban id opens", listOf(MatchStatus.AUTO, "22"), listOf(res.status, res.item?.vodId))
    }
}
