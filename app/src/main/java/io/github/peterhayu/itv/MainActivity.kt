package io.github.peterhayu.itv

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.peterhayu.itv.vod.VodBoot
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

class MainActivity : ComponentActivity() {
    private val scope = MainScope()
    private lateinit var shell: Shell

    // OK's down was seen here: an up whose down went elsewhere (the launcher's OK that opened
    // the app) must not act
    private var okDown = false

    // This OK press already sent "options"; its up is swallowed
    private var okLong = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Sources.load(applicationContext)
        VodBoot.init(applicationContext)
        shell = Shell(this, scope)
        setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                shell.Content()
            }
        }
        // A new install has no sources: ask for the link at once, 设置 being three keys away
        if (Sources.empty()) askLink(shell)
    }

    // Every key the app uses is taken here, down and up, before the views see it; the others
    // (volume, home ...) go to the system
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val name = Keys.name(event.keyCode)
        if (name == null) {
            // How an unknown remote's keys are found (Roku's console printed them too)
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                Log.d("iTv", "key: ${KeyEvent.keyCodeToString(event.keyCode)}")
            }
            return super.dispatchKeyEvent(event)
        }
        if (name == Keys.OK) {
            onOk(event)
        } else if (event.action == KeyEvent.ACTION_DOWN && (event.repeatCount == 0 || name in Keys.REPEATING)) {
            send(name)
        }
        return true
    }

    // OK acts on its up, so that a long press can send "options" instead (no * key here)
    private fun onOk(event: KeyEvent) {
        val held = event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) {
                okDown = true
                okLong = false
            } else if (okDown && !okLong && (event.isLongPress || held)) {
                okLong = true
                send(Keys.OPTIONS)
            }
        } else if (event.action == KeyEvent.ACTION_UP) {
            // held: a remote that sends no repeats while a key is held
            if (okDown && !okLong && !event.isCanceled) send(if (held) Keys.OPTIONS else Keys.OK)
            okDown = false
            okLong = false
        }
    }

    // Back that nothing handled is the second Back within 2 s in the menu: exit
    private fun send(key: String) {
        if (!shell.onKey(key) && key == Keys.BACK) finish()
    }

    override fun onStart() {
        super.onStart()
        shell.onAppStart()
    }

    override fun onStop() {
        shell.onAppStop()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
