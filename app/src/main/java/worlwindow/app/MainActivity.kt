package worlwindow.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import worlwindow.app.ui.navigation.WorlWindowNavHost
import worlwindow.app.ui.theme.WorlWindowTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WorlWindowTheme {
                WorlWindowNavHost()
            }
        }
    }
}
