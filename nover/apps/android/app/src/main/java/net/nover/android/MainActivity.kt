package net.nover.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import net.nover.android.ui.AppRoot
import net.nover.android.ui.theme.NoverTheme

/** The single activity; everything else is Compose (ui/AppRoot). */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val container = (application as NoverApplication).container
        setContent {
            NoverTheme {
                AppRoot(container)
            }
        }
    }
}
