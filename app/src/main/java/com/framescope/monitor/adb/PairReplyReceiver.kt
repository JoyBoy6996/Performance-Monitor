package com.framescope.monitor.adb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/** Receives the 6-digit code the user typed into the pairing notification. */
class PairReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val code = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_CODE)
            ?.toString()
            ?.trim()
            .orEmpty()
        if (code.length != 6 || code.any { it !in '0'..'9' }) return
        (context.applicationContext as? com.framescope.monitor.FrameScopeApp)
            ?.container?.daemon?.pairWithCode(code)
    }

    internal companion object {
        const val ACTION = "com.qstats.fpsmonitor.PAIR_REPLY"
        const val KEY_CODE = "pairing_code"
    }
}
