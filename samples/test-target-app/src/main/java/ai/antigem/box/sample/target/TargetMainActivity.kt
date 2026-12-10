package ai.antigem.box.sample.target

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Deterministic hook target methods intercepted by `:samples:test-module-api82` and
 * `:samples:test-module-api102`.
 */
object TargetHooks {
    @JvmStatic
    fun getApi82Banner(): String = "UNHOOKED_82"

    @JvmStatic
    fun getApi102Banner(): String = "UNHOOKED_102"
}

class TargetMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Intentionally request FLAG_SECURE so AntiGem Box's Disable FLAG_SECURE can be verified deterministically
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0F131A)) {
                    TargetDashboard(context = this)
                }
            }
        }
    }
}

@SuppressLint("HardwareIds")
@Composable
private fun TargetDashboard(context: Context) {
    val scope = rememberCoroutineScope()
    val manufacturer = remember { Build.MANUFACTURER }
    val model = remember { Build.MODEL }
    val androidId = remember {
        runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "null" }
            .getOrElse { "err:${it.javaClass.simpleName}" }
    }

    var hook82 by remember { mutableStateOf(TargetHooks.getApi82Banner()) }
    var hook102 by remember { mutableStateOf(TargetHooks.getApi102Banner()) }
    var noteInput by remember { mutableStateOf("") }
    var savedNote by remember { mutableStateOf("(none)") }
    var asyncBanner by remember { mutableStateOf("IDLE") }
    var galleryInfo by remember { mutableStateOf(queryVirtualGallery(context)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Box Test Target", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Text("FLAG_SECURE=REQUESTED", fontSize = 12.sp, color = Color(0xFF90CAF9))

        // 1. Spoofed Device Identity Card
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2230))) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Device Identity", fontWeight = FontWeight.SemiBold, color = Color(0xFF80CBC4))
                Text("IDENTITY:$manufacturer|$model|$androidId", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.White)
            }
        }

        // 2. Dual Xposed Hooks + Virtualized Prefs Card
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2230))) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Xposed Hook Verification", fontWeight = FontWeight.SemiBold, color = Color(0xFFCE93D8))
                Text("API82:$hook82", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.White)
                Text("API102:$hook102", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.White)
                Button(onClick = {
                    hook82 = TargetHooks.getApi82Banner()
                    hook102 = TargetHooks.getApi102Banner()
                }) {
                    Text("Refresh Hooks")
                }
            }
        }

        // 3. Jetpack Compose OutlinedTextField + InputConnection test
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2230))) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Compose Input Test", fontWeight = FontWeight.SemiBold, color = Color(0xFFFFCC80))
                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    label = { Text("Compose Note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("compose_note_field"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { savedNote = noteInput }) {
                        Text("Save Note")
                    }
                    OutlinedButton(onClick = {
                        asyncBanner = "LOADING..."
                        scope.launch {
                            delay(1200)
                            asyncBanner = "ASYNC_READY_OK"
                        }
                    }) {
                        Text("Trigger Async")
                    }
                }
                Text("SAVED_NOTE:$savedNote", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.White)
                Text("ASYNC_STATE:$asyncBanner", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color(0xFFA5D6A7))
            }
        }

        // 4. Virtual MediaStore Gallery Card
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2230))) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Virtual MediaStore Gallery", fontWeight = FontWeight.SemiBold, color = Color(0xFF90CAF9))
                Text("GALLERY:$galleryInfo", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.White)
                Button(onClick = { galleryInfo = queryVirtualGallery(context) }) {
                    Text("Refresh Gallery")
                }
            }
        }
    }
}

private fun queryVirtualGallery(context: Context): String {
    return runCatching {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
        )
        val names = mutableListOf<String>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
        )?.use { c ->
            val nameIdx = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            while (c.moveToNext()) {
                val n = if (nameIdx >= 0) c.getString(nameIdx) else "item"
                if (!n.isNullOrBlank()) names += n
            }
        }
        "count=${names.size}|latest=${names.firstOrNull() ?: "none"}"
    }.getOrElse { "err=${it.javaClass.simpleName}:${it.message}" }
}
