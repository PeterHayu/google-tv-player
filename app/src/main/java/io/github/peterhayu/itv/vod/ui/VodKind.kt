package io.github.peterhayu.itv.vod.ui

import androidx.compose.runtime.Composable
import io.github.peterhayu.itv.Screen
import io.github.peterhayu.itv.Shell

// shortcut: compiling stub, replaced when components/vod/VodKind.brs is ported
class VodKind(private val shell: Shell, private val kind: String) : Screen {
    override fun onKey(key: String): Boolean = false

    @Composable
    override fun Content() {
    }
}
