package org.yanjing.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Hands text selected or shared in another app to the search screen, through the usual startup check. */
class LookupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.toString()?.trim().orEmpty()
        // The search box accepts 200 characters; a longer selection is cut there, visibly, by the search screen.
        if (text.isNotEmpty()) startActivity(Intent(this, StartupActivity::class.java).setAction(StartupActivity.ACTION_LOOKUP)
            .putExtra(StartupActivity.EXTRA_QUERY, text.take(1_000)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
