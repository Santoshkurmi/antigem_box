package ai.antigem.box.xposed.manager

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Persisted LSPosed-style per-module, per-space, per-app scope store.
 */
class XposedScopeStore(context: Context) {
    private val file = File(context.filesDir, "xposed_scopes.json")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val lock = Any()

    private val _configs = MutableStateFlow<Map<String, ModuleScopeConfig>>(load())
    val configs: StateFlow<Map<String, ModuleScopeConfig>> = _configs.asStateFlow()

    fun setModuleEnabled(modulePkg: String, enabled: Boolean) = update { map ->
        val current = map[modulePkg] ?: ModuleScopeConfig()
        map + (modulePkg to current.copy(enabled = enabled))
    }

    fun toggleScopeTarget(modulePkg: String, spaceId: Int, targetPkg: String) = update { map ->
        val current = map[modulePkg] ?: ModuleScopeConfig()
        val target = ScopeTarget(spaceId, targetPkg)
        val nextTargets = if (target in current.targets) {
            current.targets - target
        } else {
            current.targets + target
        }
        map + (modulePkg to current.copy(targets = nextTargets))
    }

    fun setModuleScope(modulePkg: String, enabled: Boolean, targets: List<ScopeTarget>) = update { map ->
        map + (modulePkg to ModuleScopeConfig(enabled = enabled, targets = targets.distinct()))
    }

    fun activeModulesFor(spaceId: Int, targetPkg: String): List<String> =
        _configs.value.entries
            .filter { (_, cfg) -> cfg.enabled && ScopeTarget(spaceId, targetPkg) in cfg.targets }
            .map { it.key }

    private fun update(transform: (Map<String, ModuleScopeConfig>) -> Map<String, ModuleScopeConfig>) {
        val next = synchronized(lock) {
            val updated = transform(_configs.value)
            runCatching { file.writeText(json.encodeToString(updated)) }
            updated
        }
        _configs.value = next
    }

    private fun load(): Map<String, ModuleScopeConfig> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, ModuleScopeConfig>>(file.readText())
        }.getOrDefault(emptyMap())
    }
}
