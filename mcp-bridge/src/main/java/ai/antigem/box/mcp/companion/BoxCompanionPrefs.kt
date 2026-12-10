package ai.antigem.box.mcp.companion

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persisted toggle controlling whether the main AntiGem app (`ai.antigem` / `ai.antidev`)
 * may bind to [BoxCompanionService] and obtain an ephemeral MCP Bearer token.
 */
object BoxCompanionPrefs {
    private const val PREFS_NAME = "antigem_box_companion_prefs"
    private const val KEY_BRIDGE_ENABLED = "allow_antigem_bridge"

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _enabled.value = prefs.getBoolean(KEY_BRIDGE_ENABLED, true)
            loaded = true
        }
    }

    fun isBridgeEnabled(context: Context): Boolean {
        init(context)
        return _enabled.value
    }

    fun setBridgeEnabled(context: Context, allow: Boolean) {
        init(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BRIDGE_ENABLED, allow)
            .apply()
        _enabled.value = allow
    }
}
