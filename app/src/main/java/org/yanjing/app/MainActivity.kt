package org.yanjing.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import org.yanjing.app.diagnostics.StartupRecovery
import kotlinx.coroutines.flow.first
import org.yanjing.app.ui.YanJingApp
import org.yanjing.app.ui.YanJingTheme

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(org.yanjing.app.i18n.I18n.wrap(base))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        // Also cover existing desktop shortcuts pointing directly at this component.
        StartupRecovery(applicationContext).begin()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A recreated activity has already handled the request that started it.
        if (savedInstanceState == null) handle(intent)
        setContent {
            val model: AppViewModel = viewModel()
            val state by model.state.collectAsStateWithLifecycle()
            LaunchedEffect(model) {
                model.state.first { !it.loading }
                withFrameNanos { }
                withFrameNanos { }
                StartupRecovery(applicationContext).complete()
                model.updates.start()
            }
            YanJingTheme(state.appearance, state.dynamicColor) { YanJingApp(state, model) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onStop() {
        super.onStop()
        DailyWidget.refresh(applicationContext)
    }

    private fun handle(intent: Intent) {
        val model = ViewModelProvider(this)[AppViewModel::class.java]
        when (intent.action) {
            StartupActivity.ACTION_LOOKUP -> intent.getStringExtra(StartupActivity.EXTRA_QUERY)?.let(model::lookUp)
            StartupActivity.ACTION_OPEN -> model.openLink(intent.getStringExtra(StartupActivity.EXTRA_VERSION).orEmpty(),
                intent.getStringExtra(StartupActivity.EXTRA_KEY).orEmpty())
        }
    }
}
