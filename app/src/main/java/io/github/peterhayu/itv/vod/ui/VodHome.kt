package io.github.peterhayu.itv.vod.ui

import androidx.compose.runtime.Composable
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell

// shortcut: compiling stub, replaced when components/vod/VodHome.brs is ported
class VodHome(private val shell: Shell) : Screen {
    override fun onKey(key: String): Boolean = false

    @Composable
    override fun Content() {
    }
}
