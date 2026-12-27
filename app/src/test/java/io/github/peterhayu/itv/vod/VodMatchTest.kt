package io.github.peterhayu.itv.vod

import org.junit.Assert.assertEquals
import org.junit.Test

// A Douban card matched by its Douban id (VodMatch), the cases of the Roku app's
// test/vodmatch_test.brs
class VodMatchTest {
    private fun ids(list: List<VodItem>): List<String> = list.map { it.vodId }

    // The sites' answers on 2026-12-26 for 哈利·波特与魔法石: the 2026 series under a title with the
    // year appended, the 2001 film (twice, the sites disagreeing on its year) under the exact one
    private val hpSites = listOf(
        VodItem(vodId = "1", title = "哈利·波特与魔法石", year = "2002", typeName = "剧情片", typePid = 1, doubanId = "1295038"),
        VodItem(vodId = "2", title = "哈利·波特与魔法石", year = "2001", typeName = "剧情片", typePid = 1, doubanId = "1295038"),
        VodItem(vodId = "3", title = "哈利·波特与魔法石2026", year = "2026", typeName = "欧美剧", typePid = 2, doubanId = "36343738"),
        VodItem(vodId = "4", title = "哈利·波特与魔法石[电影解说]", year = "2002", typeName = "电影解说", typePid = 35, doubanId = "1295038"),
        VodItem(vodId = "5", title = "哈利•波特与魔法石2026-预告片", year = "2026", typeName = "预告片", typePid = 1, doubanId = ""),
    )

    @Test
    fun theCardsOwnId() {
        val series = VodMatch.decide(VodMatch.rankCandidates(ListItem("哈利·波特与魔法石", "", "tv", "36343738"), hpSites))
        assertEquals("the series with the card's Douban id opens, not the film of the same name", listOf("AUTO", "3"), listOf(series.status.name, series.item?.vodId))
        val film = VodMatch.decide(VodMatch.rankCandidates(ListItem("哈利·波特与魔法石", "", "movie", "1295038"), hpSites))
        assertEquals("two sites' copies of the card's film are no choice to make, the first opens", listOf("AUTO", "1"), listOf(film.status.name, film.item?.vodId))
        val noId = VodMatch.decide(VodMatch.rankCandidates(ListItem("哈利·波特与魔法石", "", "tv"), hpSites))
        assertEquals("a card without an id is matched by title as before", listOf("PICKER", 5), listOf(noId.status.name, noId.candidates.size))
        assertEquals("an item without an id never matches a card without one", 100, VodMatch.scoreCandidate(ListItem("a", doubanId = ""), VodItem(title = "a", doubanId = "")))
    }

    @Test
    fun recapsAndTrailers() {
        // A recap (电影解说) or a trailer carries its film's Douban id on the sites but is not the film
        val recap = VodItem(vodId = "2", title = "花样年华[电影解说]", year = "2000", typeName = "电影解说", typePid = 35, doubanId = "1291557")
        val card = ListItem("花样年华", "", "movie", "1291557")
        var d = VodMatch.decide(VodMatch.rankCandidates(card, listOf(recap, VodItem(vodId = "1", title = "花样年华", year = "2000", typeName = "爱情片", typePid = 1, doubanId = ""))))
        assertEquals("a recap with the card's id does not open instead of the film without one", listOf("AUTO", "1"), listOf(d.status.name, d.item?.vodId))
        d = VodMatch.decide(VodMatch.rankCandidates(card, listOf(VodItem(vodId = "1", title = "花样年华", year = "2025", typeName = "国产剧", typePid = 2, doubanId = "36402977"), recap)))
        assertEquals("only a recap and another work of the same name: the picker, the recap first", listOf("PICKER", listOf("2", "1")), listOf(d.status.name, ids(d.candidates)))
        d = VodMatch.decide(VodMatch.rankCandidates(card, listOf(VodItem(vodId = "3", title = "花样年华（预告片）", year = "2000", typeName = "预告片", typePid = 1, doubanId = "1291557"))))
        assertEquals("a trailer with the card's id does not open by itself", MatchStatus.PICKER, d.status)
    }

    @Test
    fun anotherId() {
        // Another Douban id is another work, whatever its title: 南太平洋 the series against the 1958 film
        val d = VodMatch.decide(VodMatch.rankCandidates(ListItem("南太平洋", "", "tv", "26636816"), listOf(VodItem(vodId = "1", title = "南太平洋", year = "1958", typeName = "爱情片", typePid = 1, doubanId = "1294854"))))
        assertEquals("the only candidate has another Douban id: the picker, not opened", listOf("PICKER", listOf("1")), listOf(d.status.name, ids(d.candidates)))
        assertEquals(
            "another id costs 50, so the best title, year and type (140) stays under 100",
            90,
            VodMatch.scoreCandidate(ListItem("a", "2024", "tv", "1"), VodItem(title = "a", year = "2024", typeName = "国产剧", doubanId = "2")),
        )
        assertEquals(
            "another id on a title with nothing in common ranks last, at 0",
            listOf("2" to 65, "1" to 0),
            VodMatch.rankCandidates(ListItem("a", doubanId = "1"), listOf(VodItem(vodId = "1", title = "zzz", doubanId = "2"), VodItem(vodId = "2", title = "ab"))).map { it.item.vodId to it.score },
        )
    }
}
