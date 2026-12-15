package io.github.peterhayu.itv.vod.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.github.peterhayu.itv.px
import io.github.peterhayu.itv.pxSp
import io.github.peterhayu.itv.vod.Card
import io.github.peterhayu.itv.vod.Douban
import io.github.peterhayu.itv.vod.VodTask
import io.github.peterhayu.itv.vod.VodView
import kotlinx.coroutines.launch

// Ported from components/vod/VodCard.brs + .xml: the poster card of every VOD row and grid, laid
// out in its list's widthPx x heightPx box (212 x 390 everywhere): a 2:3 poster, the title on one
// line and a small second line (score or remarks); a 历史 card adds a progress bar. focused: the
// frame round the poster, which the lists show only while they have the focus.
@Composable
fun VodCard(card: Card, focused: Boolean, widthPx: Int, heightPx: Int, modifier: Modifier = Modifier) {
    val posterW = widthPx - 12
    val posterH = posterW * 3 / 2
    // The cover chain, kept per card so a reused cell starts over with its own title: tries 0 the
    // card's picture, 1 the other Douban size, 2 the sites' poster asked for, 3 that poster shown
    var uri by remember(card.pic, card.title) { mutableStateOf(card.pic) }
    var tries by remember(card.pic, card.title) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    Box(modifier.size(widthPx.px, heightPx.px)) {
        if (focused) {
            Box(Modifier.size(widthPx.px, (posterH + 12).px).background(Color(0xFF2E7DF6)))
        }
        Box(Modifier.offset(6.px, 6.px).size(posterW.px, posterH.px).background(Color(0xFF2A2A2A)))
        if (card.pic == "") {
            // A card with no poster (a message, or an item without a picture) shows its title in the box
            Box(
                Modifier.offset(16.px, 6.px).size((posterW - 20).px, posterH.px),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = card.title,
                    style = TextStyle(color = Color(0xFFC8C8C8), fontSize = 28.pxSp, textAlign = TextAlign.Center),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 3,
                )
            }
        } else {
            val shown = uri
            val request = remember(shown) {
                ImageRequest.Builder(context)
                    .data(shown)
                    .apply { Douban.imageHeaders(shown).forEach { (k, v) -> addHeader(k, v) } }
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.offset(6.px, 6.px).size(posterW.px, posterH.px),
                contentScale = ContentScale.Crop,
                onError = {
                    // Some Douban covers fail at one size and load at the other: the other size,
                    // once. When that fails too, the sites' poster of the title (LG's fallback),
                    // so a Douban card is not left grey.
                    if (tries == 0) {
                        val other = VodView.otherCover(shown)
                        if (other != "") {
                            tries = 1
                            uri = other
                        }
                    } else if (tries == 1) {
                        tries = 2
                        val title = card.title
                        scope.launch {
                            val pic = VodTask.sitePoster(title)
                            if (pic != "" && tries == 2) {
                                tries = 3
                                uri = pic
                            }
                        }
                    }
                },
            )
        }
        // A 历史 card shows how much of its episode was watched
        if (card.dur > 0) {
            val barW = (posterW * VodView.progress(card.sec, card.dur)).toInt()
            Box(Modifier.offset(6.px, (posterH - 2).px).size(posterW.px, 8.px).background(Color(0xB3000000)))
            Box(Modifier.offset(6.px, (posterH - 2).px).size(barW.px, 8.px).background(Color(0xFF2E7DF6)))
        }
        if (card.pic != "") {
            Box(
                Modifier.offset(6.px, (posterH + 18).px).size(posterW.px, 40.px),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicText(
                    text = card.title,
                    style = TextStyle(color = Color.White, fontSize = 28.pxSp),
                    overflow = TextOverflow.Ellipsis,
                    softWrap = false,
                    maxLines = 1,
                )
            }
        }
        Box(
            Modifier.offset(6.px, (posterH + 58).px).size(posterW.px, 32.px),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicText(
                text = card.line2,
                style = TextStyle(color = Color(0xFFAAAAAA), fontSize = 24.pxSp),
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
                maxLines = 1,
            )
        }
    }
}
