package ai.antigem.box

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import ai.antigem.box.ui.AntiGemBoxApp
import ai.antigem.box.ui.theme.AntiGemBoxTheme

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<BoxViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AntiGemBoxTheme {
                AntiGemBoxApp(viewModel = viewModel)
            }
        }
    }
}
