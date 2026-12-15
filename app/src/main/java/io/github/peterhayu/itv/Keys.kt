package io.github.peterhayu.itv

import android.view.KeyEvent

// The Roku key names the screens see, and the Android keys that send them
object Keys {
    const val UP = "up"
    const val DOWN = "down"
    const val LEFT = "left"
    const val RIGHT = "right"
    const val OK = "OK"
    const val BACK = "back"
    const val OPTIONS = "options"
    const val PLAY = "play"
    const val REV = "rev"
    const val FWD = "fwd"

    // Sent again while held: the arrows, and rev/fwd, which seek as Left/Right do in the player
    val REPEATING = setOf(UP, DOWN, LEFT, RIGHT, REV, FWD)

    // The name of an Android key code, null for a key left to the system (volume, home ...)
    fun name(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> UP
        KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> OK
        KeyEvent.KEYCODE_BACK -> BACK
        // Google TV remotes have no * key: MENU, or a long press of OK (MainActivity); a
        // number-pad remote's * is Roku's
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_STAR -> OPTIONS
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> PLAY
        KeyEvent.KEYCODE_MEDIA_REWIND -> REV
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> FWD
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> (keyCode - KeyEvent.KEYCODE_0).toString()
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> (keyCode - KeyEvent.KEYCODE_NUMPAD_0).toString()
        else -> null
    }
}

// Number keys and the number they build (source/Keys.brs; rules of the LG app's live.js
// typeDigit and detail.js handleDigit). Roku's Lit_ prefix is gone: digits arrive bare here.

// The digit a key carries, "" for any other key
fun Key_Digit(key: String): String = if (key.length == 1 && key[0] in '0'..'9') key else ""

// A channel number: at most 3 digits; one more starts a new number
fun Key_ChannelBuffer(buffer: String, digit: String): String = if (buffer.length >= 3) digit else buffer + digit

// An episode number: the last 3 digits typed
fun Key_EpisodeBuffer(buffer: String, digit: String): String = (buffer + digit).takeLast(3)
