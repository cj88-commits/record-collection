package com.recordcollection.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.recordcollection.app.ui.navigation.AppNavigation
import com.recordcollection.app.ui.theme.RecordCollectionTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        // Hold the splash until the app knows where it is going, so there is no blank frame
        // or Settings flash. The deadline stops it hanging if something goes wrong.
        val deadline = android.os.SystemClock.uptimeMillis() + 2_000
        splash.setKeepOnScreenCondition {
            !StartupGate.ready && android.os.SystemClock.uptimeMillis() < deadline
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RecordCollectionTheme {
                AppNavigation()
            }
        }
    }
}

/** Set once the first destination is decided; releases the splash screen. */
object StartupGate {
    @Volatile
    var ready = false
}
