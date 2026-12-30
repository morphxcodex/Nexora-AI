package com.velox.ai

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import com.velox.ai.data.prefs.ThemeMode
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.service.AgentState
import com.velox.ai.ui.navigation.VeloxRoot
import com.velox.ai.ui.theme.VeloxTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Single-activity host. Everything (splash, voice dashboard, chat, settings) is Compose.
 * The theme (dark / light / system) follows the user's preference in Settings.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var prefs: UserPreferences
    @Inject lateinit var state: AgentState

    override fun onCreate(savedInstanceState: Bundle?) {
        // Cold-start system splash (dark background + Velox mark) → hands over to the Compose splash.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // never a black screen: the very first frame already uses the app theme's background
        // (chosen in Settings), not the system night colour, even before Compose draws.
        window.setBackgroundDrawable(ColorDrawable(if (appIsDark()) 0xFF121022.toInt() else 0xFFFBFAFF.toInt()))

        setContent {
            val settings by prefs.settings.collectAsState()
            val running by state.running.collectAsState()
            val dark = when (settings.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            // Status / navigation bar icons follow the *in-app* theme, not the system theme,
            // so a light lavender UI never ends up with white-on-white bar icons.
            val view = LocalView.current
            if (!view.isInEditMode) {
                SideEffect {
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !dark
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        controller.isAppearanceLightNavigationBars = !dark
                    }
                    // While the assistant is on, the display stays on – no black screen mid-task.
                    view.keepScreenOn = running
                }
            }
            SideEffect {
                window.setBackgroundDrawable(ColorDrawable(if (dark) 0xFF121022.toInt() else 0xFFFBFAFF.toInt()))
            }
            VeloxTheme(themeMode = settings.themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    VeloxRoot()
                }
            }
        }
    }

    /** The theme the app will show on this launch – read synchronously so the first frame is right. */
    private fun appIsDark(): Boolean = when (prefs.settings.value.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }
}
