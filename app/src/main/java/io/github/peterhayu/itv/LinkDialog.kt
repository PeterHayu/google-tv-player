package io.github.peterhayu.itv

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import kotlinx.coroutines.launch

private const val THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert

// 资源链接: asks for the link to sources.json, at the first start (MainActivity) and from 设置. The
// system's own dialog and keyboard: a dialog is a window of its own, so its keys do not pass
// MainActivity's, and a phone used as the TV's remote can paste into its field. error: why the
// link typed before did not work, shown above it.
fun askLink(shell: Shell, typed: String = Sources.link(shell.context), error: String = "") {
    val input = EditText(shell.context)
    input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    input.setText(typed)
    input.setSelection(typed.length)
    val builder = AlertDialog.Builder(shell.context, THEME)
        .setTitle("资源链接（sources.json 的网址）")
        .setView(input)
        .setPositiveButton("下载") { _, _ -> downloadLink(shell, input.text.toString()) }
        .setNegativeButton("取消", null)
    if (error != "") builder.setMessage(error)
    val dialog = builder.create()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog.show()
}

// Downloads sources.json from the link, then starts the app again: the list is read at start-up
// only, as after adb push's force-stop. A link that did not work is asked for again.
fun downloadLink(shell: Shell, typed: String) {
    if (typed.isBlank()) return
    val context = shell.context
    val busy = AlertDialog.Builder(context, THEME).setMessage("下载中...").setCancelable(false).show()
    shell.scope.launch {
        val error = Sources.download(context, typed)
        busy.dismiss()
        if (error != "") {
            askLink(shell, typed, error)
        } else {
            context.startActivity(Intent.makeRestartActivityTask(ComponentName(context, MainActivity::class.java)))
            Runtime.getRuntime().exit(0)
        }
    }
}
