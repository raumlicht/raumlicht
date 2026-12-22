package de.soerface.ledstrip

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import de.soerface.ledstrip.ui.LedStripNavHost
import de.soerface.ledstrip.ui.theme.LedStripTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LedStripTheme {
                LedStripNavHost()
            }
        }
    }
}
